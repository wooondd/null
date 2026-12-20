package it.smartparking.android.data

import android.content.Context
import it.smartparking.core.safety.UnattendedPolicy
import it.smartparking.core.zone.VehicleType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.minutes

@Serializable
data class Vehicle(
    val id: String,
    val name: String,
    val plate: String,
    val type: VehicleType = VehicleType.CAR,
    /** Indirizzo Bluetooth dell'autoradio associata (opzionale). */
    val bluetoothAddress: String? = null,
    /** Veicolo usato quando la connessione non identifica l'auto (es. Android Auto). */
    val isDefault: Boolean = false,
    /** Aspetto sulla mappa: carrozzeria e colore (solo grafica). */
    val body: CarBody = CarBody.BERLINA,
    val color: Int = CarColors.default,
)

@Serializable
enum class CarBody(val label: String) {
    UTILITARIA("Utilitaria"),
    BERLINA("Berlina"),
    COUPE("Coupé"),
    SPORTIVA("Sportiva"),
    SUV("SUV"),
    STATION_WAGON("Station wagon"),
}

object CarColors {
    const val default: Int = 0xFF2563EB.toInt()
    val all: List<Pair<String, Int>> = listOf(
        "Blu" to 0xFF2563EB.toInt(),
        "Rosso" to 0xFFDC2626.toInt(),
        "Bianco" to 0xFFF1F5F9.toInt(),
        "Nero" to 0xFF1F2937.toInt(),
        "Grigio" to 0xFF94A3B8.toInt(),
        "Giallo" to 0xFFFACC15.toInt(),
        "Verde" to 0xFF16A34A.toInt(),
        "Arancione" to 0xFFF97316.toInt(),
    )
}

data class SettingsState(
    val onboardingDone: Boolean,
    /** Consenso esplicito (GDPR) al monitoraggio automatico in background. */
    val monitoringConsent: Boolean,
    /** Interruttore "pausa monitoraggio" sempre disponibile. */
    val monitoringEnabled: Boolean,
    val autoStartEnabled: Boolean,
    val paymentMethodLabel: String?,
    val vehicles: List<Vehicle>,
    val maxDurationMinutes: Int,
    val maxSpendCents: Long,
    val stopAtPaidWindowEnd: Boolean,
    val retentionDays: Int,
    /** Consenso a scaricare i parcheggi da OpenStreetMap per l'area attorno al telefono. */
    val osmEnabled: Boolean,
    /** Mappa 3D (MapLibre); spenta = mappa semplice osmdroid, utile se il telefono ha problemi grafici. */
    val map3d: Boolean = true,
) {
    val defaultVehicle: Vehicle? get() = vehicles.firstOrNull { it.isDefault } ?: vehicles.firstOrNull()
    val monitoringActive: Boolean get() = monitoringConsent && monitoringEnabled
    val paymentMandateValid: Boolean get() = paymentMethodLabel != null

    fun policy() = UnattendedPolicy(
        maxDuration = maxDurationMinutes.minutes,
        maxSpendCents = maxSpendCents,
        stopAtPaidWindowEnd = stopAtPaidWindowEnd,
    )
}

/**
 * Impostazioni locali. Nessun dato di posizione viene salvato qui.
 * Scrittura sincrona (commit): un consenso revocato deve valere anche se il processo muore subito dopo.
 */
@android.annotation.SuppressLint("ApplySharedPref")
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val vehiclesSerializer = ListSerializer(Vehicle.serializer())

    private val _state = MutableStateFlow(read())
    val state: StateFlow<SettingsState> = _state
    val current: SettingsState get() = _state.value

    private fun read() = SettingsState(
        onboardingDone = prefs.getBoolean("onboarding_done", false),
        monitoringConsent = prefs.getBoolean("monitoring_consent", false),
        monitoringEnabled = prefs.getBoolean("monitoring_enabled", true),
        autoStartEnabled = prefs.getBoolean("auto_start", true),
        paymentMethodLabel = prefs.getString("payment_label", null),
        vehicles = prefs.getString("vehicles", null)?.let { json.decodeFromString(vehiclesSerializer, it) } ?: emptyList(),
        maxDurationMinutes = prefs.getInt("max_duration_min", 240),
        maxSpendCents = prefs.getLong("max_spend_cents", 1_000),
        stopAtPaidWindowEnd = prefs.getBoolean("stop_at_paid_end", true),
        retentionDays = prefs.getInt("retention_days", 395),
        osmEnabled = prefs.getBoolean("osm_enabled", false),
        map3d = prefs.getBoolean("map_3d", true),
    )

    fun update(block: SettingsEditor.() -> Unit) {
        val editor = prefs.edit()
        SettingsEditor(editor, json, vehiclesSerializer, current).block()
        editor.commit()
        _state.value = read()
    }

    fun clear() {
        prefs.edit().clear().commit()
        _state.value = read()
    }

    class SettingsEditor internal constructor(
        private val e: android.content.SharedPreferences.Editor,
        private val json: Json,
        private val ser: kotlinx.serialization.KSerializer<List<Vehicle>>,
        private val cur: SettingsState,
    ) {
        fun onboardingDone(v: Boolean) { e.putBoolean("onboarding_done", v) }
        fun monitoringConsent(v: Boolean) { e.putBoolean("monitoring_consent", v) }
        fun monitoringEnabled(v: Boolean) { e.putBoolean("monitoring_enabled", v) }
        fun autoStart(v: Boolean) { e.putBoolean("auto_start", v) }
        fun paymentMethod(label: String?) { if (label == null) e.remove("payment_label") else e.putString("payment_label", label) }
        fun maxDurationMinutes(v: Int) { e.putInt("max_duration_min", v) }
        fun maxSpendCents(v: Long) { e.putLong("max_spend_cents", v) }
        fun stopAtPaidWindowEnd(v: Boolean) { e.putBoolean("stop_at_paid_end", v) }
        fun osmEnabled(v: Boolean) { e.putBoolean("osm_enabled", v) }
        fun map3d(v: Boolean) { e.putBoolean("map_3d", v) }
        fun vehicles(transform: (List<Vehicle>) -> List<Vehicle>) {
            var list = transform(cur.vehicles)
            if (list.isNotEmpty() && list.none { it.isDefault }) list = list.mapIndexed { i, v -> v.copy(isDefault = i == 0) }
            e.putString("vehicles", json.encodeToString(ser, list))
        }
    }
}
