package it.smartparking.core

import it.smartparking.core.operator.OperatorResult
import it.smartparking.core.operator.SimulatedParkingOperator
import it.smartparking.core.operator.StartRequest
import it.smartparking.core.operator.StopRequest
import it.smartparking.core.tariff.TariffCalculator
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class SimulatedOperatorTest {
    private val t0 = Fixtures.at(2026, 12, 9, 10, 30)
    private val calc = TariffCalculator(Fixtures.zone())
    private fun op() = SimulatedParkingOperator(pricing = { _, a, b -> calc.quote(a, b).amountCents })

    @Test
    fun alwaysDeclaresSimulation() {
        assertTrue(op().isSimulation)
    }

    @Test
    fun retriedStartWithSameKeyCreatesNoDuplicate() = runTest {
        val o = op()
        val req = StartRequest("S1:start:1", "S1", "Z1", "AB123CD", t0, null)
        val a = o.start(req)
        val b = o.start(req)
        assertEquals(a, b)
        assertEquals(1, o.createdSessions)
    }

    @Test
    fun lostResponseIsRecoverableByReconciliation() = runTest {
        val o = op()
        o.nextLostResponse = true
        val r = o.start(StartRequest("S2:start:1", "S2", "Z1", "AB123CD", t0, null))
        assertIs<OperatorResult.Unknown>(r)
        // Il gestore ha però creato la sosta: la riconciliazione la trova
        assertTrue(o.findSession("S2")!!.active)
        assertEquals(1, o.createdSessions)
    }

    @Test
    fun stopIsIdempotentAndPricedOnce() = runTest {
        val o = op()
        val ref = (o.start(StartRequest("S3:start:1", "S3", "Z1", "AB123CD", t0, null)) as OperatorResult.Confirmed).operatorSessionRef
        val s1 = o.stop(StopRequest("S3:stop:1", "S3", ref, t0 + 75.minutes))
        val s2 = o.stop(StopRequest("S3:stop:2", "S3", ref, t0 + 120.minutes))
        assertEquals(150L, (s1 as OperatorResult.Confirmed).finalAmountCents)
        assertEquals(150L, (s2 as OperatorResult.Confirmed).finalAmountCents, "Un secondo stop non cambia l'importo")
    }

    @Test
    fun stateSurvivesProcessRestart() = runTest {
        var saved: String? = null
        val a = SimulatedParkingOperator(pricing = { _, x, y -> ((y - x).inWholeMinutes * 2) }).apply { onStateChanged = { saved = it } }
        val t0 = Fixtures.at(2026, 12, 9, 10, 0)
        val started = a.start(StartRequest("k1", "s1", "Z1", "AB123CD", t0, null)) as OperatorResult.Confirmed

        // "Riavvio": nuova istanza ripristinata dallo stato salvato.
        val b = SimulatedParkingOperator(pricing = { _, x, y -> ((y - x).inWholeMinutes * 2) }).apply { restore(saved!!) }
        assertEquals(started, b.start(StartRequest("k1", "s1", "Z1", "AB123CD", t0, null)))
        assertEquals(1, b.createdSessions)
        val stop = b.stop(StopRequest("k2", "s1", started.operatorSessionRef, t0 + 30.minutes))
        assertEquals(60L, (stop as OperatorResult.Confirmed).finalAmountCents)
        // Un nuovo avvio dopo il ripristino non riusa riferimenti già assegnati.
        val other = b.start(StartRequest("k3", "s2", "Z1", "AB123CD", t0, null)) as OperatorResult.Confirmed
        assertTrue(other.operatorSessionRef != started.operatorSessionRef)
    }
}
