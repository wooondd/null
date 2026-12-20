package it.smartparking.core.zone

import it.smartparking.core.geo.GeoPoint
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sqrt
import kotlin.math.tan

/** Lato della strada rispetto al verso in cui è disegnata la via in OpenStreetMap. */
@Serializable
enum class StreetSide { LEFT, RIGHT }

/** Disposizione degli stalli rispetto al marciapiede (tag OSM `parking:{lato}:orientation`). */
@Serializable
enum class StallOrientation(val label: String) {
    PARALLEL("in linea"),
    DIAGONAL("a spina di pesce"),
    PERPENDICULAR("a pettine"),
}

/**
 * Un lato della strada con sosta a pagamento.
 * [curbOffsetMeters]: distanza dall'asse della via al bordo interno della corsia di sosta.
 * [widthEstimated]: true se la larghezza della carreggiata non è nei dati e l'abbiamo stimata.
 */
@Serializable
data class StreetSideDto(
    val side: StreetSide,
    val orientation: StallOrientation = StallOrientation.PARALLEL,
    val curbOffsetMeters: Double,
    val widthEstimated: Boolean = true,
)

/** Solo per la mappa: dove sono davvero gli stalli lungo la via. L'asse è come coppie [lat, lon]. */
@Serializable
data class StreetLayoutDto(val line: List<List<Double>>, val sides: List<StreetSideDto>) {
    fun toDomain() = StreetLayout(line.map { GeoPoint(it[0], it[1]) }, sides)
}

data class StreetLayout(val line: List<GeoPoint>, val sides: List<StreetSideDto>)

/** Geometria disegnabile: corsie di sosta (poligoni) e linee blu degli stalli (polilinee). */
data class StreetDrawing(
    val lanes: List<List<GeoPoint>>,
    val markings: List<List<GeoPoint>>,
    /** Centro della prima corsia, per l'etichetta della tariffa. */
    val labelAt: GeoPoint?,
)

/**
 * Ricostruisce la segnaletica degli stalli da asse della via, lato e disposizione.
 *
 * Misure tipiche italiane (Codice della strada, art. 149 reg.): stallo in linea 5,0 × 2,0 m,
 * a spina di pesce 45° e a pettine larghi 2,5 m. Le linee sono disegnate a intervalli regolari:
 * il numero e la posizione esatti dei singoli stalli NON sono nei dati di OpenStreetMap.
 */
object StallGeometry {
    const val PARALLEL_LENGTH_M = 5.0
    const val PARALLEL_DEPTH_M = 2.0
    const val ANGLED_WIDTH_M = 2.5
    const val DIAGONAL_DEPTH_M = 4.6
    const val PERPENDICULAR_DEPTH_M = 5.0
    private const val DIAGONAL_ANGLE_DEG = 45.0
    private const val MAX_STALLS_PER_SIDE = 400

    fun depth(o: StallOrientation) = when (o) {
        StallOrientation.PARALLEL -> PARALLEL_DEPTH_M
        StallOrientation.DIAGONAL -> DIAGONAL_DEPTH_M
        StallOrientation.PERPENDICULAR -> PERPENDICULAR_DEPTH_M
    }

