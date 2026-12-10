package it.smartparking.backend.zones

import it.smartparking.backend.ZoneSigner
import it.smartparking.backend.db.Database
import it.smartparking.backend.db.query
import it.smartparking.backend.db.queryOne
import it.smartparking.backend.db.update
import it.smartparking.backend.users.ConflictException
import it.smartparking.backend.users.NotFoundException
import it.smartparking.backend.users.ValidationException
import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.zone.ParkingZone
import it.smartparking.core.zone.ZonePack
import kotlinx.datetime.Clock
import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class PackSummary(
    val packId: String,
    val dataVersion: String,
    val municipalityCode: String,
    val municipalityName: String,
    /** [minLat, minLon, maxLat, maxLon]: permette al dispositivo di scegliere i pacchetti senza inviare la posizione. */
    val bbox: List<Double>,
)

@Serializable
data class SignedPack(val content: String, val signature: String, val keyId: String)

@Serializable
data class PublicKeyInfo(val keyId: String, val algorithm: String, val publicKey: String)

/**
 * Pacchetti zone: import (amministrazione), validazione geometrica con PostGIS, firma Ed25519 e
 * distribuzione ai dispositivi. Il server usa le stesse classi di dominio del dispositivo.
 */
class ZoneService(private val db: Database, private val signer: ZoneSigner, private val clock: Clock) {

    private val cache = ConcurrentHashMap<String, Pair<String, ParkingZone>>() // zoneId → (dataVersion, zona)

    suspend fun import(json: String): PackSummary {
        val pack = try { ZonePack.parse(json) } catch (e: Exception) { throw ValidationException("Pacchetto non leggibile: ${e.message}") }
        val zones = try { pack.toDomain() } catch (e: Exception) { throw ValidationException("Pacchetto non valido: ${e.message}") }
        if (zones.isEmpty()) throw ValidationException("Pacchetto senza zone")
        if (zones.map { it.id }.toSet().size != zones.size) throw ValidationException("ID zona duplicati")

        val canonical = ZonePack.encode(pack) // il contenuto firmato è esattamente quello distribuito
        val all = zones.flatMap { it.polygon.outer }
        val bbox = listOf(all.minOf { it.lat }, all.minOf { it.lon }, all.maxOf { it.lat }, all.maxOf { it.lon })

        db.tx {
            for (z in zones) {
                val wkt = wkt(z)
                val reason = queryOne("SELECT ST_IsValidReason(ST_GeomFromText(?, 4326)) AS r", wkt) { it.getString("r") }
                if (reason != "Valid Geometry") throw ValidationException("Zona ${z.id}: geometria non valida ($reason)")
                val owner = queryOne("SELECT pack_id FROM zone WHERE id = ?", z.id) { it.getString("pack_id") }
                if (owner != null && owner != pack.packId) throw ConflictException("La zona ${z.id} appartiene al pacchetto $owner")
            }
            update("DELETE FROM zone_pack WHERE pack_id = ?", pack.packId)
            update(
                """INSERT INTO zone_pack(pack_id, data_version, municipality_code, municipality_name, content, signature, key_id, bbox, imported_at)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ST_MakeEnvelope(?, ?, ?, ?, 4326), ?)""",
                pack.packId, pack.dataVersion, pack.municipalityCode, pack.municipalityName, canonical,
                signer.sign(canonical), signer.keyId, bbox[1], bbox[0], bbox[3], bbox[2], clock.now(),
            )
            for (z in zones) {
                update(
                    "INSERT INTO zone(id, pack_id, name, operator_id, source, geom) VALUES (?, ?, ?, ?, ?, ST_GeomFromText(?, 4326))",
                    z.id, pack.packId, z.name, z.operatorId, z.source.name, wkt(z),
                )
            }
        }
        zones.forEach { cache.remove(it.id) }
        return PackSummary(pack.packId, pack.dataVersion, pack.municipalityCode, pack.municipalityName, bbox)
    }

    suspend fun list(): List<PackSummary> = db.tx {
        query(
            """SELECT pack_id, data_version, municipality_code, municipality_name,
                      ST_YMin(bbox) a, ST_XMin(bbox) b, ST_YMax(bbox) c, ST_XMax(bbox) d FROM zone_pack ORDER BY pack_id""",
        ) {
            PackSummary(
                it.getString("pack_id"), it.getString("data_version"), it.getString("municipality_code"), it.getString("municipality_name"),
                listOf(it.getDouble("a"), it.getDouble("b"), it.getDouble("c"), it.getDouble("d")),
            )
        }
    }

    suspend fun get(packId: String): SignedPack = db.tx {
        queryOne("SELECT content, signature, key_id FROM zone_pack WHERE pack_id = ?", packId) {
            SignedPack(it.getString("content"), it.getString("signature"), it.getString("key_id"))
        } ?: throw NotFoundException("Pacchetto inesistente")
    }

    /** Zona già caricata in memoria (per calcoli sincroni, es. gestore simulato). */
    fun cached(zoneId: String): ParkingZone? = cache[zoneId]?.second

    fun publicKey() = PublicKeyInfo(signer.keyId, "Ed25519", signer.publicKeyBase64)

    /** Zona di dominio (tariffe incluse), letta dal pacchetto e messa in cache per versione. */
    suspend fun zone(zoneId: String): ParkingZone? {
        val row = db.tx {
            queryOne("SELECT p.content, p.data_version FROM zone z JOIN zone_pack p ON p.pack_id = z.pack_id WHERE z.id = ?", zoneId) {
                it.getString("data_version") to it.getString("content")
            }
        } ?: return null
        cache[zoneId]?.takeIf { it.first == row.first }?.let { return it.second }
        val zone = ZonePack.parse(row.second).toDomain().first { it.id == zoneId }
        cache[zoneId] = row.first to zone
        return zone
    }

    /**
     * Controllo di plausibilità lato server: il punto dichiarato dal dispositivo deve essere nella
     * zona o entro l'incertezza GPS dichiarata (max 50 m). Non sostituisce il matching sul dispositivo.
     */
    suspend fun isPlausible(zoneId: String, point: GeoPoint, accuracyMeters: Double): Boolean = db.tx {
        queryOne(
            "SELECT ST_DWithin(geom::geography, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, ?) AS ok FROM zone WHERE id = ?",
            point.lon, point.lat, accuracyMeters.coerceIn(0.0, 50.0), zoneId,
        ) { it.getBoolean("ok") } ?: false
    }

    private fun wkt(z: ParkingZone): String {
        fun ring(r: List<GeoPoint>) = (r + r.first()).distinct().let { pts -> (pts + pts.first()) }
            .joinToString(", ", "(", ")") { "${it.lon} ${it.lat}" }
        return "POLYGON(" + (listOf(z.polygon.outer) + z.polygon.holes).joinToString(", ") { ring(it) } + ")"
    }
}
