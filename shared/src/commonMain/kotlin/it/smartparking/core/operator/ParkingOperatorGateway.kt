package it.smartparking.core.operator

import kotlinx.serialization.Serializable
import kotlinx.datetime.Instant

enum class BillingMode {
    /** Start/stop: si paga il tempo effettivo. */
    OPEN_ENDED,
    /** Biglietto a durata fissa, eventualmente estendibile. */
    FIXED_DURATION,
}

/**
 * Funzionalità dichiarate dal gestore nel contratto di integrazione.
 * La logica della sosta si adatta a queste capacità: nulla è presunto.
 */
data class OperatorCapabilities(
    val billingMode: BillingMode,
    val supportsExtension: Boolean,
    val supportsEarlyStopRefund: Boolean,
    val supportsStatusQuery: Boolean,
    /** Durata della prima frazione / di ogni estensione per [BillingMode.FIXED_DURATION]. */
    val fractionMinutes: Int = 30,
) {
    /** Senza estensioni, una sosta a durata fissa non può essere gestita in automatico. */
    val supportsAutomaticSessions: Boolean
        get() = billingMode == BillingMode.OPEN_ENDED || supportsExtension
}

data class StartRequest(
    val idempotencyKey: String,
    val sessionId: String,
    val zoneId: String,
    val plate: String,
    val startAt: Instant,
    /** Richiesto solo per [BillingMode.FIXED_DURATION]. */
    val durationMinutes: Int?,
)

data class ExtendRequest(
    val idempotencyKey: String,
    val sessionId: String,
    val operatorSessionRef: String,
    val additionalMinutes: Int,
)

data class StopRequest(
    val idempotencyKey: String,
    val sessionId: String,
    val operatorSessionRef: String,
    val stopAt: Instant,
)

@Serializable
sealed interface OperatorResult {
    /** Il gestore ha confermato. [operatorSessionRef] è l'ID transazione del gestore. */
    @Serializable
    data class Confirmed(
        val operatorSessionRef: String,
        /** Fine del periodo pagato (sosta a durata fissa) o null (sosta aperta). */
        val paidUntil: Instant?,
        /** Importo finale confermato dal gestore (solo nello stop). */
        val finalAmountCents: Long? = null,
    ) : OperatorResult

    /** Rifiuto esplicito: la sosta NON è attiva/estesa/chiusa. */
    @Serializable
    data class Rejected(val code: String, val message: String) : OperatorResult

    /** Esito sconosciuto (timeout, rete): va riconciliato, mai presunto. */
    @Serializable
    data class Unknown(val cause: String) : OperatorResult
}

@Serializable
data class OperatorSessionStatus(
    val operatorSessionRef: String,
    val active: Boolean,
    val paidUntil: Instant?,
    val amountCents: Long?,
)

/**
 * Contratto verso un gestore della sosta. Ogni gestore convenzionato avrà un adattatore
 * lato backend che implementa questa interfaccia secondo le API che ci fornirà.
 *
 * Nessuna implementazione reale esiste finché non c'è un accordo con un gestore:
 * l'unica implementazione presente è [SimulatedParkingOperator].
 */
interface ParkingOperatorGateway {
    val operatorId: String
    val capabilities: OperatorCapabilities

    /** true se l'implementazione è una simulazione: la UI DEVE dichiararlo all'utente. */
    val isSimulation: Boolean

    suspend fun start(request: StartRequest): OperatorResult
    suspend fun extend(request: ExtendRequest): OperatorResult
    suspend fun stop(request: StopRequest): OperatorResult

    /** Interroga lo stato per riconciliazione; null se la sessione non esiste presso il gestore. */
    suspend fun findSession(sessionId: String): OperatorSessionStatus?
}
