package it.smartparking.core.detection

import kotlinx.serialization.Serializable
import it.smartparking.core.geo.GeoMath
import it.smartparking.core.geo.LocationFix
import kotlinx.datetime.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Classi di attività comuni a iOS (CMMotionActivity) e Android (Activity Recognition). */
enum class ActivityType { AUTOMOTIVE, WALKING, RUNNING, CYCLING, STATIONARY, UNKNOWN }

enum class Confidence { LOW, MEDIUM, HIGH }

/** Canali di collegamento al veicolo registrato dall'utente. */
enum class VehicleLinkSource { BLUETOOTH, CARPLAY, ANDROID_AUTO }

/** Segnali normalizzati prodotti dagli adattatori di piattaforma. */
sealed interface DetectionSignal {
    val time: Instant

    data class Activity(val type: ActivityType, val confidence: Confidence, override val time: Instant) : DetectionSignal

    data class Location(val fix: LocationFix) : DetectionSignal {
        override val time: Instant get() = fix.time
    }

    /** Connessione/disconnessione del veicolo associato (BT, CarPlay, Android Auto). */
    data class VehicleLink(
        val connected: Boolean,
        val source: VehicleLinkSource,
        val vehicleId: String,
        override val time: Instant,
    ) : DetectionSignal

    /** Battito periodico (timer, wake-up dell'OS) per valutare le soglie temporali. */
    data class Tick(override val time: Instant) : DetectionSignal
}

/** Quanto siamo sicuri che il viaggio sia avvenuto sul veicolo dell'utente. */
@Serializable
enum class VehicleEvidence {
    /** Il veicolo registrato era collegato (BT/CarPlay/Android Auto): alta confidenza. */
    LINKED_VEHICLE,
    /** Solo classificazione "in veicolo" dell'OS: potrebbe essere bus, taxi, auto di altri. */
    ACTIVITY_ONLY,
}

sealed interface DetectionEvent {
    data class DrivingStarted(val at: Instant, val evidence: VehicleEvidence) : DetectionEvent

    /**
     * L'utente ha parcheggiato e si è allontanato a piedi.
     * [parkedAt] è l'istante stimato di arresto del veicolo (inizio sosta),
     * [detectedAt] quello in cui il rilevamento è stato completato.
     */
    data class ParkingDetected(
        val parkFix: LocationFix,
        val parkedAt: Instant,
        val detectedAt: Instant,
        val evidence: VehicleEvidence,
        val vehicleId: String?,
    ) : DetectionEvent

    data class ReturnSuspected(val at: Instant) : DetectionEvent

    /** Rientro probabile: va mostrato il riepilogo. NON chiude la sosta. */
    data class ReturnDetected(val at: Instant, val reason: ReturnReason) : DetectionEvent

    /** Rientro sospetto annullato: l'utente è passato vicino all'auto e si è allontanato. */
    data class ReturnDismissed(val at: Instant) : DetectionEvent
}

enum class ReturnReason { VEHICLE_RECONNECTED, VEHICLE_MOVING, PROLONGED_PRESENCE }

enum class DetectionPhase {
    IDLE, DRIVING, STOPPED_IN_TRAFFIC, PARKED_CANDIDATE, AWAY, RETURN_SUSPECTED,
}

data class DetectorConfig(
    /** Sotto questa velocità il veicolo è considerato fermo. */
    val stoppedSpeedMps: Double = 1.5,
    /** Sopra questa velocità il veicolo è considerato in marcia. */
    val movingSpeedMps: Double = 4.0,
    /** Fermo prolungato senza segnale di spegnimento che rende la sosta candidata. */
    val stationaryThreshold: Duration = 3.minutes,
    /** Distanza a piedi dal punto di sosta per considerare l'utente sceso. */
    val leaveDistanceMeters: Double = 25.0,
    /** Oltre questa accuratezza una lettura non è usata per decidere l'allontanamento. */
    val maxUsableAccuracyMeters: Double = 50.0,
    /** Raggio di prossimità al veicolo per sospettare il rientro. */
    val returnRadiusMeters: Double = 30.0,
    /** Distanza oltre cui un rientro sospetto viene annullato (isteresi). */
    val returnExitMeters: Double = 60.0,
    /** Permanenza vicino al veicolo che rende probabile il rientro anche senza segnale veicolo. */
    val returnDwell: Duration = 5.minutes,
)

