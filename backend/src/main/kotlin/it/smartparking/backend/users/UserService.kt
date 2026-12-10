package it.smartparking.backend.users

import it.smartparking.backend.DataCipher
import it.smartparking.backend.db.Database
import it.smartparking.backend.db.query
import it.smartparking.backend.db.queryOne
import it.smartparking.backend.db.update
import it.smartparking.backend.db.uuid
import it.smartparking.core.zone.VehicleType
import kotlinx.datetime.Clock
import kotlinx.serialization.Serializable
import java.sql.SQLException
import java.util.UUID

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

class ConflictException(message: String) : Exception(message)
class ValidationException(message: String) : Exception(message)
class NotFoundException(message: String = "Non trovato") : Exception(message)

data class UserPolicy(val maxDurationMinutes: Int, val maxSpendCents: Long, val paymentMethodRef: String?)

class UserService(private val db: Database, private val cipher: DataCipher, private val clock: Clock) {

    private val plateRegex = Regex("^[A-Z0-9]{5,8}$")

    suspend fun profile(userId: UUID): Profile = db.tx {
        val vehicles = query("SELECT * FROM vehicle WHERE user_id = ? ORDER BY created_at", userId) {
            VehicleDto(it.getString("id"), it.getString("name"), cipher.decrypt(it.getString("plate_encrypted")), VehicleType.valueOf(it.getString("vehicle_type")))
        }
        queryOne("SELECT * FROM app_user WHERE id = ?", userId) {
            Profile(userId.toString(), it.getInt("max_duration_min"), it.getLong("max_spend_cents"), it.getString("payment_method_label"), vehicles)
        } ?: throw NotFoundException()
    }

    suspend fun policy(userId: UUID): UserPolicy = db.tx {
        queryOne("SELECT * FROM app_user WHERE id = ?", userId) {
            UserPolicy(it.getInt("max_duration_min"), it.getLong("max_spend_cents"), it.getString("payment_method_ref"))
        } ?: throw NotFoundException()
    }

    suspend fun updatePolicy(userId: UUID, p: PolicyUpdate) {
        if (p.maxDurationMinutes !in 15..1440 || p.maxSpendCents !in 50..10_000) throw ValidationException("Limiti fuori intervallo")
        db.tx { update("UPDATE app_user SET max_duration_min = ?, max_spend_cents = ? WHERE id = ?", p.maxDurationMinutes, p.maxSpendCents, userId) }
    }

    suspend fun setPaymentMethod(userId: UUID, ref: String?, label: String?) = db.tx {
        update("UPDATE app_user SET payment_method_ref = ?, payment_method_label = ? WHERE id = ?", ref, label, userId)
    }

    suspend fun setPushToken(userId: UUID, u: PushTokenUpdate) {
        if (u.platform !in setOf("ios", "android") || u.token.length !in 10..4096) throw ValidationException("Token push non valido")
        db.tx { update("UPDATE app_user SET push_token = ?, push_platform = ? WHERE id = ?", u.token, u.platform, userId) }
    }

    suspend fun addVehicle(userId: UUID, v: NewVehicle): VehicleDto {
        val plate = v.plate.uppercase().filter(Char::isLetterOrDigit)
        if (!plateRegex.matches(plate)) throw ValidationException("Targa non valida")
        if (v.name.isBlank() || v.name.length > 60) throw ValidationException("Nome non valido")
        val id = UUID.randomUUID()
        try {
            db.tx {
                update(
                    "INSERT INTO vehicle(id, user_id, name, plate_encrypted, plate_hash, vehicle_type, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    id, userId, v.name.trim(), cipher.encrypt(plate), cipher.fingerprint(plate), v.type.name, clock.now(),
                )
            }
        } catch (e: SQLException) {
            if (e.sqlState == "23505") throw ConflictException("Veicolo già registrato") else throw e
        }
        return VehicleDto(id.toString(), v.name.trim(), plate, v.type)
    }

    suspend fun deleteVehicle(userId: UUID, vehicleId: UUID) = db.tx {
        val open = queryOne(
            "SELECT 1 FROM parking_session WHERE vehicle_id = ? AND status IN ('STARTING','ACTIVE','UNCERTAIN','STOPPING')", vehicleId,
        ) { true }
        if (open == true) throw ConflictException("Il veicolo ha una sosta aperta")
        if (update("DELETE FROM vehicle WHERE id = ? AND user_id = ?", vehicleId, userId) == 0) throw NotFoundException()
    }

    /** Targa in chiaro, solo per l'invio al gestore. */
    suspend fun plateOf(userId: UUID, vehicleId: UUID): Pair<String, VehicleType>? = db.tx {
        queryOne("SELECT plate_encrypted, vehicle_type FROM vehicle WHERE id = ? AND user_id = ?", vehicleId, userId) {
            cipher.decrypt(it.getString("plate_encrypted")) to VehicleType.valueOf(it.getString("vehicle_type"))
        }
    }

    /**
     * Cancellazione account (GDPR art. 17). Rifiutata con soste aperte. Le soste concluse restano
     * solo come documento contabile, anonimizzate: nessun legame con l'utente, il veicolo o il luogo.
     */
    suspend fun deleteAccount(userId: UUID) = db.tx {
        val open = queryOne(
            "SELECT 1 FROM parking_session WHERE user_id = ? AND status NOT IN ('SETTLED','FAILED')", userId,
        ) { true }
        if (open == true) throw ConflictException("Ci sono soste non concluse: terminale prima di cancellare l'account")
        update("UPDATE parking_session SET user_id = NULL, vehicle_id = NULL, park_point = NULL, park_accuracy_m = NULL WHERE user_id = ?", userId)
        update("DELETE FROM app_user WHERE id = ?", userId)
    }
}
