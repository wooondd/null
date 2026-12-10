package it.smartparking.core

import it.smartparking.core.Fixtures.offset
import it.smartparking.core.detection.ActivityType
import it.smartparking.core.detection.Confidence
import it.smartparking.core.detection.DetectionEvent
import it.smartparking.core.detection.DetectionPhase
import it.smartparking.core.detection.DetectionSignal
import it.smartparking.core.detection.ParkingDetector
import it.smartparking.core.detection.ReturnReason
import it.smartparking.core.detection.VehicleEvidence
import it.smartparking.core.detection.VehicleLinkSource
import it.smartparking.core.geo.GeoPoint
import kotlinx.datetime.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Scenari riprodotti come tracce di segnali (replay deterministico). */
class ParkingDetectorTest {
    private val car = "VEH-1"
    private val t0 = Fixtures.at(2026, 12, 9, 10, 0)
    private val p = Fixtures.center

    private class Trace(val detector: ParkingDetector) {
        val events = mutableListOf<DetectionEvent>()
        fun send(s: DetectionSignal) { events += detector.onSignal(s) }
    }

    private fun act(type: ActivityType, t: Instant) = DetectionSignal.Activity(type, Confidence.HIGH, t)
    private fun loc(pt: GeoPoint, t: Instant, speed: Double?, acc: Double = 8.0) = DetectionSignal.Location(Fixtures.fix(pt, acc, t, speed))
    private fun link(on: Boolean, t: Instant) = DetectionSignal.VehicleLink(on, VehicleLinkSource.BLUETOOTH, car, t)

    private fun drive(tr: Trace) {
        tr.send(link(true, t0))
        tr.send(act(ActivityType.AUTOMOTIVE, t0 + 10.seconds))
        tr.send(loc(p.offset(-500.0, 0.0), t0 + 1.minutes, 12.0))
    }

    @Test
    fun trafficLightNeverStartsParking() {
        val tr = Trace(ParkingDetector(knownVehicleIds = setOf(car)))
        drive(tr)
        // Fermo al semaforo per 90 s, poi riparte
        tr.send(loc(p, t0 + 2.minutes, 0.0))
        tr.send(DetectionSignal.Tick(t0 + 3.minutes + 30.seconds))
        tr.send(loc(p.offset(50.0, 0.0), t0 + 4.minutes, 8.0))
        assertEquals(DetectionPhase.DRIVING, tr.detector.phase)
        assertTrue(tr.events.none { it is DetectionEvent.ParkingDetected })
    }

    @Test
    fun longQueueWithCarConnectedIsNotParking() {
        val tr = Trace(ParkingDetector(knownVehicleIds = setOf(car)))
        drive(tr)
        tr.send(loc(p, t0 + 2.minutes, 0.0))
        tr.send(DetectionSignal.Tick(t0 + 12.minutes)) // 10 minuti in coda, BT ancora connesso
        assertEquals(DetectionPhase.STOPPED_IN_TRAFFIC, tr.detector.phase)
        assertTrue(tr.events.none { it is DetectionEvent.ParkingDetected })
    }

    @Test
    fun parkingDetectedAfterEngineOffAndWalkingAway() {
        val tr = Trace(ParkingDetector(knownVehicleIds = setOf(car)))
        drive(tr)
        val stopAt = t0 + 2.minutes
        tr.send(loc(p, stopAt, 0.0))
        tr.send(link(false, stopAt + 30.seconds))
        assertEquals(DetectionPhase.PARKED_CANDIDATE, tr.detector.phase)
        tr.send(act(ActivityType.WALKING, stopAt + 1.minutes))
        tr.send(loc(p.offset(10.0, 0.0), stopAt + 70.seconds, 1.2)) // ancora vicino
        assertTrue(tr.events.none { it is DetectionEvent.ParkingDetected })
        tr.send(loc(p.offset(40.0, 0.0), stopAt + 2.minutes, 1.3))

        val det = tr.events.filterIsInstance<DetectionEvent.ParkingDetected>().single()
        assertEquals(stopAt, det.parkedAt, "L'inizio sosta è l'istante di arresto, non di rilevamento")
        assertEquals(VehicleEvidence.LINKED_VEHICLE, det.evidence)
        assertEquals(car, det.vehicleId)
        assertEquals(DetectionPhase.AWAY, tr.detector.phase)
    }

