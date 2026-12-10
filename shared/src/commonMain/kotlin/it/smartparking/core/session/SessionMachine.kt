package it.smartparking.core.session

import kotlinx.serialization.Serializable
import it.smartparking.core.operator.OperatorResult
import it.smartparking.core.operator.OperatorSessionStatus
import it.smartparking.core.session.SessionState.*
import kotlinx.datetime.Instant

/** Ragioni per cui serve la conferma dell'utente prima di avviare. */
@Serializable
enum class ConfirmationReason {
    ZONE_NEAR_BOUNDARY, ZONE_LOW_ACCURACY, MULTIPLE_ZONES, ZONE_NOT_OPERATOR_VERIFIED,
    VEHICLE_NOT_CONFIRMED, DETECTION_DELAYED, AUTO_START_DISABLED, OPERATOR_NEEDS_DURATION,
    /** Avvio richiesto manualmente dall'utente dal pulsante della dashboard. */
    MANUAL_START,
}

@Serializable
enum class DiscardReason { OUTSIDE_PAID_ZONE, NO_PAID_PERIOD_AHEAD, USER_DECLINED, RETURNED_BEFORE_START, NO_PAYMENT_MANDATE }

@Serializable
enum class AutoStopReason {
    /** Finito l'orario a pagamento della zona: nessun rischio di sanzione. */
    PAID_WINDOW_ENDED,
    MAX_DURATION_REACHED,
    MAX_SPEND_REACHED,
}

@Serializable
sealed interface SessionEvent {
    val at: Instant

    // --- Decisione di avvio
    @Serializable
    data class AutoStartDecided(val zoneId: String, val operatorId: String, override val at: Instant) : SessionEvent
    @Serializable
    data class ConfirmationNeeded(val reason: ConfirmationReason, val candidateZoneIds: List<String>, override val at: Instant) : SessionEvent
    @Serializable
    data class StartScheduled(val zoneId: String, val operatorId: String, val startAt: Instant, override val at: Instant) : SessionEvent
    @Serializable
    data class Discarded(val reason: DiscardReason, override val at: Instant) : SessionEvent
    @Serializable
    data class PaidWindowStarted(override val at: Instant) : SessionEvent

    // --- Azioni dell'utente
    @Serializable
    data class UserConfirmedStart(val zoneId: String, val operatorId: String, override val at: Instant) : SessionEvent
    @Serializable
    data class UserDeclined(override val at: Instant) : SessionEvent
    @Serializable
    data class UserRetryStart(override val at: Instant) : SessionEvent
    @Serializable
    data class UserExtended(override val at: Instant) : SessionEvent
    @Serializable
    data class UserConfirmedEnd(override val at: Instant) : SessionEvent

    // --- Rilevamento
    @Serializable
    data class ReturnDetected(override val at: Instant) : SessionEvent

    // --- Esiti del gestore
    @Serializable
    data class OperatorStartResult(val result: OperatorResult, override val at: Instant) : SessionEvent
    @Serializable
    data class OperatorExtendResult(val result: OperatorResult, override val at: Instant) : SessionEvent
    @Serializable
    data class OperatorStopResult(val result: OperatorResult, override val at: Instant) : SessionEvent
    /** Esito della riconciliazione: [status] null = la sessione non esiste presso il gestore. */
    @Serializable
    data class Reconciled(val status: OperatorSessionStatus?, override val at: Instant) : SessionEvent

    // --- Supervisione
    @Serializable
    data class ExtensionDue(override val at: Instant) : SessionEvent
    @Serializable
    data class RetryExtension(override val at: Instant) : SessionEvent
    @Serializable
    data class AutoStop(val reason: AutoStopReason, override val at: Instant) : SessionEvent
    @Serializable
    data class ReminderDue(override val at: Instant) : SessionEvent

    // --- Pagamento
    @Serializable
    data class PaymentSettled(val amountCents: Long, override val at: Instant) : SessionEvent
    @Serializable
    data class PaymentFailed(val reason: String, override val at: Instant) : SessionEvent
}

@Serializable
enum class NotificationKind {
    CONFIRM_ZONE, START_SCHEDULED, SESSION_ACTIVE, START_FAILED, START_UNCERTAIN,
    EXTENSION_FAILED, END_PROMPT, END_REMINDER, AUTO_STOPPED, STOP_UNCERTAIN,
    RECEIPT, PAYMENT_FAILED,
}

@Serializable
data class UserNotification(
    val kind: NotificationKind,
    val sessionId: SessionId,
    /** true = notifica time-sensitive (iOS) / alta priorità (Android). */
    val urgent: Boolean,
    val detail: String? = null,
)

