package it.smartparking.android.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import it.smartparking.android.AppGraph
import it.smartparking.android.data.Format
import it.smartparking.android.ui.ScreenBar
import it.smartparking.android.ui.SectionCard
import it.smartparking.android.ui.label
import it.smartparking.android.ui.observe
import it.smartparking.core.session.ParkingSession
import it.smartparking.core.session.SessionState

/** Storico soste e storico pagamenti (con importo confermato dal gestore e addebitato). */
@Composable
fun HistoryScreen(g: AppGraph, onOpen: (String) -> Unit, onBack: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    val sessions by g.observe(emptyList<ParkingSession>()) { store.recentSessions(500) }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        ScreenBar("Storico", onBack)
        TabRow(selectedTabIndex = tab) {
            Tab(tab == 0, { tab = 0 }, text = { Text("Soste") })
            Tab(tab == 1, { tab = 1 }, text = { Text("Pagamenti") })
        }
        val items = if (tab == 0) sessions.filter { it.state != SessionState.DISCARDED }
        else sessions.filter { it.finalAmountCents != null || it.state == SessionState.SETTLEMENT_FAILED }
        if (items.isEmpty()) Text("Nessun elemento", Modifier.padding(20.dp))
        LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items, key = { it.id.value }) { s ->
                SectionCard(Modifier.clickable { onOpen(s.id.value) }) {
                    Row(Modifier.fillMaxWidth()) {
                        Text(Format.dateTime(s.startAt ?: s.parkedAt), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Text(
                            if (tab == 0) s.state.label()
                            else s.settledAmountCents?.let { "Addebitato ${Format.euro(it)}" } ?: "Da addebitare ${Format.euro(s.finalAmountCents ?: 0)}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Text(s.zoneId?.let(g.zones::zone)?.name ?: "—", style = MaterialTheme.typography.bodySmall)
                    if (tab == 1) Text("Ricevuta: sosta ${s.id.value.take(8)} · gestore ${s.operatorSessionRef ?: "—"}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
