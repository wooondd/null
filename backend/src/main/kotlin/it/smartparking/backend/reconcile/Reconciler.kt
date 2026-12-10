package it.smartparking.backend.reconcile

import it.smartparking.core.api.*

import it.smartparking.backend.sessions.ServerStatus
import it.smartparking.backend.sessions.SessionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

data class ReconcileReport(var reconciled: Int = 0, var safetyStops: Int = 0, var captured: Int = 0, var purged: Int = 0)

/**
 * Lavoro periodico lato server: ultima linea di difesa se il dispositivo è spento, offline o
 * l'app è stata disinstallata durante una sosta.
 *
 * 1. Soste con esito incerto → interroga il gestore.
 * 2. Soste attive oltre la durata massima dell'utente (+ tolleranza) → stop di sicurezza + push.
 * 3. Soste chiuse ma non addebitate → addebito (importo del gestore, entro l'autorizzato).
 * 4. Autorizzazioni di soste fallite → annullate.
 * 5. Conservazione: azzera il punto di sosta delle soste concluse oltre il periodo previsto.
 */
class Reconciler(
    private val sessions: SessionService,
    private val clock: Clock,
    private val retention: Duration,
    private val grace: Duration = 15.minutes,
) {
    private val log = LoggerFactory.getLogger("reconciler")

    suspend fun runOnce(): ReconcileReport {
        val report = ReconcileReport()
        val now = clock.now()
        for (row in sessions.openRows()) {
            try {
                when (row.status) {
                    ServerStatus.STARTING, ServerStatus.UNCERTAIN, ServerStatus.STOPPING -> if (now - row.createdAt > 1.minutes) {
                        sessions.reconcile(row)
                        report.reconciled++
                    }
                    ServerStatus.ACTIVE -> {
                        val maxMinutes = row.userId?.let { sessions.userPolicyMaxMinutes(it) } ?: 0
                        if (now - row.startAt > maxMinutes.minutes + grace) {
                            sessions.stopRow(row, row.startAt + maxMinutes.minutes, "${row.id}:stop:safety")
                            sessions.notify(row, "SAFETY_STOP")
                            report.safetyStops++
                        }
                    }
                    ServerStatus.STOPPED -> if (now - (row.stopAt ?: row.createdAt) > 30.minutes) {
                        sessions.doCapture(row)
                        report.captured++
                    }
                    else -> Unit
                }
            } catch (e: Exception) {
                log.warn("riconciliazione sessione {} fallita: {}", row.id, e.message)
            }
        }
        sessions.voidStaleAuthorizations(now - 30.minutes)
        report.purged = sessions.purgeParkPoints(now - retention)
        return report
    }

    fun start(scope: CoroutineScope, interval: Duration): Job = scope.launch {
        while (isActive) {
            runCatching { runOnce() }.onFailure { log.error("ciclo di riconciliazione fallito", it) }
            delay(interval)
        }
    }
}
