package it.smartparking.core.geo

import kotlinx.serialization.Serializable
import kotlinx.datetime.Instant
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Coordinate WGS84 in gradi decimali. */
@Serializable
data class GeoPoint(val lat: Double, val lon: Double) {
    init {
        require(lat in -90.0..90.0) { "Latitudine non valida: $lat" }
        require(lon in -180.0..180.0) { "Longitudine non valida: $lon" }
    }
}

/**
 * Una lettura di posizione dal sistema operativo.
 * [accuracyMeters] è il raggio di incertezza orizzontale riportato dall'OS
 * (iOS `horizontalAccuracy`, Android `Location.getAccuracy()`, ~68% di confidenza).
 */
@Serializable
data class LocationFix(
    val point: GeoPoint,
    val accuracyMeters: Double,
    val time: Instant,
    val speedMps: Double? = null,
) {
    init {
        require(accuracyMeters >= 0) { "Accuratezza negativa" }
    }
}

object GeoMath {
    const val EARTH_RADIUS_M = 6_371_008.8

    private fun Double.rad() = this * PI / 180.0

    /** Distanza ortodromica (haversine) in metri. */
    fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val dLat = (b.lat - a.lat).rad()
        val dLon = (b.lon - a.lon).rad()
        val h = sin(dLat / 2).let { it * it } +
            cos(a.lat.rad()) * cos(b.lat.rad()) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(h)))
    }

    /**
     * Proiezione equirettangolare locale attorno a [origin], in metri.
     * Errore trascurabile alle scale di una zona di sosta (< pochi km).
     */
    internal fun project(origin: GeoPoint, p: GeoPoint): Pair<Double, Double> {
        val x = (p.lon - origin.lon).rad() * cos(origin.lat.rad()) * EARTH_RADIUS_M
        val y = (p.lat - origin.lat).rad() * EARTH_RADIUS_M
        return x to y
    }
}

/**
 * Poligono semplice (anello esterno + eventuali fori). Gli anelli possono essere
 * aperti o chiusi (primo punto ripetuto in coda): la chiusura è implicita.
 */
data class GeoPolygon(
    val outer: List<GeoPoint>,
    val holes: List<List<GeoPoint>> = emptyList(),
) {
    init {
        require(outer.distinct().size >= 3) { "Un poligono richiede almeno 3 vertici distinti" }
    }

    fun contains(p: GeoPoint): Boolean =
        ringContains(outer, p) && holes.none { ringContains(it, p) }

    /** Distanza minima in metri dal punto al bordo (anello esterno o fori). */
    fun distanceToBoundaryMeters(p: GeoPoint): Double =
        (listOf(outer) + holes).minOf { ringDistance(it, p) }

    private fun ringContains(ring: List<GeoPoint>, p: GeoPoint): Boolean {
        // Ray casting sul piano lon/lat: corretto per poligoni che non attraversano l'antimeridiano.
        var inside = false
        var j = ring.lastIndex
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[j]
            if ((a.lat > p.lat) != (b.lat > p.lat)) {
                val xCross = (b.lon - a.lon) * (p.lat - a.lat) / (b.lat - a.lat) + a.lon
                if (p.lon < xCross) inside = !inside
            }
            j = i
        }
        return inside
    }

    private fun ringDistance(ring: List<GeoPoint>, p: GeoPoint): Double {
        var best = Double.MAX_VALUE
        var j = ring.lastIndex
        for (i in ring.indices) {
            best = min(best, segmentDistance(p, ring[j], ring[i]))
            j = i
        }
        return best
    }

    private fun segmentDistance(p: GeoPoint, a: GeoPoint, b: GeoPoint): Double {
        val (ax, ay) = GeoMath.project(p, a)
        val (bx, by) = GeoMath.project(p, b)
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else ((-ax) * dx + (-ay) * dy) / len2
        val tc = t.coerceIn(0.0, 1.0)
        val cx = ax + tc * dx
        val cy = ay + tc * dy
        return sqrt(cx * cx + cy * cy)
    }
}
