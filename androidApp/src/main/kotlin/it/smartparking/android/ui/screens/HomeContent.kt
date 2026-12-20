package it.smartparking.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocalParking
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Wallet
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import it.smartparking.android.data.CarBody
import it.smartparking.android.data.CarColors
import it.smartparking.android.ui.car.Car3D
import it.smartparking.android.ui.car.CarImage
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import it.smartparking.android.data.Format
import it.smartparking.android.data.ParkedCar
import it.smartparking.android.ui.BigButton
import it.smartparking.android.ui.DemoChip
import it.smartparking.android.ui.HealthLevel
import it.smartparking.android.ui.IconBadge
import it.smartparking.android.ui.ParkingMap
import it.smartparking.android.ui.RoundIconButton
import it.smartparking.android.ui.SoftButton
import it.smartparking.android.ui.StatusPill
import it.smartparking.android.ui.color
import it.smartparking.android.ui.theme.Brand
import it.smartparking.android.ui.theme.StatusColors
import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.zone.ParkingZone
import kotlin.time.Duration

/** Cosa mostra la scheda in basso: una sola situazione, un'azione principale. */
sealed interface HomeMode {
    data object Idle : HomeMode
    data class Driving(val stopped: Boolean) : HomeMode
    data class Parked(val car: ParkedCar, val zoneKnown: Boolean) : HomeMode
    data class Confirm(val sessionId: String, val zoneName: String?) : HomeMode
    data class Active(
        val sessionId: String, val zoneName: String, val elapsed: Duration, val amountCents: Long,
        val rate: String, val endPrompted: Boolean,
    ) : HomeMode
    data class Problem(val sessionId: String, val title: String, val text: String) : HomeMode
    /** Stati di passaggio (avvio, chiusura, programmata): informazione, nessuna urgenza. */
    data class Info(val sessionId: String, val title: String, val text: String) : HomeMode
}

data class HomeState(
    val health: HealthLevel,
    val healthText: String,
    val simulation: Boolean,
    val mode: HomeMode,
    val zones: List<ParkingZone>,
    val parked: ParkedCar?,
    val center: GeoPoint?,
    /** Zone a pagamento conosciute entro ~1 km. */
    val nearbyZones: Int,
    val osmEnabled: Boolean,
    val osmBusy: Boolean,
    val vehicleLabel: String?,
    val message: String?,
    /** Mappa 3D (MapLibre) o semplice (osmdroid), da Impostazioni. */
    val map3d: Boolean = true,
    /** Aspetto dell'auto sulla mappa (dal veicolo predefinito). */
    val carBody: CarBody = CarBody.BERLINA,
    val carColor: Int = CarColors.default,
    val motorcycle: Boolean = false,
)

class HomeActions(
    val onStartHere: () -> Unit = {},
    val onSimulateHere: () -> Unit = {},
    val onDismissParked: () -> Unit = {},
    val onOpenSession: (String) -> Unit = {},
    val onEndSession: (String) -> Unit = {},
    val onDownloadOsm: () -> Unit = {},
    val onHealth: () -> Unit = {},
    val onNavigate: (String) -> Unit = {},
)

@Composable
fun HomeContent(state: HomeState, actions: HomeActions) {
    var recenter by remember { mutableIntStateOf(0) }
    var tilted by rememberSaveable { mutableStateOf(true) }
    var focusCar by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current.density
    val carIcon = remember(state.carBody, state.carColor, state.motorcycle, density) {
        Car3D.render(state.carBody, state.motorcycle, state.carColor, (116 * density).toInt())
    }
    Box(Modifier.fillMaxSize()) {
        ParkingMap(
            state.zones, state.parked, state.center, Modifier.fillMaxSize(),
            use3d = state.map3d, tilted = tilted, recenter = recenter, carIcon = carIcon, focusCar = focusCar,
            carSprite = { yaw, pitch -> Car3D.render(state.carBody, state.motorcycle, state.carColor, (90 * density).toInt(), yaw, pitch) },
            carKey = Triple(state.carBody, state.carColor, state.motorcycle),
        )

        // In alto: stato del sistema e contrassegno DEMO, sempre visibili.
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusPill(state.healthText, state.health.color(), onClick = actions.onHealth)
            Spacer(Modifier.weight(1f))
            if (state.simulation) DemoChip()
        }

        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, bottom = 10.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    if (state.map3d) "OpenFreeMap © OpenMapTiles · © OpenStreetMap" else "© OpenStreetMap · © CARTO",
                    style = MaterialTheme.typography.labelSmall, color = Color(0xFF55627A),
                    modifier = Modifier.background(Color.White.copy(alpha = 0.75f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
                Spacer(Modifier.weight(1f))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.End) {
                    if (state.map3d) {
                        Surface(
                            onClick = { tilted = !tilted }, shape = CircleShape, shadowElevation = 4.dp,
                            color = MaterialTheme.colorScheme.surface, modifier = Modifier.size(52.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(if (tilted) "2D" else "3D", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                    if (state.parked != null) RoundIconButton(Icons.Default.DirectionsCar, "Vai alla mia auto", { focusCar++ }, size = 52)
                    RoundIconButton(Icons.Default.MyLocation, "La mia posizione", { recenter++ }, size = 52)
                }
            }
            Surface(
                shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
                color = MaterialTheme.colorScheme.surface, shadowElevation = 16.dp, modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 6.dp)) {
                    Box(Modifier.align(Alignment.CenterHorizontally).size(width = 40.dp, height = 5.dp)
                        .background(MaterialTheme.colorScheme.outline, CircleShape))
                    Spacer(Modifier.height(16.dp))
                    ModeCard(state, actions)
                    state.message?.let {
                        Spacer(Modifier.height(10.dp))
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(14.dp))
                    NavRow(actions.onNavigate)
                }
            }
        }
    }
}

