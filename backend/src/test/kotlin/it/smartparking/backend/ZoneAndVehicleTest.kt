package it.smartparking.backend

import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import it.smartparking.backend.db.query
import it.smartparking.backend.zones.PackSummary
import it.smartparking.backend.zones.PublicKeyInfo
import it.smartparking.backend.zones.SignedPack
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ZoneAndVehicleTest {
    @Test fun `import, elenco e firma verificabile`() = withApp { _, c ->
        assertEquals(HttpStatusCode.Created, c.importPack().status)
        val list = json.decodeFromString(ListSerializer(PackSummary.serializer()), c.get("/v1/zones/packs").bodyAsText())
        assertEquals(listOf("TEST-ROMA"), list.map { it.packId })
        assertEquals(41.899, list[0].bbox[0], 1e-9)

        val pack = json.decodeFromString(SignedPack.serializer(), c.get("/v1/zones/packs/TEST-ROMA").bodyAsText())
        val key = json.decodeFromString(PublicKeyInfo.serializer(), c.get("/v1/zones/signing-key").bodyAsText())
        assertEquals(key.keyId, pack.keyId)
        assertTrue(ZoneSigner.verify(key.publicKey, pack.content, pack.signature))
        assertFalse(ZoneSigner.verify(key.publicKey, pack.content.replace("120", "999"), pack.signature))
        // Il contenuto distribuito è un pacchetto valido per il dispositivo.
        assertEquals("Z1", it.smartparking.core.zone.ZonePack.parse(pack.content).zones.single().id)
    }

    @Test fun `import vietato senza token amministrativo`() = withApp { _, c ->
        val r = c.post("/v1/admin/zones/packs") { bearerAuth("sbagliato"); contentType(ContentType.Application.Json); setBody(TEST_PACK) }
        assertEquals(HttpStatusCode.Forbidden, r.status)
        assertEquals(HttpStatusCode.Forbidden, c.post("/v1/admin/zones/packs") { setBody(TEST_PACK) }.status)
    }

    @Test fun `poligono auto-intersecante rifiutato`() = withApp { _, c ->
        val bowtie = TEST_PACK.replace(
            "[[41.899,12.499],[41.899,12.501],[41.901,12.501],[41.901,12.499]]",
            "[[41.899,12.499],[41.901,12.501],[41.899,12.501],[41.901,12.499]]",
        )
        assertEquals(HttpStatusCode.UnprocessableEntity, c.importPack(bowtie).status)
        assertEquals("[]", c.get("/v1/zones/packs").bodyAsText())
    }

    @Test fun `pacchetto malformato rifiutato`() = withApp { _, c ->
        assertEquals(HttpStatusCode.UnprocessableEntity, c.importPack("{\"packId\":1}").status)
    }

    @Test fun `veicoli - targa cifrata, duplicati e isolamento tra utenti`() = withApp { env, c ->
        val r = c.readyUser(importZones = false)
        // Targa normalizzata e mai in chiaro nel database.
        val stored = env.services.db.txBlocking { query("SELECT plate_encrypted, plate_hash FROM vehicle") { it.getString(1) + it.getString(2) } }
        assertEquals(1, stored.size)
        assertFalse(stored.single().contains("AB123CD"))

        val dup = c.postJson("/v1/me/vehicles", r.token, """{"name":"Altra","plate":"ab 123 cd"}""")
        assertEquals(HttpStatusCode.Conflict, dup.status)
        assertEquals(HttpStatusCode.UnprocessableEntity, c.postJson("/v1/me/vehicles", r.token, """{"name":"X","plate":"??"}""").status)

        val other = c.login("bob")
        assertEquals(HttpStatusCode.NotFound, c.delete("/v1/me/vehicles/${r.vehicleId}") { bearerAuth(other) }.status)
        assertEquals(HttpStatusCode.NoContent, c.delete("/v1/me/vehicles/${r.vehicleId}") { bearerAuth(r.token) }.status)
    }

    @Test fun `metodo di pagamento non simulato rifiutato`() = withApp { _, c ->
        val t = c.login()
        val res = c.put("/v1/me/payment-method") {
            bearerAuth(t); contentType(ContentType.Application.Json)
            setBody(mapOf("paymentMethodRef" to "pm_real_123", "label" to "Carta"))
        }
        assertEquals(HttpStatusCode.UnprocessableEntity, res.status)
    }
}
