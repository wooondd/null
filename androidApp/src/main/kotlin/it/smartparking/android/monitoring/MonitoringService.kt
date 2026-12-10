package it.smartparking.android.monitoring

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.car.app.connection.CarConnection
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import it.smartparking.android.graph
import it.smartparking.android.notifications.AndroidNotifier
import it.smartparking.core.detection.DetectionPhase
import it.smartparking.core.detection.DetectionSignal
import it.smartparking.core.detection.VehicleLinkSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock

/**
 * Servizio in primo piano (tipo `location`) attivo SOLO durante un viaggio, una sosta candidata
 * o una sosta aperta. Mostra una notifica persistente: l'utente sa sempre quando l'app usa la
 * posizione.
 *
 * Modalità:
 * - viaggio: alta precisione ogni 3 s (serve a distinguere semaforo, parcheggio, discesa);
 * - sosta: precisione bilanciata ogni 30 s (serve solo a rilevare il rientro).
 */
class MonitoringService : LifecycleService() {

    private enum class Mode { TRIP, SESSION }

    private var mode: Mode? = null
    private val fused by lazy { LocationServices.getFusedLocationProviderClient(this) }

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val g = graph
            g.scope.launch { result.locations.forEach { g.engine.onSignal(Signals.location(it)) } }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val g = graph
        val notification = g.notifier.monitoringNotification(this)
        ServiceCompat.startForeground(
            this, AndroidNotifier.MONITORING_NOTIFICATION_ID, notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
        )

        // Android Auto: la proiezione indica che si è sul veicolo predefinito.
        CarConnection(this).type.observe(this) { type ->
            val vehicle = g.settings.current.defaultVehicle ?: return@observe
            val connected = type == CarConnection.CONNECTION_TYPE_PROJECTION
            g.scope.launch {
                g.engine.onSignal(DetectionSignal.VehicleLink(connected, VehicleLinkSource.ANDROID_AUTO, vehicle.id, Clock.System.now()))
            }
        }

        lifecycleScope.launch { g.engine.phase.collect { applyMode(it) } }

        // Battito: valuta le soglie temporali del rilevatore e la supervisione delle soste.
        lifecycleScope.launch {
            while (isActive) {
                delay(60_000)
                g.engine.onSignal(DetectionSignal.Tick(Clock.System.now()))
                g.processPending()
                g.notifier.refreshMonitoring(this@MonitoringService)
                MonitoringScheduler.sync(this@MonitoringService, g)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Ogni startForegroundService() deve essere seguito da startForeground().
        ServiceCompat.startForeground(
            this, AndroidNotifier.MONITORING_NOTIFICATION_ID, graph.notifier.monitoringNotification(this),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
        )
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun applyMode(phase: DetectionPhase) {
        val wanted = when (phase) {
            DetectionPhase.DRIVING, DetectionPhase.STOPPED_IN_TRAFFIC, DetectionPhase.PARKED_CANDIDATE -> Mode.TRIP
            else -> Mode.SESSION
        }
        if (wanted == mode || !MonitoringScheduler.hasLocationPermission(this)) return
        mode = wanted
        fused.removeLocationUpdates(callback)
        val request = when (wanted) {
            Mode.TRIP -> LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 3_000).setMinUpdateIntervalMillis(1_000).build()
            Mode.SESSION -> LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 30_000).build()
        }
        fused.requestLocationUpdates(request, callback, Looper.getMainLooper())
    }

    override fun onDestroy() {
        fused.removeLocationUpdates(callback)
        super.onDestroy()
    }

    companion object {
        @Volatile var lastStartError: String? = null
            private set

        fun start(context: Context) {
            if (!MonitoringScheduler.hasLocationPermission(context)) {
                lastStartError = "Permesso di posizione mancante"
                return
            }
            try {
                ContextCompat.startForegroundService(context, Intent(context, MonitoringService::class.java))
                lastStartError = null
            } catch (e: IllegalStateException) {
                // Android 12+ (ForegroundServiceStartNotAllowedException) e versioni precedenti: l'avvio
                // dal background è consentito solo in casi specifici (transizioni di attività, geofence,
                // boot…). L'errore viene mostrato nella diagnostica della dashboard.
                lastStartError = "Il sistema non ha consentito l'avvio del monitoraggio in background"
                Log.w("SmartParking", "Avvio servizio non consentito", e)
            } catch (e: SecurityException) {
                lastStartError = "Permessi insufficienti per il monitoraggio in background"
                Log.w("SmartParking", "Avvio servizio non consentito", e)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MonitoringService::class.java))
        }
    }
}
