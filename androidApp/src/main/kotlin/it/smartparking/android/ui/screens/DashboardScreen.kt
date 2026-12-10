package it.smartparking.android.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Payment
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import it.smartparking.android.AppGraph
import it.smartparking.android.data.Format
import it.smartparking.android.monitoring.CurrentLocation
import it.smartparking.android.monitoring.ManualStartResult
import it.smartparking.android.monitoring.MonitoringScheduler
import it.smartparking.android.monitoring.Signals
import it.smartparking.android.ui.Health
import it.smartparking.android.ui.HealthAction
import it.smartparking.android.ui.HealthLevel
import it.smartparking.android.ui.SectionCard
import it.smartparking.android.ui.SimulationBanner
import it.smartparking.android.ui.StatusDot
import it.smartparking.android.ui.color
import it.smartparking.android.ui.label
import it.smartparking.android.ui.observe
import it.smartparking.core.detection.DetectionPhase
import it.smartparking.core.session.ParkingSession
import it.smartparking.core.session.SessionState
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

@Composable
fun DashboardScreen(g: AppGraph, nav: NavController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by g.settings.state.collectAsState()
    val phase by g.engine.phase.collectAsState()
    val open by g.observe(emptyList<ParkingSession>()) { runtime.openSessions() }
    val recent by g.observe(emptyList<ParkingSession>()) { store.recentSessions(100) }
    val health by g.observe(emptyList()) { Health.check(ctx, this) }
    var showHealth by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    val now = g.clock.now()
    val tz = TimeZone.currentSystemDefault()
    val month = now.toLocalDateTime(tz).let { it.year to it.monthNumber }
    val monthSpend = recent.filter { it.state == SessionState.SETTLED }
        .filter { (it.startAt ?: it.parkedAt).toLocalDateTime(tz).let { d -> d.year to d.monthNumber } == month }
        .sumOf { it.settledAmountCents ?: 0 }

    fun runAction(a: HealthAction) {
        when (a) {
            HealthAction.OPEN_VEHICLES -> nav.navigate("vehicles")
            HealthAction.OPEN_PAYMENTS -> nav.navigate("payments")
            HealthAction.OPEN_PRIVACY -> nav.navigate("settings")
            HealthAction.OPEN_PERMISSIONS, HealthAction.OPEN_APP_SETTINGS -> ctx.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")),
            )
            HealthAction.OPEN_BATTERY_SETTINGS -> ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    fun manualStart() {
        scope.launch {
            if (!MonitoringScheduler.hasLocationPermission(ctx)) { message = "Serve il permesso di posizione"; return@launch }
            val loc = CurrentLocation.get(ctx)
            if (loc == null) { message = "Posizione non disponibile: riprova all'aperto o paga al parcometro"; return@launch }
            message = when (val r = g.engine.manualStart(Signals.fix(loc))) {
                is ManualStartResult.NeedsZoneChoice -> { nav.navigate("session/${r.sessionId.value}"); null }
                is ManualStartResult.AlreadyOpen -> { nav.navigate("session/${r.sessionId.value}"); null }
                ManualStartResult.NoPaidZoneNearby -> "Nessuna zona a pagamento nota in questo punto. Verifica la segnaletica e usa il parcometro."
                ManualStartResult.NoVehicle -> "Registra prima un veicolo"
            }
            MonitoringScheduler.sync(ctx, g)
        }
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Smart Parking", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            IconButton(onClick = { nav.navigate("history") }) { Icon(Icons.Default.History, "Storico") }
            IconButton(onClick = { nav.navigate("payments") }) { Icon(Icons.Default.Payment, "Pagamenti") }
            IconButton(onClick = { nav.navigate("vehicles") }) { Icon(Icons.Default.DirectionsCar, "Veicoli") }
            IconButton(onClick = { nav.navigate("settings") }) { Icon(Icons.Default.Settings, "Impostazioni") }
        }
        if (g.simulationMode) SimulationBanner()

        // Stato del sistema: l'utente deve capire subito se l'app funziona.
        val overall = Health.overall(health)
        SectionCard(Modifier.clickable { showHealth = !showHealth }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(overall.color())
                Spacer(Modifier.width(10.dp))
                Text(
                    when (overall) {
                        HealthLevel.OK -> "Tutto funziona"
                        HealthLevel.WARNING -> "Funziona con limitazioni"
                        HealthLevel.ERROR -> "Avvio automatico non disponibile"
                    },
                    style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                )
                Text(if (showHealth) "Nascondi" else "Dettagli", style = MaterialTheme.typography.labelLarge)
            }
            AnimatedVisibility(showHealth) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    health.forEach { item ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusDot(item.level.color())
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.label, style = MaterialTheme.typography.bodyMedium)
                                item.fix?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                            item.action?.let { a -> TextButton(onClick = { runAction(a) }) { Text("Risolvi") } }
                        }
                    }
                }
            }
        }

        SectionCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Monitoraggio automatico", style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            !settings.monitoringConsent -> "Non autorizzato — modalità manuale"
                            !settings.monitoringEnabled -> "In pausa"
                            phase == DetectionPhase.DRIVING || phase == DetectionPhase.STOPPED_IN_TRAFFIC -> "Viaggio in corso"
                            phase == DetectionPhase.PARKED_CANDIDATE -> "Veicolo fermo: in attesa che tu scenda"
                            else -> "In attesa del prossimo viaggio"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = settings.monitoringActive,
                    enabled = settings.monitoringConsent,
                    onCheckedChange = { on ->
                        g.settings.update { monitoringEnabled(on) }
                        scope.launch { MonitoringScheduler.sync(ctx, g) }
                    },
                )
            }
            Text("Veicolo: ${settings.defaultVehicle?.let { "${it.name} · ${it.plate}" } ?: "nessuno"}", style = MaterialTheme.typography.bodyMedium)
        }

        open.forEach { s -> SessionCard(g, s) { nav.navigate("session/${s.id.value}") } }

        Button(onClick = ::manualStart, Modifier.fillMaxWidth()) { Text("Avvia sosta manualmente") }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }

        SectionCard {
            Text("Spesa del mese", style = MaterialTheme.typography.titleMedium)
            Text(Format.euro(monthSpend), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        }

        SectionCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Ultime soste", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { nav.navigate("history") }) { Text("Tutte") }
            }
            val closed = recent.filter { it.state.isTerminal || it.state == SessionState.STOPPED }.take(3)
            if (closed.isEmpty()) Text("Nessuna sosta", style = MaterialTheme.typography.bodySmall)
            closed.forEach { s ->
                Row(Modifier.fillMaxWidth().clickable { nav.navigate("session/${s.id.value}") }.padding(vertical = 4.dp)) {
                    Text(
                        "${Format.dateTime(s.startAt ?: s.parkedAt)} · ${s.zoneId?.let(g.zones::zone)?.name ?: "—"}",
                        modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(s.settledAmountCents?.let(Format::euro) ?: s.state.label(), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun SessionCard(g: AppGraph, s: ParkingSession, onClick: () -> Unit) {
    SectionCard(Modifier.clickable(onClick = onClick)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(s.state.color())
            Spacer(Modifier.width(8.dp))
            Text(s.state.label(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
        Text(s.zoneId?.let(g.zones::zone)?.name ?: "Zona da confermare", style = MaterialTheme.typography.bodyMedium)
        Text("Dalle ${Format.time(s.startAt ?: s.parkedAt)} · ${Format.duration(g.clock.now() - (s.startAt ?: s.parkedAt))}", style = MaterialTheme.typography.bodySmall)
        Text("Tocca per i dettagli", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}
