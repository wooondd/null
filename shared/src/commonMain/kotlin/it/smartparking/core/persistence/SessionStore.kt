package it.smartparking.core.persistence

import app.cash.sqldelight.db.SqlDriver
import it.smartparking.core.persistence.db.SmartParkingDb
import it.smartparking.core.session.ParkingSession
import it.smartparking.core.session.SessionCommand
import it.smartparking.core.session.SessionEvent
import it.smartparking.core.session.SessionId
import it.smartparking.core.session.SessionState
import kotlinx.datetime.Instant
import kotlinx.serialization.json.Json

/** Elemento della coda dei comandi pendenti. */
data class OutboxItem(
    val id: Long,
    val sessionId: SessionId,
    val dedupKey: String,
    val command: SessionCommand,
    val attempts: Int,
    val nextAttemptAt: Instant,
    val lastError: String?,
)

data class StoredEvent(
    val seq: Long,
    val at: Instant,
    val event: SessionEvent,
    val applied: Boolean,
    val resultingState: SessionState,
)

class ConcurrentModificationException(id: SessionId) : IllegalStateException("Sessione ${id.value} modificata in concorrenza")

class OpenSessionExistsException(val vehicleId: String, val existing: SessionId) :
    IllegalStateException("Il veicolo $vehicleId ha già una sosta aperta (${existing.value})")

/**
 * Archivio locale delle soste: istantanea + giornale degli eventi + outbox, scritti in un'unica
 * transazione. Se l'app viene terminata in qualunque momento, il database contiene o tutta la
 * transizione (stato nuovo + comandi da eseguire) o niente.
 *
 * Il driver è fornito dalla piattaforma: SQLCipher su Android/iOS (database cifrato),
 * `JdbcSqliteDriver` su JVM (test e strumenti).
 */
class SessionStore(driver: SqlDriver) {

    private val db = SmartParkingDb(driver)
    private val q = db.smartParkingQueries

    internal val json = Json {
        ignoreUnknownKeys = true // compatibilità con istantanee scritte da versioni successive
        encodeDefaults = true
        classDiscriminator = "type"
    }

    /** Esegue [block] in una transazione. Le eccezioni annullano tutte le scritture. */
    fun <T> transaction(block: () -> T): T = db.transactionWithResult { block() }

    /** Crea una nuova sessione. Rifiuta una seconda sosta aperta per lo stesso veicolo. */
    fun create(session: ParkingSession, now: Instant) = transaction {
        session.vehicleId?.let { v ->
            q.openSessionForVehicle(v).executeAsOneOrNull()?.let { throw OpenSessionExistsException(v, SessionId(it)) }
        }
        q.insertSession(
            id = session.id.value,
            vehicle_id = session.vehicleId,
            state = session.state.name,
            terminal = if (session.state.isTerminal) 1 else 0,
            snapshot = json.encodeToString(ParkingSession.serializer(), session),
            created_at = now.toEpochMilliseconds(),
            updated_at = now.toEpochMilliseconds(),
        )
    }

    fun load(id: SessionId): Pair<ParkingSession, Long>? =
        q.sessionById(id.value).executeAsOneOrNull()?.let { decode(it.snapshot) to it.version }

    fun openSessions(): List<ParkingSession> = q.openSessions().executeAsList().map { decode(it.snapshot) }

    fun recentSessions(limit: Long): List<ParkingSession> = q.recentSessions(limit).executeAsList().map { decode(it.snapshot) }

