package it.smartparking.android.monitoring

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import it.smartparking.android.graph

/**
 * Rete di sicurezza ogni 15 minuti (minimo consentito da WorkManager): recupero, esecuzione dei
 * comandi in coda, supervisione (rinnovi, promemoria, tetti) e verifica del monitoraggio.
 */
class SupervisionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val g = applicationContext.graph
        g.runtime.recover()
        g.processPending()
        MonitoringScheduler.sync(applicationContext, g)
        return Result.success()
    }
}
