package it.smartparking.android.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import it.smartparking.android.ui.StatusDot
import it.smartparking.android.ui.color
import it.smartparking.android.ui.label
import it.smartparking.android.ui.observe
import it.smartparking.core.detection.DetectionPhase
import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.geo.LocationFix
import it.smartparking.core.session.ParkingSession
import it.smartparking.core.session.SessionEvent
import it.smartparking.core.session.SessionId
import it.smartparking.core.session.SessionState
import it.smartparking.core.tariff.TariffCalculator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun DashboardScreen(g: AppGraph, nav: NavController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by g.settings.state.collectAsState()
    val phase by g.engine.phase.collectAsState()
    val parked by g.journal.parked.collectAsState()
    val open by g.observe(emptyList<ParkingSession>()) { runtime.openSessions() }
    val health by g.observe(emptyList()) { Health.check(ctx, this) }
    val revision by g.revision.collectAsState()
    var here by remember { mutableStateOf<GeoPoint?>(null) }
    var now by remember { mutableStateOf(g.clock.now()) }
    var message by remember { mutableStateOf<String?>(null) }
    var osmBusy by remember { mutableStateOf(false) }
    var showHealth by remember { mutableStateOf(false) }
    var askOsm by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { while (true) { now = g.clock.now(); delay(1_000) } }

    fun downloadOsm(point: GeoPoint, force: Boolean) {
        osmBusy = true
        scope.launch {
            message = try {
                val r = g.osm.download(point, force)
                g.bump()
                if (r.zones == 0) "OpenStreetMap non ha ancora parcheggi a pagamento mappati in quest'area." else null
            } catch (e: Exception) { e.message }
            osmBusy = false
        }
    }

    // Posizione all'apertura: centra la mappa e, se consentito, scarica i parcheggi dell'area se mancano.
    LaunchedEffect(settings.osmEnabled) {
        if (!MonitoringScheduler.hasLocationPermission(ctx)) return@LaunchedEffect
        // Subito l'ultima posizione nota, così la mappa si apre già su di te; poi quella precisa.
        CurrentLocation.last(ctx)?.let { if (here == null) here = GeoPoint(it.latitude, it.longitude) }
        val l = CurrentLocation.get(ctx) ?: return@LaunchedEffect
        val p = GeoPoint(l.latitude, l.longitude)
        here = p
        if (settings.osmEnabled && !g.osm.hasDataFor(p)) downloadOsm(p, force = false)
    }

    suspend fun currentFix(): LocationFix? {
        if (!MonitoringScheduler.hasLocationPermission(ctx)) { message = "Serve il permesso di posizione"; return null }
        return CurrentLocation.get(ctx)?.let { Signals.fix(it) } ?: run { message = "Posizione non disponibile: riprova all'aperto"; null }
    }

    fun handle(r: ManualStartResult) {
        message = when (r) {
            is ManualStartResult.NeedsZoneChoice -> { nav.navigate("session/${r.sessionId.value}"); null }
            is ManualStartResult.AlreadyOpen -> { nav.navigate("session/${r.sessionId.value}"); null }
            ManualStartResult.NoPaidZoneNearby -> "Nessuna zona a pagamento nota qui. Controlla il cartello e usa il parcometro."
            ManualStartResult.NoVehicle -> "Aggiungi prima la tua auto (sezione Auto)."
        }
    }

    val actions = HomeActions(
        onStartHere = {
            scope.launch {
                message = null
                val fix = currentFix() ?: return@launch
                var r = g.engine.manualStart(fix)
                // Versione demo: dove non conosciamo zone si può comunque provare la sosta.
                if (r == ManualStartResult.NoPaidZoneNearby && g.simulationMode) r = g.engine.simulateHere(fix)
                handle(r)
                MonitoringScheduler.sync(ctx, g)
            }
        },
        onSimulateHere = {
            scope.launch {
                val car = parked
                val fix = car?.let { LocationFix(GeoPoint(it.lat, it.lon), it.accuracyMeters, it.at) } ?: currentFix() ?: return@launch
                handle(g.engine.simulateHere(fix))
                MonitoringScheduler.sync(ctx, g)
            }
        },
        onDismissParked = { g.journal.setParked(null) },
        onOpenSession = { nav.navigate("session/$it") },
        onEndSession = { id -> scope.launch { g.dispatch(SessionId(id), SessionEvent.UserConfirmedEnd(g.clock.now())) } },
        onDownloadOsm = {
            val p = here
            when {
                !settings.osmEnabled -> askOsm = true
                p == null -> message = "Posizione non disponibile"
                else -> downloadOsm(p, force = true)
            }
        },
        onHealth = { showHealth = true },
        onNavigate = { nav.navigate(it) },
    )

    val overall = Health.overall(health)
    val state = HomeState(
        health = overall,
        healthText = when {
            !settings.monitoringActive -> "Rilevamento spento"
            overall == HealthLevel.OK -> "Tutto pronto"
            overall == HealthLevel.WARNING -> "Funziona con limitazioni"
            else -> "Serve un'azione"
        },
        simulation = g.simulationMode,
        mode = homeMode(g, open.firstOrNull(), phase, parked, now),
        zones = remember(revision) { g.zones.zones },
        parked = parked,
        center = here,
        nearbyZones = remember(revision, here) {
            here?.let { p -> g.zones.nearby(p, 1_000.0).size } ?: 0
        },
        osmEnabled = settings.osmEnabled,
        osmBusy = osmBusy,
        vehicleLabel = settings.defaultVehicle?.let { "${it.name} · ${it.plate}" },
        message = message,
        map3d = settings.map3d,
        carBody = settings.defaultVehicle?.body ?: it.smartparking.android.data.CarBody.BERLINA,
        carColor = settings.defaultVehicle?.color ?: it.smartparking.android.data.CarColors.default,
        motorcycle = settings.defaultVehicle?.type == it.smartparking.core.zone.VehicleType.MOTORCYCLE,
    )
    HomeContent(state, actions)

    if (askOsm) {
        AlertDialog(
            onDismissRequest = { askOsm = false },
            title = { Text("Parcheggi reali da OpenStreetMap") },
            text = {
                Text(
                    "Scarichiamo strade con sosta a pagamento e parcheggi a raso dalla mappa libera OpenStreetMap. " +
                        "Al servizio inviamo solo un riquadro di circa 13 km attorno a te, mai la posizione esatta.\n\n" +
                        "Le tariffe sono quelle mappate o indicative: verifica sempre il cartello.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askOsm = false
                    g.settings.update { osmEnabled(true) }
                    here?.let { downloadOsm(it, force = true) }
                }) { Text("Scarica") }
            },
            dismissButton = { TextButton(onClick = { askOsm = false }) { Text("Non ora") } },
        )
    }

    if (showHealth) {
        AlertDialog(
            onDismissRequest = { showHealth = false },
            title = { Text("Stato dell'app") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    health.forEach { item ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusDot(item.level.color())
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.label, style = MaterialTheme.typography.bodyMedium)
                                item.fix?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                            item.action?.let { a ->
                                TextButton(onClick = {
                                    showHealth = false
                                    when (a) {
                                        HealthAction.OPEN_VEHICLES -> nav.navigate("vehicles")
                                        HealthAction.OPEN_PAYMENTS -> nav.navigate("payments")
                                        HealthAction.OPEN_PRIVACY -> nav.navigate("settings")
                                        HealthAction.OPEN_PERMISSIONS, HealthAction.OPEN_APP_SETTINGS -> ctx.startActivity(
                                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")),
                                        )
                                        HealthAction.OPEN_BATTERY_SETTINGS -> ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                    }
                                }) { Text("Risolvi") }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showHealth = false }) { Text("Chiudi") } },
        )
    }
}

