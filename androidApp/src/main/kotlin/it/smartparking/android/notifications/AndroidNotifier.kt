package it.smartparking.android.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import it.smartparking.android.AppGraph
import it.smartparking.android.R
import it.smartparking.android.data.Format
import it.smartparking.android.data.ParkedCar
import it.smartparking.core.session.DiscardReason
import it.smartparking.android.ui.MainActivity
import it.smartparking.core.runtime.Notifier
import it.smartparking.core.session.NotificationKind
import it.smartparking.core.session.ParkingSession
import it.smartparking.core.session.SessionState
import it.smartparking.core.session.UserNotification
import it.smartparking.core.tariff.TariffCalculator

/**
 * Notifiche locali. Regola: il testo "SOSTA ATTIVA" compare solo per sessioni confermate dal
 * gestore; in modalità simulazione ogni notifica lo dichiara.
 */
class AndroidNotifier(private val context: Context, private val g: AppGraph) : Notifier {

    fun createChannels() {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(
            listOf(
                NotificationChannel(CH_SESSION, "Stato della sosta", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(CH_ACTION, "Azioni richieste", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Conferme di zona, fine sosta, anomalie: possono evitare multe o addebiti"
                },
                NotificationChannel(CH_MONITOR, "Monitoraggio attivo", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Indica quando l'app usa la posizione"
                },
            ),
        )
    }

    override suspend fun show(notification: UserNotification, id: String) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            android.os.Build.VERSION.SDK_INT >= 33
        ) {
            throw IllegalStateException("Permesso notifiche negato") // l'outbox ritenterà; la dashboard lo segnala
        }
        val session = g.runtime.session(notification.sessionId) ?: return
        val (title, body) = texts(notification, session)
        val builder = NotificationCompat.Builder(context, if (notification.urgent) CH_ACTION else CH_SESSION)
            .setSmallIcon(R.drawable.ic_stat_parking)
            .setContentTitle(if (g.simulationMode) "$title · SIMULAZIONE" else title)
            .setContentText(body.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openSession(session))
            .setAutoCancel(true)
            .setPriority(if (notification.urgent) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(if (notification.urgent) NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_STATUS)

        when (notification.kind) {
            NotificationKind.END_PROMPT, NotificationKind.END_REMINDER -> {
                builder.addAction(0, "Conferma e termina", NotificationActionReceiver.intent(context, session.id, NotificationActionReceiver.CONFIRM_END))
                builder.addAction(0, "Prolunga", NotificationActionReceiver.intent(context, session.id, NotificationActionReceiver.EXTEND))
            }
            NotificationKind.START_FAILED, NotificationKind.START_UNCERTAIN ->
                builder.addAction(0, "Apri e avvia manualmente", openSession(session))
            else -> Unit
        }
        // Un id per sessione: le notifiche successive sostituiscono le precedenti (nessun accumulo).
        NotificationManagerCompat.from(context).notify(session.id.value, notification.kind.channelSlot(), builder.build())
    }

    private fun NotificationKind.channelSlot() = when (this) {
        NotificationKind.RECEIPT, NotificationKind.PAYMENT_FAILED -> 2
        else -> 1
    }

