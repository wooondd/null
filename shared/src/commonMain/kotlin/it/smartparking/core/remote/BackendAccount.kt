package it.smartparking.core.remote

import it.smartparking.core.api.NewVehicle
import it.smartparking.core.api.PaymentMethodBody
import it.smartparking.core.api.PolicyUpdate
import it.smartparking.core.api.Profile
import it.smartparking.core.api.VehicleDto
import it.smartparking.core.zone.VehicleType
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Ciò che il dispositivo ha autorizzato: il server lo replica prima di ogni avvio. */
data class AccountSpec(
    val maxDurationMinutes: Int,
    val maxSpendCents: Long,
    /** null = nessun mandato di pagamento sul dispositivo: il server rifiuterà l'avvio. */
    val paymentMethodRef: String?,
    val paymentMethodLabel: String?,
)

/**
 * Allinea al server limiti, metodo di pagamento e veicoli definiti sul dispositivo.
 * Il dispositivo resta la fonte delle scelte dell'utente; il server le applica.
 */
class BackendAccount(private val client: BackendClient) {
    private val lock = Mutex()
    private var synced: AccountSpec? = null
    private val vehicleIds = mutableMapOf<String, String>() // targa normalizzata → id sul server

    suspend fun profile(): Profile = client.get("/v1/me", Profile.serializer())

    suspend fun sync(spec: AccountSpec) = lock.withLock {
        if (spec == synced) return@withLock
        // Il server accetta 15–1440 min e 0,50–100,00 €: i valori del dispositivo sono già in questi limiti.
        client.send("PUT", "/v1/me/policy", PolicyUpdate.serializer(),
            PolicyUpdate(spec.maxDurationMinutes.coerceIn(15, 1440), spec.maxSpendCents.coerceIn(50, 10_000)), Profile.serializer())
        if (spec.paymentMethodRef != null) {
            client.send("PUT", "/v1/me/payment-method", PaymentMethodBody.serializer(),
                PaymentMethodBody(spec.paymentMethodRef, spec.paymentMethodLabel ?: "Metodo di pagamento"), Profile.serializer())
        }
        synced = spec
    }

    /** Id sul server del veicolo con questa targa; lo registra se manca. */
    suspend fun vehicleId(name: String, plate: String, type: VehicleType): String = lock.withLock {
        val key = normalizePlate(plate)
        vehicleIds[key]?.let { return@withLock it }
        val id = try {
            client.send("POST", "/v1/me/vehicles", NewVehicle.serializer(), NewVehicle(name, plate, type), VehicleDto.serializer()).id
        } catch (e: BackendException) {
            if (e.status != 409) throw e
            profile().vehicles.firstOrNull { normalizePlate(it.plate) == key }?.id ?: throw e
        }
        vehicleIds[key] = id
        id
    }

    /** Da chiamare quando cambia server o utente. */
    suspend fun reset() = lock.withLock { synced = null; vehicleIds.clear() }

    companion object {
        fun normalizePlate(p: String) = p.uppercase().filter { it.isLetterOrDigit() }
    }
}