    /**
     * Registra l'esito di un evento: evento nel giornale, nuova istantanea (se applicato) e comandi
     * in outbox. Deve essere chiamato dentro [transaction].
     */
    internal fun record(
        before: ParkingSession,
        expectedVersion: Long,
        event: SessionEvent,
        after: ParkingSession,
        applied: Boolean,
        commands: List<SessionCommand>,
        now: Instant,
    ) {
        q.insertEvent(
            session_id = before.id.value,
            at = event.at.toEpochMilliseconds(),
            type = event::class.simpleName ?: "Unknown",
            payload = json.encodeToString(SessionEvent.serializer(), event),
            applied = if (applied) 1 else 0,
            resulting_state = after.state.name,
        )
        if (!applied) return
        q.updateSession(
            state = after.state.name,
            terminal = if (after.state.isTerminal) 1 else 0,
            snapshot = json.encodeToString(ParkingSession.serializer(), after),
            updated_at = now.toEpochMilliseconds(),
            id = before.id.value,
            version = expectedVersion,
        )
        if (q.changes().executeAsOne() != 1L) throw ConcurrentModificationException(before.id)
        commands.forEach { enqueue(after.id, it, now) }
    }

    internal fun enqueue(id: SessionId, command: SessionCommand, now: Instant) {
        val seq = q.nextOutboxSeq(id.value).executeAsOne()
        q.insertOutbox(
            session_id = id.value,
            dedup_key = dedupKey(id, command, seq),
            kind = command::class.simpleName ?: "Unknown",
            command = json.encodeToString(SessionCommand.serializer(), command),
            next_attempt_at = now.toEpochMilliseconds(),
            created_at = now.toEpochMilliseconds(),
        )
    }

    /**
     * Chiave di deduplicazione: per i comandi verso gestore/PSP coincide con la chiave di
     * idempotenza (lo stesso comando non viene accodato due volte); per gli altri è sequenziale.
     */
    private fun dedupKey(id: SessionId, c: SessionCommand, seq: Long): String = when (c) {
        is SessionCommand.OperatorStart -> c.idempotencyKey
        is SessionCommand.OperatorExtend -> c.idempotencyKey
        is SessionCommand.OperatorStop -> c.idempotencyKey
        is SessionCommand.CapturePayment -> c.idempotencyKey
        else -> "${id.value}:${c::class.simpleName}:$seq"
    }

    fun pendingOutbox(): List<OutboxItem> = q.pendingOutbox().executeAsList().map {
        OutboxItem(
            id = it.id,
            sessionId = SessionId(it.session_id),
            dedupKey = it.dedup_key,
            command = json.decodeFromString(SessionCommand.serializer(), it.command),
            attempts = it.attempts.toInt(),
            nextAttemptAt = Instant.fromEpochMilliseconds(it.next_attempt_at),
            lastError = it.last_error,
        )
    }

    fun hasPendingOutbox(id: SessionId): Boolean = q.pendingOutboxForSession(id.value).executeAsList().isNotEmpty()

    internal fun markDone(itemId: Long) = q.markOutboxDone(itemId)

    internal fun reschedule(itemId: Long, at: Instant, error: String) = q.rescheduleOutbox(at.toEpochMilliseconds(), error, itemId)

    internal fun markFailed(itemId: Long, error: String) = q.markOutboxFailed(error, itemId)

    fun events(id: SessionId): List<StoredEvent> = q.eventsForSession(id.value).executeAsList().map {
        StoredEvent(
            seq = it.seq,
            at = Instant.fromEpochMilliseconds(it.at),
            event = json.decodeFromString(SessionEvent.serializer(), it.payload),
            applied = it.applied == 1L,
            resultingState = SessionState.valueOf(it.resulting_state),
        )
    }

    /**
     * Conservazione (GDPR, minimizzazione): elimina giornale, outbox e soste concluse prima di
     * [cutoff]. Le soste aperte non vengono mai toccate.
     */
    fun purgeTerminalBefore(cutoff: Instant) = transaction {
        val ms = cutoff.toEpochMilliseconds()
        q.deleteEventsOfTerminalBefore(ms)
        q.deleteOutboxOfTerminalBefore(ms)
        q.deleteSessionsBefore(ms)
    }

    /** Cancellazione completa dei dati locali (cancellazione account / revoca consenso). */
    fun wipe() = q.deleteAll()

    private fun decode(snapshot: String) = json.decodeFromString(ParkingSession.serializer(), snapshot)
}
