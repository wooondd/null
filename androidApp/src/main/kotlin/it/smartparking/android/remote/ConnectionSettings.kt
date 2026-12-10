package it.smartparking.android.remote

import android.annotation.SuppressLint
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

enum class ConnectionMode {
    /** Gestore e pagamenti simulati interamente sul telefono: nessun server, nessun dato inviato. */
    LOCAL_SIMULATION,
    /** Soste gestite dal backend (in Fase 2 un server di sviluppo con gestori e pagamenti simulati). */
    DEV_SERVER,
}

data class ConnectionState(
    val mode: ConnectionMode,
    val serverUrl: String,
    /** Identificativo casuale dell'installazione, usato come identità SOLO verso un server di sviluppo. */
    val installId: String,
    /** Chiave pubblica delle zone fissata al primo collegamento (trust on first use). */
    val pinnedZoneKey: String?,
    val serverSimulation: Boolean,
    val lastSync: String?,
)

@SuppressLint("ApplySharedPref")
class ConnectionSettings(context: Context) {
    private val prefs = context.getSharedPreferences("connection", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<ConnectionState> = _state
    val current get() = _state.value

    private fun read(): ConnectionState {
        val install = prefs.getString("install_id", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("install_id", it).commit() }
        return ConnectionState(
            mode = prefs.getString("mode", null)?.let { runCatching { ConnectionMode.valueOf(it) }.getOrNull() } ?: ConnectionMode.LOCAL_SIMULATION,
            serverUrl = prefs.getString("server_url", null) ?: "http://192.168.1.10:8080",
            installId = install,
            pinnedZoneKey = prefs.getString("pinned_zone_key", null),
            serverSimulation = prefs.getBoolean("server_simulation", true),
            lastSync = prefs.getString("last_sync", null),
        )
    }

    fun update(
        mode: ConnectionMode = current.mode,
        serverUrl: String = current.serverUrl,
        pinnedZoneKey: String? = current.pinnedZoneKey,
        serverSimulation: Boolean = current.serverSimulation,
        lastSync: String? = current.lastSync,
    ) {
        prefs.edit()
            .putString("mode", mode.name)
            .putString("server_url", serverUrl)
            .apply { if (pinnedZoneKey == null) remove("pinned_zone_key") else putString("pinned_zone_key", pinnedZoneKey) }
            .putBoolean("server_simulation", serverSimulation)
            .apply { if (lastSync == null) remove("last_sync") else putString("last_sync", lastSync) }
            .commit()
        _state.value = read()
    }

    fun clear() {
        prefs.edit().clear().commit()
        _state.value = read()
    }
}
