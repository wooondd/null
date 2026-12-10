package it.smartparking.core.runtime

import it.smartparking.core.operator.ExtendRequest
import it.smartparking.core.operator.OperatorResult
import it.smartparking.core.operator.ParkingOperatorGateway
import it.smartparking.core.operator.StartRequest
import it.smartparking.core.operator.StopRequest
import it.smartparking.core.payment.PaymentProcessor
import it.smartparking.core.payment.PaymentResult
import it.smartparking.core.session.ParkingSession
import it.smartparking.core.session.SessionCommand
import it.smartparking.core.session.SessionEvent
import it.smartparking.core.session.StartPolicy
import it.smartparking.core.session.UserNotification
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.Clock

sealed interface ExecutionOutcome {
    /** Comando eseguito; [followUp] è l'evento da applicare alla sessione (se c'è). */
    data class Completed(val followUp: SessionEvent?) : ExecutionOutcome

    /** Errore transitorio (rete assente…): ritentare più tardi, stessa chiave di idempotenza. */
    data class RetryLater(val error: String) : ExecutionOutcome

    /** Impossibile eseguire, ritentare non serve. La sessione resta nello stato di anomalia già notificato. */
    data class Failed(val error: String) : ExecutionOutcome
}

/** Notifiche locali. [id] è stabile: una notifica rieseguita sostituisce la precedente, non si duplica. */
interface Notifier {
    suspend fun show(notification: UserNotification, id: String)
}

interface CommandExecutor {
    suspend fun execute(session: ParkingSession, command: SessionCommand, dedupKey: String): ExecutionOutcome
}

/**
 * Esecutore standard dei comandi della macchina a stati.
 *
 * Le chiamate al gestore non producono mai "riprova più tardi": qualunque errore diventa un esito
 * [OperatorResult.Unknown], che la macchina a stati trasforma in stato incerto + notifica +
 * riconciliazione. È la riconciliazione a ritentare finché la rete non torna.
 */
class DefaultCommandExecutor(
    private val gatewayFor: (operatorId: String) -> ParkingOperatorGateway?,
    private val payments: PaymentProcessor,
    private val notifier: Notifier,
    private val clock: Clock,
) : CommandExecutor {

    override suspend fun execute(session: ParkingSession, command: SessionCommand, dedupKey: String): ExecutionOutcome {
        val now = clock.now()
        return when (command) {
            is SessionCommand.Notify -> guarded { notifier.show(command.notification, dedupKey); ExecutionOutcome.Completed(null) }

            is SessionCommand.OperatorStart -> {
                val gw = gateway(session) ?: return noGateway(SessionEvent.OperatorStartResult(noGatewayResult, now))
                val req = StartRequest(
                    idempotencyKey = command.idempotencyKey,
                    sessionId = session.id.value,
                    zoneId = command.zoneId,
                    plate = session.plate,
                    startAt = command.startAt,
                    durationMinutes = StartPolicy.initialDurationMinutes(gw.capabilities),
                )
                ExecutionOutcome.Completed(SessionEvent.OperatorStartResult(callOperator { gw.start(req) }, clock.now()))
            }

            is SessionCommand.OperatorExtend -> {
                val gw = gateway(session) ?: return noGateway(SessionEvent.OperatorExtendResult(noGatewayResult, now))
                val req = ExtendRequest(command.idempotencyKey, session.id.value, command.operatorSessionRef, gw.capabilities.fractionMinutes)
                ExecutionOutcome.Completed(SessionEvent.OperatorExtendResult(callOperator { gw.extend(req) }, clock.now()))
            }

            is SessionCommand.OperatorStop -> {
                val gw = gateway(session) ?: return noGateway(SessionEvent.OperatorStopResult(noGatewayResult, now))
                val req = StopRequest(command.idempotencyKey, session.id.value, command.operatorSessionRef, command.stopAt)
                ExecutionOutcome.Completed(SessionEvent.OperatorStopResult(callOperator { gw.stop(req) }, clock.now()))
            }

            SessionCommand.Reconcile -> {
                val gw = gateway(session) ?: return ExecutionOutcome.Failed("Gestore non disponibile")
                if (!gw.capabilities.supportsStatusQuery) return ExecutionOutcome.Failed("Il gestore non consente l'interrogazione dello stato")
                guarded { ExecutionOutcome.Completed(SessionEvent.Reconciled(gw.findSession(session.id.value), clock.now())) }
            }

            is SessionCommand.CapturePayment -> guarded {
                when (val r = payments.capture(command.idempotencyKey, session.id.value, command.amountCents)) {
                    is PaymentResult.Captured -> ExecutionOutcome.Completed(SessionEvent.PaymentSettled(r.amountCents, clock.now()))
                    is PaymentResult.Declined -> ExecutionOutcome.Completed(SessionEvent.PaymentFailed(r.reason, clock.now()))
                    is PaymentResult.Unknown -> ExecutionOutcome.RetryLater(r.cause)
                }
            }
        }
    }

    private fun gateway(s: ParkingSession) = s.operatorId?.let(gatewayFor)

    private val noGatewayResult = OperatorResult.Rejected("NO_GATEWAY", "Gestore non integrato")

    private fun noGateway(e: SessionEvent) = ExecutionOutcome.Completed(e)

    private suspend fun callOperator(call: suspend () -> OperatorResult): OperatorResult = try {
        call()
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        OperatorResult.Unknown(t.message ?: t::class.simpleName ?: "errore")
    }

    private suspend fun guarded(block: suspend () -> ExecutionOutcome): ExecutionOutcome = try {
        block()
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        ExecutionOutcome.RetryLater(t.message ?: t::class.simpleName ?: "errore")
    }
}