    fun build(layout: StreetLayout): StreetDrawing {
        val pts = layout.line.zipWithNext().filter { (a, b) -> a != b }.map { it.first } + layout.line.last()
        if (pts.size < 2) return StreetDrawing(emptyList(), emptyList(), null)
        val lat0 = pts.first().lat
        val mLat = 111_320.0
        val mLon = 111_320.0 * cos(lat0 * PI / 180)
        val full = pts.map { Vec(it.lon * mLon, it.lat * mLat) }
        fun geo(v: Vec) = GeoPoint(v.y / mLat, v.x / mLon)

        val length = full.zipWithNext().sumOf { (a, b) -> (b - a).len() }
        // Niente stalli negli incroci: si lascia libero un tratto a ogni estremità.
        val trim = when {
            length > 40 -> 6.0
            length > 15 -> 3.0
            else -> 0.0
        }
        val line = slice(full, trim, length - trim)
        val usable = length - 2 * trim
        if (line.size < 2 || usable < 1.0) return StreetDrawing(emptyList(), emptyList(), null)

        val lanes = mutableListOf<List<GeoPoint>>()
        val markings = mutableListOf<List<GeoPoint>>()
        var label: GeoPoint? = null
        for (s in layout.sides) {
            val sign = if (s.side == StreetSide.LEFT) 1.0 else -1.0
            val d0 = s.curbOffsetMeters
            val depth = depth(s.orientation)
            val inner = offset(line, sign * d0)
            val outer = offset(line, sign * (d0 + depth))
            lanes += (inner + outer.reversed()).map(::geo)
            if (label == null) {
                val mid = pointAt(line, usable / 2)
                label = geo(mid.p + mid.n * (sign * (d0 + depth / 2)))
            }
            // Linea continua sul lato della carreggiata.
            markings += inner.map(::geo)
            // Linee trasversali di separazione.
            val spacing: Double
            val shift: Double
            when (s.orientation) {
                StallOrientation.PARALLEL -> { spacing = PARALLEL_LENGTH_M; shift = 0.0 }
                StallOrientation.PERPENDICULAR -> { spacing = ANGLED_WIDTH_M; shift = 0.0 }
                StallOrientation.DIAGONAL -> {
                    val a = DIAGONAL_ANGLE_DEG * PI / 180
                    spacing = ANGLED_WIDTH_M / kotlin.math.sin(a)
                    shift = depth / tan(a)
                }
            }
            val span = usable - shift
            if (span < spacing * 0.8) continue
            val n = floor(span / spacing).toInt().coerceAtMost(MAX_STALLS_PER_SIDE)
            val start = (span - n * spacing) / 2 // stalli centrati nel tratto disponibile
            for (k in 0..n) {
                val sIn = start + k * spacing
                val a = pointAt(line, sIn)
                val b = pointAt(line, sIn + shift)
                markings += listOf(geo(a.p + a.n * (sign * d0)), geo(b.p + b.n * (sign * (d0 + depth))))
            }
        }
        return StreetDrawing(lanes, markings, label)
    }

    // ------------------------------------------------------------------ geometria piana (metri)

    private data class Vec(val x: Double, val y: Double) {
        operator fun plus(o: Vec) = Vec(x + o.x, y + o.y)
        operator fun minus(o: Vec) = Vec(x - o.x, y - o.y)
        operator fun times(k: Double) = Vec(x * k, y * k)
        fun len() = sqrt(x * x + y * y)
        fun unit() = len().coerceAtLeast(1e-9).let { Vec(x / it, y / it) }
        /** Normale a sinistra del verso di percorrenza. */
        fun left() = Vec(-y, x)
    }

    private class Station(val p: Vec, val n: Vec)

    private fun pointAt(line: List<Vec>, s: Double): Station {
        var acc = 0.0
        for (i in 0 until line.lastIndex) {
            val seg = line[i + 1] - line[i]
            val l = seg.len()
            if (acc + l >= s || i == line.lastIndex - 1) {
                val t = ((s - acc) / l.coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
                return Station(line[i] + seg * t, seg.unit().left())
            }
            acc += l
        }
        return Station(line.last(), (line.last() - line[line.lastIndex - 1]).unit().left())
    }

    private fun slice(line: List<Vec>, from: Double, to: Double): List<Vec> {
        if (to <= from) return emptyList()
        val out = mutableListOf<Vec>()
        var acc = 0.0
        for (i in 0 until line.lastIndex) {
            val a = line[i]; val b = line[i + 1]
            val l = (b - a).len()
            val s0 = acc; val s1 = acc + l
            if (s1 >= from && s0 <= to && l > 0) {
                if (out.isEmpty()) out += a + (b - a) * ((from - s0) / l).coerceIn(0.0, 1.0)
                if (s1 <= to) out += b else { out += a + (b - a) * ((to - s0) / l); break }
            }
            acc = s1
        }
        return out
    }

    /** Polilinea parallela a distanza [d] (positiva a sinistra), con giunti limitati. */
    private fun offset(line: List<Vec>, d: Double): List<Vec> = line.indices.map { k ->
        val n = when (k) {
            0 -> (line[1] - line[0]).unit().left()
            line.lastIndex -> (line[k] - line[k - 1]).unit().left()
            else -> {
                val a = (line[k] - line[k - 1]).unit().left()
                val b = (line[k + 1] - line[k]).unit().left()
                val sum = a + b
                if (sum.len() < 1e-6) a else {
                    val u = sum.unit()
                    val cosHalf = (u.x * a.x + u.y * a.y).coerceAtLeast(0.5)
                    u * (1 / cosHalf)
                }
            }
        }
        line[k] + n * d
    }
}
