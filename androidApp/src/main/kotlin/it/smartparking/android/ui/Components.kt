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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScreenBar(title: String, onBack: (() -> Unit)?) {
    TopAppBar(
        title = { Text(title) },
        navigationIcon = {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Indietro") }
        },
    )
}

@Composable
fun SectionCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) { Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() } }
}

@Composable
fun StatusDot(color: Color) {
    Box(Modifier.size(10.dp).background(color, CircleShape))
}

fun HealthLevel.color() = when (this) {
    HealthLevel.OK -> StatusColors.ok
    HealthLevel.WARNING -> StatusColors.warning
    HealthLevel.ERROR -> StatusColors.error
}

@Composable
fun SimulationBanner() {
    Row(
        Modifier.fillMaxWidth().background(StatusColors.warning.copy(alpha = 0.15f), RoundedCornerShape(12.dp)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "MODALITÀ SIMULAZIONE — nessun gestore reale collegato e nessun pagamento effettuato. " +
                "Le soste simulate NON valgono su strada.",
            style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium,
        )
    }
}

/** Testo onesto per ogni stato: "attiva" solo se confermata dal gestore. */
fun SessionState.label(): String = when (this) {
    SessionState.DETECTED -> "Parcheggio rilevato"
    SessionState.AWAITING_USER_CONFIRMATION -> "Da confermare — sosta NON avviata"
    SessionState.SCHEDULED -> "Programmata — parte all'inizio dell'orario a pagamento"
    SessionState.STARTING -> "Avvio in corso — non ancora confermata"
    SessionState.START_UNCERTAIN -> "Non confermata — verifica in corso"
    SessionState.START_FAILED -> "NON avviata"
    SessionState.ACTIVE -> "SOSTA ATTIVA"
    SessionState.EXTENDING -> "SOSTA ATTIVA — rinnovo in corso"
    SessionState.ACTIVE_EXTENSION_FAILED -> "Attiva — rinnovo NON riuscito"
    SessionState.END_PROMPTED -> "SOSTA ATTIVA — rientro rilevato"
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