@Composable
private fun ModeCard(state: HomeState, a: HomeActions) {
    val cs = MaterialTheme.colorScheme
    when (val m = state.mode) {
        HomeMode.Idle -> {
            Header(Icons.Default.LocalParking, cs.primary, cs.primaryContainer, "Dove parcheggi oggi?",
                "Quando parcheggi in una zona blu te lo diciamo noi. Puoi anche avviare la sosta adesso.")
            Spacer(Modifier.height(16.dp))
            BigButton("Avvia sosta qui", a.onStartHere, icon = Icons.Default.PlayArrow)
            Spacer(Modifier.height(10.dp))
            when {
                state.osmBusy -> { Text("Scarico i parcheggi di quest'area…", style = MaterialTheme.typography.bodySmall); LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp)) }
                state.nearbyZones > 0 -> InfoLine("${state.nearbyZones} zone a pagamento conosciute qui vicino")
                else -> SoftButton(
                    if (state.osmEnabled) "Aggiorna i parcheggi di quest'area" else "Scarica i parcheggi reali (OpenStreetMap)",
                    a.onDownloadOsm, Modifier.fillMaxWidth(), icon = Icons.Default.CloudDownload,
                )
            }
        }
        is HomeMode.Driving -> {
            Header(Icons.Default.DirectionsCar, Color.White, cs.primary, if (m.stopped) "Fermo nel traffico?" else "Stai guidando",
                if (m.stopped) "Se hai parcheggiato, scendi pure: lo capiremo quando ti allontani."
                else "Buon viaggio! Quando parcheggi e scendi, ti proponiamo la sosta.")
            state.vehicleLabel?.let { Spacer(Modifier.height(10.dp)); InfoLine(it) }
        }
        is HomeMode.Parked -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CarImage(state.carBody, state.carColor, state.motorcycle, 64.dp)
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(if (state.motorcycle) "La tua moto è qui" else "La tua auto è qui", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        listOfNotNull(m.car.zoneName, m.car.outcome, "dalle ${Format.time(m.car.at)}").joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            if (m.zoneKnown || !state.simulation) BigButton("Avvia sosta", a.onStartHere, icon = Icons.Default.PlayArrow)
            else BigButton("Simula una sosta qui", a.onSimulateHere, icon = Icons.Default.PlayArrow)
            Spacer(Modifier.height(10.dp))
            SoftButton("Non devo pagare", a.onDismissParked, Modifier.fillMaxWidth())
        }
        is HomeMode.Confirm -> {
            Header(Icons.Default.LocalParking, Brand.Ink, Brand.Sun, "Confermi la sosta?",
                (m.zoneName ?: "Scegli la zona") + " · la sosta non è ancora partita")
            Spacer(Modifier.height(16.dp))
            BigButton("Conferma la zona", { a.onOpenSession(m.sessionId) }, icon = Icons.Default.PlayArrow)
        }
        is HomeMode.Active -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.background(StatusColors.ok.copy(alpha = 0.15f), CircleShape).padding(horizontal = 12.dp, vertical = 5.dp)) {
                    Text(if (m.endPrompted) "SEI TORNATO?" else "SOSTA ATTIVA", style = MaterialTheme.typography.labelMedium, color = StatusColors.ok)
                }
                Spacer(Modifier.width(10.dp))
                Text(m.zoneName, style = MaterialTheme.typography.titleMedium, maxLines = 1, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(Format.clock(m.elapsed), style = MaterialTheme.typography.displayLarge, color = cs.onSurface)
                Spacer(Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.End) {
                    Text(Format.euro(m.amountCents), style = MaterialTheme.typography.headlineMedium, color = cs.primary)
                    Text(m.rate, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton("Termina", { a.onEndSession(m.sessionId) }, Modifier.weight(1f), icon = Icons.Default.Stop, container = StatusColors.error, content = Color.White)
                SoftButton("Dettagli", { a.onOpenSession(m.sessionId) }, Modifier.weight(0.8f).height(58.dp))
            }
        }
        is HomeMode.Info -> {
            Header(Icons.Default.LocalParking, cs.primary, cs.primaryContainer, m.title, m.text)
            Spacer(Modifier.height(16.dp))
            SoftButton("Dettagli della sosta", { a.onOpenSession(m.sessionId) }, Modifier.fillMaxWidth())
        }
        is HomeMode.Problem -> {
            Header(Icons.Default.Warning, Color.White, StatusColors.error, m.title, m.text)
            Spacer(Modifier.height(16.dp))
            BigButton("Apri la sosta", { a.onOpenSession(m.sessionId) })
        }
    }
}

@Composable
private fun Header(icon: ImageVector, tint: Color, bg: Color, title: String, subtitle: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconBadge(icon, tint, bg, 52)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun InfoLine(text: String) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(Brand.Blue, CircleShape))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun NavRow(onNavigate: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
        NavItem(Icons.Default.DirectionsCar, "Auto") { onNavigate("vehicles") }
        NavItem(Icons.Default.Wallet, "Pagamenti") { onNavigate("payments") }
        NavItem(Icons.Default.History, "Storico") { onNavigate("history") }
        NavItem(Icons.Default.Settings, "Impostazioni") { onNavigate("settings") }
    }
}

@Composable
private fun NavItem(icon: ImageVector, label: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = Color.Transparent) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, label, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}