/**
 * Fusione dei segnali di sensori in eventi di parcheggio/rientro.
 *
 * Deterministico e puro rispetto al tempo: il tempo arriva solo dai segnali, quindi le tracce
 * registrate su strada possono essere riprodotte nei test (replay).
 *
 * Regole chiave:
 * - un semaforo o una coda ([DetectionPhase.STOPPED_IN_TRAFFIC]) non avvia mai una sosta;
 * - una sosta è rilevata solo quando l'utente si è **allontanato a piedi** dal punto di sosta;
 * - passare vicino all'auto produce al più un rientro sospetto, poi annullato.
 */
class ParkingDetector(
    private val config: DetectorConfig = DetectorConfig(),
    /** Veicoli registrati dall'utente: solo i loro collegamenti contano come evidenza forte. */
    private val knownVehicleIds: Set<String> = emptySet(),
) {
    var phase: DetectionPhase = DetectionPhase.IDLE
        private set

    private var evidence = VehicleEvidence.ACTIVITY_ONLY
    private var linkedVehicleId: String? = null
    private var linkConnected = false
    private var lastActivity: ActivityType = ActivityType.UNKNOWN
    private var lastFix: LocationFix? = null
    private var stopStartedAt: Instant? = null
    private var stopFix: LocationFix? = null
    private var walkingSeen = false
    private var parkFix: LocationFix? = null
    private var nearSince: Instant? = null

    /** Ripristina lo stato "utente lontano dall'auto" dopo un riavvio dell'app (recovery). */
    fun restoreAway(parkFix: LocationFix, vehicleId: String?) {
        reset()
        this.parkFix = parkFix
        this.linkedVehicleId = vehicleId
        phase = DetectionPhase.AWAY
    }

    fun onSignal(signal: DetectionSignal): List<DetectionEvent> {
        val out = mutableListOf<DetectionEvent>()
        when (signal) {
            is DetectionSignal.Activity -> if (signal.confidence != Confidence.LOW) lastActivity = signal.type
            is DetectionSignal.Location -> lastFix = signal.fix
            is DetectionSignal.VehicleLink -> if (signal.vehicleId in knownVehicleIds) {
                linkConnected = signal.connected
                if (signal.connected) linkedVehicleId = signal.vehicleId
            }
            is DetectionSignal.Tick -> Unit
        }

        when (phase) {
            DetectionPhase.IDLE -> onIdle(signal, out)
            DetectionPhase.DRIVING -> onDriving(signal)
            DetectionPhase.STOPPED_IN_TRAFFIC -> onStopped(signal)
            DetectionPhase.PARKED_CANDIDATE -> onParkedCandidate(signal, out)
            DetectionPhase.AWAY -> onAway(signal, out)
            DetectionPhase.RETURN_SUSPECTED -> onReturnSuspected(signal, out)
        }
        return out
    }

    private fun isKnownLink(s: DetectionSignal) = s is DetectionSignal.VehicleLink && s.vehicleId in knownVehicleIds

    private fun onIdle(s: DetectionSignal, out: MutableList<DetectionEvent>) {
        val linked = isKnownLink(s) && (s as DetectionSignal.VehicleLink).connected
        val automotive = s is DetectionSignal.Activity && s.type == ActivityType.AUTOMOTIVE && s.confidence != Confidence.LOW
        if (linked || automotive) {
            evidence = if (linkConnected) VehicleEvidence.LINKED_VEHICLE else VehicleEvidence.ACTIVITY_ONLY
            phase = DetectionPhase.DRIVING
            out += DetectionEvent.DrivingStarted(s.time, evidence)
        }
    }

    private fun onDriving(s: DetectionSignal) {
        if (linkConnected) evidence = VehicleEvidence.LINKED_VEHICLE
        when {
            isKnownLink(s) && !(s as DetectionSignal.VehicleLink).connected -> becomeCandidate(s.time, lastFix)
            // Bicicletta senza veicolo collegato: il "viaggio in veicolo" era un errore di classificazione.
            s is DetectionSignal.Activity && s.type == ActivityType.CYCLING && !linkConnected -> reset()
            s is DetectionSignal.Location && (s.fix.speedMps ?: Double.MAX_VALUE) < config.stoppedSpeedMps -> {
                phase = DetectionPhase.STOPPED_IN_TRAFFIC
                stopStartedAt = s.time
                stopFix = s.fix
            }
        }
    }

    private fun onStopped(s: DetectionSignal) {
        val started = stopStartedAt ?: s.time
        when {
            s is DetectionSignal.Location && (s.fix.speedMps ?: 0.0) > config.movingSpeedMps -> {
                phase = DetectionPhase.DRIVING
                stopStartedAt = null
            }
            isKnownLink(s) && !(s as DetectionSignal.VehicleLink).connected -> becomeCandidate(started, stopFix)
            s is DetectionSignal.Activity && (s.type == ActivityType.WALKING || s.type == ActivityType.RUNNING) -> {
                becomeCandidate(started, stopFix)
                walkingSeen = true
            }
            // Fermo prolungato con il veicolo ancora collegato = coda o motore acceso: non è sosta.
            s.time - started >= config.stationaryThreshold && !linkConnected -> becomeCandidate(started, stopFix)
        }
    }

    private fun becomeCandidate(at: Instant, fix: LocationFix?) {
        phase = DetectionPhase.PARKED_CANDIDATE
        stopStartedAt = at
        parkFix = fix ?: lastFix
        walkingSeen = lastActivity == ActivityType.WALKING || lastActivity == ActivityType.RUNNING
    }

    private fun onParkedCandidate(s: DetectionSignal, out: MutableList<DetectionEvent>) {
        val vehicleMoving = s is DetectionSignal.Location && (s.fix.speedMps ?: 0.0) > config.movingSpeedMps &&
            lastActivity == ActivityType.AUTOMOTIVE
        val relinked = isKnownLink(s) && (s as DetectionSignal.VehicleLink).connected
        if (vehicleMoving || relinked) {
            phase = DetectionPhase.DRIVING
            stopStartedAt = null
            walkingSeen = false
            return
        }
        if (s is DetectionSignal.Activity && (s.type == ActivityType.WALKING || s.type == ActivityType.RUNNING)) {
            walkingSeen = true
        }
        val park = parkFix
        if (park == null && s is DetectionSignal.Location) parkFix = s.fix
        if (s is DetectionSignal.Location && park != null && walkingSeen &&
            s.fix.accuracyMeters <= config.maxUsableAccuracyMeters &&
            GeoMath.distanceMeters(park.point, s.fix.point) > config.leaveDistanceMeters
        ) {
            out += DetectionEvent.ParkingDetected(
                parkFix = park,
                parkedAt = stopStartedAt ?: park.time,
                detectedAt = s.time,
                evidence = evidence,
                vehicleId = linkedVehicleId,
            )
            phase = DetectionPhase.AWAY
            nearSince = null
        }
    }

    private fun onAway(s: DetectionSignal, out: MutableList<DetectionEvent>) {
        if (isKnownLink(s) && (s as DetectionSignal.VehicleLink).connected) {
            confirmReturn(s.time, ReturnReason.VEHICLE_RECONNECTED, out)
            return
        }
        val park = parkFix ?: return
        if (s is DetectionSignal.Location &&
            GeoMath.distanceMeters(park.point, s.fix.point) <= config.returnRadiusMeters
        ) {
            phase = DetectionPhase.RETURN_SUSPECTED
            nearSince = s.time
            out += DetectionEvent.ReturnSuspected(s.time)
        }
    }

    private fun onReturnSuspected(s: DetectionSignal, out: MutableList<DetectionEvent>) {
        val park = parkFix ?: return
        when {
            isKnownLink(s) && (s as DetectionSignal.VehicleLink).connected ->
                confirmReturn(s.time, ReturnReason.VEHICLE_RECONNECTED, out)
            s is DetectionSignal.Location && (s.fix.speedMps ?: 0.0) > config.movingSpeedMps &&
                lastActivity == ActivityType.AUTOMOTIVE ->
                confirmReturn(s.time, ReturnReason.VEHICLE_MOVING, out)
            s is DetectionSignal.Location &&
                GeoMath.distanceMeters(park.point, s.fix.point) > config.returnExitMeters -> {
                phase = DetectionPhase.AWAY
                nearSince = null
                out += DetectionEvent.ReturnDismissed(s.time)
            }
            s.time - (nearSince ?: s.time) >= config.returnDwell ->
                confirmReturn(s.time, ReturnReason.PROLONGED_PRESENCE, out)
        }
    }

    private fun confirmReturn(at: Instant, reason: ReturnReason, out: MutableList<DetectionEvent>) {
        out += DetectionEvent.ReturnDetected(at, reason)
        val vehicleMoving = reason != ReturnReason.PROLONGED_PRESENCE
        reset()
        if (vehicleMoving) {
            phase = DetectionPhase.DRIVING
            evidence = if (linkConnected) VehicleEvidence.LINKED_VEHICLE else VehicleEvidence.ACTIVITY_ONLY
        }
    }

    private fun reset() {
        phase = DetectionPhase.IDLE
        evidence = VehicleEvidence.ACTIVITY_ONLY
        stopStartedAt = null
        stopFix = null
        walkingSeen = false
        parkFix = null
        nearSince = null
    }
}
