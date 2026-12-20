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
import it.smartparking.android.data.ParkedCar
import it.smartparking.core.geo.GeoMath
import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.session.DiscardReason
import kotlinx.coroutines.withTimeout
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
        val before = detector.phase
        val events = detector.onSignal(signal)
        _phase.value = detector.phase
        if (detector.phase != before) g.journal.log(signal.time, "${phaseLabel(before)} → ${phaseLabel(detector.phase)}")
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
            is DetectionEvent.DrivingStarted -> {
                g.journal.log(e.at, if (e.evidence == VehicleEvidence.LINKED_VEHICLE) "Viaggio iniziato (auto collegata)" else "Viaggio iniziato (rilevato dai sensori)")
                // Si riparte: la posizione dell'auto parcheggiata non vale più.
                if (g.runtime.openSessions().isEmpty()) g.journal.setParked(null)
            }
            else -> Unit
        }
    }

    private suspend fun onParked(e: DetectionEvent.ParkingDetected) {
        val s = g.settings.current
        g.journal.log(e.detectedAt, "Parcheggio rilevato (fermo dalle ${it.smartparking.android.data.Format.time(e.parkedAt)})")
        val vehicle = s.vehicles.firstOrNull { it.id == e.vehicleId } ?: s.defaultVehicle ?: run {
            g.journal.log(e.detectedAt, "Nessun veicolo registrato: sosta non creata")
            g.journal.setParked(ParkedCar(e.parkFix.point.lat, e.parkFix.point.lon, e.parkFix.accuracyMeters, e.parkedAt, null, "Registra un veicolo per gestire la sosta"))
            return
        }
        // Prima del confronto con le zone: scarica i parcheggi OSM dell'area se mancano (es. città nuova).
        if (s.osmEnabled && !g.osm.hasDataFor(e.parkFix.point)) {
            val r = runCatching { withTimeout(40_000) { g.osm.download(e.parkFix.point) } }
            g.journal.log(g.clock.now(), r.fold({ "Parcheggi OpenStreetMap scaricati: ${it.zones}" }, { "Download OpenStreetMap non riuscito: ${it.message}" }))
        }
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
        val match = g.zones.matcher().match(e.parkFix, vehicle.type)
        val decision = StartPolicy.decide(
            session = session,
            match = match,
            capabilitiesOf = g::capabilities,
            config = StartPolicyConfig(autoStartEnabled = s.autoStartEnabled, paymentMandateValid = s.paymentMandateValid),
            now = g.clock.now(),
        )
        val zoneName = when (match) {
            is ZoneMatch.Certain -> match.zone.name
            is ZoneMatch.Ambiguous -> match.candidates.first().name
            ZoneMatch.Outside -> null
        }
        val outcome = when (decision) {
            is SessionEvent.Discarded -> when (decision.reason) {
                DiscardReason.OUTSIDE_PAID_ZONE -> "Fuori dalle zone a pagamento note"
                DiscardReason.NO_PAYMENT_MANDATE -> "Pagamento non attivo: sosta non avviata"
                DiscardReason.NO_PAID_PERIOD_AHEAD -> "Sosta gratuita in questo orario"
                else -> "Sosta non avviata"
            }
            is SessionEvent.ConfirmationNeeded -> "Sosta da confermare"
            is SessionEvent.StartScheduled -> "Sosta programmata"
            else -> "Avvio della sosta in corso"
        }
        g.journal.log(g.clock.now(), "Esito: $outcome${zoneName?.let { " · $it" } ?: ""}")
        val car = ParkedCar(e.parkFix.point.lat, e.parkFix.point.lon, e.parkFix.accuracyMeters, e.parkedAt, zoneName, outcome, session.id.value)
        g.journal.setParked(car)
        g.dispatch(session.id, decision)
        // Regola: niente scarti silenziosi. Se la sosta non parte, l'utente lo sa e può agire.
        if (decision is SessionEvent.Discarded) g.notifier.parkingWithoutSession(car, decision.reason)
        GeofenceManager.watchParkedCar(g.context, e.parkFix)
        MonitoringScheduler.sync(g.context, g)
    }

    private suspend fun onReturn(e: DetectionEvent.ReturnDetected) {
        g.journal.log(e.at, "Rientro all'auto rilevato")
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
        return@withLock startWithCandidates(fix, vehicle.id, vehicle.plate, candidates.map { it.id })
    }

    /**
     * SOLO SIMULAZIONE: dove non conosciamo zone, crea una zona DEMO attorno al punto (tariffa
     * stimata) e chiede conferma come per ogni avvio manuale. Così la sosta si prova ovunque.
     */
    suspend fun simulateHere(fix: LocationFix): ManualStartResult = mutex.withLock {
        if (!g.simulationMode) return@withLock ManualStartResult.NoPaidZoneNearby
        val vehicle = g.settings.current.defaultVehicle ?: return@withLock ManualStartResult.NoVehicle
        g.runtime.openSessions().firstOrNull { it.vehicleId == vehicle.id }?.let { return@withLock ManualStartResult.AlreadyOpen(it.id) }
        val zoneId = g.zones.createDemoZone(fix.point)
        g.journal.log(g.clock.now(), "Zona DEMO creata per simulare la sosta")
        startWithCandidates(fix, vehicle.id, vehicle.plate, listOf(zoneId))
    }

    private suspend fun startWithCandidates(fix: LocationFix, vehicleId: String, plate: String, zoneIds: List<String>): ManualStartResult {
        // Se il parcheggio rilevato è qui, la sosta parte dall'ora di arresto, non da adesso.
        val parked = g.journal.parked.value?.takeIf {
            it.sessionId != null && GeoMath.distanceMeters(GeoPoint(it.lat, it.lon), fix.point) < 80
        }
        val session = ParkingSession(
            id = SessionId.random(), vehicleId = vehicleId, plate = plate,
            parkFix = fix, parkedAt = parked?.at ?: g.clock.now(), evidence = VehicleEvidence.ACTIVITY_ONLY,
        )
        g.runtime.create(session)
        g.dispatch(session.id, SessionEvent.ConfirmationNeeded(ConfirmationReason.MANUAL_START, zoneIds, g.clock.now()))
        g.journal.setParked(ParkedCar(fix.point.lat, fix.point.lon, fix.accuracyMeters, session.parkedAt, zoneIds.firstNotNullOfOrNull { g.zones.zone(it)?.name }, "Sosta da confermare", session.id.value))
        detector.restoreAway(fix, vehicleId)
        _phase.value = detector.phase
        return ManualStartResult.NeedsZoneChoice(session.id)
    }

    private fun phaseLabel(p: DetectionPhase) = when (p) {
        DetectionPhase.IDLE -> "In attesa"
        DetectionPhase.DRIVING -> "In auto"
        DetectionPhase.STOPPED_IN_TRAFFIC -> "Fermo (semaforo o coda)"
        DetectionPhase.PARKED_CANDIDATE -> "Fermo: possibile parcheggio"
        DetectionPhase.AWAY -> "Lontano dall'auto"
        DetectionPhase.RETURN_SUSPECTED -> "Vicino all'auto"
    }
}
