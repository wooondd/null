package it.smartparking.android.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import it.smartparking.android.AppGraph
import it.smartparking.android.ui.ScreenBar
import it.smartparking.android.ui.SectionCard
import it.smartparking.android.ui.SimulationBanner

/**
 * Metodo di pagamento. In Fase 2 esiste solo il metodo SIMULATO. In Fase 3 questa schermata usa
 * il Payment Sheet del PSP (carta, Google Pay) con SetupIntent per il mandato agli addebiti
 * automatici: i dati della carta non passano mai dall'app né dal nostro backend.
 */
@Composable
fun PaymentsScreen(g: AppGraph, onBack: () -> Unit) {
    val settings by g.settings.state.collectAsState()
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        ScreenBar("Pagamenti", onBack)
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (g.simulationMode) SimulationBanner()
            SectionCard {
                Text("Metodo attuale", style = MaterialTheme.typography.titleMedium)
                Text(settings.paymentMethodLabel ?: "Nessuno")
                Text(
                    "Autorizzando un metodo acconsenti agli addebiti automatici delle soste confermate dal gestore, " +
                        "entro i limiti di durata e spesa che imposti nelle impostazioni.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (g.simulationMode) {
                if (settings.paymentMethodLabel == null) {
                    Button(onClick = { g.settings.update { paymentMethod("Carta simulata •••• 0000") } }, Modifier.fillMaxWidth()) {
                        Text("Attiva metodo di pagamento simulato")
                    }
                } else {
                    OutlinedButton(onClick = { g.settings.update { paymentMethod(null) } }, Modifier.fillMaxWidth()) { Text("Rimuovi metodo") }
                }
                Text(
                    "Carte reali, Apple Pay e Google Pay saranno disponibili con l'integrazione del fornitore di pagamenti (Fase 3).",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                Text("Integrazione del fornitore di pagamenti non ancora disponibile in questa versione.", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
