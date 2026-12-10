package it.smartparking.android.monitoring

import it.smartparking.android.AppGraph
import it.smartparking.core.detection.DetectionEvent
import it.smartparking.core.detection.DetectionPhase
import it.smartparking.core.detection.DetectionSignal
import it.smartparking.core.detection.ParkingDetector
import it.smartparking.core.detection.VehicleEvidence
import it.smartparking.core.geo.LocationFix
import it.smartparking.core.persistence.OpenSessionExistsException
import it.smartparking.core.session.ConfirmationReason
import it.smartparking.core.session.ParkingSession
import it.smartparking.core.session.SessionEvent
import it.smartparking.core.session.SessionId
import it.smartparking.core.session.SessionState
import it.smartparking.core.session.StartPolicy
import it.smartparking.core.session.StartPolicyConfig
import it.smartparking.core.zone.ZoneMatch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface ManualStartResult {
    data class NeedsZoneChoice(val sessionId: SessionId) : ManualStartResult
    data object NoPaidZoneNearby : ManualStartResult
    data object NoVehicle : ManualStartResult
    data class AlreadyOpen(val sessionId: SessionId) : ManualStartResult
}

/**
 * Collega i segnali dei sensori Android al rilevatore del core e trasforma gli eventi di
 * parcheggio/rientro in sessioni. Tutto in memoria: nessun segnale di posizione viene salvato.
 */
class MonitoringEngine(private val g: AppGraph) {
    private val mutex = Mutex()
    private var detector = newDetector()
    private var restored = false

    private val _phase = MutableStateFlow(DetectionPhase.IDLE)
    val phase: StateFlow<DetectionPhase> = _phase

    @Volatile var lastSignalAt: kotlinx.datetime.Instant? = null
        private set

    private fun newDetector() = ParkingDetector(knownVehicleIds = g.settings.current.vehicles.map { it.id }.toSet())

    /** Da chiamare quando cambia l'elenco dei veicoli. */
    suspend fun reloadVehicles() = mutex.withLock {
        detector = newDetector()
        restored = false
        _phase.value = detector.phase
    }

    suspend fun onSignal(signal: DetectionSignal) = mutex.withLock {
        if (!g.settings.current.monitoringActive) return@withLock
        lastSignalAt = signal.time
        restoreIfNeeded()
        val events = detector.onSignal(signal)
        _phase.value = detector.phase
        events.forEach { handle(it) }
    }

    /** Dopo la morte del processo il rilevatore riparte "lontano dall'auto" se c'è una sosta aperta. */
    private fun restoreIfNeeded() {
        if (restored) return
        restored = true
        g.runtime.openSessions().firstOrNull { it.state.isOperatorConfirmedActive && it.state != SessionState.END_PROMPTED || it.state == SessionState.AWAITING_USER_CONFIRMATION || it.state == SessionState.SCHEDULED }
            ?.let { detector.restoreAway(it.parkFix, it.vehicleId) }
        _phase.value = detector.phase
    }

    private suspend fun handle(e: DetectionEvent) {
        when (e) {
            is DetectionEvent.ParkingDetected -> onParked(e)
            is DetectionEvent.ReturnDetected -> onReturn(e)
            else -> Unit
        }
    }

    private suspend fun onParked(e: DetectionEvent.ParkingDetected) {
        val s = g.settings.current
        val vehicle = s.vehicles.firstOrNull { it.id == e.vehicleId } ?: s.defaultVehicle ?: return
        val session = ParkingSession(
            id = SessionId.random(), vehicleId = vehicle.id, plate = vehicle.plate,
            parkFix = e.parkFix, parkedAt = e.parkedAt,
            // Senza collegamento al veicolo registrato l'evidenza resta debole anche se il veicolo è noto.
            evidence = if (e.vehicleId != null) e.evidence else VehicleEvidence.ACTIVITY_ONLY,
        )
        try {
            g.runtime.create(session)
        } catch (_: OpenSessionExistsException) {
            return // c'è già una sosta aperta per questo veicolo: nessun doppione
        }
        val decision = StartPolicy.decide(
            session = session,
            match = g.zones.matcher().match(e.parkFix, vehicle.type),
            capabilitiesOf = g::capabilities,
            config = StartPolicyConfig(autoStartEnabled = s.autoStartEnabled, paymentMandateValid = s.paymentMandateValid),
            now = g.clock.now(),
        )
        g.dispatch(session.id, decision)
        GeofenceManager.watchParkedCar(g.context, e.parkFix)
        MonitoringScheduler.sync(g.context, g)
    }

    private suspend fun onReturn(e: DetectionEvent.ReturnDetected) {
        g.runtime.openSessions().forEach { g.dispatch(it.id, SessionEvent.ReturnDetected(e.at)) }
        GeofenceManager.clear(g.context)
        MonitoringScheduler.sync(g.context, g)
    }

    /**
     * Avvio manuale (fallback sempre disponibile): crea la sessione e chiede all'utente di scegliere
     * la zona tra quelle compatibili con la posizione. Nessun avvio senza scelta esplicita.
     */
    suspend fun manualStart(fix: LocationFix): ManualStartResult = mutex.withLock {
        val s = g.settings.current
        val vehicle = s.defaultVehicle ?: return@withLock ManualStartResult.NoVehicle
        g.runtime.openSessions().firstOrNull { it.vehicleId == vehicle.id }?.let { return@withLock ManualStartResult.AlreadyOpen(it.id) }

        val candidates = when (val m = g.zones.matcher().match(fix, vehicle.type)) {
            is ZoneMatch.Certain -> listOf(m.zone)
            is ZoneMatch.Ambiguous -> m.candidates
            ZoneMatch.Outside -> g.zones.nearby(fix.point, 150.0)
        }
        if (candidates.isEmpty()) return@withLock ManualStartResult.NoPaidZoneNearby

        val session = ParkingSession(
            id = SessionId.random(), vehicleId = vehicle.id, plate = vehicle.plate,
            parkFix = fix, parkedAt = g.clock.now(), evidence = VehicleEvidence.ACTIVITY_ONLY,
        )
        g.runtime.create(session)
        g.dispatch(session.id, SessionEvent.ConfirmationNeeded(ConfirmationReason.MANUAL_START, candidates.map { it.id }, g.clock.now()))
        detector.restoreAway(fix, vehicle.id)
        _phase.value = detector.phase
        ManualStartResult.NeedsZoneChoice(session.id)
    }
}
