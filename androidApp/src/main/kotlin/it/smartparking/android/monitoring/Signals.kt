package it.smartparking.android.monitoring

import android.location.Location
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.DetectedActivity
import it.smartparking.core.detection.ActivityType
import it.smartparking.core.detection.Confidence
import it.smartparking.core.detection.DetectionSignal
import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.geo.LocationFix
import kotlinx.datetime.Instant

/** Conversioni dai tipi Android/Play Services ai segnali normalizzati del core. */
internal object Signals {

    fun fix(l: Location) = LocationFix(
        point = GeoPoint(l.latitude, l.longitude),
        accuracyMeters = if (l.hasAccuracy()) l.accuracy.toDouble() else 100.0,
        time = Instant.fromEpochMilliseconds(l.time),
        speedMps = if (l.hasSpeed()) l.speed.toDouble() else null,
    )

    fun location(l: Location) = DetectionSignal.Location(fix(l))

    fun activityType(detected: Int): ActivityType = when (detected) {
        DetectedActivity.IN_VEHICLE -> ActivityType.AUTOMOTIVE
        DetectedActivity.WALKING, DetectedActivity.ON_FOOT -> ActivityType.WALKING
        DetectedActivity.RUNNING -> ActivityType.RUNNING
        DetectedActivity.ON_BICYCLE -> ActivityType.CYCLING
        DetectedActivity.STILL -> ActivityType.STATIONARY
        else -> ActivityType.UNKNOWN
    }

    /**
     * La Transition API notifica solo transizioni già filtrate da Google Play Services, senza
     * confidenza esplicita: ENTER viene trattato come confidenza alta. EXIT non genera segnali.
     */
    fun activity(detected: Int, transition: Int, elapsedRealtimeNanos: Long): DetectionSignal.Activity? {
        if (transition != ActivityTransition.ACTIVITY_TRANSITION_ENTER) return null
        val wallMs = System.currentTimeMillis() - (android.os.SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos) / 1_000_000
        return DetectionSignal.Activity(activityType(detected), Confidence.HIGH, Instant.fromEpochMilliseconds(wallMs))
    }

    val monitoredActivities = listOf(
        DetectedActivity.IN_VEHICLE, DetectedActivity.WALKING, DetectedActivity.ON_FOOT,
        DetectedActivity.RUNNING, DetectedActivity.ON_BICYCLE, DetectedActivity.STILL,
    )
}