/** Effetti collaterali richiesti dalla macchina a stati; eseguiti dal runtime tramite outbox. */
@Serializable
sealed interface SessionCommand {
    @Serializable
    data class OperatorStart(val idempotencyKey: String, val zoneId: String, val startAt: Instant) : SessionCommand
    @Serializable
    data class OperatorExtend(val idempotencyKey: String, val operatorSessionRef: String) : SessionCommand
    @Serializable
    data class OperatorStop(val idempotencyKey: String, val operatorSessionRef: String, val stopAt: Instant) : SessionCommand
    @Serializable
    data object Reconcile : SessionCommand
    @Serializable
    data class CapturePayment(val idempotencyKey: String, val amountCents: Long) : SessionCommand
    @Serializable
    data class Notify(val notification: UserNotification) : SessionCommand
}

sealed interface Transition {
    data class Applied(val session: ParkingSession, val commands: List<SessionCommand>) : Transition

    /** Evento non applicabile allo stato corrente (es. risposta duplicata): ignorato, sessione invariata. */
    data class Ignored(val session: ParkingSession, val reason: String) : Transition

    val resulting: ParkingSession
        get() = when (this) {
            is Applied -> session
            is Ignored -> session
        }
}

/**
 * Macchina a stati della sosta: funzione pura (stato, evento) → (stato, comandi).
 *
 * Invariante fondamentale: l'unico modo di entrare in [ACTIVE] è un [OperatorResult.Confirmed]
 * del gestore (diretto o ottenuto per riconciliazione).
 */
object SessionMachine {

    fun reduce(s: ParkingSession, e: SessionEvent): Transition = when (e) {
        is SessionEvent.AutoStartDecided -> from(s, e, DETECTED) {
            startRequested(s.copy(zoneId = e.zoneId, operatorId = e.operatorId, startAt = s.parkedAt))
        }
        is SessionEvent.ConfirmationNeeded -> from(s, e, DETECTED) {
            apply(s.copy(state = AWAITING_USER_CONFIRMATION), notify(s, NotificationKind.CONFIRM_ZONE, urgent = true, e.reason.name))
        }
        is SessionEvent.StartScheduled -> from(s, e, DETECTED, AWAITING_USER_CONFIRMATION) {
            apply(
                s.copy(state = SCHEDULED, zoneId = e.zoneId, operatorId = e.operatorId, startAt = e.startAt),
                notify(s, NotificationKind.START_SCHEDULED, urgent = false),
            )
        }
        is SessionEvent.Discarded -> from(s, e, DETECTED, AWAITING_USER_CONFIRMATION, SCHEDULED) {
            apply(s.copy(state = DISCARDED, lastError = e.reason.name))
        }
        is SessionEvent.PaidWindowStarted -> from(s, e, SCHEDULED) { startRequested(s) }
        is SessionEvent.UserConfirmedStart -> from(s, e, AWAITING_USER_CONFIRMATION) {
            startRequested(s.copy(zoneId = e.zoneId, operatorId = e.operatorId, startAt = s.startAt ?: e.at))
        }
        is SessionEvent.UserDeclined -> from(s, e, AWAITING_USER_CONFIRMATION, SCHEDULED) {
            apply(s.copy(state = DISCARDED, lastError = DiscardReason.USER_DECLINED.name))
        }
        is SessionEvent.UserRetryStart -> from(s, e, START_FAILED) {
            // Nuovo tentativo dopo un rifiuto esplicito: nuova chiave di idempotenza.
            startRequested(s.copy(startAttempt = s.startAttempt + 1, startAt = maxOf(s.startAt ?: e.at, e.at)))
        }
        is SessionEvent.OperatorStartResult -> from(s, e, STARTING, START_UNCERTAIN) { onStartResult(s, e.result) }
        is SessionEvent.Reconciled -> onReconciled(s, e)
        is SessionEvent.ExtensionDue -> from(s, e, ACTIVE, END_PROMPTED) { extensionRequested(s) }
        is SessionEvent.RetryExtension -> from(s, e, ACTIVE_EXTENSION_FAILED) { extensionRequested(s) }
        is SessionEvent.OperatorExtendResult -> from(s, e, EXTENDING) { onExtendResult(s, e.result) }
        is SessionEvent.ReturnDetected -> when (s.state) {
            ACTIVE, EXTENDING, ACTIVE_EXTENSION_FAILED -> apply(
                s.copy(state = END_PROMPTED, endPromptedAt = e.at, remindersSent = 0),
                notify(s, NotificationKind.END_PROMPT, urgent = true),
            )
            // Rientro prima dell'avvio effettivo: non serve pagare.
            AWAITING_USER_CONFIRMATION, SCHEDULED -> apply(s.copy(state = DISCARDED, lastError = DiscardReason.RETURNED_BEFORE_START.name))
            else -> ignore(s, e)
        }
        is SessionEvent.UserExtended -> from(s, e, END_PROMPTED) {
            apply(s.copy(state = ACTIVE, endPromptedAt = null, remindersSent = 0))
        }
        is SessionEvent.ReminderDue -> from(s, e, END_PROMPTED) {
            apply(s.copy(remindersSent = s.remindersSent + 1), notify(s, NotificationKind.END_REMINDER, urgent = true))
        }
        is SessionEvent.UserConfirmedEnd -> from(s, e, ACTIVE, END_PROMPTED, ACTIVE_EXTENSION_FAILED) { stopRequested(s, e.at) }
        is SessionEvent.AutoStop -> from(s, e, ACTIVE, END_PROMPTED, ACTIVE_EXTENSION_FAILED) {
            val stop = stopRequested(s, e.at)
            apply(stop.session, stop.commands + notify(s, NotificationKind.AUTO_STOPPED, urgent = true, e.reason.name))
        }
        is SessionEvent.OperatorStopResult -> from(s, e, STOPPING, STOP_UNCERTAIN) { onStopResult(s, e.result) }
        is SessionEvent.PaymentSettled -> from(s, e, STOPPED, SETTLEMENT_FAILED) {
            apply(s.copy(state = SETTLED, settledAmountCents = e.amountCents), notify(s, NotificationKind.RECEIPT, urgent = false))
        }
        is SessionEvent.PaymentFailed -> from(s, e, STOPPED) {
            apply(s.copy(state = SETTLEMENT_FAILED, lastError = e.reason), notify(s, NotificationKind.PAYMENT_FAILED, urgent = true, e.reason))
        }
    }

