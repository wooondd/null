package it.smartparking.backend.payments

import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap

sealed interface PspResult {
    data class Succeeded(val reference: String, val amountCents: Long) : PspResult
    data class Declined(val reason: String) : PspResult
    data class Unknown(val cause: String) : PspResult
}

/**
 * Fornitore di servizi di pagamento (PSP). In Fase 3: adattatore Stripe/Adyen con PaymentIntent a
 * cattura manuale (pre-autorizzazione), metodo salvato off-session (mandato) e chiavi di idempotenza.
 * Tutte le operazioni DEVONO essere idempotenti per chiave.
 */
interface PaymentGateway {
    val isSimulation: Boolean
    suspend fun authorize(idempotencyKey: String, paymentMethodRef: String, amountCents: Long): PspResult
    suspend fun capture(idempotencyKey: String, authorizationRef: String, amountCents: Long): PspResult
    suspend fun void(idempotencyKey: String, authorizationRef: String): PspResult
}

/** SIMULAZIONE: nessun denaro viene mosso. Idempotente per chiave come un PSP reale. */
class SimulatedPaymentGateway : PaymentGateway {
    override val isSimulation = true
    private val results = ConcurrentHashMap<String, PspResult>()
    /** Metodo di pagamento che simula il rifiuto della carta. */
    val declinedMethod = "sim_declined"

    val operations: Map<String, PspResult> get() = results

    override suspend fun authorize(idempotencyKey: String, paymentMethodRef: String, amountCents: Long) =
        results.computeIfAbsent(idempotencyKey) {
            if (paymentMethodRef == declinedMethod) PspResult.Declined("card_declined")
            else PspResult.Succeeded("sim_auth_${results.size + 1}", amountCents)
        }

    override suspend fun capture(idempotencyKey: String, authorizationRef: String, amountCents: Long) =
        results.computeIfAbsent(idempotencyKey) { PspResult.Succeeded("sim_cap_${results.size + 1}", amountCents) }

    override suspend fun void(idempotencyKey: String, authorizationRef: String) =
        results.computeIfAbsent(idempotencyKey) { PspResult.Succeeded("sim_void_${results.size + 1}", 0) }
}

@Serializable
data class CaptureResponse(val status: String, val amountCents: Long, val pspReference: String?)
