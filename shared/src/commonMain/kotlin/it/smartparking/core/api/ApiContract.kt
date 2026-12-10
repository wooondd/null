package it.smartparking.core.api

import it.smartparking.core.zone.VehicleType
import kotlinx.datetime.Instant
import kotlinx.serialization.Serializable

/*
 * Contratto HTTP tra app e backend, condiviso da entrambi: una modifica qui rompe la
 * compilazione da entrambe le parti invece di emergere in produzione.
 * Le risposte di avvio/estensione/stop sono [it.smartparking.core.operator.OperatorResult].
 */

@Serializable
data class ErrorBody(val code: String, val message: String)

// ---------------------------------------------------------------- accesso

@Serializable
data class LoginBody(val idToken: String)

@Serializable
data class RefreshBody(val refreshToken: String)

@Serializable
data class TokenPair(val accessToken: String, val refreshToken: String, val expiresInSeconds: Long)

// ---------------------------------------------------------------- account

@Serializable
data class VehicleDto(val id: String, val name: String, val plate: String, val type: VehicleType)

@Serializable
data class NewVehicle(val name: String, val plate: String, val type: VehicleType = VehicleType.CAR)

@Serializable
data class Profile(
    val userId: String,
    val maxDurationMinutes: Int,
    val maxSpendCents: Long,
    val paymentMethodLabel: String?,
    val vehicles: List<VehicleDto>,
)

@Serializable
data class PolicyUpdate(val maxDurationMinutes: Int, val maxSpendCents: Long)

@Serializable
data class PushTokenUpdate(val token: String, val platform: String)

@Serializable
data class PaymentMethodBody(val paymentMethodRef: String, val label: String)

// ---------------------------------------------------------------- soste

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
data class CaptureResponse(val status: String, val amountCents: Long, val pspReference: String?)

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

// ---------------------------------------------------------------- zone

@Serializable
data class PackSummary(
    val packId: String,
    val dataVersion: String,
    val municipalityCode: String,
    val municipalityName: String,
    /** [minLat, minLon, maxLat, maxLon]: permette al dispositivo di scegliere i pacchetti senza inviare la posizione. */
    val bbox: List<Double>,
)

@Serializable
data class SignedPack(val content: String, val signature: String, val keyId: String)

@Serializable
data class PublicKeyInfo(val keyId: String, val algorithm: String, val publicKey: String)
