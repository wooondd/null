package it.smartparking.core

import it.smartparking.core.Fixtures.offset
import it.smartparking.core.detection.VehicleEvidence
import it.smartparking.core.operator.BillingMode
import it.smartparking.core.operator.OperatorCapabilities
import it.smartparking.core.operator.OperatorResult
import it.smartparking.core.operator.OperatorSessionStatus
import it.smartparking.core.safety.SessionSupervisor
import it.smartparking.core.safety.UnattendedPolicy
import it.smartparking.core.session.AutoStopReason
import it.smartparking.core.session.ConfirmationReason
import it.smartparking.core.session.DiscardReason
import it.smartparking.core.session.NotificationKind
import it.smartparking.core.session.ParkingSession
import it.smartparking.core.session.SessionCommand
import it.smartparking.core.session.SessionEvent
import it.smartparking.core.session.SessionId
import it.smartparking.core.session.SessionMachine
import it.smartparking.core.session.SessionState
import it.smartparking.core.session.StartPolicy
import it.smartparking.core.session.StartPolicyConfig
import it.smartparking.core.session.Transition
import it.smartparking.core.zone.ZoneDataSource
import it.smartparking.core.zone.ZoneMatcher
import kotlinx.datetime.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class SessionMachineTest {
    private val t0 = Fixtures.at(2026, 12, 9, 10, 30)
    private val openEnded = OperatorCapabilities(BillingMode.OPEN_ENDED, true, true, true)
    private val fixed = OperatorCapabilities(BillingMode.FIXED_DURATION, supportsExtension = true, supportsEarlyStopRefund = false, supportsStatusQuery = true)
    private val autoCfg = StartPolicyConfig(autoStartEnabled = true, paymentMandateValid = true)

    private fun newSession(evidence: VehicleEvidence = VehicleEvidence.LINKED_VEHICLE, parkedAt: Instant = t0) = ParkingSession(
        id = SessionId.random(), vehicleId = "VEH-1", plate = "AB123CD",
        parkFix = Fixtures.fix(Fixtures.center, 6.0, parkedAt), parkedAt = parkedAt, evidence = evidence,
    )

    private fun ParkingSession.on(e: SessionEvent): Transition = SessionMachine.reduce(this, e)
    private fun Transition.applied() = assertIs<Transition.Applied>(this)
    private fun Transition.notifications() = (this as? Transition.Applied)?.commands
        ?.filterIsInstance<SessionCommand.Notify>()?.map { it.notification.kind }.orEmpty()

    private fun active(): ParkingSession {
        val s = newSession().on(SessionEvent.AutoStartDecided("Z1", "SIMULATED", t0)).resulting
        return s.on(SessionEvent.OperatorStartResult(OperatorResult.Confirmed("OP-1", null), t0)).resulting
    }

    // ------------------------------------------------------------------ invarianti

    @Test
    fun sessionIdsAreUnique() {
        val ids = List(1000) { SessionId.random() }.toSet()
        assertEquals(1000, ids.size)
    }

    @Test
    fun activeOnlyAfterOperatorConfirmation() {
        val starting = newSession().on(SessionEvent.AutoStartDecided("Z1", "SIMULATED", t0)).applied()
        assertEquals(SessionState.STARTING, starting.session.state)
        assertFalse(starting.session.state.isOperatorConfirmedActive)
        assertTrue(starting.commands.any { it is SessionCommand.OperatorStart })
        assertTrue(NotificationKind.SESSION_ACTIVE !in starting.notifications())

        val active = starting.session.on(SessionEvent.OperatorStartResult(OperatorResult.Confirmed("OP-1", null), t0)).applied()
        assertEquals(SessionState.ACTIVE, active.session.state)
        assertTrue(NotificationKind.SESSION_ACTIVE in active.notifications())
    }

    @Test
    fun noEventOtherThanOperatorConfirmationLeadsToActive() {
        val nonOperatorEvents = listOf(
            SessionEvent.UserConfirmedStart("Z1", "SIMULATED", t0), SessionEvent.PaidWindowStarted(t0),
            SessionEvent.UserExtended(t0), SessionEvent.ReturnDetected(t0), SessionEvent.ExtensionDue(t0),
            SessionEvent.UserRetryStart(t0), SessionEvent.OperatorStartResult(OperatorResult.Unknown("x"), t0),
            SessionEvent.OperatorStartResult(OperatorResult.Rejected("X", "no"), t0),
        )
        val fromStates = listOf(SessionState.DETECTED, SessionState.AWAITING_USER_CONFIRMATION, SessionState.SCHEDULED,
            SessionState.STARTING, SessionState.START_UNCERTAIN, SessionState.START_FAILED)
        for (st in fromStates) for (e in nonOperatorEvents) {
            val s = newSession().copy(state = st, zoneId = "Z1", startAt = t0)
            val r = s.on(e).resulting
            assertFalse(r.state.isOperatorConfirmedActive, "$st + ${e::class.simpleName} → ${r.state}")
        }
    }

    @Test
    fun timeoutIsUncertainNotActiveAndUserIsWarned() {
        val starting = newSession().on(SessionEvent.AutoStartDecided("Z1", "SIMULATED", t0)).resulting
        val t = starting.on(SessionEvent.OperatorStartResult(OperatorResult.Unknown("timeout"), t0)).applied()
        assertEquals(SessionState.START_UNCERTAIN, t.session.state)
        assertTrue(t.commands.contains(SessionCommand.Reconcile))
        assertTrue(NotificationKind.START_UNCERTAIN in t.notifications())

        // Riconciliazione: il gestore aveva in realtà avviato la sosta
        val rec = t.session.on(SessionEvent.Reconciled(OperatorSessionStatus("OP-9", true, null, null), t0)).resulting
        assertEquals(SessionState.ACTIVE, rec.state)
        assertEquals("OP-9", rec.operatorSessionRef)
    }

    @Test
    fun uncertainStartReconciledAsMissingFallsBackToManual() {
        val s = newSession().copy(state = SessionState.START_UNCERTAIN, zoneId = "Z1", startAt = t0)
        val t = s.on(SessionEvent.Reconciled(null, t0)).applied()
        assertEquals(SessionState.START_FAILED, t.session.state)
        assertTrue(NotificationKind.START_FAILED in t.notifications())
    }

    @Test
    fun idempotencyKeysStableOnRetryAfterUnknownAndNewAfterRejection() {
        val starting = newSession().on(SessionEvent.AutoStartDecided("Z1", "SIMULATED", t0)).applied()
        val k1 = (starting.commands.first { it is SessionCommand.OperatorStart } as SessionCommand.OperatorStart).idempotencyKey
        val failed = starting.session.on(SessionEvent.OperatorStartResult(OperatorResult.Rejected("PAY", "carta rifiutata"), t0)).resulting
        val retry = failed.on(SessionEvent.UserRetryStart(t0 + 1.minutes)).applied()
        val k2 = (retry.commands.first { it is SessionCommand.OperatorStart } as SessionCommand.OperatorStart).idempotencyKey
        assertNotEquals(k1, k2)
        assertTrue(k1.startsWith(starting.session.id.value))
    }

    @Test
    fun duplicateOperatorResponsesAreIgnored() {
        val a = active()
        val dup = a.on(SessionEvent.OperatorStartResult(OperatorResult.Confirmed("OP-2", null), t0))
        assertIs<Transition.Ignored>(dup)
        assertEquals("OP-1", dup.resulting.operatorSessionRef)
    }

    // ------------------------------------------------------------------ rientro e fine

    @Test
    fun returnPromptsButDoesNotStop() {
        val t = active().on(SessionEvent.ReturnDetected(t0 + 75.minutes)).applied()
        assertEquals(SessionState.END_PROMPTED, t.session.state)
        assertTrue(t.commands.none { it is SessionCommand.OperatorStop })
        assertTrue(NotificationKind.END_PROMPT in t.notifications())
    }

    @Test
    fun confirmEndStopsAndCapturesFinalAmount() {
        val prompted = active().on(SessionEvent.ReturnDetected(t0 + 75.minutes)).resulting
        val stopping = prompted.on(SessionEvent.UserConfirmedEnd(t0 + 76.minutes)).applied()
        assertEquals(SessionState.STOPPING, stopping.session.state)
        val stopped = stopping.session.on(SessionEvent.OperatorStopResult(OperatorResult.Confirmed("OP-1", null, 150), t0)).applied()
        assertEquals(SessionState.STOPPED, stopped.session.state)
        assertEquals(SessionCommand.CapturePayment("${stopped.session.id.value}:capture", 150), stopped.commands.single())
        val settled = stopped.session.on(SessionEvent.PaymentSettled(150, t0)).resulting
        assertEquals(SessionState.SETTLED, settled.state)
    }

    @Test
    fun extendKeepsSessionActive() {
        val prompted = active().on(SessionEvent.ReturnDetected(t0 + 75.minutes)).resulting
        assertEquals(SessionState.ACTIVE, prompted.on(SessionEvent.UserExtended(t0 + 76.minutes)).resulting.state)
    }

    @Test
    fun uncertainStopIsReconciledAndRetried() {
        val stopping = active().on(SessionEvent.UserConfirmedEnd(t0 + 60.minutes)).resulting
        val unc = stopping.on(SessionEvent.OperatorStopResult(OperatorResult.Unknown("rete"), t0)).resulting
        assertEquals(SessionState.STOP_UNCERTAIN, unc.state)
        val retry = unc.on(SessionEvent.Reconciled(OperatorSessionStatus("OP-1", true, null, null), t0)).applied()
        assertEquals(SessionState.STOPPING, retry.session.state)
        assertEquals("${unc.id.value}:stop:2", (retry.commands.single() as SessionCommand.OperatorStop).idempotencyKey)
    }

    // ------------------------------------------------------------------ politica di avvio

    private fun decide(s: ParkingSession, cfg: StartPolicyConfig = autoCfg, source: ZoneDataSource = ZoneDataSource.OPERATOR_VERIFIED, now: Instant = s.parkedAt + 3.minutes): SessionEvent {
        val matcher = ZoneMatcher(listOf(Fixtures.zone(source = source)))
        return StartPolicy.decide(s, matcher.match(s.parkFix), { openEnded }, cfg, now)
    }

    @Test
    fun autoStartOnlyWhenAllConditionsHold() {
        assertIs<SessionEvent.AutoStartDecided>(decide(newSession()))
        assertEquals(ConfirmationReason.VEHICLE_NOT_CONFIRMED,
            assertIs<SessionEvent.ConfirmationNeeded>(decide(newSession(VehicleEvidence.ACTIVITY_ONLY))).reason)
        assertEquals(ConfirmationReason.ZONE_NOT_OPERATOR_VERIFIED,
            assertIs<SessionEvent.ConfirmationNeeded>(decide(newSession(), source = ZoneDataSource.COMMUNITY)).reason)
        assertEquals(ConfirmationReason.AUTO_START_DISABLED,
            assertIs<SessionEvent.ConfirmationNeeded>(decide(newSession(), autoCfg.copy(autoStartEnabled = false))).reason)
        assertEquals(ConfirmationReason.DETECTION_DELAYED,
            assertIs<SessionEvent.ConfirmationNeeded>(decide(newSession(), now = t0 + 20.minutes)).reason)
        assertEquals(DiscardReason.NO_PAYMENT_MANDATE,
            assertIs<SessionEvent.Discarded>(decide(newSession(), autoCfg.copy(paymentMandateValid = false))).reason)
    }

    @Test
    fun outsideZoneIsDiscarded() {
        val s = newSession().copy(parkFix = Fixtures.fix(Fixtures.center.offset(0.0, 300.0), 5.0, t0))
        assertEquals(DiscardReason.OUTSIDE_PAID_ZONE, assertIs<SessionEvent.Discarded>(decide(s)).reason)
    }

    @Test
    fun parkingDuringFreeHoursIsScheduled() {
        val evening = Fixtures.at(2026, 12, 11, 21) // venerdì 21:00
        val ev = decide(newSession(parkedAt = evening))
        assertEquals(Fixtures.at(2026, 12, 12, 8), assertIs<SessionEvent.StartScheduled>(ev).startAt)
    }

    // ------------------------------------------------------------------ supervisione e tetti

    @Test
    fun unattendedSessionIsCappedAndReminded() {
        val sup = SessionSupervisor(UnattendedPolicy(maxDuration = 3.hours, maxSpendCents = 1_000))
        val zone = Fixtures.zone()
        val prompted = active().copy(startAt = t0).on(SessionEvent.ReturnDetected(t0 + 60.minutes)).resulting

        assertEquals(null, sup.evaluate(prompted, zone, openEnded, t0 + 65.minutes))
        assertIs<SessionEvent.ReminderDue>(sup.evaluate(prompted, zone, openEnded, t0 + 71.minutes))
        val stop = assertIs<SessionEvent.AutoStop>(sup.evaluate(prompted, zone, openEnded, t0 + 3.hours))
        assertEquals(AutoStopReason.MAX_DURATION_REACHED, stop.reason)
    }

    @Test
    fun zoneMaxStayTightensCap() {
        val sup = SessionSupervisor(UnattendedPolicy())
        val zone = Fixtures.zone(maxStayMinutes = 120)
        val s = active().copy(startAt = t0)
        assertEquals(AutoStopReason.MAX_DURATION_REACHED,
            assertIs<SessionEvent.AutoStop>(sup.evaluate(s, zone, openEnded, t0 + 2.hours)).reason)
    }

    @Test
    fun stopsAtEndOfPaidHours() {
        val sup = SessionSupervisor(UnattendedPolicy(maxDuration = 12.hours))
        val s = active().copy(startAt = Fixtures.at(2026, 12, 9, 18))
        assertEquals(AutoStopReason.PAID_WINDOW_ENDED,
            assertIs<SessionEvent.AutoStop>(sup.evaluate(s, Fixtures.zone(), openEnded, Fixtures.at(2026, 12, 9, 20))).reason)
    }

    @Test
    fun fixedDurationIsExtendedBeforeExpiryWithinSpendCap() {
        val zone = Fixtures.zone()
        val s = active().copy(startAt = t0, paidUntil = t0 + 30.minutes)
        val sup = SessionSupervisor(UnattendedPolicy())
        assertEquals(null, sup.evaluate(s, zone, fixed, t0 + 20.minutes))
        assertIs<SessionEvent.ExtensionDue>(sup.evaluate(s, zone, fixed, t0 + 26.minutes))

        // Con tetto di € 0,70 il rinnovo (totale € 1,20) non è consentito → stop di sicurezza
        val tight = SessionSupervisor(UnattendedPolicy(maxSpendCents = 70))
        assertEquals(AutoStopReason.MAX_SPEND_REACHED,
            assertIs<SessionEvent.AutoStop>(tight.evaluate(s, zone, fixed, t0 + 26.minutes)).reason)
    }

    @Test
    fun failedExtensionWarnsUserUrgently() {
        val s = active().copy(paidUntil = t0 + 30.minutes)
        val ext = s.on(SessionEvent.ExtensionDue(t0 + 26.minutes)).resulting
        val t = ext.on(SessionEvent.OperatorExtendResult(OperatorResult.Rejected("LIMIT", "durata massima"), t0)).applied()
        assertEquals(SessionState.ACTIVE_EXTENSION_FAILED, t.session.state)
        assertTrue(t.session.state.isAnomaly)
        assertTrue(NotificationKind.EXTENSION_FAILED in t.notifications())
    }
}