    @Test
    fun activityOnlyTripIsMarkedWeakEvidence() {
        val tr = Trace(ParkingDetector(knownVehicleIds = setOf(car)))
        tr.send(act(ActivityType.AUTOMOTIVE, t0))
        tr.send(loc(p.offset(-300.0, 0.0), t0 + 1.minutes, 10.0))
        tr.send(loc(p, t0 + 2.minutes, 0.0))
        tr.send(DetectionSignal.Tick(t0 + 6.minutes)) // fermo > 3 min, nessun BT
        tr.send(act(ActivityType.WALKING, t0 + 7.minutes))
        tr.send(loc(p.offset(0.0, 40.0), t0 + 8.minutes, 1.2))
        val det = tr.events.filterIsInstance<DetectionEvent.ParkingDetected>().single()
        assertEquals(VehicleEvidence.ACTIVITY_ONLY, det.evidence)
    }

    @Test
    fun unknownBluetoothDeviceIsIgnored() {
        val tr = Trace(ParkingDetector(knownVehicleIds = setOf(car)))
        tr.send(DetectionSignal.VehicleLink(true, VehicleLinkSource.BLUETOOTH, "CUFFIE", t0))
        assertEquals(DetectionPhase.IDLE, tr.detector.phase)
    }

    @Test
    fun cyclingCancelsMisclassifiedTrip() {
        val tr = Trace(ParkingDetector(knownVehicleIds = setOf(car)))
        tr.send(act(ActivityType.AUTOMOTIVE, t0))
        tr.send(act(ActivityType.CYCLING, t0 + 1.minutes))
        assertEquals(DetectionPhase.IDLE, tr.detector.phase)
    }

    @Test
    fun walkingPastTheCarDoesNotEndSession() {
        val tr = Trace(ParkingDetector(knownVehicleIds = setOf(car)))
        tr.detector.restoreAway(Fixtures.fix(p, 5.0, t0), car)
        tr.send(loc(p.offset(15.0, 0.0), t0 + 30.minutes, 1.3))
        assertEquals(DetectionPhase.RETURN_SUSPECTED, tr.detector.phase)
        tr.send(loc(p.offset(80.0, 0.0), t0 + 31.minutes, 1.3))
        assertEquals(DetectionPhase.AWAY, tr.detector.phase)
        assertTrue(tr.events.none { it is DetectionEvent.ReturnDetected })
        assertTrue(tr.events.any { it is DetectionEvent.ReturnDismissed })
    }

    @Test
    fun returnConfirmedByVehicleReconnection() {
        val tr = Trace(ParkingDetector(knownVehicleIds = setOf(car)))
        tr.detector.restoreAway(Fixtures.fix(p, 5.0, t0), car)
        tr.send(loc(p.offset(5.0, 0.0), t0 + 75.minutes, 1.0))
        tr.send(link(true, t0 + 76.minutes))
        val r = tr.events.filterIsInstance<DetectionEvent.ReturnDetected>().single()
        assertEquals(ReturnReason.VEHICLE_RECONNECTED, r.reason)
        assertEquals(DetectionPhase.DRIVING, tr.detector.phase)
    }

    @Test
    fun returnByProlongedPresence() {
        val tr = Trace(ParkingDetector(knownVehicleIds = setOf(car)))
        tr.detector.restoreAway(Fixtures.fix(p, 5.0, t0), car)
        tr.send(loc(p.offset(5.0, 0.0), t0 + 60.minutes, 0.5))
        tr.send(DetectionSignal.Tick(t0 + 66.minutes))
        assertIs<DetectionEvent.ReturnDetected>(tr.events.last())
    }
}
