package it.smartparking.core

import it.smartparking.core.detection.VehicleEvidence
import it.smartparking.core.operator.OperatorCapabilities
import it.smartparking.core.operator.BillingMode
import it.smartparking.core.operator.OperatorResult
import it.smartparking.core.operator.ParkingOperatorGateway
import it.smartparking.core.operator.SimulatedParkingOperator
import it.smartparking.core.payment.PaymentResult
import it.smartparking.core.payment.SimulatedPaymentProcessor
import it.smartparking.core.persistence.JvmDatabase
import it.smartparking.core.persistence.OpenSessionExistsException
import it.smartparking.core.persistence.SessionStore
import it.smartparking.core.runtime.CommandExecutor
import it.smartparking.core.runtime.DefaultCommandExecutor
import it.smartparking.core.runtime.ExecutionOutcome
import it.smartparking.core.runtime.Notifier
import it.smartparking.core.runtime.SessionRuntime
import it.smartparking.core.safety.SessionSupervisor
import it.smartparking.core.safety.UnattendedPolicy
import it.smartparking.core.session.NotificationKind
import it.smartparking.core.session.ParkingSession
import it.smartparking.core.session.SessionCommand
import it.smartparking.core.session.SessionEvent
import it.smartparking.core.session.SessionId
import it.smartparking.core.session.SessionState
import it.smartparking.core.session.UserNotification
import it.smartparking.core.tariff.TariffCalculator
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SessionRuntimeTest {
    private val t0 = Fixtures.at(2026, 12, 9, 10, 30)

    private class MutableClock(var now: Instant) : Clock {
        override fun now() = now
        fun advance(d: Duration) { now += d }
    }

    private class RecordingNotifier : Notifier {
        val shown = mutableListOf<Pair<String, UserNotification>>()
        override suspend fun show(notification: UserNotification, id: String) { shown += id to notification }
        val kinds get() = shown.map { it.second.kind }
    }

    /** Gestore che simula l'assenza di rete: ogni chiamata lancia un'eccezione. */
    private class FlakyGateway(val inner: SimulatedParkingOperator) : ParkingOperatorGateway by inner {
        var offline = false
        private fun check() { if (offline) throw IllegalStateException("rete assente") }
        override suspend fun start(request: it.smartparking.core.operator.StartRequest) = run { check(); inner.start(request) }
        override suspend fun stop(request: it.smartparking.core.operator.StopRequest) = run { check(); inner.stop(request) }
        override suspend fun findSession(sessionId: String) = run { check(); inner.findSession(sessionId) }
    }

    private val dbFile = File.createTempFile("smartparking", ".db").also { it.delete() }
    private val calc = TariffCalculator(Fixtures.zone())
    private val operator = SimulatedParkingOperator(pricing = { _, a, b -> calc.quote(a, b).amountCents })
    private val gateway = FlakyGateway(operator)
    private val payments = SimulatedPaymentProcessor()
    private val notifier = RecordingNotifier()
    private val clock = MutableClock(t0)

    @AfterTest
    fun cleanup() { dbFile.delete() }

    private fun store() = SessionStore(JvmDatabase.open(dbFile.absolutePath))

    private fun executor() = DefaultCommandExecutor({ if (it == "SIMULATED") gateway else null }, payments, notifier, clock)

    /** Una nuova istanza equivale a un riavvio del processo: si riparte solo da ciò che è su disco. */
    private fun runtime(exec: CommandExecutor = executor()) = SessionRuntime(store(), exec, clock)

    private fun newSession(vehicle: String = "VEH-1") = ParkingSession(
        id = SessionId.random(), vehicleId = vehicle, plate = "AB123CD",
        parkFix = Fixtures.fix(Fixtures.center, 6.0, t0), parkedAt = t0, evidence = VehicleEvidence.LINKED_VEHICLE,
    )

    @Test
    fun fullLifecycleSurvivesRestartsAndChargesOnce() = runTest {
        val s = newSession()
        runtime().apply {
            create(s)
            dispatch(s.id, SessionEvent.AutoStartDecided("Z1", "SIMULATED", t0))
            processDue()
        }
        // riavvio
        val rt = runtime()
        assertEquals(SessionState.ACTIVE, rt.session(s.id)!!.state)
        assertTrue(NotificationKind.SESSION_ACTIVE in notifier.kinds)

        clock.advance(75.minutes)
        rt.dispatch(s.id, SessionEvent.ReturnDetected(clock.now()))
        rt.dispatch(s.id, SessionEvent.UserConfirmedEnd(clock.now()))
        rt.processDue()

        val done = runtime().session(s.id)!!
        assertEquals(SessionState.SETTLED, done.state)
        assertEquals(150, done.settledAmountCents) // 1 h 15 min a 1,20 €/h
        assertEquals(1, payments.captureCount)
        assertEquals(1, operator.createdSessions)
        assertTrue(rt.openSessions().isEmpty())

        val journal = store().events(s.id).map { it.event::class.simpleName }
        assertEquals(
            listOf("AutoStartDecided", "OperatorStartResult", "ReturnDetected", "UserConfirmedEnd", "OperatorStopResult", "PaymentSettled"),
            journal,
        )
    }

    @Test
    fun crashAfterOperatorCallReexecutesWithSameKeyWithoutDuplicates() = runTest {
        val s = newSession()
        // Esecutore che esegue davvero la chiamata al gestore e poi "muore" prima di salvarne l'esito.
        val crashing = object : CommandExecutor {
            val real = executor()
            override suspend fun execute(session: ParkingSession, command: SessionCommand, dedupKey: String): ExecutionOutcome {
                real.execute(session, command, dedupKey)
                throw IllegalStateException("processo terminato dal sistema operativo")
            }
        }
        val rt1 = runtime(crashing)
        rt1.create(s)
        rt1.dispatch(s.id, SessionEvent.AutoStartDecided("Z1", "SIMULATED", t0))
        runCatching { rt1.processDue() }
        assertEquals(1, operator.createdSessions, "Il gestore ha avviato la sosta")
        assertEquals(SessionState.STARTING, runtime().session(s.id)!!.state, "Non ancora confermata localmente: mai mostrata come attiva")

        // Riavvio: il comando è ancora in coda e viene rieseguito con la stessa chiave.
        val rt2 = runtime()
        rt2.recover()
        rt2.processDue()
        assertEquals(SessionState.ACTIVE, rt2.session(s.id)!!.state)
        assertEquals(1, operator.createdSessions, "Nessuna sosta duplicata presso il gestore")
    }

    @Test
    fun offlineStartIsUncertainUserIsWarnedAndReconciledWhenBackOnline() = runTest {
        val s = newSession()
        val rt = runtime()
        rt.create(s)
        gateway.offline = true
        rt.dispatch(s.id, SessionEvent.AutoStartDecided("Z1", "SIMULATED", t0))
        rt.processDue()

        assertEquals(SessionState.START_UNCERTAIN, rt.session(s.id)!!.state)
        assertTrue(NotificationKind.START_UNCERTAIN in notifier.kinds, "La notifica non deve essere bloccata dalla rete")
        assertTrue(NotificationKind.SESSION_ACTIVE !in notifier.kinds)

        // Ancora offline: la riconciliazione viene rimandata (backoff), lo stato non cambia.
        clock.advance(10.seconds)
        rt.processDue()
        assertEquals(SessionState.START_UNCERTAIN, rt.session(s.id)!!.state)

        // Rete tornata: la sosta non era mai arrivata al gestore → fallita, l'utente deve avviarla a mano.
        gateway.offline = false
        clock.advance(1.minutes)
        rt.processDue()
        assertEquals(SessionState.START_FAILED, rt.session(s.id)!!.state)
        assertTrue(NotificationKind.START_FAILED in notifier.kinds)

        rt.dispatch(s.id, SessionEvent.UserRetryStart(clock.now()))
        rt.processDue()
        assertEquals(SessionState.ACTIVE, rt.session(s.id)!!.state)
    }

    @Test
    fun lostResponseIsResolvedAsActiveByReconciliation() = runTest {
        val s = newSession()
        val rt = runtime()
        rt.create(s)
        operator.nextLostResponse = true
        rt.dispatch(s.id, SessionEvent.AutoStartDecided("Z1", "SIMULATED", t0))
        rt.processDue()
        assertEquals(SessionState.ACTIVE, rt.session(s.id)!!.state)
        assertEquals(listOf(NotificationKind.START_UNCERTAIN, NotificationKind.SESSION_ACTIVE), notifier.kinds)
        assertEquals(1, operator.createdSessions)
    }

    @Test
    fun recoveryReconcilesSessionStuckInStopping() = runTest {
        val s = newSession()
        val rt = runtime()
        rt.create(s)
        rt.dispatch(s.id, SessionEvent.AutoStartDecided("Z1", "SIMULATED", t0))
        rt.processDue()
        clock.advance(60.minutes)
        gateway.offline = true
        rt.dispatch(s.id, SessionEvent.UserConfirmedEnd(clock.now()))
        rt.processDue()
        assertEquals(SessionState.STOP_UNCERTAIN, rt.session(s.id)!!.state)

        gateway.offline = false
        clock.advance(10.minutes)
        val rt2 = runtime()
        val report = rt2.recover()
        assertEquals(listOf(s.id), report.anomalies.map { it.id })
        assertEquals(0, report.reconciliationsQueued, "La riconciliazione era già in coda")
        rt2.processDue()
        val final = rt2.session(s.id)!!
        assertEquals(SessionState.SETTLED, final.state)
        assertEquals(120, final.settledAmountCents, "Si paga fino all'istante della richiesta di stop, non della riconnessione")
    }

    @Test
    fun onlyOneOpenSessionPerVehicle() = runTest {
        val rt = runtime()
        rt.create(newSession("VEH-1"))
        assertFailsWith<OpenSessionExistsException> { rt.create(newSession("VEH-1")) }
        rt.create(newSession("VEH-2"))
    }

    @Test
    fun paymentRetriedWithSameKeyAfterUnknownResult() = runTest {
        val s = newSession()
        val rt = runtime()
        rt.create(s)
        rt.dispatch(s.id, SessionEvent.AutoStartDecided("Z1", "SIMULATED", t0))
        rt.processDue()
        clock.advance(30.minutes)
        payments.nextResult = PaymentResult.Unknown("timeout PSP")
        rt.dispatch(s.id, SessionEvent.UserConfirmedEnd(clock.now()))
        rt.processDue()
        assertEquals(SessionState.STOPPED, rt.session(s.id)!!.state)
        clock.advance(1.minutes)
        rt.processDue()
        assertEquals(SessionState.SETTLED, rt.session(s.id)!!.state)
        assertEquals(1, payments.captureCount)
        assertEquals(60, payments.totalCapturedCents)
    }

    @Test
    fun tickAppliesSafetyPolicyToUnansweredSession() = runTest {
        val s = newSession()
        val rt = runtime()
        rt.create(s)
        rt.dispatch(s.id, SessionEvent.AutoStartDecided("Z1", "SIMULATED", t0))
        rt.processDue()
        rt.dispatch(s.id, SessionEvent.ReturnDetected(clock.now()))

        val supervisor = SessionSupervisor(UnattendedPolicy(maxSpendCents = 300))
        val caps = { _: String -> operator.capabilities }
        val zones = { _: String -> Fixtures.zone() }
        clock.advance(11.minutes)
        rt.tick(supervisor, zones, caps)
        assertTrue(NotificationKind.END_REMINDER in notifier.kinds)

        // Valutazione ogni 5 minuti, come farebbe il runtime: il tetto di 3,00 € non viene mai superato.
        repeat(40) { clock.advance(5.minutes); rt.tick(supervisor, zones, caps) }
        val final = rt.session(s.id)!!
        assertEquals(SessionState.SETTLED, final.state)
        assertTrue(final.settledAmountCents!! in 280..300, "addebitato ${final.settledAmountCents}")
        assertTrue(NotificationKind.AUTO_STOPPED in notifier.kinds)
    }

    @Test
    fun scheduledSessionStartsWhenPaidWindowOpens() = runTest {
        val evening = Fixtures.at(2026, 12, 11, 21)
        clock.now = evening
        val s = newSession().copy(parkedAt = evening)
        val rt = runtime()
        rt.create(s)
        rt.dispatch(s.id, SessionEvent.StartScheduled("Z1", "SIMULATED", Fixtures.at(2026, 12, 12, 8), evening))
        val sup = SessionSupervisor(UnattendedPolicy())
        val caps = { _: String -> OperatorCapabilities(BillingMode.OPEN_ENDED, true, true, true) }
        rt.tick(sup, { Fixtures.zone() }, caps)
        assertEquals(SessionState.SCHEDULED, rt.session(s.id)!!.state)
        clock.now = Fixtures.at(2026, 12, 12, 8)
        rt.tick(sup, { Fixtures.zone() }, caps)
        assertEquals(SessionState.ACTIVE, rt.session(s.id)!!.state)
    }

    @Test
    fun retentionPurgesOnlyClosedSessionsAndWipeDeletesEverything() = runTest {
        val closed = newSession("VEH-1")
        val open = newSession("VEH-2")
        val rt = runtime()
        rt.create(closed)
        rt.create(open)
        rt.dispatch(closed.id, SessionEvent.Discarded(it.smartparking.core.session.DiscardReason.OUTSIDE_PAID_ZONE, t0))

        val st = store()
        st.purgeTerminalBefore(t0 + 1.days)
        assertEquals(null, st.load(closed.id))
        assertEquals(SessionState.DETECTED, st.load(open.id)!!.first.state)

        st.wipe()
        assertTrue(st.recentSessions(10).isEmpty())
    }

    @Test
    fun duplicateOperatorResponseIsJournaledButIgnored() = runTest {
        val s = newSession()
        val rt = runtime()
        rt.create(s)
        rt.dispatch(s.id, SessionEvent.AutoStartDecided("Z1", "SIMULATED", t0))
        rt.processDue()
        rt.dispatch(s.id, SessionEvent.OperatorStartResult(OperatorResult.Confirmed("ALTRO", null), clock.now()))
        val events = store().events(s.id)
        assertEquals(false, events.last().applied)
        assertEquals("SIM-1", rt.session(s.id)!!.operatorSessionRef)
    }
}
