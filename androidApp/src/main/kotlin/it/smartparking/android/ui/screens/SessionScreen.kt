package it.smartparking.android.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import it.smartparking.android.AppGraph
import it.smartparking.android.data.Format
import it.smartparking.android.monitoring.MonitoringScheduler
import it.smartparking.android.ui.ScreenBar
import it.smartparking.android.ui.SectionCard
import it.smartparking.android.ui.SimulationBanner
import it.smartparking.android.ui.StatusDot
import it.smartparking.android.ui.color
import it.smartparking.android.ui.label
import it.smartparking.android.ui.observe
import it.smartparking.core.persistence.StoredEvent
import it.smartparking.core.session.ParkingSession
import it.smartparking.core.session.SessionEvent
import it.smartparking.core.session.SessionId
import it.smartparking.core.session.SessionState
import it.smartparking.core.tariff.TariffCalculator
import kotlinx.coroutines.launch

@Composable
fun SessionScreen(g: AppGraph, id: String, onBack: () -> Unit) {
    val sid = SessionId(id)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val session by g.observe<ParkingSession?>(null) { runtime.session(sid) }
    val events by g.observe(emptyList<StoredEvent>()) { store.events(sid) }
    var busy by remember { mutableStateOf(false) }
    var showJournal by remember { mutableStateOf(false) }

    fun send(e: SessionEvent) {
        busy = true
        scope.launch {
            g.dispatch(sid, e)
            MonitoringScheduler.sync(ctx, g)
            busy = false
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        ScreenBar("Sosta", onBack)
        val s = session ?: run { Text("Sosta non trovata", Modifier.padding(20.dp)); return@Column }
        val zone = s.zoneId?.let(g.zones::zone)
        val start = s.startAt ?: s.parkedAt
        val now = g.clock.now()
        val accrued = zone?.let { TariffCalculator(it).quote(start, now).amountCents }

        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (g.simulationMode) SimulationBanner()

            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(s.state.color())
                Spacer(Modifier.width(10.dp))
                Text(s.state.label(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            }

            when (s.state) {
                SessionState.AWAITING_USER_CONFIRMATION -> ConfirmZone(g, s, events, busy, ::send)

                SessionState.END_PROMPTED -> SectionCard {
                    Text("La tua sosta è terminata?", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    Detail("Luogo", zone?.name ?: "—")
                    Detail("Inizio", Format.time(start))
                    Detail("Durata", Format.duration(now - start))
                    Detail("Importo maturato (stima)", accrued?.let(Format::euro) ?: "—")
                    Spacer(Modifier.height(6.dp))
                    Button(onClick = { send(SessionEvent.UserConfirmedEnd(g.clock.now())) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("CONFERMA E TERMINA SOSTA")
                    }
                    OutlinedButton(onClick = { send(SessionEvent.UserExtended(g.clock.now())) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("PROLUNGA LA SOSTA")
                    }
                }

                else -> SectionCard {
                    Detail("Zona", zone?.name ?: "—")
                    Detail("Gestore", g.operatorName(s.operatorId))
                    Detail("Targa", s.plate)
                    Detail(if (s.state == SessionState.SCHEDULED) "Inizio previsto" else "Inizio", Format.dateTime(start))
                    zone?.let { Detail("Tariffa attuale", Format.rate(TariffCalculator(it).centsPerHourAt(now))) }
                    zone?.tariffNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    s.paidUntil?.let { Detail("Pagata fino alle", Format.time(it)) }
                    if (s.state.isOperatorConfirmedActive) {
                        Detail("Durata", Format.duration(now - start))
                        Detail("Importo maturato (stima)", accrued?.let(Format::euro) ?: "—")
                        Detail("Conferma gestore", s.operatorSessionRef ?: "—")
                    }
                    s.finalAmountCents?.let { Detail("Importo finale (gestore)", Format.euro(it)) }
                    s.settledAmountCents?.let { Detail("Addebitato", Format.euro(it)) }
                    s.lastError?.let { Detail("Ultimo errore", it) }
                }
            }

            when (s.state) {
                SessionState.ACTIVE, SessionState.ACTIVE_EXTENSION_FAILED ->
                    Button(onClick = { send(SessionEvent.UserConfirmedEnd(g.clock.now())) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Termina sosta")
                    }
                SessionState.START_FAILED -> {
                    Text(
                        "La sosta NON è attiva. Riprova oppure paga al parcometro o con l'app ufficiale del comune.",
                        color = MaterialTheme.colorScheme.error,
                    )
                    Button(onClick = { send(SessionEvent.UserRetryStart(g.clock.now())) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Riprova avvio") }
                }
                SessionState.START_UNCERTAIN, SessionState.STARTING -> Text(
                    "In attesa della conferma del gestore. Finché non arriva, considera la sosta NON pagata. " +
                        "Ti avviseremo appena la situazione è chiara.",
                    color = MaterialTheme.colorScheme.error,
                )
                SessionState.SCHEDULED -> OutlinedButton(onClick = { send(SessionEvent.UserDeclined(g.clock.now())) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Annulla sosta programmata")
                }
                else -> Unit
            }
            if (s.state == SessionState.ACTIVE_EXTENSION_FAILED) {
                Button(onClick = { send(SessionEvent.RetryExtension(g.clock.now())) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Riprova rinnovo") }
            }

            HorizontalDivider()
            TextButton(onClick = { showJournal = !showJournal }) { Text(if (showJournal) "Nascondi cronologia" else "Cronologia della sosta (per contestazioni)") }
            if (showJournal) {
                events.forEach { e ->
                    Text(
                        "${Format.dateTime(e.at)} · ${e.event::class.simpleName}${if (!e.applied) " (ignorato)" else ""} → ${e.resultingState.label()}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text("ID sosta: ${s.id.value}", style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ConfirmZone(g: AppGraph, s: ParkingSession, events: List<StoredEvent>, busy: Boolean, send: (SessionEvent) -> Unit) {
    val request = events.lastOrNull { it.event is SessionEvent.ConfirmationNeeded }?.event as? SessionEvent.ConfirmationNeeded
    val candidates = request?.candidateZoneIds.orEmpty().mapNotNull(g.zones::zone)
    val mandate = g.settings.current.paymentMandateValid

    SectionCard {
        Text("Conferma la zona di sosta", style = MaterialTheme.typography.titleMedium)
        Text(
            "La sosta NON è ancora avviata. Controlla la segnaletica e scegli la zona in cui hai parcheggiato.",
            style = MaterialTheme.typography.bodyMedium,
        )
        if (!mandate) Text("Aggiungi un metodo di pagamento per avviare la sosta.", color = MaterialTheme.colorScheme.error)
    }
    candidates.forEach { z ->
        val calc = TariffCalculator(z)
        val now = g.clock.now()
        val integrated = g.gateway(z.operatorId) != null
        SectionCard {
            Text(z.name, style = MaterialTheme.typography.titleMedium)
            Detail("Gestore", g.operatorName(z.operatorId))
            Detail(
                "Ora",
                if (calc.isPaidAt(now)) Format.rate(calc.centsPerHourAt(now))
                else "gratuita" + (calc.nextPaidStart(now)?.let { " fino alle ${Format.dateTime(it)}" } ?: ""),
            )
            z.maxStayMinutes?.let { Detail("Durata massima", Format.duration(kotlin.time.Duration.parse("${it}m"))) }
            z.tariffNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (integrated) {
                Button(
                    onClick = { send(SessionEvent.UserConfirmedStart(z.id, z.operatorId, g.clock.now())) },
                    enabled = !busy && mandate, modifier = Modifier.fillMaxWidth(),
                ) { Text("Avvia sosta qui") }
            } else {
                Text("Gestore non integrato: paga al parcometro o con l'app del comune.", color = MaterialTheme.colorScheme.error)
            }
        }
    }
    OutlinedButton(
        onClick = { send(SessionEvent.UserDeclined(g.clock.now())) }, enabled = !busy,
        modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.outlinedButtonColors(),
    ) { Text("Non sono in una zona a pagamento") }
}

@Composable
private fun Detail(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}