private fun homeMode(g: AppGraph, s: ParkingSession?, phase: DetectionPhase, parked: it.smartparking.android.data.ParkedCar?, now: kotlinx.datetime.Instant): HomeMode {
    if (s != null) {
        val zone = s.zoneId?.let(g.zones::zone)
        val id = s.id.value
        return when {
            s.state == SessionState.AWAITING_USER_CONFIRMATION -> HomeMode.Confirm(id, zone?.name ?: parked?.zoneName)
            s.state.isOperatorConfirmedActive -> {
                val start = s.startAt ?: s.parkedAt
                val calc = zone?.let { TariffCalculator(it) }
                HomeMode.Active(
                    sessionId = id, zoneName = zone?.name ?: "Sosta",
                    elapsed = now - start,
                    amountCents = calc?.quote(start, now)?.amountCents ?: 0,
                    rate = calc?.centsPerHourAt(now)?.let(Format::rate) ?: "",
                    endPrompted = s.state == SessionState.END_PROMPTED,
                )
            }
            s.state.isAnomaly -> HomeMode.Problem(id, s.state.label(), s.lastError ?: "Apri la sosta per i dettagli.")
            else -> HomeMode.Info(id, s.state.label(), zone?.name ?: "")
        }
    }
    return when {
        phase == DetectionPhase.DRIVING -> HomeMode.Driving(stopped = false)
        phase == DetectionPhase.STOPPED_IN_TRAFFIC || phase == DetectionPhase.PARKED_CANDIDATE -> HomeMode.Driving(stopped = true)
        parked != null -> HomeMode.Parked(parked, zoneKnown = parked.zoneName != null)
        else -> HomeMode.Idle
    }
}

