package it.smartparking.android.data

import android.annotation.SuppressLint
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Dove si trova l'auto: l'ultimo parcheggio rilevato o avviato a mano (solo sul telefono). */
@Serializable
data class ParkedCar(
    val lat: Double,
    val lon: Double,
    val accuracyMeters: Double,
    val at: Instant,
    /** Nome della zona a pagamento, se il punto è in una zona nota. */
    val zoneName: String? = null,
    /** Esito leggibile: "Sosta da confermare", "Fuori dalle zone a pagamento note"… */
    val outcome: String,
    val sessionId: String? = null,
)

@Serializable
data class JournalEntry(val at: Instant, val text: String)

/**
 * Diario del rilevamento per la versione alpha: ultime 40 voci (fasi del viaggio ed esiti),
 * senza coordinate. Serve a capire, dopo una prova in auto, perché una sosta è o non è partita.
 */
@SuppressLint("ApplySharedPref")
class TripJournal(context: Context) {
    private val prefs = context.getSharedPreferences("trip_journal", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val listSer = ListSerializer(JournalEntry.serializer())

    private val _parked = MutableStateFlow(prefs.getString("parked", null)?.let { runCatching { json.decodeFromString(ParkedCar.serializer(), it) }.getOrNull() })
    val parked: StateFlow<ParkedCar?> = _parked

    private val _entries = MutableStateFlow(prefs.getString("entries", null)?.let { runCatching { json.decodeFromString(listSer, it) }.getOrNull() } ?: emptyList())
    val entries: StateFlow<List<JournalEntry>> = _entries

    @Synchronized
    fun log(at: Instant, text: String) {
        val list = (listOf(JournalEntry(at, text)) + _entries.value).take(40)
        _entries.value = list
        prefs.edit().putString("entries", json.encodeToString(listSer, list)).commit()
    }

    fun setParked(car: ParkedCar?) {
        _parked.value = car
        prefs.edit().apply { if (car == null) remove("parked") else putString("parked", json.encodeToString(ParkedCar.serializer(), car)) }.commit()
    }

    fun clear() {
        prefs.edit().clear().commit()
        _parked.value = null
        _entries.value = emptyList()
    }
}