    // ---------------------------------------------------------------- avvio

    private fun startRequested(s: ParkingSession): Transition.Applied {
        val zone = requireNotNull(s.zoneId) { "Zona mancante" }
        val next = s.copy(state = STARTING)
        return apply(next, SessionCommand.OperatorStart(next.startKey(), zone, requireNotNull(s.startAt)))
    }

    private fun onStartResult(s: ParkingSession, r: OperatorResult): Transition = when (r) {
        is OperatorResult.Confirmed -> apply(
            s.copy(state = ACTIVE, operatorSessionRef = r.operatorSessionRef, paidUntil = r.paidUntil, lastError = null),
            notify(s, NotificationKind.SESSION_ACTIVE, urgent = false),
        )
        is OperatorResult.Rejected -> apply(
            s.copy(state = START_FAILED, lastError = "${r.code}: ${r.message}"),
            notify(s, NotificationKind.START_FAILED, urgent = true, r.message),
        )
        // Esito sconosciuto: NON è attiva e NON è fallita. Lo diciamo all'utente e riconciliamo.
        is OperatorResult.Unknown -> apply(
            s.copy(state = START_UNCERTAIN, lastError = r.cause),
            SessionCommand.Reconcile,
            notify(s, NotificationKind.START_UNCERTAIN, urgent = true, r.cause),
        )
    }

    // ---------------------------------------------------------------- estensione

    private fun extensionRequested(s: ParkingSession): Transition.Applied {
        val ref = requireNotNull(s.operatorSessionRef)
        val next = s.copy(state = EXTENDING, extendAttempt = s.extendAttempt + 1)
        return apply(next, SessionCommand.OperatorExtend(next.extendKey(), ref))
    }

    private fun onExtendResult(s: ParkingSession, r: OperatorResult): Transition = when (r) {
        is OperatorResult.Confirmed -> apply(
            s.copy(state = if (s.endPromptedAt != null) END_PROMPTED else ACTIVE, paidUntil = r.paidUntil, lastError = null),
        )
        is OperatorResult.Rejected -> apply(
            s.copy(state = ACTIVE_EXTENSION_FAILED, lastError = "${r.code}: ${r.message}"),
            notify(s, NotificationKind.EXTENSION_FAILED, urgent = true, r.message),
        )
        is OperatorResult.Unknown -> apply(
            s.copy(state = ACTIVE_EXTENSION_FAILED, lastError = r.cause),
            SessionCommand.Reconcile,
            notify(s, NotificationKind.EXTENSION_FAILED, urgent = true, r.cause),
        )
    }

