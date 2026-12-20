package it.smartparking.core.osm

import it.smartparking.core.geo.GeoMath
import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.zone.BandDto
import it.smartparking.core.zone.HolidayTreatment
import it.smartparking.core.zone.StallOrientation
import it.smartparking.core.zone.StreetLayoutDto
import it.smartparking.core.zone.StreetSide
import it.smartparking.core.zone.StreetSideDto
import it.smartparking.core.zone.ZoneDataSource
import it.smartparking.core.zone.ZoneDto
import it.smartparking.core.zone.ZonePack
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** Riquadro geografico (gradi). */
data class GeoBox(val minLat: Double, val minLon: Double, val maxLat: Double, val maxLon: Double) {
    val center get() = GeoPoint((minLat + maxLat) / 2, (minLon + maxLon) / 2)
    fun overpass() = "$minLat,$minLon,$maxLat,$maxLon"
}

/**
 * Tariffa oraria INDICATIVA di una città, da fonti pubbliche, usata solo quando OpenStreetMap non
 * riporta la tariffa. Non sostituisce il cartello: l'app la mostra sempre come indicativa.
 */
data class CityTariff(val city: String, val center: GeoPoint, val radiusMeters: Double, val centsPerHour: Long, val source: String)

/**
 * Converte i dati di OpenStreetMap (risposta Overpass `out tags geom`) in un pacchetto zone.
 *
 * Cosa viene importato (dati reali, licenza ODbL):
 * - strade con sosta su strada a pagamento: `parking:{both|left|right}:fee=yes` o
 *   `parking:{lato}:condition=ticket` (anche lo schema precedente `parking:condition:{lato}`);
 *   la zona per il RILEVAMENTO è un corridoio largo attorno alla strada (tolleranza GPS); per la MAPPA si
 *   ricostruiscono lato, disposizione e linee degli stalli ([StreetLayoutDto]), con carreggiata stimata se manca `width`;
 * - parcheggi a raso a pagamento (`amenity=parking` + `fee=yes`), esclusi interrati, multipiano e privati.
 *
 * Tariffe e orari arrivano da `charge`, `fee:conditional`, `maxstay` quando presenti; altrimenti
 * si usa una stima dichiarata in [ZoneDto.tariffNote]. La fonte è sempre COMMUNITY: nessun avvio
 * automatico senza conferma dell'utente.
 */
object OsmParkingImporter {
    const val ATTRIBUTION = "© OpenStreetMap contributors (ODbL)"
    const val DEFAULT_CENTS_PER_HOUR = 150L

    /** Fonte: sicurauto.it, guide strisce blu 2026 (valori indicativi per area centrale/ordinaria). */
    val cityTariffs = listOf(
        CityTariff("Roma", GeoPoint(41.9028, 12.4964), 15_000.0, 120, "sicurauto.it 2026"),
        CityTariff("Milano", GeoPoint(45.4642, 9.1900), 12_000.0, 200, "sicurauto.it 2026"),
        CityTariff("Torino", GeoPoint(45.0703, 7.6869), 10_000.0, 170, "sicurauto.it 2026"),
        CityTariff("Bologna", GeoPoint(44.4949, 11.3426), 8_000.0, 180, "sicurauto.it 2026"),
    )

    private const val STREET_HALF_WIDTH_M = 12.0
    private val defaultBands = listOf(BandDto((1..6).toSet(), "08:00", "20:00", DEFAULT_CENTS_PER_HOUR))

    /** Celle di griglia fisse: al server si invia il riquadro della cella, mai la posizione esatta. */
    fun cellAround(point: GeoPoint, cellDegLat: Double = 0.04, cellDegLon: Double = 0.06, rings: Int = 1): Pair<String, GeoBox> {
        val i = floor(point.lat / cellDegLat).toLong()
        val j = floor(point.lon / cellDegLon).toLong()
        val box = GeoBox(
            round6((i - rings) * cellDegLat), round6((j - rings) * cellDegLon),
            round6((i + rings + 1) * cellDegLat), round6((j + rings + 1) * cellDegLon),
        )
        return "$i-$j" to box
    }

