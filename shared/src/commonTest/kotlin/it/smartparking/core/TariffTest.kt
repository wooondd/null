package it.smartparking.core

import it.smartparking.core.tariff.TariffCalculator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes

class TariffTest {
    private val calc = TariffCalculator(Fixtures.zone())

    @Test
    fun firstFractionOf30Minutes() {
        // Mercoledì 9 dicembre 2026, 10:30 → 30 min a 1,20 €/h = 0,60 €
        val q = calc.quoteFor(Fixtures.at(2026, 12, 9, 10, 30), 30.minutes)
        assertEquals(30, q.paidMinutes)
        assertEquals(60, q.amountCents)
    }

    @Test
    fun exampleFromSpec_1h15m() {
        val q = calc.quote(Fixtures.at(2026, 12, 9, 10, 30), Fixtures.at(2026, 12, 9, 11, 45))
        assertEquals(75, q.paidMinutes)
        assertEquals(150, q.amountCents) // € 1,50
    }

    @Test
    fun onlyPaidHoursAreCharged() {
        // 19:00 → 21:00: solo un'ora a pagamento
        val q = calc.quote(Fixtures.at(2026, 12, 9, 19), Fixtures.at(2026, 12, 9, 21))
        assertEquals(60, q.paidMinutes)
        assertEquals(120, q.amountCents)
    }

    @Test
    fun sundayAndHolidaysAreFree() {
        assertEquals(0, calc.quote(Fixtures.at(2026, 12, 13, 10), Fixtures.at(2026, 12, 13, 12)).amountCents) // domenica
        assertEquals(0, calc.quote(Fixtures.at(2026, 12, 8, 10), Fixtures.at(2026, 12, 8, 12)).amountCents) // Immacolata (martedì)
    }

    @Test
    fun differentiatedSaturdayRate() {
        val q = calc.quote(Fixtures.at(2026, 12, 12, 13), Fixtures.at(2026, 12, 12, 15))
        assertEquals(60, q.paidMinutes)
        assertEquals(100, q.amountCents)
    }

    @Test
    fun billingStepAndMinimumCharge() {
        val zone = Fixtures.zone(tariff = Fixtures.tariff.copy(billingStepMinutes = 15, minimumChargeCents = 50))
        val c = TariffCalculator(zone)
        val q = c.quoteFor(Fixtures.at(2026, 12, 9, 10), 16.minutes)
        assertEquals(30, q.billedMinutes)
        assertEquals(60, q.amountCents)
        assertEquals(50, c.quoteFor(Fixtures.at(2026, 12, 9, 10), 5.minutes).amountCents)
    }

    @Test
    fun paidWindowBoundaries() {
        assertEquals(Fixtures.at(2026, 12, 9, 20), calc.paidWindowEnd(Fixtures.at(2026, 12, 9, 18)))
        // Parcheggio venerdì sera 21:00 → prossimo pagamento sabato 8:00
        assertEquals(Fixtures.at(2026, 12, 12, 8), calc.nextPaidStart(Fixtures.at(2026, 12, 11, 21)))
        assertFalse(calc.isPaidAt(Fixtures.at(2026, 12, 9, 7, 59)))
        assertNull(TariffCalculator(Fixtures.zone(tariff = Fixtures.tariff.copy(bands = emptyList())))
            .nextPaidStart(Fixtures.at(2026, 12, 9, 10)))
    }
}
