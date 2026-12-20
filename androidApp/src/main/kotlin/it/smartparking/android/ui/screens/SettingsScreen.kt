package it.smartparking.android.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import it.smartparking.android.AppGraph
import it.smartparking.android.data.Format
import it.smartparking.android.monitoring.CurrentLocation
import it.smartparking.android.remote.ConnectionMode
import it.smartparking.android.monitoring.GeofenceManager
import it.smartparking.android.monitoring.MonitoringScheduler
import it.smartparking.android.monitoring.MonitoringService
import it.smartparking.android.ui.ScreenBar
import it.smartparking.android.ui.SectionCard
import it.smartparking.core.geo.GeoPoint
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
fun SettingsScreen(g: AppGraph, onDeleted: () -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by g.settings.state.collectAsState()
    var confirmDelete by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }
    val conn by g.connection.state.collectAsState()
    val journal by g.journal.entries.collectAsState()
    var osmBusy by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        ScreenBar("Impostazioni", onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {

            SectionCard {
                Text("Privacy", style = MaterialTheme.typography.titleMedium)
                Toggle("Monitoraggio automatico in background", s.monitoringConsent) { on ->
                    g.settings.update { monitoringConsent(on) }
                    scope.launch { MonitoringScheduler.sync(ctx, g) }
                }
                Toggle("Avvio automatico della sosta (se tutte le condizioni sono certe)", s.autoStartEnabled) { on ->
                    g.settings.update { autoStart(on) }
                }
                Text(
                    "I percorsi non vengono salvati. Conserviamo solo le soste (punto di sosta, orari, importi) " +
                        "per ${s.retentionDays} giorni, utili in caso di contestazione.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            SectionCard {
                Text("Limiti di sicurezza", style = MaterialTheme.typography.titleMedium)
                Text("Se non rispondi alla richiesta di fine sosta, la sosta viene chiusa al primo limite raggiunto.", style = MaterialTheme.typography.bodySmall)
                Text("Durata massima: ${Format.duration(kotlin.time.Duration.parse("${s.maxDurationMinutes}m"))}")
                Slider(
                    value = s.maxDurationMinutes.toFloat(), valueRange = 30f..720f, steps = 22,
                    onValueChange = { v -> g.settings.update { maxDurationMinutes((v / 30).roundToInt() * 30) } },
                )
                Text("Spesa massima per sosta: ${Format.euro(s.maxSpendCents)}")
                Slider(
                    value = s.maxSpendCents.toFloat(), valueRange = 100f..3_000f, steps = 28,
                    onValueChange = { v -> g.settings.update { maxSpendCents((v / 100).roundToLong() * 100) } },
                )
                Toggle("Chiudi la sosta quando finisce l'orario a pagamento", s.stopAtPaidWindowEnd) { on ->
                    g.settings.update { stopAtPaidWindowEnd(on) }
                }
                Text(
                    "Attenzione: se l'auto resta parcheggiata oltre un limite, la sosta non è più pagata e potresti ricevere una sanzione. Ti avviseremo.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            SectionCard {
                Text("Notifiche", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = {
                    ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
                }, Modifier.fillMaxWidth()) { Text("Gestisci notifiche") }
                Text("Non disattivare \"Azioni richieste\": servono a evitare multe e addebiti non voluti.", style = MaterialTheme.typography.bodySmall)
            }

            ConnectionSection(g)

            if (g.simulationMode && conn.mode == ConnectionMode.LOCAL_SIMULATION) {
                SectionCard {
                    Text("Strumenti di simulazione", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Crea una zona dimostrativa di ~300 m attorno a te per provare il flusso. È marcata come non verificata: " +
                            "l'app chiederà sempre conferma.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(onClick = {
                        scope.launch {
                            if (!MonitoringScheduler.hasLocationPermission(ctx)) { info = "Serve il permesso di posizione"; return@launch }
                            val l = CurrentLocation.get(ctx)
                            info = if (l == null) "Posizione non disponibile" else {
                                g.zones.createDemoZone(GeoPoint(l.latitude, l.longitude)); g.bump(); "Zona DEMO creata"
                            }
                        }
                    }, Modifier.fillMaxWidth()) { Text("Crea zona DEMO qui") }
                }
            }

            SectionCard {
                Text("Mappa", style = MaterialTheme.typography.titleMedium)
                Toggle("Mappa 3D (edifici in rilievo, vista inclinata)", s.map3d) { on -> g.settings.update { map3d(on) } }
                Text(
                    "Se la mappa 3D è lenta o non si vede bene sul tuo telefono, spegnila: userai la mappa semplice.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            SectionCard {
                Text("Parcheggi reali (OpenStreetMap)", style = MaterialTheme.typography.titleMedium)
                Toggle("Scarica i parcheggi a pagamento della mia zona", s.osmEnabled) { on -> g.settings.update { osmEnabled(on) } }
                Text(
                    "Usiamo i dati liberi di OpenStreetMap: strade con sosta a pagamento e parcheggi a raso. Al servizio inviamo " +
                        "solo un riquadro di circa 13 km, mai la tua posizione esatta. Le tariffe sono indicative (versione demo): " +
                        "verifica sempre il cartello.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(enabled = s.osmEnabled && !osmBusy, onClick = {
                    scope.launch {
                        if (!MonitoringScheduler.hasLocationPermission(ctx)) { info = "Serve il permesso di posizione"; return@launch }
                        val l = CurrentLocation.get(ctx) ?: run { info = "Posizione non disponibile"; return@launch }
                        osmBusy = true
                        info = try {
                            val r = g.osm.download(GeoPoint(l.latitude, l.longitude), force = true)
                            g.bump()
                            "${r.zones} zone a pagamento trovate (${r.areaName})"
                        } catch (e: Exception) { e.message ?: "Download non riuscito" }
                        osmBusy = false
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text(if (osmBusy) "Scarico…" else "Aggiorna parcheggi qui") }
                g.zones.attributions.forEach { Text(it, style = MaterialTheme.typography.labelSmall) }
                info?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }

            SectionCard {
                Text("Diario del rilevamento", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Cosa ha capito l'app negli ultimi spostamenti. Resta solo su questo telefono; non contiene percorsi.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (journal.isEmpty()) Text("Ancora nessun evento.", style = MaterialTheme.typography.bodyMedium)
                journal.asReversed().take(25).forEach { e ->
                    Row {
                        Text(Format.time(e.at), style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(56.dp))
                        Text(e.text, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            SectionCard {
                Text("Account e dati", style = MaterialTheme.typography.titleMedium)
                Button(
                    onClick = { confirmDelete = true }, Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text("Cancella tutti i miei dati") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmDelete) {
        val hasOpen = g.runtime.openSessions().any { it.state.isOperatorConfirmedActive }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Cancellare tutti i dati?") },
            text = {
                Text(
                    if (hasOpen) "Hai una sosta attiva: terminala prima di cancellare i dati, altrimenti resterebbe aperta presso il gestore."
                    else "Verranno eliminati soste, veicoli, impostazioni e zone scaricate da questo telefono. L'operazione non è reversibile.",
                )
            },
            confirmButton = {
                if (!hasOpen) TextButton(onClick = {
                    confirmDelete = false
                    MonitoringService.stop(ctx)
                    GeofenceManager.clear(ctx)
                    g.wipeAllData()
                    scope.launch { MonitoringScheduler.sync(ctx, g) }
                    onDeleted()
                }) { Text("Cancella") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Annulla") } },
        )
    }
}

@Composable
private fun ConnectionSection(g: AppGraph) {
    val scope = rememberCoroutineScope()
    val conn by g.connection.state.collectAsState()
    val revision by g.revision.collectAsState()
    var url by remember(conn.serverUrl) { mutableStateOf(conn.serverUrl) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    val canChange = remember(revision) { g.canChangeConnection() }

    fun run(block: suspend () -> String) {
        busy = true; message = null
        scope.launch {
            try { message = block(); isError = false } catch (e: Exception) { message = e.message ?: e.toString(); isError = true }
            busy = false
        }
    }

    SectionCard {
        Text("Collegamento", style = MaterialTheme.typography.titleMedium)
        Choice("Simulazione sul telefono", "Gestore e pagamenti simulati sul dispositivo. Nessun server, nessun dato inviato.",
            selected = conn.mode == ConnectionMode.LOCAL_SIMULATION, enabled = canChange && !busy) {
            run { g.useLocalSimulation(); "Simulazione sul telefono attiva." }
        }
        Choice("Server di sviluppo", "Le soste passano dal backend (anch'esso simulato). Solo per test.",
            selected = conn.mode == ConnectionMode.DEV_SERVER, enabled = canChange && !busy) {
            if (conn.mode != ConnectionMode.DEV_SERVER) run { g.connectServer(url) }
        }
        if (!canChange) Text("C'è una sosta aperta: la modalità si può cambiare solo dopo averla chiusa.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = url, onValueChange = { url = it }, label = { Text("Indirizzo del server") }, singleLine = true,
            enabled = canChange && !busy, modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { run { g.connectServer(url) } }, enabled = canChange && !busy && url.isNotBlank()) {
                Text(if (conn.mode == ConnectionMode.DEV_SERVER) "Ricollega" else "Collega")
            }
            if (conn.mode == ConnectionMode.DEV_SERVER) {
                OutlinedButton(onClick = { run { "Zone scaricate: ${g.backend.syncZones()}" } }, enabled = !busy) { Text("Aggiorna zone") }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (conn.mode == ConnectionMode.DEV_SERVER) {
            Text("Ultimo aggiornamento zone: ${conn.lastSync ?: "mai"}", style = MaterialTheme.typography.bodySmall)
        }
        message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun Choice(title: String, subtitle: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onChange)
    }
}
