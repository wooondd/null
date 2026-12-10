package it.smartparking.core.operator

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Instant
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.minutes

private val stateJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

/**
 * SIMULAZIONE di un gestore della sosta, per l'MVP (Fase 2) e per i test.
 *
 * Non comunica con nessun gestore reale e non rende valida alcuna sosta su strada.
 * [isSimulation] è sempre `true`: l'app mostra il banner "Modalità simulazione".
 *
 * È comunque fedele alle proprietà che pretenderemo dai gestori reali: idempotenza per chiave,
 * rifiuti espliciti, esiti sconosciuti iniettabili, interrogazione dello stato.
 */
class SimulatedParkingOperator(
    override val operatorId: String = "SIMULATED",
    override val capabilities: OperatorCapabilities = OperatorCapabilities(
        billingMode = BillingMode.OPEN_ENDED,
        supportsExtension = true,
        supportsEarlyStopRefund = true,
        supportsStatusQuery = true,
    ),
    /** Calcolo dell'importo finale (zona, inizio, fine) → centesimi, fornito dal chiamante. */
    private val pricing: (zoneId: String, start: Instant, end: Instant) -> Long = { _, _, _ -> 0 },
) : ParkingOperatorGateway {

    override val isSimulation: Boolean = true

    /** Fault injection: se impostato, la prossima chiamata restituisce questo esito. */
    var nextFailure: OperatorResult? = null

    /**
     * Simula un timeout in cui il gestore ha però eseguito l'operazione
     * (il caso più insidioso: il client non sa che la sosta è partita).
     */
    var nextLostResponse: Boolean = false

    @Serializable
    private data class SimSession(
        val ref: String,
        val sessionId: String,
        val zoneId: String,
        val startAt: Instant,
        var paidUntil: Instant?,
        var stoppedAt: Instant? = null,
        var finalAmount: Long? = null,
    )

    @Serializable
    private data class State(val sessions: List<SimSession>, val responses: Map<String, OperatorResult>, val counter: Int)

    /**
     * Chiamato (sotto lock) dopo ogni operazione con lo stato serializzato: l'app lo salva, così la
     * simulazione sopravvive alla chiusura del processo come farebbe un gestore vero.
     */
    var onStateChanged: ((String) -> Unit)? = null

    /** Ripristina uno stato prodotto da [onStateChanged]. Da chiamare prima di qualsiasi operazione. */
    fun restore(encoded: String) {
        val st = stateJson.decodeFromString(State.serializer(), encoded)
        sessions.clear(); st.sessions.associateByTo(sessions) { it.sessionId }
        responses.clear(); responses.putAll(st.responses)
        counter = st.counter
    }

    private fun encodeState() = stateJson.encodeToString(State.serializer(), State(sessions.values.toList(), responses.toMap(), counter))

    private val mutex = Mutex()
    private val sessions = mutableMapOf<String, SimSession>() // per sessionId
    private val responses = mutableMapOf<String, OperatorResult>() // per idempotencyKey
    private var counter = 0

    /** Numero di sessioni effettivamente create (per verificare l'assenza di duplicati). */
    val createdSessions: Int get() = sessions.size

    override suspend fun start(request: StartRequest): OperatorResult = idempotent(request.idempotencyKey) {
        if (capabilities.billingMode == BillingMode.FIXED_DURATION) {
            requireNotNull(request.durationMinutes) { "Durata obbligatoria per sosta a durata fissa" }
        }
        val existing = sessions[request.sessionId]
        val s = existing ?: SimSession(
            ref = "SIM-${++counter}",
            sessionId = request.sessionId,
            zoneId = request.zoneId,
            startAt = request.startAt,
            paidUntil = request.durationMinutes?.let { request.startAt + it.minutes },
        ).also { sessions[request.sessionId] = it }
        OperatorResult.Confirmed(s.ref, s.paidUntil)
    }

    override suspend fun extend(request: ExtendRequest): OperatorResult = idempotent(request.idempotencyKey) {
        val s = sessions[request.sessionId]
        when {
            !capabilities.supportsExtension -> OperatorResult.Rejected("NOT_SUPPORTED", "Estensione non supportata")
            s == null || s.stoppedAt != null -> OperatorResult.Rejected("NOT_ACTIVE", "Sosta non attiva")
            else -> {
                s.paidUntil = (s.paidUntil ?: s.startAt) + request.additionalMinutes.minutes
                OperatorResult.Confirmed(s.ref, s.paidUntil)
            }
        }
    }

    override suspend fun stop(request: StopRequest): OperatorResult = idempotent(request.idempotencyKey) {
        val s = sessions[request.sessionId]
        if (s == null) {
            OperatorResult.Rejected("NOT_FOUND", "Sosta inesistente")
        } else {
            if (s.stoppedAt == null) {
                s.stoppedAt = request.stopAt
                s.finalAmount = pricing(s.zoneId, s.startAt, request.stopAt)
            }
            OperatorResult.Confirmed(s.ref, s.paidUntil, s.finalAmount)
        }
    }

    override suspend fun findSession(sessionId: String): OperatorSessionStatus? = mutex.withLock {
        sessions[sessionId]?.let { OperatorSessionStatus(it.ref, it.stoppedAt == null, it.paidUntil, it.finalAmount) }
    }

    private suspend fun idempotent(key: String, op: () -> OperatorResult): OperatorResult = mutex.withLock {
        nextFailure?.let { nextFailure = null; return@withLock it }
        responses[key]?.let { return@withLock it }
        val result = op()
        if (result !is OperatorResult.Unknown) responses[key] = result
        onStateChanged?.invoke(encodeState())
        if (nextLostResponse) {
            nextLostResponse = false
            return@withLock OperatorResult.Unknown("timeout (simulato): operazione eseguita ma risposta persa")
        }
        result
    }
}
