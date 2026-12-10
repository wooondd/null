package it.smartparking.android.monitoring

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import it.smartparking.core.geo.LocationFix

/**
 * Un solo geofence attorno all'auto parcheggiata: risveglia l'app quando l'utente si avvicina
 * (anche se il processo è stato terminato). Rimosso al rientro. Il limite Android è 100 geofence.
 */
object GeofenceManager {
    private const val ID = "parked-car"
    const val RADIUS_M = 100f

    @SuppressLint("MissingPermission")
    fun watchParkedCar(context: Context, fix: LocationFix) {
        if (!MonitoringScheduler.hasLocationPermission(context)) return
        val geofence = Geofence.Builder()
            .setRequestId(ID)
            .setCircularRegion(fix.point.lat, fix.point.lon, RADIUS_M)
            .setExpirationDuration(Geofence.NEVER_EXPIRE)
            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
            .build()
        val request = GeofencingRequest.Builder()
            .setInitialTrigger(0)
            .addGeofence(geofence)
            .build()
        LocationServices.getGeofencingClient(context).addGeofences(request, intent(context))
    }

    fun clear(context: Context) {
        LocationServices.getGeofencingClient(context).removeGeofences(listOf(ID))
    }

    private fun intent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 2, Intent(context, GeofenceReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0),
    )
}
