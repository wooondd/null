package it.smartparking.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.vector.ImageVector
import it.smartparking.android.ui.theme.Brand
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import it.smartparking.android.AppGraph
import it.smartparking.android.ui.theme.StatusColors
import it.smartparking.core.session.SessionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Legge dati dal database fuori dal thread UI, ricalcolando a ogni cambiamento delle soste. */
@Composable
fun <T> AppGraph.observe(initial: T, read: AppGraph.() -> T): State<T> {
    val rev by revision.collectAsState()
    val state = remember { mutableStateOf(initial) }
    LaunchedEffect(rev) { state.value = withContext(Dispatchers.IO) { read() } }
    return state
}

@Composable
fun ScreenBar(title: String, onBack: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            RoundIconButton(Icons.AutoMirrored.Filled.ArrowBack, "Indietro", onBack)
            Spacer(Modifier.width(8.dp))
        } else Spacer(Modifier.width(12.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium)
    }
}

@Composable
fun SectionCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) { Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() } }
}

@Composable
fun StatusDot(color: Color, size: Int = 10) {
    Box(Modifier.size(size.dp).background(color, CircleShape))
}

/** Pulsante principale: grande, a pillola, leggibile con un'occhiata. */
@Composable
fun BigButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    container: Color = MaterialTheme.colorScheme.primary,
    content: Color = MaterialTheme.colorScheme.onPrimary,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick, enabled = enabled,
        modifier = modifier.fillMaxWidth().height(58.dp),
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = content),
        contentPadding = PaddingValues(horizontal = 20.dp),
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(22.dp)); Spacer(Modifier.width(10.dp)) }
        Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

/** Pulsante secondario a pillola con bordo. */
@Composable
fun SoftButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Surface(
        onClick = onClick, modifier = modifier.height(52.dp), shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            if (icon != null) { Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
            Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/** Pulsante tondo flottante (sulla mappa o nelle barre). */
@Composable
fun RoundIconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Int = 48) {
    Surface(
        onClick = onClick, modifier = modifier.size(size.dp), shape = CircleShape,
        color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 4.dp,
    ) { Box(contentAlignment = Alignment.Center) { Icon(icon, description, Modifier.size((size * 0.48).dp)) } }
}

/** Etichetta di stato a pillola (es. salute del sistema sulla mappa). */
@Composable
fun StatusPill(text: String, color: Color, onClick: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick ?: {}, enabled = onClick != null, modifier = modifier.height(40.dp), shape = CircleShape,
        color = MaterialTheme.colorScheme.surface, shadowElevation = 4.dp,
    ) {
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusDot(color, 12)
            Spacer(Modifier.width(8.dp))
            Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

/** Icona dentro un cerchio colorato, per intestazioni di schede e righe. */
@Composable
fun IconBadge(icon: ImageVector, tint: Color, background: Color, size: Int = 44) {
    Box(Modifier.size(size.dp).background(background, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size((size * 0.52).dp))
    }
}

fun HealthLevel.color() = when (this) {
    HealthLevel.OK -> StatusColors.ok
    HealthLevel.WARNING -> StatusColors.warning
    HealthLevel.ERROR -> StatusColors.error
}

@Composable
fun SimulationBanner() {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DemoChip()
        Spacer(Modifier.width(10.dp))
        Text(
            "Versione dimostrativa: nessun pagamento reale. Le soste simulate NON valgono su strada.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

/** Contrassegno compatto della modalità dimostrativa, sempre visibile sulla mappa. */
@Composable
fun DemoChip(modifier: Modifier = Modifier) {
    Box(modifier.background(Brand.Sun, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text("DEMO", style = MaterialTheme.typography.labelSmall, color = Brand.Ink)
    }
}

/** Testo onesto per ogni stato: "attiva" solo se confermata dal gestore. */
fun SessionState.label(): String = when (this) {
    SessionState.DETECTED -> "Parcheggio rilevato"
    SessionState.AWAITING_USER_CONFIRMATION -> "Da confermare — non ancora avviata"
    SessionState.SCHEDULED -> "Programmata — parte all'inizio dell'orario a pagamento"
    SessionState.STARTING -> "Avvio in corso — non ancora confermata"
    SessionState.START_UNCERTAIN -> "Non confermata — verifica in corso"
    SessionState.START_FAILED -> "NON avviata"
    SessionState.ACTIVE -> "Sosta attiva"
    SessionState.EXTENDING -> "Sosta attiva — rinnovo in corso"
    SessionState.ACTIVE_EXTENSION_FAILED -> "Attiva — rinnovo NON riuscito"
    SessionState.END_PROMPTED -> "Sosta attiva — sei tornato all'auto?"
    SessionState.STOPPING -> "Chiusura in corso"
    SessionState.STOP_UNCERTAIN -> "Chiusura da verificare"
    SessionState.STOPPED -> "Terminata — pagamento in corso"
    SessionState.SETTLED -> "Pagata"
    SessionState.SETTLEMENT_FAILED -> "Pagamento non riuscito"
    SessionState.DISCARDED -> "Annullata"
}

fun SessionState.color(): Color = when {
    isAnomaly -> StatusColors.error
    isOperatorConfirmedActive || this == SessionState.SETTLED -> StatusColors.ok
    else -> StatusColors.warning
}
