package it.smartparking.core

import it.smartparking.core.geo.GeoMath
import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.geo.LocationFix
import it.smartparking.core.osm.GeoBox
import it.smartparking.core.osm.OsmParkingImporter
import it.smartparking.core.zone.StallGeometry
import it.smartparking.core.zone.StallOrientation
import it.smartparking.core.zone.StreetLayout
import it.smartparking.core.zone.StreetSide
import it.smartparking.core.zone.StreetSideDto
import it.smartparking.core.zone.ZoneDataSource
import kotlin.math.abs
import kotlin.math.sqrt
import it.smartparking.core.zone.ZoneMatch
import it.smartparking.core.zone.ZoneMatcher
import it.smartparking.core.zone.ZonePack
import it.smartparking.core.zone.VehicleType
import kotlinx.datetime.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Dati reali OpenStreetMap (estratti Overpass del dicembre 2026) di Roma e Firenze centro. */
class OsmParkingImporterTest {
    private fun fixture(name: String) = javaClass.getResource("/osm/$name.json")!!.readText()
    private val romaBox = GeoBox(41.890, 12.465, 41.910, 12.495)
    private val firenzeBox = GeoBox(43.765, 11.245, 43.778, 11.265)

    @Test fun romaImportsStreetsAndSurfaceLotsButNotGarages() {
        val pack = OsmParkingImporter.toPack(fixture("roma"), "OSM-test", romaBox, "osm-2026-12-20")
        // Il pacchetto prodotto deve rileggersi come un pacchetto qualsiasi.
        val reparsed = ZonePack.parse(ZonePack.encode(pack))
        val zones = reparsed.toDomain()
        assertEquals("Roma", pack.municipalityName)
        assertEquals(OsmParkingImporter.ATTRIBUTION, pack.attribution)
        assertTrue(zones.size >= 15, "zone: ${zones.size}")
        assertTrue(zones.all { it.source == ZoneDataSource.COMMUNITY && it.tariffNote != null })
        // Garage interrato privato (con tariffa 2,70 €/h in OSM): non sono strisce blu, escluso.
        assertTrue(zones.none { it.name.contains("Villa Borghese") })
        // Strade con sosta a pagamento: corridoio attorno alla via.
        val street = zones.first { it.name == "Lungotevere degli Altoviti" }
        assertTrue(street.polygon.outer.size >= 4)
        assertEquals(3, zones.count { it.polygon.outer.size >= 4 && it.name in setOf("Lungotevere degli Altoviti", "Via di San Teodoro", "Foro Romano") })
        // Altrove: tariffa indicativa di Roma (1,20 €/h), dichiarata come tale.
        val indicative = reparsed.zones.first { it.tariffNote!!.startsWith("Tariffa indicativa per Roma") }
        assertEquals(120L, indicative.bands.first().centsPerHour)
    }

    @Test fun firenzeSkipsUndergroundAndUsesDeclaredEstimate() {
        val pack = OsmParkingImporter.toPack(fixture("firenze"), "OSM-test", firenzeBox, "v")
        assertEquals(5, pack.zones.size) // 7 parcheggi, 2 interrati esclusi
        assertTrue(pack.zones.all { it.tariffNote!!.startsWith("Tariffa stimata (demo)") })
        assertEquals("Area OpenStreetMap", pack.municipalityName)
    }

    @Test fun corridorContainsTheStreetAndNotFarPoints() {
        val a = GeoPoint(41.90, 12.48); val b = GeoPoint(41.90, 12.482); val c = GeoPoint(41.9015, 12.4835)
        val ring = OsmParkingImporter.corridor(listOf(a, b, c), 12.0)
        val zone = ZonePack.parse(
            """{"packId":"t","dataVersion":"v","municipalityCode":"0","municipalityName":"t","zones":[{"id":"z","name":"Via","operatorId":"SIMULATED",
               "outer":${ring.map { listOf(it.lat, it.lon) }},"bands":[{"days":[1],"from":"08:00","to":"20:00","centsPerHour":100}],"source":"COMMUNITY"}]}""",
        ).toDomain().single()
        val mid = GeoPoint(41.90, 12.481)
        assertTrue(zone.polygon.contains(mid))
        assertTrue(zone.polygon.contains(GeoPoint(41.90 + 8 / 111_320.0, 12.481))) // auto parcheggiata a 8 m dall'asse
        assertTrue(!zone.polygon.contains(GeoPoint(41.90 + 40 / 111_320.0, 12.481)))
        // Con un'accuratezza GPS buona la sosta lungo la via è riconosciuta (certa o da confermare), mai ignorata.
        val match = ZoneMatcher(listOf(zone)).match(LocationFix(mid, 4.0, Instant.parse("2026-12-09T10:00:00Z")), VehicleType.CAR)
        assertTrue(match !is ZoneMatch.Outside)
    }

