package it.smartparking.backend.sessions

import it.smartparking.backend.Hashing
import it.smartparking.backend.db.Database
import it.smartparking.backend.db.instant
import it.smartparking.backend.db.longOrNull
import it.smartparking.backend.db.query
import it.smartparking.backend.db.queryOne
import it.smartparking.backend.db.update
import it.smartparking.backend.db.uuid
import it.smartparking.backend.notify.PushNotifier
import it.smartparking.backend.payments.CaptureResponse
import it.smartparking.backend.payments.PaymentGateway
import it.smartparking.backend.payments.PspResult
import it.smartparking.backend.users.ConflictException
import it.smartparking.backend.users.NotFoundException
import it.smartparking.backend.users.UserService
import it.smartparking.backend.users.ValidationException
import it.smartparking.backend.zones.ZoneService
import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.operator.ExtendRequest
import it.smartparking.core.operator.OperatorResult
import it.smartparking.core.operator.OperatorSessionStatus
import it.smartparking.core.operator.ParkingOperatorGateway
import it.smartparking.core.operator.StartRequest
import it.smartparking.core.operator.StopRequest
import it.smartparking.core.tariff.TariffCalculator
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID
import kotlin.time.Duration.Companion.minutes

@Serializable
data class StartBody(
    val idempotencyKey: String,
    val sessionId: String,
    val vehicleId: String,
    val zoneId: String,
    val startAt: Instant,
    val durationMinutes: Int? = null,
    val parkLat: Double,
    val parkLon: Double,
    val parkAccuracyMeters: Double,
)

@Serializable
data class ExtendBody(val idempotencyKey: String, val additionalMinutes: Int)

@Serializable
data class StopBody(val idempotencyKey: String, val stopAt: Instant)

@Serializable
data class CaptureBody(val idempotencyKey: String, val amountCents: Long)

@Serializable
data class SessionView(
    val id: String,
    val status: String,
    val zoneId: String,
    val operatorId: String,
    val operatorRef: String?,
    val startAt: Instant,
    val paidUntil: Instant?,
    val stopAt: Instant?,
    val finalAmountCents: Long?,
    val capturedCents: Long?,
)

enum class ServerStatus { STARTING, ACTIVE, UNCERTAIN, STOPPING, STOPPED, SETTLED, FAILED }

internal data class Row(
    val id: UUID,
    val userId: UUID?,
    val zoneId: String,
    val operatorId: String,
    val status: ServerStatus,
    val operatorRef: String?,
    val startAt: Instant,
    val paidUntil: Instant?,
    val stopAt: Instant?,
    val finalAmount: Long?,
    val authorized: Long?,
    val createdAt: Instant,
)

/** Sessione non ancora risolta presso il gestore: il client deve ritentare più tardi (HTTP 503). */
class RetryLaterException(message: String) : Exception(message)

/**
 * Stato autorevole delle soste lato server. Il dispositivo lo usa come "gestore" (stesso contratto
 * [ParkingOperatorGateway]); il server parla con l'adattatore del gestore reale e con il PSP.
 *
 * Garanzie:
 * - ogni richiesta del dispositivo è idempotente per chiave (stessa chiave + corpo diverso = 422);
 * - una sola sosta aperta per veicolo (indice univoco nel database);
 * - pre-autorizzazione pari al tetto di spesa dell'utente; si cattura al massimo l'autorizzato;
 * - l'importo da addebitare è quello del gestore, mai quello inviato dal client;
 * - un solo addebito per sosta (vincolo UNIQUE sui movimenti).
 */
