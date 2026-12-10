package it.smartparking.core.remote

import it.smartparking.core.api.CaptureBody
import it.smartparking.core.api.CaptureResponse
import it.smartparking.core.api.ExtendBody
import it.smartparking.core.api.StartBody
import it.smartparking.core.api.StopBody
import it.smartparking.core.operator.BillingMode
import it.smartparking.core.operator.ExtendRequest
import it.smartparking.core.operator.OperatorCapabilities
import it.smartparking.core.operator.OperatorResult
import it.smartparking.core.operator.OperatorSessionStatus
import it.smartparking.core.operator.ParkingOperatorGateway
import it.smartparking.core.operator.StartRequest
import it.smartparking.core.operator.StopRequest
import it.smartparking.core.payment.PaymentProcessor
import it.smartparking.core.payment.PaymentResult
import it.smartparking.core.zone.VehicleType

/** Dati del dispositivo necessari al server per avviare la sosta (punto di sosta, veicolo, limiti). */
data class StartContext(
    val vehicleName: String,
    val plate: String,
    val vehicleType: VehicleType,
    val lat: Double,
    val lon: Double,
    val accuracyMeters: Double,
    val account: AccountSpec,
)

/**
 * Gestore visto dal dispositivo quando le soste passano dal backend: è il server a parlare con il
 * gestore reale (o simulato) della zona e a gestire pre-autorizzazione e addebito.
 *
 * Mappatura degli esiti, senza mai presumere un successo:
 * - 2xx → l'esito del server (Confermata / Rifiutata / Sconosciuta);
 * - errore del server prima di raggiungere il gestore (4xx) → Rifiutata con il codice del server;
 * - 409 (stessa richiesta in corso), 5xx, rete assente → Sconosciuta: la riconciliazione chiarirà.
 */
class BackendOperatorGateway(
    private val client: BackendClient,
    private val account: BackendAccount,
    private val contextFor: suspend (sessionId: String) -> StartContext?,
    override val operatorId: String,
    /** Dichiarato dal server (/health): se il server usa gestori simulati, l'app lo mostra. */
    private val serverSimulation: () -> Boolean,
) : ParkingOperatorGateway {

    override val isSimulation: Boolean get() = serverSimulation()

    // Il server espone sempre sosta aperta con estensione e interrogazione dello stato.
    override val capabilities = OperatorCapabilities(
        billingMode = BillingMode.OPEN_ENDED,
        supportsExtension = true,
        supportsEarlyStopRefund = true,
        supportsStatusQuery = true,
    )

    override suspend fun start(request: StartRequest): OperatorResult {
        val ctx = contextFor(request.sessionId) ?: return OperatorResult.Rejected("NO_CONTEXT", "Dati della sosta non disponibili sul dispositivo")
        val vehicleId = try {
            account.sync(ctx.account)
            account.vehicleId(ctx.vehicleName, ctx.plate, ctx.vehicleType)
        } catch (e: BackendException) {
            // Il server ha risposto con un errore prima dell'avvio: la sosta non è partita.
            return if (e.status >= 500) OperatorResult.Unknown(e.message ?: "errore del server")
            else OperatorResult.Rejected(e.code, e.message ?: "Richiesta rifiutata dal server")
        }
        val body = StartBody(
            idempotencyKey = request.idempotencyKey,
            sessionId = request.sessionId,
            vehicleId = vehicleId,
            zoneId = request.zoneId,
            startAt = request.startAt,
            durationMinutes = request.durationMinutes,
            parkLat = ctx.lat,
            parkLon = ctx.lon,
            parkAccuracyMeters = ctx.accuracyMeters,
        )
        return client.call("POST", "/v1/sessions/start", apiJson.encodeToString(StartBody.serializer(), body)).toResult()
    }

    override suspend fun extend(request: ExtendRequest): OperatorResult =
        client.call("POST", "/v1/sessions/${request.sessionId}/extend",
            apiJson.encodeToString(ExtendBody.serializer(), ExtendBody(request.idempotencyKey, request.additionalMinutes))).toResult()

    override suspend fun stop(request: StopRequest): OperatorResult =
        client.call("POST", "/v1/sessions/${request.sessionId}/stop",
            apiJson.encodeToString(StopBody.serializer(), StopBody(request.idempotencyKey, request.stopAt))).toResult()

    /** 404 = la sosta non esiste presso il server/gestore; altri errori → eccezione (si ritenta). */
    override suspend fun findSession(sessionId: String): OperatorSessionStatus? {
        val r = client.call("GET", "/v1/sessions/$sessionId/status")
        if (r.status == 404) return null
        return r.decode(OperatorSessionStatus.serializer())
    }

    private fun HttpResponse.toResult(): OperatorResult = when {
        status in 200..299 -> apiJson.decodeFromString(OperatorResult.serializer(), body)
        status == 409 || status >= 500 || status == 401 || status == 429 -> OperatorResult.Unknown(error().message ?: "HTTP $status")
        else -> error().let { OperatorResult.Rejected(it.code, it.message ?: "Richiesta rifiutata") }
    }
}

/**
 * Addebito finale tramite il backend. L'importo effettivo è deciso dal server (importo del gestore,
 * mai oltre la pre-autorizzazione): quello inviato dal dispositivo serve solo come controllo.
 */
class BackendPaymentProcessor(private val client: BackendClient, private val serverSimulation: () -> Boolean) : PaymentProcessor {
    override val isSimulation: Boolean get() = serverSimulation()
    override suspend fun capture(idempotencyKey: String, sessionId: String, amountCents: Long): PaymentResult {
        val r = client.call("POST", "/v1/sessions/$sessionId/capture",
            apiJson.encodeToString(CaptureBody.serializer(), CaptureBody(idempotencyKey, amountCents)))
        if (r.status !in 200..299) return PaymentResult.Unknown(r.error().message ?: "HTTP ${r.status}")
        val c = apiJson.decodeFromString(CaptureResponse.serializer(), r.body)
        return when (c.status) {
            "CAPTURED" -> PaymentResult.Captured(c.pspReference ?: "", c.amountCents)
            "DECLINED" -> PaymentResult.Declined("Pagamento rifiutato")
            else -> PaymentResult.Unknown("Esito di pagamento non riconosciuto: ${c.status}")
        }
    }
}
