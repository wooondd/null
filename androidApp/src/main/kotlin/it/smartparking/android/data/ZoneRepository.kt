package it.smartparking.android.data

import android.content.Context
import it.smartparking.core.geo.GeoMath
import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.zone.BandDto
import it.smartparking.core.zone.HolidayTreatment
import it.smartparking.core.zone.ParkingZone
import it.smartparking.core.zone.ZoneDataSource
import it.smartparking.core.zone.ZoneDto
import it.smartparking.core.zone.ZoneMatcher
import it.smartparking.core.zone.ZonePack
import java.io.File
import kotlin.math.cos

/**
 * Pacchetti zone disponibili sul dispositivo: quelli in i file JSON in `assets/zones` (distribuiti con
 * l'app) e quelli scaricati in `files/zones/`. Il matching avviene solo sul dispositivo.
 */
class ZoneRepository(private val context: Context) {

    @Volatile
    var zones: List<ParkingZone> = emptyList()
        private set

    @Volatile
    var packs: List<ZonePack> = emptyList()
        private set

    private val localDir get() = File(context.filesDir, "zones").apply { mkdirs() }

    init { reload() }

    fun reload() {
        val bundled = context.assets.list("zones").orEmpty().filter { it.endsWith(".json") }
            .map { context.assets.open("zones/$it").bufferedReader().use { r -> r.readText() } }
        val local = localDir.listFiles { f -> f.extension == "json" }.orEmpty().map { it.readText() }
        packs = (bundled + local).mapNotNull { runCatching { ZonePack.parse(it) }.getOrNull() }
        zones = packs.flatMap { it.toDomain() }
    }

    fun matcher() = ZoneMatcher(zones)

    fun zone(id: String): ParkingZone? = zones.firstOrNull { it.id == id }

    fun nearby(point: GeoPoint, radiusMeters: Double): List<ParkingZone> =
        zones.filter { it.polygon.contains(point) || it.polygon.distanceToBoundaryMeters(point) <= radiusMeters }
            .sortedBy { if (it.polygon.contains(point)) 0.0 else it.polygon.distanceToBoundaryMeters(point) }

    /**
     * SOLO MODALITÀ SIMULAZIONE: crea una zona DEMO quadrata di ~300 m attorno al punto, con tariffa
     * fittizia. Fonte COMMUNITY: non abilita mai l'avvio automatico, l'utente deve confermare.
     */
    fun createDemoZone(center: GeoPoint): String {
        val half = 150.0
        val dLat = half / 111_320.0
        val dLon = half / (111_320.0 * cos(Math.toRadians(center.lat)))
        val ring = listOf(
            listOf(center.lat - dLat, center.lon - dLon), listOf(center.lat - dLat, center.lon + dLon),
            listOf(center.lat + dLat, center.lon + dLon), listOf(center.lat + dLat, center.lon - dLon),
        )
        val id = "DEMO-${System.currentTimeMillis()}"
        val pack = ZonePack(
            packId = id, dataVersion = "demo", municipalityCode = "000000", municipalityName = "Zona dimostrativa",
            zones = listOf(
                ZoneDto(
                    id = id, name = "Zona DEMO (simulazione)", operatorId = SIMULATED_OPERATOR_ID, outer = ring,
                    bands = listOf(BandDto((1..7).toSet(), "00:00", "23:59", 150)),
                    holidayTreatment = HolidayTreatment.FREE, source = ZoneDataSource.COMMUNITY,
                    tariffNote = "Zona dimostrativa con tariffa stimata: non corrisponde a strisce blu reali.",
                ),
            ),
        )
        File(localDir, "$id.json").writeText(ZonePack.encode(pack))
        reload()
        return id
    }

    /**
     * Sostituisce i pacchetti scaricati dal server (già verificati) in modo atomico per pacchetto:
     * prima si scrivono i nuovi, poi si eliminano quelli non più pubblicati.
     */
    fun replaceServerPacks(packs: Map<String, String>) {
        val prefix = "server-"
        packs.forEach { (id, content) ->
            val safe = id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            val tmp = File(localDir, "$prefix$safe.json.tmp")
            tmp.writeText(content)
            tmp.renameTo(File(localDir, "$prefix$safe.json"))
        }
        val keep = packs.keys.map { id -> "$prefix${id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }}.json" }.toSet()
        localDir.listFiles { f -> f.name.startsWith(prefix) && f.name !in keep }.orEmpty().forEach { it.delete() }
        reload()
    }

    /** Elimina i pacchetti scaricati il cui nome soddisfa [match] (es. cache di un formato precedente). */
    fun deleteLocalPacks(match: (String) -> Boolean) {
        val old = localDir.listFiles { f -> f.extension == "json" && match(f.name) }.orEmpty()
        if (old.isEmpty()) return
        old.forEach { it.delete() }
        reload()
    }

    fun hasLocalPack(fileName: String) = File(localDir, fileName).exists()

    fun localPack(fileName: String): ZonePack? = File(localDir, fileName).takeIf { it.exists() }?.let { runCatching { ZonePack.parse(it.readText()) }.getOrNull() }

    /** Salva un pacchetto in modo atomico (file temporaneo + rinomina) e ricarica le zone. */
    fun saveLocalPack(fileName: String, content: String) {
        val tmp = File(localDir, "$fileName.tmp")
        tmp.writeText(content)
        tmp.renameTo(File(localDir, fileName))
        reload()
    }

    /** Zone DEMO create dall'utente e pacchetti OpenStreetMap scaricati. */
    val attributions: List<String> get() = packs.mapNotNull { it.attribution }.distinct()

    fun deleteDownloaded() {
        localDir.deleteRecursively()
        reload()
    }

    companion object {
        const val SIMULATED_OPERATOR_ID = "SIMULATED"
        fun distance(a: GeoPoint, b: GeoPoint) = GeoMath.distanceMeters(a, b)
    }
}
