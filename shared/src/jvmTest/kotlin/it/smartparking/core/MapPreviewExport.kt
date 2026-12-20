package it.smartparking.core

import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.osm.GeoBox
import it.smartparking.core.osm.OsmParkingImporter
import it.smartparking.core.zone.StallGeometry
import it.smartparking.core.zone.ZonePack
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Esporta in GeoJSON quello che la mappa dell'app disegna per l'estratto OSM di Roma (corsie, linee
 * degli stalli, parcheggi a raso, etichette), con lo stesso codice dell'app. Lo usa tools/map-preview.
 */
class MapPreviewExport {
    @Test fun exportRomaGeoJson() {
        val text = javaClass.getResource("/osm/roma.json")!!.readText()
        val zones = ZonePack.parse(ZonePack.encode(OsmParkingImporter.toPack(text, "OSM-preview", GeoBox(41.890, 12.465, 41.910, 12.495), "v"))).toDomain()
        val features = mutableListOf<String>()
        val labels = mutableListOf<String>()
        fun ring(r: List<GeoPoint>) = (r + r.first()).joinToString(",", "[[", "]]") { "[${it.lon},${it.lat}]" }
        fun line(l: List<GeoPoint>) = l.joinToString(",", "[", "]") { "[${it.lon},${it.lat}]" }
        fun feature(kind: String, type: String, coords: String) =
            """{"type":"Feature","properties":{"kind":"$kind"},"geometry":{"type":"$type","coordinates":$coords}}"""
        for (z in zones) {
            val d = z.street?.let(StallGeometry::build)
            val at = if (d != null && d.lanes.isNotEmpty()) {
                d.lanes.forEach { features += feature("lane", "Polygon", ring(it)) }
                d.markings.forEach { features += feature("mark", "LineString", line(it)) }
                d.labelAt!!
            } else {
                features += feature("lot", "Polygon", ring(z.polygon.outer))
                GeoPoint(z.polygon.outer.map { it.lat }.average(), z.polygon.outer.map { it.lon }.average())
            }
            labels += feature("label", "Point", "[${at.lon},${at.lat}]")
        }
        val out = File("build/map-preview").apply { mkdirs() }
        File(out, "zones.geojson").writeText(features.joinToString(",", """{"type":"FeatureCollection","features":[""", "]}"))
        File(out, "labels.geojson").writeText(labels.joinToString(",", """{"type":"FeatureCollection","features":[""", "]}"))
        assertTrue(features.any { "\"mark\"" in it })
    }
}
