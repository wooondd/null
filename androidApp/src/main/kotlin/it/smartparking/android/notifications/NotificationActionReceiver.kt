package it.smartparking.android.notifications

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import it.smartparking.android.graph
import it.smartparking.android.monitoring.MonitoringScheduler
import it.smartparking.core.session.SessionEvent
import it.smartparking.core.session.SessionId
import kotlinx.coroutines.launch

/** Azioni direttamente dalla notifica: "Conferma e termina" / "Prolunga". */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = SessionId(intent.getStringExtra(EXTRA_SESSION) ?: return)
        val g = context.graph
        val pending = goAsync()
        g.scope.launch {
            try {
                val now = g.clock.now()
                when (intent.action) {
                    CONFIRM_END -> g.dispatch(id, SessionEvent.UserConfirmedEnd(now))
                    EXTEND -> g.dispatch(id, SessionEvent.UserExtended(now))
                }
                MonitoringScheduler.sync(context, g)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val CONFIRM_END = "it.smartparking.CONFIRM_END"
        const val EXTEND = "it.smartparking.EXTEND"
        private const val EXTRA_SESSION = "session"

        fun intent(context: Context, id: SessionId, action: String): PendingIntent = PendingIntent.getBroadcast(
            context, (id.value + action).hashCode(),
            Intent(context, NotificationActionReceiver::class.java).setAction(action).putExtra(EXTRA_SESSION, id.value),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