    fun overpassQuery(box: GeoBox, timeoutSeconds: Int = 90): String {
        val b = box.overpass()
        return "[out:json][timeout:$timeoutSeconds];(" +
            "way[\"highway\"][~\"^parking:(both|left|right)(:fee|:condition)\$\"~\"^(yes|ticket)\"]($b);" +
            "way[\"highway\"][~\"^parking:condition:(both|left|right)\$\"~\"ticket\"]($b);" +
            "way[\"amenity\"=\"parking\"][\"fee\"~\"^yes\"]($b);" +
            ");out tags geom;"
    }

    private val json = Json { ignoreUnknownKeys = true }

    fun toPack(overpassJson: String, packId: String, box: GeoBox, dataVersion: String): ZonePack {
        val root = json.parseToJsonElement(overpassJson).jsonObject
        val city = cityTariffs.firstOrNull { GeoMath.distanceMeters(it.center, box.center) <= it.radiusMeters }
        val zones = root["elements"]?.jsonArray.orEmpty().mapNotNull { el ->
            val o = el.jsonObject
            if (o["type"]?.jsonPrimitive?.content != "way") return@mapNotNull null
            val tags = o["tags"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content } ?: return@mapNotNull null
            val geom = (o["geometry"] as? JsonArray)?.map {
                val p = it.jsonObject
                GeoPoint(p["lat"]!!.jsonPrimitive.double, p["lon"]!!.jsonPrimitive.double)
            } ?: return@mapNotNull null
            val id = o["id"]!!.jsonPrimitive.long
            runCatching { convert(id, tags, geom, city) }.getOrNull()
        }
        return ZonePack(
            packId = packId, dataVersion = dataVersion, municipalityCode = "000000",
            municipalityName = city?.city ?: "Area OpenStreetMap", zones = zones, attribution = ATTRIBUTION,
        )
    }

    private fun convert(id: Long, tags: Map<String, String>, geom: List<GeoPoint>, city: CityTariff?): ZoneDto? {
        val isLot = tags["amenity"] == "parking"
        val ring: List<GeoPoint>
        val name: String
        val side: String?
        if (isLot) {
            if (tags["parking"] in setOf("underground", "multi-storey", "rooftop", "garage_boxes", "carports")) return null
            if (tags["access"] in setOf("private", "customers", "no", "permissive")) return null
            if (geom.size < 4 || geom.first() != geom.last()) return null
            ring = geom.dropLast(1)
            name = tags["name"] ?: "Parcheggio a pagamento"
            side = null
        } else {
            side = listOf("both", "left", "right").firstOrNull { s ->
                tags["parking:$s:fee"]?.startsWith("yes") == true ||
                    tags["parking:$s:condition"]?.contains("ticket") == true ||
                    tags["parking:condition:$s"]?.contains("ticket") == true
            } ?: return null
            if (geom.size < 2) return null
            ring = corridor(geom, STREET_HALF_WIDTH_M)
            name = tags["name"] ?: "Strada con sosta a pagamento"
        }
        val street = if (isLot) null else streetLayout(tags, geom)

        fun tag(vararg keys: String) = keys.firstNotNullOfOrNull { k -> tags[k]?.takeIf { it.isNotBlank() } }
        val sideKeys = listOfNotNull(side, "both").distinct()
        val chargeText = tag(*(sideKeys.flatMap { listOf("parking:$it:charge", "parking:$it:fee:charge") } + "charge").toTypedArray())
        val condText = tag(*(sideKeys.map { "parking:$it:fee:conditional" } + "fee:conditional").toTypedArray())
        val maxStayText = tag(*(sideKeys.map { "parking:$it:maxstay" } + "maxstay").toTypedArray())

        val osmCents = chargeText?.let(::parseChargeCents)
        val hours = condText?.let(::parseFeeHours)
        val cents = osmCents ?: city?.centsPerHour ?: DEFAULT_CENTS_PER_HOUR
        val bands = (hours ?: defaultBands.map { it.days to (it.from to it.to) }).map { (days, t) -> BandDto(days, t.first, t.second, cents) }

        val tariffPart = when {
            osmCents != null -> "Tariffa da OpenStreetMap"
            city != null -> "Tariffa indicativa per ${city.city} (${city.source})"
            else -> "Tariffa stimata (demo)"
        }
        val hoursPart = if (hours != null) "orari da OpenStreetMap" else "orari stimati lun–sab 8–20"
        return ZoneDto(
            id = "osm-w$id",
            name = name,
            operatorId = "SIMULATED",
            outer = ring.map { listOf(round6(it.lat), round6(it.lon)) },
            bands = bands,
            holidayTreatment = HolidayTreatment.FREE,
            maxStayMinutes = maxStayText?.let(::parseMaxStayMinutes),
            source = ZoneDataSource.COMMUNITY,
            tariffNote = "$tariffPart, $hoursPart. Verifica sempre il cartello.",
            street = street,
        )
    }

