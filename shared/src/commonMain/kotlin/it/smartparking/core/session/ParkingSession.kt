package it.smartparking.core.session

import kotlinx.serialization.Serializable
import it.smartparking.core.detection.VehicleEvidence
import it.smartparking.core.geo.LocationFix
import kotlinx.datetime.Instant
import kotlin.jvm.JvmInline
import kotlin.uuid.Uuid

/** Identificativo univoco della sessione, generato sul dispositivo (UUID v4). */
@Serializable
@JvmInline
value class SessionId(val value: String) {
    companion object {
        fun random(): SessionId = SessionId(Uuid.random().toString())
    }
}

@Serializable
enum class SessionState {
    DETECTED,
    AWAITING_USER_CONFIRMATION,
    /** In attesa dell'inizio dell'orario a pagamento (sosta parcheggiata in orario gratuito). */
    SCHEDULED,
    STARTING,
    START_UNCERTAIN,
    START_FAILED,
    ACTIVE,
    EXTENDING,
    ACTIVE_EXTENSION_FAILED,
    END_PROMPTED,
    STOPPING,
    STOP_UNCERTAIN,
    STOPPED,
    SETTLED,
    SETTLEMENT_FAILED,
    DISCARDED;

    /**
     * Stati in cui il gestore HA confermato la sosta e non l'ha ancora chiusa.
     * È l'unico insieme di stati che la UI può presentare come "SOSTA ATTIVA".
     */
    val isOperatorConfirmedActive: Boolean
        get() = this == ACTIVE || this == EXTENDING || this == ACTIVE_EXTENSION_FAILED || this == END_PROMPTED

    val isTerminal: Boolean get() = this == SETTLED || this == DISCARDED

    /** Stati che richiedono attenzione immediata dell'utente. */
    val isAnomaly: Boolean
        get() = this == START_UNCERTAIN || this == START_FAILED || this == ACTIVE_EXTENSION_FAILED ||
            this == STOP_UNCERTAIN || this == SETTLEMENT_FAILED
}

@Serializable
data class ParkingSession(
    val id: SessionId,
    val vehicleId: String?,
    val plate: String,
    val parkFix: LocationFix,
    /** Istante stimato di arresto del veicolo. */
    val parkedAt: Instant,
    val evidence: VehicleEvidence,
    val state: SessionState = SessionState.DETECTED,
    val zoneId: String? = null,
    val operatorId: String? = null,
    /** Inizio sosta comunicato al gestore (può differire da [parkedAt] se programmata). */
    val startAt: Instant? = null,
    val operatorSessionRef: String? = null,
    val paidUntil: Instant? = null,
    val startAttempt: Int = 1,
    val extendAttempt: Int = 0,
    val stopAttempt: Int = 1,
    val stopRequestedAt: Instant? = null,
    val endPromptedAt: Instant? = null,
    val remindersSent: Int = 0,
    val finalAmountCents: Long? = null,
    val settledAmountCents: Long? = null,
    val lastError: String? = null,
) {
    fun startKey() = "${id.value}:start:$startAttempt"
    fun extendKey() = "${id.value}:extend:$extendAttempt"
    fun stopKey() = "${id.value}:stop:$stopAttempt"
    fun captureKey() = "${id.value}:capture"
}
