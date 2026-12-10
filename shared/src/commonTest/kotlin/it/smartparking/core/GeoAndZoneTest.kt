package it.smartparking.core

import it.smartparking.core.Fixtures.offset
import it.smartparking.core.geo.GeoMath
import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.zone.ItalianHolidays
import it.smartparking.core.zone.ZoneMatch
import it.smartparking.core.zone.ZoneMatcher
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class GeoAndZoneTest {
    private val t = Fixtures.at(2026, 12, 9, 10)

    @Test
    fun haversineDistanceIsAccurate() {
        // Un millesimo di grado di latitudine ≈ 111,2 m
        val d = GeoMath.distanceMeters(GeoPoint(41.9, 12.5), GeoPoint(41.901, 12.5))
        assertEquals(111.2, d, 0.5)
    }

    @Test
    fun polygonContainmentAndBoundaryDistance() {
        assertTrue(Fixtures.square.contains(Fixtures.center))
        assertFalse(Fixtures.square.contains(GeoPoint(41.9020, 12.5000)))
        // Il centro dista ~83 m dal bordo est/ovest (0,001° di longitudine a 41,9°N)
        assertEquals(82.8, Fixtures.square.distanceToBoundaryMeters(Fixtures.center), 1.0)
    }

    @Test
    fun certainOnlyWhenUncertaintyCircleIsInside() {
        val matcher = ZoneMatcher(listOf(Fixtures.zone()))
        assertIs<ZoneMatch.Certain>(matcher.match(Fixtures.fix(Fixtures.center, 10.0, t)))
    }

    @Test
    fun nearBoundaryIsAmbiguousNotInside() {
        val matcher = ZoneMatcher(listOf(Fixtures.zone()))
        // 8 m dentro al bordo est, accuratezza 10 m → cerchio (20 m) esce dalla zona
        val p = Fixtures.center.offset(0.0, 82.8 - 8)
        val m = matcher.match(Fixtures.fix(p, 10.0, t))
        assertIs<ZoneMatch.Ambiguous>(m)
        assertEquals(ZoneMatch.Ambiguous.Reason.NEAR_BOUNDARY, m.reason)
    }

    @Test
    fun proximityOutsideIsNeverCertain() {
        val matcher = ZoneMatcher(listOf(Fixtures.zone()))
        // 5 m fuori dalla zona: non deve MAI risultare dentro
        val p = Fixtures.center.offset(0.0, 82.8 + 5)
        assertIs<ZoneMatch.Ambiguous>(matcher.match(Fixtures.fix(p, 5.0, t)))
        // 100 m fuori con buona accuratezza: fuori
        val far = Fixtures.center.offset(0.0, 82.8 + 100)
        assertEquals(ZoneMatch.Outside, matcher.match(Fixtures.fix(far, 5.0, t)))
    }

    @Test
    fun lowAccuracyRequiresConfirmation() {
        val matcher = ZoneMatcher(listOf(Fixtures.zone()))
        val m = matcher.match(Fixtures.fix(Fixtures.center, 35.0, t))
        assertIs<ZoneMatch.Ambiguous>(m)
        assertEquals(ZoneMatch.Ambiguous.Reason.LOW_ACCURACY, m.reason)
    }

    @Test
    fun easterAndNationalHolidays() {
        assertEquals(LocalDate(2026, 4, 5), ItalianHolidays.easterSunday(2026))
        assertEquals(LocalDate(2027, 3, 28), ItalianHolidays.easterSunday(2027))
        assertEquals(LocalDate(2024, 3, 31), ItalianHolidays.easterSunday(2024))
        assertTrue(ItalianHolidays.isHoliday(LocalDate(2026, 4, 6))) // Pasquetta
        assertTrue(ItalianHolidays.isHoliday(LocalDate(2026, 12, 8)))
        assertTrue(ItalianHolidays.isHoliday(LocalDate(2026, 10, 4)))
        assertFalse(ItalianHolidays.isHoliday(LocalDate(2025, 10, 4)))
        assertFalse(ItalianHolidays.isHoliday(LocalDate(2026, 12, 9)))
        assertTrue(ItalianHolidays.isHoliday(LocalDate(2026, 6, 29), setOf(it.smartparking.core.zone.MonthDay(6, 29))))
    }
}
