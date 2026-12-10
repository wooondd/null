package it.smartparking.core

import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.geo.GeoPolygon
import it.smartparking.core.geo.LocationFix
import it.smartparking.core.zone.HolidayTreatment
import it.smartparking.core.zone.ParkingZone
import it.smartparking.core.zone.Tariff
import it.smartparking.core.zone.TariffBand
import it.smartparking.core.zone.ZoneDataSource
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/** Dati di test sintetici: NON rappresentano zone o tariffe reali. */
object Fixtures {
    val rome = TimeZone.of("Europe/Rome")

    fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0): Instant = LocalDateTime(y, mo, d, h, mi).toInstant(rome)

    /** Quadrato di ~222 m x ~175 m attorno a (41.9000, 12.5000). */
    val square = GeoPolygon(
        listOf(
            GeoPoint(41.8990, 12.4990),
            GeoPoint(41.8990, 12.5010),
            GeoPoint(41.9010, 12.5010),
            GeoPoint(41.9010, 12.4990),
        ),
    )
    val center = GeoPoint(41.9000, 12.5000)

    private val weekdays = setOf(
        DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY,
    )

    /** Lun–Ven 8–20 a 1,20 €/h; Sab 8–14 a 1,00 €/h; domenica e festivi gratis. */
    val tariff = Tariff(
        bands = listOf(
            TariffBand(weekdays, LocalTime(8, 0), LocalTime(20, 0), 120),
            TariffBand(setOf(DayOfWeek.SATURDAY), LocalTime(8, 0), LocalTime(14, 0), 100),
        ),
        holidayTreatment = HolidayTreatment.FREE,
    )

    fun zone(
        id: String = "Z1",
        polygon: GeoPolygon = square,
        source: ZoneDataSource = ZoneDataSource.OPERATOR_VERIFIED,
        tariff: Tariff = this.tariff,
        maxStayMinutes: Int? = null,
    ) = ParkingZone(
        id = id, name = "Zona test $id", operatorId = "SIMULATED", municipalityCode = "000000",
        polygon = polygon, tariff = tariff, maxStayMinutes = maxStayMinutes, source = source,
        dataVersion = "test-1", timeZone = rome,
    )

    fun fix(p: GeoPoint, acc: Double = 5.0, t: Instant, speed: Double? = null) = LocationFix(p, acc, t, speed)

    /** Sposta un punto di [north] e [east] metri. */
    fun GeoPoint.offset(north: Double, east: Double): GeoPoint {
        val dLat = north / 111_320.0
        val dLon = east / (111_320.0 * kotlin.math.cos(lat * kotlin.math.PI / 180))
        return GeoPoint(lat + dLat, lon + dLon)
    }
}