    // ------------------------------------------------------------------ sosta su strada

    private fun paid(tags: Map<String, String>, s: String) =
        tags["parking:$s:fee"]?.startsWith("yes") == true ||
            tags["parking:$s:condition"]?.contains("ticket") == true ||
            tags["parking:condition:$s"]?.contains("ticket") == true

    /**
     * Lati con sosta a pagamento, disposizione degli stalli e distanza dall'asse, dai tag OSM.
     * La larghezza della carreggiata viene da `width`, altrimenti da `lanes` o dalla classe della
     * strada: è una stima, dichiarata in [StreetSideDto.widthEstimated].
     */
    internal fun streetLayout(tags: Map<String, String>, geom: List<GeoPoint>): StreetLayoutDto? {
        val sides = buildList {
            if (paid(tags, "both") || paid(tags, "left")) add(StreetSide.LEFT)
            if (paid(tags, "both") || paid(tags, "right")) add(StreetSide.RIGHT)
        }
        if (sides.isEmpty() || geom.size < 2) return null
        val declared = tags["width"]?.let(::parseMeters)?.takeIf { it in 2.5..40.0 }
        val lanes = tags["lanes"]?.trim()?.toIntOrNull()?.takeIf { it in 1..8 }
        val carriageway = declared ?: lanes?.let { it * 3.2 } ?: when (tags["highway"]) {
            "primary", "trunk" -> 9.0
            "secondary" -> 8.0
            "tertiary" -> 7.0
            "service", "living_street", "pedestrian" -> 4.5
            else -> 6.0
        }
        return StreetLayoutDto(
            line = geom.map { listOf(round6(it.lat), round6(it.lon)) },
            sides = sides.map { side ->
                val s = side.name.lowercase()
                val o = listOf("parking:$s:orientation", "parking:both:orientation", "parking:lane:$s", "parking:lane:both")
                    .firstNotNullOfOrNull { k -> orientation(tags[k]) } ?: StallOrientation.PARALLEL
                StreetSideDto(side, o, curbOffsetMeters = round2(carriageway / 2), widthEstimated = declared == null)
            },
        )
    }

    private fun orientation(v: String?) = when (v?.trim()) {
        "parallel" -> StallOrientation.PARALLEL
        "diagonal" -> StallOrientation.DIAGONAL
        "perpendicular" -> StallOrientation.PERPENDICULAR
        else -> null
    }

    internal fun parseMeters(text: String): Double? =
        Regex("""^\s*(\d+(?:[.,]\d+)?)\s*(?:m)?\s*$""").find(text)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()

    private fun round2(v: Double) = (v * 100).roundToLong() / 100.0

    // ------------------------------------------------------------------ geometria

