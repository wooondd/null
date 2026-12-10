package it.smartparking.android.monitoring

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.GeofencingEvent
import it.smartparking.android.graph
import it.smartparking.core.detection.ActivityType
import it.smartparking.core.detection.DetectionSignal
import it.smartparking.core.detection.VehicleLinkSource
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock

/** Esegue [block] in background mantenendo vivo il receiver (goAsync). */
private fun BroadcastReceiver.async(context: Context, block: suspend () -> Unit) {
    val pending = goAsync()
    context.graph.scope.launch {
        try { block() } finally { pending.finish() }
    }
}

/** Transizioni di attività (Google Play Services). Eccezione Android all'avvio di servizi in primo piano. */
class ActivityTransitionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        val g = context.graph
        async(context) {
            for (e in result.transitionEvents) {
                val signal = Signals.activity(e.activityType, e.transitionType, e.elapsedRealTimeNanos) ?: continue
                g.engine.onSignal(signal)
                // Si sale in auto: avvia il servizio di posizione per seguire il viaggio.
                if (signal.type == ActivityType.AUTOMOTIVE) MonitoringScheduler.sync(context, g)
            }
        }
    }
}

/** Ingresso/uscita dal cerchio attorno all'auto parcheggiata. */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) return
        val g = context.graph
        async(context) {
            event.triggeringLocation?.let { g.engine.onSignal(Signals.location(it)) }
            MonitoringScheduler.sync(context, g)
        }
    }
}

/**
 * Connessione/disconnessione Bluetooth (ACL). È tra i broadcast impliciti ancora consegnati ai
 * receiver dichiarati nel manifest. Solo i dispositivi associati a un veicolo registrato contano.
 */
class BluetoothAclReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val device: BluetoothDevice = (if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }) ?: return
        val g = context.graph
        val vehicle = g.settings.current.vehicles.firstOrNull { it.bluetoothAddress.equals(device.address, ignoreCase = true) } ?: return
        val connected = intent.action == BluetoothDevice.ACTION_ACL_CONNECTED
        async(context) {
            g.engine.onSignal(DetectionSignal.VehicleLink(connected, VehicleLinkSource.BLUETOOTH, vehicle.id, Clock.System.now()))
            MonitoringScheduler.sync(context, g)
        }
    }
}

/** Dopo il riavvio del telefono: recupero delle soste e ripristino del monitoraggio. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val g = context.graph
        async(context) {
            g.runtime.recover()
            g.processPending()
            g.runtime.openSessions().firstOrNull { it.state.isOperatorConfirmedActive }
                ?.let { GeofenceManager.watchParkedCar(context, it.parkFix) }
            MonitoringScheduler.sync(context, g)
        }
    }
}