    private fun texts(n: UserNotification, s: ParkingSession): Pair<String, String> {
        val zone = s.zoneId?.let(g.zones::zone)
        val place = zone?.name ?: "posizione di sosta"
        val rate = zone?.let { TariffCalculator(it).centsPerHourAt(s.startAt ?: s.parkedAt) }?.let(Format::rate) ?: "—"
        val start = Format.time(s.startAt ?: s.parkedAt)
        return when (n.kind) {
            NotificationKind.SESSION_ACTIVE -> "SOSTA ATTIVA" to
                "Parcheggio rilevato automaticamente.\nZona: $place\nGestore: ${g.operatorName(s.operatorId)}\n" +
                "Inizio: $start · Tariffa: $rate\nPagamento: sosta confermata dal gestore"
            NotificationKind.CONFIRM_ZONE -> "Sei in una zona a pagamento?" to
                "Abbiamo rilevato un parcheggio alle $start ma non siamo sicuri della zona.\n" +
                "La sosta NON è stata avviata: tocca per confermare o avviarla manualmente."
            NotificationKind.START_SCHEDULED -> "Sosta programmata" to
                "Ora la sosta è gratuita. La sosta in $place partirà alle ${Format.time(s.startAt!!)}, quando inizia l'orario a pagamento."
            NotificationKind.START_FAILED -> "Sosta NON avviata" to
                "Il gestore non ha confermato la sosta${n.detail?.let { " ($it)" } ?: ""}.\nAvviala manualmente o paga al parcometro."
            NotificationKind.START_UNCERTAIN -> "Sosta non confermata" to
                "Non abbiamo ancora la conferma del gestore (${n.detail ?: "rete"}). Stiamo verificando.\n" +
                "Finché non arriva la conferma, considera la sosta NON pagata."
            NotificationKind.EXTENSION_FAILED -> "Rinnovo della sosta non riuscito" to
                "La sosta potrebbe scadere alle ${s.paidUntil?.let(Format::time) ?: "—"}. Apri l'app per rinnovarla o spostare l'auto."
            NotificationKind.END_PROMPT -> "La tua sosta è terminata?" to
                "Sembra che tu sia tornato all'auto.\nInizio: $start · Durata: ${Format.duration(g.clock.now() - (s.startAt ?: s.parkedAt))}"
            NotificationKind.END_REMINDER -> "Sosta ancora aperta" to
                "Non hai confermato la fine della sosta in $place. Se sei ripartito, termina la sosta per non pagare oltre."
            NotificationKind.AUTO_STOPPED -> "Sosta terminata automaticamente" to
                when (n.detail) {
                    "PAID_WINDOW_ENDED" -> "È terminato l'orario a pagamento: non serve pagare oltre."
                    else -> "Raggiunto il limite di sicurezza che hai impostato. Se l'auto è ancora in sosta, avvia una nuova sosta."
                }
            NotificationKind.STOP_UNCERTAIN -> "Chiusura sosta da verificare" to
                "Non abbiamo la conferma di chiusura dal gestore. Stiamo verificando: non verrà addebitato oltre l'orario richiesto."
            NotificationKind.RECEIPT -> "Ricevuta sosta" to
                "Sosta in $place: ${s.settledAmountCents?.let(Format::euro) ?: "—"}"
            NotificationKind.PAYMENT_FAILED -> "Pagamento non riuscito" to
                "L'addebito della sosta non è andato a buon fine (${n.detail}). Aggiorna il metodo di pagamento."
        }
    }

    /** Parcheggio rilevato ma sosta non avviata: mai in silenzio, l'utente può sempre agire. */
    fun parkingWithoutSession(car: ParkedCar, reason: DiscardReason) {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val (title, body) = when (reason) {
            DiscardReason.OUTSIDE_PAID_ZONE -> "Hai parcheggiato" to
                "Qui non conosciamo strisce blu, quindi nessuna sosta è partita.\nSe è una zona a pagamento, apri l'app: puoi avviare la sosta (o simularla)."
            DiscardReason.NO_PAYMENT_MANDATE -> "Hai parcheggiato · sosta non avviata" to
                "Per avviare le soste attiva il pagamento (simulato) nella sezione Pagamenti, poi avvia la sosta dall'app."
            DiscardReason.NO_PAID_PERIOD_AHEAD -> "Hai parcheggiato" to "In questo orario la sosta è gratuita: non serve pagare."
            else -> "Hai parcheggiato" to "La sosta non è stata avviata. Apri l'app per i dettagli."
        }
        val n = NotificationCompat.Builder(context, CH_ACTION)
            .setSmallIcon(R.drawable.ic_stat_parking)
            .setContentTitle(if (g.simulationMode) "$title · SIMULAZIONE" else title)
            .setContentText(body.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, 7, Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE))
            .build()
        NotificationManagerCompat.from(context).notify("parked", 3, n)
    }

    private fun openSession(s: ParkingSession): PendingIntent = PendingIntent.getActivity(
        context, s.id.value.hashCode(),
        Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SESSION_ID, s.id.value)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Notifica persistente del servizio in primo piano: dice sempre cosa sta facendo l'app. */
    fun monitoringNotification(context: Context): Notification {
        val open = g.runtime.openSessions().firstOrNull()
        val text = when {
            open == null -> "Viaggio in corso: rilevamento del parcheggio attivo"
            open.state.isOperatorConfirmedActive -> "Sosta attiva dalle ${Format.time(open.startAt ?: open.parkedAt)}"
            open.state == SessionState.AWAITING_USER_CONFIRMATION -> "Sosta da confermare"
            open.state.isAnomaly -> "Attenzione: sosta da verificare"
            else -> "Gestione sosta in corso"
        }
        return NotificationCompat.Builder(context, CH_MONITOR)
            .setSmallIcon(R.drawable.ic_stat_parking)
            .setContentTitle(if (g.simulationMode) "Smart Parking · SIMULAZIONE" else "Smart Parking")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            )
            .build()
    }

    fun refreshMonitoring(context: Context) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED ||
            android.os.Build.VERSION.SDK_INT < 33
        ) {
            NotificationManagerCompat.from(context).notify(MONITORING_NOTIFICATION_ID, monitoringNotification(context))
        }
    }

    companion object {
        const val MONITORING_NOTIFICATION_ID = 1000
        private const val CH_SESSION = "session"
        private const val CH_ACTION = "action"
        private const val CH_MONITOR = "monitor"
    }
}
