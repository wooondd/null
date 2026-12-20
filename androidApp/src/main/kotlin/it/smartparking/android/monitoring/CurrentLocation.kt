package it.smartparking.android.monitoring

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.tasks.await

/** Posizione corrente ad alta precisione, solo su richiesta esplicita dell'utente. */
object CurrentLocation {
    @SuppressLint("MissingPermission") // verificato esplicitamente qui sotto
    suspend fun get(context: Context): Location? {
        if (!MonitoringScheduler.hasLocationPermission(context)) return null
        return runCatching {
            LocationServices.getFusedLocationProviderClient(context)
                .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null).await()
        }.getOrNull()
    }

    /** Ultima posizione nota, immediata (può essere vecchia di qualche minuto): serve a centrare subito la mappa. */
    @SuppressLint("MissingPermission") // verificato esplicitamente qui sotto
    suspend fun last(context: Context): Location? {
        if (!MonitoringScheduler.hasLocationPermission(context)) return null
        return runCatching { LocationServices.getFusedLocationProviderClient(context).lastLocation.await() }.getOrNull()
    }
}
