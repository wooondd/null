package it.smartparking.core.payment

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface PaymentResult {
    data class Captured(val pspReference: String, val amountCents: Long) : PaymentResult
    /** Rifiuto definitivo (carta scaduta, fondi insufficienti, SCA richiesta…). */
    data class Declined(val reason: String) : PaymentResult
    /** Esito sconosciuto: va ritentato con la stessa chiave di idempotenza. */
    data class Unknown(val cause: String) : PaymentResult
}

/**
 * Addebito finale di una sosta. L'implementazione reale vive nel backend (Payment Service),
 * che usa il metodo tokenizzato e il mandato off-session presso il PSP: il dispositivo non
 * vede mai i dati della carta. Sul dispositivo questa interfaccia è un client del backend.
 */
interface PaymentProcessor {
    val isSimulation: Boolean
    suspend fun capture(idempotencyKey: String, sessionId: String, amountCents: Long): PaymentResult
}

/** SIMULAZIONE di pagamento per l'MVP: nessun denaro viene mosso. Idempotente per chiave. */
class SimulatedPaymentProcessor : PaymentProcessor {
    override val isSimulation = true

    var nextResult: PaymentResult? = null

    private val mutex = Mutex()
    private val captured = mutableMapOf<String, PaymentResult.Captured>()

    /** Numero di addebiti distinti eseguiti (per verificare l'assenza di doppi addebiti). */
    val captureCount: Int get() = captured.size
    val totalCapturedCents: Long get() = captured.values.sumOf { it.amountCents }

    override suspend fun capture(idempotencyKey: String, sessionId: String, amountCents: Long): PaymentResult = mutex.withLock {
        require(amountCents >= 0)
        nextResult?.let { nextResult = null; return@withLock it }
        captured.getOrPut(idempotencyKey) { PaymentResult.Captured("SIMPAY-${captured.size + 1}", amountCents) }
    }
}