class SessionService(
    private val db: Database,
    private val users: UserService,
    private val zones: ZoneService,
    private val operators: Map<String, ParkingOperatorGateway>,
    private val payments: PaymentGateway,
    private val push: PushNotifier,
    private val clock: Clock,
) {
    private val json = Json { encodeDefaults = true }

    // ------------------------------------------------------------------------ API del dispositivo

    suspend fun start(userId: UUID, b: StartBody): OperatorResult =
        idempotent(userId, b.idempotencyKey, json.encodeToString(StartBody.serializer(), b), OperatorResult.serializer()) { doStart(userId, b) }

    suspend fun extend(userId: UUID, sessionId: UUID, b: ExtendBody): OperatorResult =
        idempotent(userId, b.idempotencyKey, "$sessionId|" + json.encodeToString(ExtendBody.serializer(), b), OperatorResult.serializer()) {
            doExtend(userId, sessionId, b)
        }

    suspend fun stop(userId: UUID, sessionId: UUID, b: StopBody): OperatorResult =
        idempotent(userId, b.idempotencyKey, "$sessionId|" + json.encodeToString(StopBody.serializer(), b), OperatorResult.serializer()) {
            doStop(userId, sessionId, b.stopAt)
        }

    suspend fun capture(userId: UUID, sessionId: UUID, b: CaptureBody): CaptureResponse {
        val row = owned(userId, sessionId)
        if (row.finalAmount != null && b.amountCents != row.finalAmount) {
            audit(sessionId, "CLIENT_AMOUNT_MISMATCH", "client=${b.amountCents} gestore=${row.finalAmount}")
        }
        return doCapture(row)
    }

    /** Stato per la riconciliazione del dispositivo; null = la sosta non esiste/non è partita. */
    suspend fun status(userId: UUID, sessionId: UUID): OperatorSessionStatus? {
        var row = ownedOrNull(userId, sessionId) ?: return null
        if (row.status in setOf(ServerStatus.STARTING, ServerStatus.UNCERTAIN, ServerStatus.STOPPING)) {
            reconcile(row)
            row = ownedOrNull(userId, sessionId) ?: return null
        }
        return when (row.status) {
            ServerStatus.FAILED -> null
            ServerStatus.STARTING, ServerStatus.UNCERTAIN -> throw RetryLaterException("Esito presso il gestore non ancora noto")
            ServerStatus.ACTIVE, ServerStatus.STOPPING -> OperatorSessionStatus(row.operatorRef ?: "", true, row.paidUntil, null)
            ServerStatus.STOPPED, ServerStatus.SETTLED -> OperatorSessionStatus(row.operatorRef ?: "", false, row.paidUntil, row.finalAmount)
        }
    }

    suspend fun view(userId: UUID, sessionId: UUID): SessionView = toView(owned(userId, sessionId))

    suspend fun history(userId: UUID, limit: Int): List<SessionView> = db.tx {
        query("SELECT * FROM parking_session WHERE user_id = ? ORDER BY created_at DESC LIMIT ?", userId, limit.coerceIn(1, 200)) { readRow(it) }
    }.map { toView(it) }

    // ------------------------------------------------------------------------ avvio

    private suspend fun doStart(userId: UUID, b: StartBody): OperatorResult {
        val sessionId = parseUuid(b.sessionId)
        val vehicleId = parseUuid(b.vehicleId)
        val now = clock.now()
        if (b.startAt < now - 20.minutes || b.startAt > now + 2.minutes) {
            throw ValidationException("Orario di inizio non plausibile")
        }
        val (plate, vehicleType) = users.plateOf(userId, vehicleId) ?: throw NotFoundException("Veicolo inesistente")
        val policy = users.policy(userId)
        val paymentRef = policy.paymentMethodRef ?: return reject("NO_PAYMENT_METHOD", "Nessun metodo di pagamento autorizzato")
        val zone = zones.zone(b.zoneId) ?: return reject("UNKNOWN_ZONE", "Zona sconosciuta")
        if (vehicleType !in zone.vehicleTypes) return reject("VEHICLE_NOT_ALLOWED", "Tipo di veicolo non ammesso nella zona")
        if (!zones.isPlausible(zone.id, GeoPoint(b.parkLat, b.parkLon), b.parkAccuracyMeters)) {
            return reject("POSITION_OUTSIDE_ZONE", "La posizione non corrisponde alla zona")
        }
        val gateway = operators[zone.operatorId] ?: return reject("OPERATOR_NOT_INTEGRATED", "Gestore non integrato")

        // Crea (o riprende) la sessione. L'indice univoco impedisce due soste aperte per lo stesso veicolo.
        val existing = db.tx { queryOne("SELECT * FROM parking_session WHERE id = ?", sessionId) { readRow(it) } }
        when {
            existing == null -> try {
                db.tx {
                    update(
                        """INSERT INTO parking_session(id, user_id, vehicle_id, zone_id, zone_data_version, operator_id, status, start_at,
                               park_point, park_accuracy_m, created_at, updated_at)
                           VALUES (?, ?, ?, ?, ?, ?, 'STARTING', ?, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, ?, ?, ?)""",
                        sessionId, userId, vehicleId, zone.id, zone.dataVersion, zone.operatorId, b.startAt,
                        b.parkLon, b.parkLat, b.parkAccuracyMeters, now, now,
                    )
                }
            } catch (e: SQLException) {
                if (e.sqlState == "23505") return reject("OPEN_SESSION_EXISTS", "Il veicolo ha già una sosta aperta")
                throw e
            }
            existing.userId != userId -> throw NotFoundException()
            existing.status == ServerStatus.ACTIVE -> return OperatorResult.Confirmed(existing.operatorRef!!, existing.paidUntil)
            existing.status == ServerStatus.FAILED -> try {
                db.tx { setStatus(sessionId, ServerStatus.STARTING, null) }
            } catch (e: SQLException) {
                if (e.sqlState == "23505") return reject("OPEN_SESSION_EXISTS", "Il veicolo ha già una sosta aperta")
                throw e
            }
            existing.status == ServerStatus.STARTING || existing.status == ServerStatus.UNCERTAIN -> Unit // nuovo tentativo: stessa chiave verso il gestore
            else -> return reject("ALREADY_CLOSED", "Sosta già chiusa")
        }

        // Pre-autorizzazione pari al tetto di spesa: nessun addebito potrà superarlo.
        val auth = authorize(sessionId, paymentRef, policy.maxSpendCents)
        if (auth is PspResult.Declined) {
            db.tx { setStatus(sessionId, ServerStatus.FAILED, "PAYMENT_DECLINED") }
            audit(sessionId, "START_REJECTED", "PAYMENT_DECLINED")
            return reject("PAYMENT_DECLINED", "Pagamento rifiutato: ${auth.reason}")
        }
        if (auth is PspResult.Unknown) {
            db.tx { setStatus(sessionId, ServerStatus.FAILED, "PAYMENT_UNAVAILABLE") }
            return OperatorResult.Unknown("Servizio di pagamento non raggiungibile")
        }

        val result = runCatching {
            gateway.start(StartRequest("$sessionId:start:${b.idempotencyKey}", sessionId.toString(), zone.id, plate, b.startAt, b.durationMinutes))
        }.getOrElse { OperatorResult.Unknown(it.message ?: "errore gestore") }

        db.tx {
            when (result) {
                is OperatorResult.Confirmed -> {
                    update("UPDATE parking_session SET status = 'ACTIVE', operator_ref = ?, paid_until = ?, last_error = NULL, updated_at = ? WHERE id = ?",
                        result.operatorSessionRef, result.paidUntil, clock.now(), sessionId)
                }
                is OperatorResult.Rejected -> setStatus(sessionId, ServerStatus.FAILED, result.code)
                is OperatorResult.Unknown -> setStatus(sessionId, ServerStatus.UNCERTAIN, result.cause)
            }
        }
        audit(sessionId, "START_${result::class.simpleName?.uppercase()}", null)
        return result
    }

    private suspend fun authorize(sessionId: UUID, paymentRef: String, cap: Long): PspResult {
        val existing = db.tx {
            queryOne("SELECT status, psp_reference, amount_cents FROM payment WHERE session_id = ? AND kind = 'AUTHORIZATION'", sessionId) {
                Triple(it.getString("status"), it.getString("psp_reference"), it.getLong("amount_cents"))
            }
        }
        if (existing?.first == "SUCCEEDED") return PspResult.Succeeded(existing.second, existing.third)
        if (existing != null) db.tx { update("DELETE FROM payment WHERE session_id = ? AND kind = 'AUTHORIZATION'", sessionId) }

        val attempt = db.tx { queryOne("SELECT count(*) c FROM audit_log WHERE session_id = ? AND action = 'AUTHORIZE'", sessionId) { it.getInt("c") } } ?: 0
        audit(sessionId, "AUTHORIZE", null)
        val r = payments.authorize("$sessionId:auth:$attempt", paymentRef, cap)
        db.tx {
            when (r) {
                is PspResult.Succeeded -> {
                    insertPayment(sessionId, "AUTHORIZATION", r.amountCents, r.reference, "SUCCEEDED")
                    update("UPDATE parking_session SET authorized_cents = ? WHERE id = ?", r.amountCents, sessionId)
                }
                is PspResult.Declined -> insertPayment(sessionId, "AUTHORIZATION", cap, null, "DECLINED")
                is PspResult.Unknown -> Unit
            }
        }
        return r
    }

    // ------------------------------------------------------------------------ estensione

    private suspend fun doExtend(userId: UUID, sessionId: UUID, b: ExtendBody): OperatorResult {
        val row = owned(userId, sessionId)
        if (row.status != ServerStatus.ACTIVE) return reject("NOT_ACTIVE", "Sosta non attiva")
        if (b.additionalMinutes !in 1..240) throw ValidationException("Durata non valida")
        val gateway = operators[row.operatorId] ?: return reject("OPERATOR_NOT_INTEGRATED", "Gestore non integrato")
        val policy = users.policy(userId)
        val zone = zones.zone(row.zoneId) ?: return reject("UNKNOWN_ZONE", "Zona sconosciuta")

        val newEnd = (row.paidUntil ?: clock.now()) + b.additionalMinutes.minutes
        val cost = TariffCalculator(zone).quote(row.startAt, newEnd).amountCents
        val maxDuration = listOfNotNull(policy.maxDurationMinutes, zone.maxStayMinutes).min().minutes
        if (newEnd - row.startAt > maxDuration || cost > (row.authorized ?: 0)) {
            return reject("SAFETY_LIMIT", "Il rinnovo supererebbe i limiti di durata o di spesa")
        }
        val r = runCatching {
            gateway.extend(ExtendRequest("$sessionId:extend:${b.idempotencyKey}", sessionId.toString(), row.operatorRef!!, b.additionalMinutes))
        }.getOrElse { OperatorResult.Unknown(it.message ?: "errore gestore") }
        if (r is OperatorResult.Confirmed) {
            db.tx { update("UPDATE parking_session SET paid_until = ?, updated_at = ? WHERE id = ?", r.paidUntil, clock.now(), sessionId) }
        }
        audit(sessionId, "EXTEND_${r::class.simpleName?.uppercase()}", null)
        return r
    }

    // ------------------------------------------------------------------------ stop e addebito

    private suspend fun doStop(userId: UUID, sessionId: UUID, requestedStop: Instant): OperatorResult {
        val row = owned(userId, sessionId)
        return stopRow(row, requestedStop, "${sessionId}:stop:client")
    }

    internal suspend fun stopRow(row: Row, requestedStop: Instant, key: String): OperatorResult {
        when (row.status) {
            ServerStatus.STOPPED, ServerStatus.SETTLED -> return OperatorResult.Confirmed(row.operatorRef ?: "", row.paidUntil, row.finalAmount)
            ServerStatus.ACTIVE, ServerStatus.STOPPING -> Unit
            else -> return reject("NOT_ACTIVE", "Sosta non attiva")
        }
        val gateway = operators[row.operatorId] ?: return reject("OPERATOR_NOT_INTEGRATED", "Gestore non integrato")
        // Non si accetta uno stop nel futuro né precedente all'inizio.
        val stopAt = row.stopAt ?: requestedStop.coerceIn(row.startAt, clock.now())
        db.tx {
            update("UPDATE parking_session SET status = 'STOPPING', stop_at = ?, updated_at = ? WHERE id = ?", stopAt, clock.now(), row.id)
        }
        val r = runCatching {
            gateway.stop(StopRequest(key, row.id.toString(), row.operatorRef!!, stopAt))
        }.getOrElse { OperatorResult.Unknown(it.message ?: "errore gestore") }
        db.tx {
            when (r) {
                is OperatorResult.Confirmed -> update(
                    "UPDATE parking_session SET status = 'STOPPED', final_amount_cents = ?, last_error = NULL, updated_at = ? WHERE id = ?",
                    r.finalAmountCents ?: 0L, clock.now(), row.id,
                )
                is OperatorResult.Rejected -> update("UPDATE parking_session SET last_error = ? WHERE id = ?", r.code, row.id)
                is OperatorResult.Unknown -> update("UPDATE parking_session SET last_error = ? WHERE id = ?", r.cause, row.id)
            }
        }
        audit(row.id, "STOP_${r::class.simpleName?.uppercase()}", null)
        return r
    }

    internal suspend fun doCapture(row: Row): CaptureResponse {
        db.tx {
            queryOne("SELECT amount_cents, psp_reference FROM payment WHERE session_id = ? AND kind = 'CAPTURE' AND status = 'SUCCEEDED'", row.id) {
                CaptureResponse("CAPTURED", it.getLong("amount_cents"), it.getString("psp_reference"))
            }
        }?.let { return it }
        if (row.status != ServerStatus.STOPPED && row.status != ServerStatus.SETTLED) throw ConflictException("Sosta non ancora chiusa dal gestore")

        val authRef = db.tx {
            queryOne("SELECT psp_reference FROM payment WHERE session_id = ? AND kind = 'AUTHORIZATION' AND status = 'SUCCEEDED'", row.id) {
                it.getString("psp_reference")
            }
        } ?: throw ConflictException("Nessuna autorizzazione di pagamento")
        // Mai oltre l'autorizzato: l'eccedenza (che non dovrebbe esistere) viene segnalata, non addebitata.
        val amount = minOf(row.finalAmount ?: 0, row.authorized ?: 0)
        if ((row.finalAmount ?: 0) > amount) audit(row.id, "AMOUNT_ABOVE_AUTHORIZATION", "gestore=${row.finalAmount} autorizzato=${row.authorized}")

        return when (val r = payments.capture("${row.id}:capture", authRef, amount)) {
            is PspResult.Succeeded -> {
                db.tx {
                    insertPayment(row.id, "CAPTURE", r.amountCents, r.reference, "SUCCEEDED")
                    update("UPDATE parking_session SET status = 'SETTLED', updated_at = ? WHERE id = ?", clock.now(), row.id)
                }
                audit(row.id, "CAPTURED", null)
                CaptureResponse("CAPTURED", r.amountCents, r.reference)
            }
            is PspResult.Declined -> {
                audit(row.id, "CAPTURE_DECLINED", r.reason)
                CaptureResponse("DECLINED", amount, null)
            }
            is PspResult.Unknown -> throw RetryLaterException("Servizio di pagamento non raggiungibile")
        }
    }

    // ------------------------------------------------------------------------ riconciliazione

    /** Allinea una sessione dall'esito incerto con lo stato presso il gestore. */
    internal suspend fun reconcile(row: Row) {
        val gateway = operators[row.operatorId] ?: return
        if (!gateway.capabilities.supportsStatusQuery) return
        val st = runCatching { gateway.findSession(row.id.toString()) }.getOrElse { return }
        when (row.status) {
            ServerStatus.STARTING, ServerStatus.UNCERTAIN -> db.tx {
                when {
                    st == null -> setStatus(row.id, ServerStatus.FAILED, "NOT_FOUND_AT_OPERATOR")
                    st.active -> update("UPDATE parking_session SET status = 'ACTIVE', operator_ref = ?, paid_until = ?, last_error = NULL, updated_at = ? WHERE id = ?",
                        st.operatorSessionRef, st.paidUntil, clock.now(), row.id)
                    else -> update("UPDATE parking_session SET status = 'STOPPED', operator_ref = ?, final_amount_cents = ?, updated_at = ? WHERE id = ?",
                        st.operatorSessionRef, st.amountCents ?: 0L, clock.now(), row.id)
                }
            }.also { audit(row.id, "RECONCILED", st?.let { if (it.active) "ACTIVE" else "STOPPED" } ?: "MISSING") }
            ServerStatus.STOPPING -> when {
                st != null && !st.active -> db.tx {
                    update("UPDATE parking_session SET status = 'STOPPED', final_amount_cents = ?, updated_at = ? WHERE id = ?", st.amountCents ?: 0L, clock.now(), row.id)
                }
                st != null && st.active -> stopRow(row, row.stopAt ?: clock.now(), "${row.id}:stop:server")
                else -> Unit
            }
            else -> Unit
        }
    }

    internal suspend fun openRows(): List<Row> = db.tx {
        query("SELECT * FROM parking_session WHERE status NOT IN ('SETTLED', 'FAILED')") { readRow(it) }
    }

    internal suspend fun userPolicyMaxMinutes(userId: UUID) = users.policy(userId).maxDurationMinutes

    internal suspend fun notify(row: Row, kind: String) { row.userId?.let { push.notify(it, kind, row.id) } }

    internal suspend fun voidStaleAuthorizations(olderThan: Instant) {
        val stale = db.tx {
            query(
                """SELECT s.id, a.psp_reference FROM parking_session s JOIN payment a ON a.session_id = s.id AND a.kind = 'AUTHORIZATION' AND a.status = 'SUCCEEDED'
                   WHERE s.status = 'FAILED' AND s.updated_at < ? AND NOT EXISTS (SELECT 1 FROM payment v WHERE v.session_id = s.id AND v.kind = 'VOID')""",
                olderThan,
            ) { it.uuid("id")!! to it.getString("psp_reference") }
        }
        for ((id, ref) in stale) {
            val r = payments.void("$id:void", ref)
            if (r is PspResult.Succeeded) db.tx { insertPayment(id, "VOID", 0, r.reference, "SUCCEEDED") }
        }
    }

    internal suspend fun purgeParkPoints(before: Instant): Int = db.tx {
        update("UPDATE parking_session SET park_point = NULL, park_accuracy_m = NULL WHERE park_point IS NOT NULL AND status IN ('SETTLED','FAILED') AND updated_at < ?", before)
    }

    // ------------------------------------------------------------------------ idempotenza

    private suspend fun <T> idempotent(userId: UUID, key: String, request: String, ser: KSerializer<T>, op: suspend () -> T): T {
        if (key.length !in 8..200) throw ValidationException("Chiave di idempotenza non valida")
        val hash = Hashing.sha256(request)
        val stored = db.tx {
            val inserted = update(
                "INSERT INTO idempotency_record(user_id, idem_key, request_hash, created_at) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING",
                userId, key, hash, clock.now(),
            )
            if (inserted == 1) null
            else queryOne("SELECT request_hash, response FROM idempotency_record WHERE user_id = ? AND idem_key = ?", userId, key) {
                it.getString("request_hash") to it.getString("response")
            }
        }
        if (stored != null) {
            if (stored.first != hash) throw ValidationException("Chiave di idempotenza già usata per una richiesta diversa")
            val response = stored.second ?: throw ConflictException("Richiesta con la stessa chiave in corso")
            return json.decodeFromString(ser, response)
        }
        val result = try {
            op()
        } catch (t: Throwable) {
            db.tx { update("DELETE FROM idempotency_record WHERE user_id = ? AND idem_key = ?", userId, key) }
            throw t
        }
        // Un esito sconosciuto non viene memorizzato: il nuovo tentativo deve interrogare di nuovo il gestore.
        db.tx {
            if (result is OperatorResult.Unknown) update("DELETE FROM idempotency_record WHERE user_id = ? AND idem_key = ?", userId, key)
            else update("UPDATE idempotency_record SET response = ? WHERE user_id = ? AND idem_key = ?", json.encodeToString(ser, result), userId, key)
        }
        return result
    }

    // ------------------------------------------------------------------------ helper

    private fun reject(code: String, message: String) = OperatorResult.Rejected(code, message)

    private fun parseUuid(s: String) = try { UUID.fromString(s) } catch (e: IllegalArgumentException) { throw ValidationException("ID non valido") }

    private suspend fun owned(userId: UUID, id: UUID): Row = ownedOrNull(userId, id) ?: throw NotFoundException("Sosta inesistente")

    private suspend fun ownedOrNull(userId: UUID, id: UUID): Row? = db.tx {
        queryOne("SELECT * FROM parking_session WHERE id = ? AND user_id = ?", id, userId) { readRow(it) }
    }

    private fun Connection.setStatus(id: UUID, s: ServerStatus, error: String?) =
        update("UPDATE parking_session SET status = ?, last_error = ?, updated_at = ? WHERE id = ?", s.name, error, clock.now(), id)

    private fun Connection.insertPayment(sessionId: UUID, kind: String, amount: Long, ref: String?, status: String) =
        update(
            "INSERT INTO payment(id, session_id, kind, amount_cents, psp_reference, status, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), sessionId, kind, amount, ref, status, clock.now(),
        )

    private suspend fun audit(sessionId: UUID, action: String, detail: String?) = db.tx {
        update("INSERT INTO audit_log(at, session_id, action, detail) VALUES (?, ?, ?, ?)", clock.now(), sessionId, action, detail)
    }

    private suspend fun toView(r: Row): SessionView {
        val captured = db.tx {
            queryOne("SELECT amount_cents FROM payment WHERE session_id = ? AND kind = 'CAPTURE' AND status = 'SUCCEEDED'", r.id) { it.getLong("amount_cents") }
        }
        return SessionView(r.id.toString(), r.status.name, r.zoneId, r.operatorId, r.operatorRef, r.startAt, r.paidUntil, r.stopAt, r.finalAmount, captured)
    }
}

internal fun readRow(rs: java.sql.ResultSet) = Row(
    id = rs.uuid("id")!!,
    userId = rs.uuid("user_id"),
    zoneId = rs.getString("zone_id"),
    operatorId = rs.getString("operator_id"),
    status = ServerStatus.valueOf(rs.getString("status")),
    operatorRef = rs.getString("operator_ref"),
    startAt = rs.instant("start_at")!!,
    paidUntil = rs.instant("paid_until"),
    stopAt = rs.instant("stop_at"),
    finalAmount = rs.longOrNull("final_amount_cents"),
    authorized = rs.longOrNull("authorized_cents"),
    createdAt = rs.instant("created_at")!!,
)
