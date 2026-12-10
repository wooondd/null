package it.smartparking.android.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import it.smartparking.android.AppGraph
import it.smartparking.android.ui.SectionCard
import it.smartparking.android.ui.SimulationBanner

/**
 * Onboarding in 4 passi. Il consenso al monitoraggio è separato e facoltativo (GDPR): senza,
 * l'app funziona in modalità manuale. La posizione in background viene chiesta dopo quella in
 * primo piano, come richiesto da Android 11+.
 */
@Composable
fun OnboardingScreen(g: AppGraph, onDone: () -> Unit) {
    var step by remember { mutableIntStateOf(0) }
    var consent by remember { mutableStateOf(false) }

    val foreground = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { step = 3 }
    val background = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { finish(g, consent, onDone) }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Smart Parking", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
        if (g.simulationMode) SimulationBanner()
        when (step) {
            0 -> {
                Text("Paga le strisce blu senza pensarci.", style = MaterialTheme.typography.headlineSmall)
                SectionCard {
                    Text("• Riconosce quando parcheggi in una zona a pagamento e scendi dall'auto.")
                    Text("• Avvia la sosta presso il gestore e ti avvisa solo quando lui l'ha confermata.")
                    Text("• Quando torni all'auto ti chiede se terminare: paghi solo il tempo usato.")
                }
                Button(onClick = { step = 1 }, Modifier.fillMaxWidth()) { Text("Continua") }
            }
            1 -> {
                Text("Cosa NON fa", style = MaterialTheme.typography.headlineSmall)
                SectionCard {
                    Text("• Non registra i tuoi percorsi: la posizione durante la guida resta in memoria e viene scartata.")
                    Text("• Non avvia mai una sosta se non è sicura della zona: in quel caso te lo chiede.")
                    Text("• Non mostra una sosta come pagata finché il gestore non la conferma.")
                    Text("• Non può sapere se lo stallo è riservato (residenti, carico/scarico, disabili): la segnaletica resta tua responsabilità.")
                    Text("• Funziona solo nelle zone e con i gestori integrati.")
                }
                Button(onClick = { step = 2 }, Modifier.fillMaxWidth()) { Text("Ho capito") }
            }
            2 -> {
                Text("Monitoraggio automatico", style = MaterialTheme.typography.headlineSmall)
                SectionCard {
                    Text(
                        "Per riconoscere da solo il parcheggio l'app deve usare posizione e attività fisica anche quando è chiusa. " +
                            "I dati sono elaborati sul telefono; al server arriva solo il punto in cui hai parcheggiato, per la durata della sosta.",
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(consent, { consent = it })
                        Text("Acconsento al monitoraggio automatico in background (revocabile in ogni momento)")
                    }
                }
                Button(
                    onClick = {
                        val perms = buildList {
                            add(Manifest.permission.ACCESS_FINE_LOCATION)
                            add(Manifest.permission.ACCESS_COARSE_LOCATION)
                            if (consent) add(Manifest.permission.ACTIVITY_RECOGNITION)
                            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        foreground.launch(perms.toTypedArray())
                    },
                    Modifier.fillMaxWidth(),
                ) { Text(if (consent) "Concedi i permessi" else "Continua in modalità manuale") }
            }
            else -> {
                Text("Posizione \"Consenti sempre\"", style = MaterialTheme.typography.headlineSmall)
                SectionCard {
                    Text(
                        if (consent) "Nella prossima schermata scegli \"Consenti sempre\". Senza, l'app non può rilevare il parcheggio quando è chiusa."
                        else "Hai scelto la modalità manuale: non serve la posizione in background.",
                    )
                }
                if (consent) {
                    Button(onClick = { background.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }, Modifier.fillMaxWidth()) { Text("Apri impostazione") }
                    OutlinedButton(onClick = { finish(g, consent, onDone) }, Modifier.fillMaxWidth()) { Text("Più tardi") }
                } else {
                    Button(onClick = { finish(g, false, onDone) }, Modifier.fillMaxWidth()) { Text("Inizia") }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

private fun finish(g: AppGraph, consent: Boolean, onDone: () -> Unit) {
    g.settings.update {
        monitoringConsent(consent)
        monitoringEnabled(true)
        onboardingDone(true)
    }
    onDone()
}
