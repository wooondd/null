package it.smartparking.core

import it.smartparking.core.geo.GeoMath
import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.geo.LocationFix
import it.smartparking.core.osm.GeoBox
import it.smartparking.core.osm.OsmParkingImporter
import it.smartparking.core.zone.ZoneDataSource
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