    /** Corridoio di semilarghezza [half] metri attorno a una polilinea (offset con giunti limitati). */
    internal fun corridor(line: List<GeoPoint>, half: Double): List<GeoPoint> {
        val pts = line.zipWithNext().filter { (a, b) -> a != b }.map { it.first } + line.last()
        val lat0 = pts.first().lat
        val mLat = 111_320.0
        val mLon = 111_320.0 * cos(lat0 * PI / 180)
        val xy = pts.map { (it.lon * mLon) to (it.lat * mLat) }
        fun normal(i: Int, j: Int): Pair<Double, Double> {
            val dx = xy[j].first - xy[i].first; val dy = xy[j].second - xy[i].second
            val len = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-9)
            return (-dy / len) to (dx / len)
        }
        val left = mutableListOf<Pair<Double, Double>>()
        val right = mutableListOf<Pair<Double, Double>>()
        for (k in xy.indices) {
            val n = when (k) {
                0 -> normal(0, 1)
                xy.lastIndex -> normal(k - 1, k)
                else -> {
                    val a = normal(k - 1, k); val b = normal(k, k + 1)
                    val sx = a.first + b.first; val sy = a.second + b.second
                    val len = sqrt(sx * sx + sy * sy)
                    if (len < 1e-6) a else {
                        val ux = sx / len; val uy = sy / len
                        val cosHalf = (ux * a.first + uy * a.second).coerceAtLeast(0.5) // limite del giunto: 2× la semilarghezza
                        (ux / cosHalf) to (uy / cosHalf)
                    }
                }
            }
            left += (xy[k].first + n.first * half) to (xy[k].second + n.second * half)
            right += (xy[k].first - n.first * half) to (xy[k].second - n.second * half)
        }
        return (left + right.reversed()).map { (x, y) -> GeoPoint(y / mLat, x / mLon) }
    }

    // ------------------------------------------------------------------ tag

    private val chargeRegexes = listOf(
        Regex("""(\d+(?:[.,]\d{1,2})?)\s*(?:EUR|€|euro)\s*/\s*(?:h|hr|hour|ora|1h)\b""", RegexOption.IGNORE_CASE),
        Regex("""(?:EUR|€)\s*(\d+(?:[.,]\d{1,2})?)\s*/\s*(?:h|hr|hour|ora)\b""", RegexOption.IGNORE_CASE),
    )

    /** "1.50 EUR/hour", "1,20 €/h", "EUR 2/h" → centesimi l'ora; altri formati → null (si usa la stima). */
    fun parseChargeCents(text: String): Long? {
        for (r in chargeRegexes) {
            val m = r.find(text) ?: continue
            val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
            if (v in 0.1..20.0) return (v * 100).roundToLong()
        }
        return null
    }

    private val dayNames = listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")

    /**
     * Orari a pagamento da `fee:conditional`, es. "yes @ (Mo-Sa 08:00-20:00)" o
     * "yes @ (Mo-Fr 08:00-13:00,15:00-19:00; Sa 08:00-13:00)". Formati non riconosciuti → null.
     */
    fun parseFeeHours(text: String): List<Pair<Set<Int>, Pair<String, String>>>? {
        val inner = Regex("""yes\s*@\s*\((.*)\)""").find(text)?.groupValues?.get(1) ?: return null
        val out = mutableListOf<Pair<Set<Int>, Pair<String, String>>>()
        for (rule in inner.split(';').map { it.trim() }.filter { it.isNotEmpty() }) {
            val m = Regex("""^([A-Za-z,\- ]+?)\s+(\d{2}:\d{2}-\d{2}:\d{2}(?:\s*,\s*\d{2}:\d{2}-\d{2}:\d{2})*)$""").find(rule) ?: return null
            val days = parseDays(m.groupValues[1].trim()) ?: return null
            for (range in m.groupValues[2].split(',')) {
                val (from, to) = range.trim().split('-')
                if (from >= to) return null
                out += days to (from to to)
            }
        }
        return out.ifEmpty { null }
    }

    private fun parseDays(text: String): Set<Int>? {
        val result = mutableSetOf<Int>()
        for (part in text.split(',').map { it.trim() }) {
            val ends = part.split('-').map { it.trim() }
            val idx = ends.map { dayNames.indexOf(it) }
            if (idx.any { it < 0 }) return null
            if (idx.size == 1) result += idx[0] + 1
            else if (idx.size == 2 && idx[0] <= idx[1]) result += (idx[0]..idx[1]).map { it + 1 }
            else return null
        }
        return result
    }

    /** "2 hours", "90 minutes", "2 h", "120" (minuti) → minuti. */
    fun parseMaxStayMinutes(text: String): Int? {
        val m = Regex("""^\s*(\d+(?:\.\d+)?)\s*(h|hr|hours?|ore?|min|minutes?|minuti)?\s*$""", RegexOption.IGNORE_CASE).find(text) ?: return null
        val v = m.groupValues[1].toDouble()
        val unit = m.groupValues[2].lowercase()
        return if (unit.startsWith("h") || unit.startsWith("or")) (v * 60).toInt() else v.toInt()
    }

    private fun round6(v: Double) = (v * 1e6).roundToLong() / 1e6
}

private fun JsonArray?.orEmpty(): List<kotlinx.serialization.json.JsonElement> = this ?: emptyList()
