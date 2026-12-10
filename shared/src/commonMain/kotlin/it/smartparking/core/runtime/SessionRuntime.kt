package it.smartparking.core.runtime

import it.smartparking.core.operator.OperatorCapabilities
import it.smartparking.core.persistence.OutboxItem
import it.smartparking.core.persistence.SessionStore
import it.smartparking.core.safety.SessionSupervisor
import it.smartparking.core.session.ParkingSession
import it.smartparking.core.session.SessionCommand
import it.smartparking.core.session.SessionEvent
import it.smartparking.core.session.SessionId
import it.smartparking.core.session.SessionMachine
import it.smartparking.core.session.SessionState
import it.smartparking.core.session.Transition
import it.smartparking.core.zone.ParkingZone
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock
import kotlin.math.min
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Attesa esponenziale tra i tentativi: 2 s, 4 s, 8 s… fino a [max]. */
data class RetryBackoff(val base: Duration = 2.seconds, val max: Duration = 5.minutes) {
    fun delayFor(attempts: Int): Duration {
        val factor = 1L shl min(attempts, 20)
        return minOf(base * factor.toDouble(), max)
    }
}

data class ProcessReport(val executed: Int, val retried: Int, val failed: Int)

data class RecoveryReport(
    val openSessions: List<ParkingSession>,
    /** Soste in uno stato che richiede attenzione dell'utente. */
    val anomalies: List<ParkingSession>,
    /** Riconciliazioni accodate per sessioni il cui esito non è noto. */
    val reconciliationsQueued: Int,
)

/**
 * Motore delle soste sul dispositivo: collega macchina a stati, archivio e esecuzione dei comandi.
 *
 * Proprietà garantite:
 * - ogni transizione è persistita insieme ai comandi che genera (outbox transazionale);
 * - un comando viene marcato eseguito nella stessa transazione in cui se ne applica l'esito:
 *   se l'app muore nel mezzo, il comando viene rieseguito con la STESSA chiave di idempotenza,
 *   quindi gestore e PSP non creano duplicati;
 * - i comandi verso gestore e PSP di una sessione sono eseguiti in ordine; le notifiche non
 *   vengono mai bloccate da un comando in attesa di rete.
 */
class SessionRuntime(
    private val store: SessionStore,
    private val executor: CommandExecutor,
    private val clock: Clock,
    private val backoff: RetryBackoff = RetryBackoff(),
) {
    private val mutex = Mutex()

    suspend fun create(session: ParkingSession): ParkingSession = mutex.withLock {
        store.create(session, clock.now())
        session
    }

    fun session(id: SessionId): ParkingSession? = store.load(id)?.first

    fun openSessions(): List<ParkingSession> = store.openSessions()

    /** Applica un evento e persiste la transizione. I comandi generati restano in coda per [processDue]. */
    suspend fun dispatch(id: SessionId, event: SessionEvent): Transition = mutex.withLock { dispatchLocked(id, event) }

    private fun dispatchLocked(id: SessionId, event: SessionEvent, alsoInTx: () -> Unit = {}): Transition {
        val (current, version) = store.load(id) ?: error("Sessione inesistente: ${id.value}")
        val t = SessionMachine.reduce(current, event)
        store.transaction {
            when (t) {
                is Transition.Applied -> store.record(current, version, event, t.session, true, t.commands, clock.now())
                is Transition.Ignored -> store.record(current, version, event, current, false, emptyList(), clock.now())
            }
            alsoInTx()
        }
        return t
    }

    /**
     * Esegue i comandi in coda già scaduti. Ripete finché emergono nuovi comandi eseguibili
     * (es. riconciliazione accodata dopo un esito sconosciuto), con un limite di passate.
     */
    suspend fun processDue(maxPasses: Int = 10): ProcessReport {
        var executed = 0
        var retried = 0
        var failed = 0
        repeat(maxPasses) {
            val blocked = mutableSetOf<SessionId>()
            var progress = false
            for (item in store.pendingOutbox()) {
                val blocking = item.command !is SessionCommand.Notify
                if (blocking && item.sessionId in blocked) continue
                if (item.nextAttemptAt > clock.now()) {
                    if (blocking) blocked += item.sessionId
                    continue
                }
                when (runItem(item)) {
                    is ExecutionOutcome.Completed -> { executed++; progress = true }
                    is ExecutionOutcome.RetryLater -> { retried++; if (blocking) blocked += item.sessionId }
                    is ExecutionOutcome.Failed -> failed++
                }
            }
            if (!progress) return ProcessReport(executed, retried, failed)
        }
        return ProcessReport(executed, retried, failed)
    }

    private suspend fun runItem(item: OutboxItem): ExecutionOutcome {
        val session = store.load(item.sessionId)?.first
        if (session == null) {
            mutex.withLock { store.markFailed(item.id, "Sessione inesistente") }
            return ExecutionOutcome.Failed("Sessione inesistente")
        }
        // La chiamata di rete avviene FUORI dal lock: gli eventi dei sensori non restano bloccati.
        val outcome = executor.execute(session, item.command, item.dedupKey)
        mutex.withLock {
            when (outcome) {
                is ExecutionOutcome.Completed -> {
                    val follow = outcome.followUp
                    if (follow == null) store.transaction { store.markDone(item.id) }
                    else dispatchLocked(item.sessionId, follow) { store.markDone(item.id) }
                }
                is ExecutionOutcome.RetryLater ->
                    store.reschedule(item.id, clock.now() + backoff.delayFor(item.attempts), outcome.error)
                is ExecutionOutcome.Failed -> store.markFailed(item.id, outcome.error)
            }
        }
        return outcome
    }

    /**
     * Da chiamare a ogni avvio del processo (anche quando l'OS rilancia l'app in background).
     * Accoda una riconciliazione per le soste il cui esito presso il gestore non è noto e che
     * non hanno già comandi in coda.
     */
    suspend fun recover(): RecoveryReport = mutex.withLock {
        val open = store.openSessions()
        var queued = 0
        store.transaction {
            for (s in open) {
                if (s.state in needsReconciliation && !store.hasPendingOutbox(s.id)) {
                    store.enqueue(s.id, SessionCommand.Reconcile, clock.now())
                    queued++
                }
            }
        }
        RecoveryReport(open, open.filter { it.state.isAnomaly }, queued)
    }

    /**
     * Supervisione periodica delle soste attive (rinnovi, promemoria, tetti di sicurezza),
     * seguita dall'esecuzione dei comandi in coda.
     */
    suspend fun tick(
        supervisor: SessionSupervisor,
        zoneOf: (String) -> ParkingZone?,
        capabilitiesOf: (String) -> OperatorCapabilities?,
    ): ProcessReport {
        val now = clock.now()
        for (s in store.openSessions()) {
            val zone = s.zoneId?.let(zoneOf) ?: continue
            val caps = s.operatorId?.let(capabilitiesOf) ?: continue
            val due = when (s.state) {
                SessionState.SCHEDULED -> if (s.startAt != null && now >= s.startAt) SessionEvent.PaidWindowStarted(now) else null
                else -> supervisor.evaluate(s, zone, caps, now)
            }
            if (due != null) dispatch(s.id, due)
        }
        return processDue()
    }

    private companion object {
        val needsReconciliation = setOf(
            SessionState.STARTING, SessionState.START_UNCERTAIN,
            SessionState.EXTENDING, SessionState.ACTIVE_EXTENSION_FAILED,
            SessionState.STOPPING, SessionState.STOP_UNCERTAIN,
        )
    }
}