    @Test fun streetParkingIsDrawnOnTheRealSideWithTheRealOrientation() {
        val pack = OsmParkingImporter.toPack(fixture("roma"), "OSM-test", romaBox, "v")
        val zones = ZonePack.parse(ZonePack.encode(pack)).toDomain()
        // Lungotevere degli Altoviti: 3 corsie, sosta a pagamento solo a sinistra, in linea; a destra divieto di fermata.
        val altoviti = zones.first { it.name == "Lungotevere degli Altoviti" }.street!!
        val side = altoviti.sides.single()
        assertEquals(StreetSide.LEFT, side.side)
        assertEquals(StallOrientation.PARALLEL, side.orientation)
        assertEquals(4.8, side.curbOffsetMeters, 0.01) // 3 corsie × 3,2 m / 2
        assertTrue(side.widthEstimated)
        // Via di San Teodoro: una corsia, sosta a sinistra.
        val teodoro = zones.first { it.name == "Via di San Teodoro" }.street!!
        assertEquals(listOf(StreetSide.LEFT), teodoro.sides.map { it.side })
        // Ogni via con sosta su strada ha la sua segnaletica; i parcheggi a raso no.
        assertTrue(zones.filter { it.street != null }.all { StallGeometry.build(it.street!!).lanes.isNotEmpty() })
        assertTrue(zones.filter { it.id.startsWith("osm-w") && it.street == null }.isNotEmpty())
    }

    @Test fun stallMarkingsFollowTheCurb() {
        // Via rettilinea di 100 m verso est: la sinistra è a nord.
        val a = GeoPoint(41.90, 12.48)
        val b = GeoPoint(41.90, 12.48 + 100 / (111_320.0 * kotlin.math.cos(41.90 * kotlin.math.PI / 180)))
        fun layout(o: StallOrientation, s: StreetSide = StreetSide.LEFT) =
            StreetLayout(listOf(a, b), listOf(StreetSideDto(s, o, curbOffsetMeters = 3.0)))
        val north = { p: GeoPoint -> (p.lat - 41.90) * 111_320.0 }

        val parallel = StallGeometry.build(layout(StallOrientation.PARALLEL))
        val separators = parallel.markings.drop(1)
        assertEquals(18, separators.size) // 88 m utili / 5 m = 17 stalli, 18 linee
        val lane = parallel.lanes.single()
        assertTrue(lane.all { north(it) in 2.9..5.1 }, "corsia tra 3 e 5 m a nord dell'asse")
        assertTrue(separators.all { s -> abs(GeoMath.distanceMeters(s[0], s[1]) - 2.0) < 0.05 })
        assertTrue(north(parallel.labelAt!!) in 3.9..4.1)

        val right = StallGeometry.build(layout(StallOrientation.PERPENDICULAR, StreetSide.RIGHT))
        assertTrue(right.lanes.single().all { north(it) in -8.1..-2.9 }, "a destra = a sud, profonda 5 m")
        assertEquals(36, right.markings.size - 1) // 88 / 2,5 = 35 stalli

        val diagonal = StallGeometry.build(layout(StallOrientation.DIAGONAL))
        val d = diagonal.markings[1]
        assertTrue(abs(GeoMath.distanceMeters(d[0], d[1]) - 4.6 * sqrt(2.0)) < 0.1, "linee a 45°")
    }

    @Test fun parsesTags() {
        assertEquals(150L, OsmParkingImporter.parseChargeCents("1.50 EUR/hour"))
        assertEquals(120L, OsmParkingImporter.parseChargeCents("1,20 €/h"))
        assertEquals(200L, OsmParkingImporter.parseChargeCents("EUR 2/h"))
        assertNull(OsmParkingImporter.parseChargeCents("5 EUR/day"))
        assertEquals(listOf(setOf(1, 2, 3, 4, 5, 6) to ("08:00" to "20:00")), OsmParkingImporter.parseFeeHours("yes @ (Mo-Sa 08:00-20:00)"))
        val split = OsmParkingImporter.parseFeeHours("yes @ (Mo-Fr 08:00-13:00,15:00-19:00; Sa 08:00-13:00)")
        assertNotNull(split); assertEquals(3, split.size)
        assertNull(OsmParkingImporter.parseFeeHours("yes @ (sunrise-sunset)"))
        assertEquals(120, OsmParkingImporter.parseMaxStayMinutes("2 hours"))
        assertEquals(90, OsmParkingImporter.parseMaxStayMinutes("90 min"))
        assertEquals(7.5, OsmParkingImporter.parseMeters("7.5"))
        assertEquals(6.0, OsmParkingImporter.parseMeters("6 m"))
        assertNull(OsmParkingImporter.parseMeters("narrow"))
        assertNull(OsmParkingImporter.parseMaxStayMinutes("unlimited"))
    }

    @Test fun cellIsCoarseAndStable() {
        val (id1, box1) = OsmParkingImporter.cellAround(GeoPoint(41.9001, 12.4801))
        val (id2, _) = OsmParkingImporter.cellAround(GeoPoint(41.9019, 12.4889))
        assertEquals(id1, id2) // punti vicini → stessa richiesta: il server non vede la posizione esatta
        assertTrue(GeoMath.distanceMeters(GeoPoint(box1.minLat, box1.minLon), GeoPoint(box1.maxLat, box1.minLon)) > 10_000)
        val q = OsmParkingImporter.overpassQuery(box1)
        assertTrue(q.contains("out tags geom") && q.contains(box1.overpass()))
    }
}
