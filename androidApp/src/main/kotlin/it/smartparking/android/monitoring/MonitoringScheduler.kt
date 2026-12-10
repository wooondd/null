package it.smartparking.android.monitoring

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import it.smartparking.android.AppGraph
import it.smartparking.core.detection.DetectionPhase
import java.util.concurrent.TimeUnit

/**
 * Decide quali meccanismi di background sono attivi:
 * - Activity Recognition Transition API sempre registrata se il monitoraggio è attivo
 *   (basso consumo, risveglia l'app quando si sale in auto);
 * - servizio in primo piano solo durante viaggio, sosta candidata o sosta aperta;
 * - lavoro periodico WorkManager (15 min) come rete di sicurezza per supervisione e recupero.
 */
object MonitoringScheduler {

    private const val PERIODIC_WORK = "supervision"

    fun sync(context: Context, g: AppGraph) {
        val s = g.settings.current
        val wm = WorkManager.getInstance(context)
        val hasOpenSession = g.runtime.openSessions().isNotEmpty()

        if (s.monitoringActive) registerTransitions(context) else unregisterTransitions(context)

        if (s.monitoringActive || hasOpenSession) {
            wm.enqueueUniquePeriodicWork(
                PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SupervisionWorker>(15, TimeUnit.MINUTES).build(),
            )
        } else {
            wm.cancelUniqueWork(PERIODIC_WORK)
        }

        val tripInProgress = g.engine.phase.value in setOf(
            DetectionPhase.DRIVING, DetectionPhase.STOPPED_IN_TRAFFIC, DetectionPhase.PARKED_CANDIDATE,
        )
        if ((s.monitoringActive && tripInProgress) || hasOpenSession) MonitoringService.start(context)
        else MonitoringService.stop(context)
    }

    fun hasLocationPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasActivityPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun registerTransitions(context: Context) {
        if (!hasActivityPermission(context)) return
        val transitions = Signals.monitoredActivities.map {
            ActivityTransition.Builder().setActivityType(it)
                .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build()
        }
        ActivityRecognition.getClient(context).requestActivityTransitionUpdates(ActivityTransitionRequest(transitions), transitionsIntent(context))
    }

    @SuppressLint("MissingPermission")
    private fun unregisterTransitions(context: Context) {
        if (!hasActivityPermission(context)) return
        ActivityRecognition.getClient(context).removeActivityTransitionUpdates(transitionsIntent(context))
    }

    private fun transitionsIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 1, Intent(context, ActivityTransitionReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0),
    )
}