    // ---------------------------------------------------------------- stop

    private fun stopRequested(s: ParkingSession, at: Instant): Transition.Applied {
        val ref = requireNotNull(s.operatorSessionRef)
        val next = s.copy(state = STOPPING, stopRequestedAt = at)
        return apply(next, SessionCommand.OperatorStop(next.stopKey(), ref, at))
    }

    private fun onStopResult(s: ParkingSession, r: OperatorResult): Transition = when (r) {
        is OperatorResult.Confirmed -> stopped(s, r.finalAmountCents)
        is OperatorResult.Rejected -> apply(
            s.copy(state = STOP_UNCERTAIN, lastError = "${r.code}: ${r.message}"),
            SessionCommand.Reconcile,
            notify(s, NotificationKind.STOP_UNCERTAIN, urgent = true, r.message),
        )
        is OperatorResult.Unknown -> apply(
            s.copy(state = STOP_UNCERTAIN, lastError = r.cause),
            SessionCommand.Reconcile,
            notify(s, NotificationKind.STOP_UNCERTAIN, urgent = true, r.cause),
        )
    }

    private fun stopped(s: ParkingSession, finalAmount: Long?): Transition.Applied {
        val amount = finalAmount ?: 0
        val next = s.copy(state = STOPPED, finalAmountCents = amount, lastError = null)
        return apply(next, SessionCommand.CapturePayment(next.captureKey(), amount))
    }

    // ---------------------------------------------------------------- riconciliazione

    private fun onReconciled(s: ParkingSession, e: SessionEvent.Reconciled): Transition {
        val st = e.status
        return when (s.state) {
            // STARTING/STOPPING/EXTENDING: usati dal recupero dopo un crash, se il comando non è più in coda.
            START_UNCERTAIN, STARTING -> when {
                st == null -> apply(
                    s.copy(state = START_FAILED, lastError = "Sosta non presente presso il gestore"),
                    notify(s, NotificationKind.START_FAILED, urgent = true, "Sosta non avviata: avviala manualmente"),
                )
                st.active -> apply(
                    s.copy(state = ACTIVE, operatorSessionRef = st.operatorSessionRef, paidUntil = st.paidUntil, lastError = null),
                    notify(s, NotificationKind.SESSION_ACTIVE, urgent = false),
                )
                else -> stopped(s.copy(operatorSessionRef = st.operatorSessionRef), st.amountCents)
            }
            ACTIVE_EXTENSION_FAILED, EXTENDING -> when {
                st == null || !st.active -> ignore(s, e)
                // L'estensione è andata a buon fine presso il gestore anche se la risposta era persa.
                st.paidUntil != null && (s.paidUntil == null || st.paidUntil > s.paidUntil) -> apply(
                    s.copy(state = if (s.endPromptedAt != null) END_PROMPTED else ACTIVE, paidUntil = st.paidUntil, lastError = null),
                )
                s.state == EXTENDING -> apply(
                    s.copy(state = ACTIVE_EXTENSION_FAILED, lastError = "Estensione non registrata dal gestore"),
                    notify(s, NotificationKind.EXTENSION_FAILED, urgent = true),
                )
                else -> ignore(s, e)
            }
            STOP_UNCERTAIN, STOPPING -> when {
                st != null && !st.active -> stopped(s, st.amountCents)
                st != null && st.active -> {
                    // Il gestore non ha chiuso: si ripete lo stop con una nuova chiave.
                    val next = s.copy(state = STOPPING, stopAttempt = s.stopAttempt + 1)
                    apply(next, SessionCommand.OperatorStop(next.stopKey(), st.operatorSessionRef, s.stopRequestedAt ?: e.at))
                }
                else -> ignore(s, e)
            }
            else -> ignore(s, e)
        }
    }

    // ---------------------------------------------------------------- helper

    private inline fun from(s: ParkingSession, e: SessionEvent, vararg allowed: SessionState, block: () -> Transition): Transition =
        if (s.state in allowed) block() else ignore(s, e)

    private fun ignore(s: ParkingSession, e: SessionEvent) =
        Transition.Ignored(s, "${e::class.simpleName} non applicabile in ${s.state}")

    private fun apply(s: ParkingSession, vararg commands: SessionCommand) = Transition.Applied(s, commands.toList())

    private fun apply(s: ParkingSession, commands: List<SessionCommand>) = Transition.Applied(s, commands)

    private fun notify(s: ParkingSession, kind: NotificationKind, urgent: Boolean, detail: String? = null) =
        SessionCommand.Notify(UserNotification(kind, s.id, urgent, detail))
}
