package it.smartparking.android.data

import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.osm.OsmParkingImporter
import it.smartparking.core.zone.ZonePack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.Clock
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Esito del download leggibile dall'utente. */
data class OsmDownloadResult(val zones: Int, val areaName: String, val fromCache: Boolean)

/**
 * Scarica da OpenStreetMap (servizio Overpass) i parcheggi a pagamento dell'area attorno al telefono.
 *
 * Privacy: al servizio si invia solo il riquadro di una cella fissa della griglia (~13 × 14 km),
 * uguale per tutti i punti della cella, mai la posizione esatta. Nessun identificativo personale.
 */
class OsmZoneDownloader(private val zones: ZoneRepository) {
    private val servers = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
    )

    // v2: le zone su strada portano lato e disposizione degli stalli. I file della versione
    // precedente non li hanno: si eliminano e l'area viene riscaricata al prossimo avvio.
    private fun fileName(cellId: String) = "osm-v2-$cellId.json"

    init {
        zones.deleteLocalPacks { it.startsWith("osm-") && !it.startsWith("osm-v2-") }
    }

    fun hasDataFor(point: GeoPoint): Boolean = zones.hasLocalPack(fileName(OsmParkingImporter.cellAround(point).first))

    suspend fun download(point: GeoPoint, force: Boolean = false): OsmDownloadResult = withContext(Dispatchers.IO) {
        val (cellId, box) = OsmParkingImporter.cellAround(point)
        if (!force && zones.hasLocalPack(fileName(cellId))) {
            val pack = zones.localPack(fileName(cellId))
            return@withContext OsmDownloadResult(pack?.zones?.size ?: 0, pack?.municipalityName ?: "", fromCache = true)
        }
        val query = OsmParkingImporter.overpassQuery(box)
        var lastError: Exception? = null
        for (server in servers) {
            try {
                val body = post(server, query)
                if (!body.trimStart().startsWith("{")) throw IllegalStateException("risposta non valida dal server")
                val pack = OsmParkingImporter.toPack(body, "OSM-$cellId", box, "osm-${Clock.System.now().toString().take(10)}")
                zones.saveLocalPack(fileName(cellId), ZonePack.encode(pack))
                return@withContext OsmDownloadResult(pack.zones.size, pack.municipalityName, fromCache = false)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IllegalStateException("OpenStreetMap non raggiungibile (${lastError?.message ?: "rete"}). Riprova più tardi.")
    }

    private fun post(server: String, query: String): String {
        val c = URL(server).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 100_000
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("User-Agent", "SmartParkingAlpha/0.3 (demo app)")
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write(("data=" + URLEncoder.encode(query, "UTF-8")).toByteArray()) }
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}
