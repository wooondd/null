package it.smartparking.backend

import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import it.smartparking.backend.db.query
import it.smartparking.backend.notify.LoggingPushNotifier
import it.smartparking.backend.payments.CaptureResponse
import it.smartparking.backend.payments.PspResult
import it.smartparking.backend.sessions.CaptureBody
import it.smartparking.backend.sessions.SessionView
import it.smartparking.backend.sessions.StartBody
import it.smartparking.backend.sessions.StopBody
import it.smartparking.backend.sessions.ExtendBody
import it.smartparking.core.operator.OperatorResult
import it.smartparking.core.operator.OperatorSessionStatus
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class SessionTest {
    private suspend fun HttpClient.start(r: Ready, b: StartBody): HttpResponse =
        postJson("/v1/sessions/start", r.token, json.encodeToString(StartBody.serializer(), b))

    private suspend fun HttpResponse.result(): OperatorResult = json.decodeFromString(OperatorResult.serializer(), bodyAsText())

    private suspend fun HttpClient.view(r: Ready, id: String) =
        json.decodeFromString(SessionView.serializer(), getAuth("/v1/sessions/$id", r.token).bodyAsText())

    private suspend fun HttpClient.stop(r: Ready, id: String, env: TestEnv, key: String = "$id:stop:1") =
        postJson("/v1/sessions/$id/stop", r.token, json.encodeToString(StopBody.serializer(), StopBody(key, env.clock.now())))

    private suspend fun HttpClient.capture(r: Ready, id: String, amount: Long) =
        postJson("/v1/sessions/$id/capture", r.token, json.encodeToString(CaptureBody.serializer(), CaptureBody("$id:capture", amount)))
            .let { json.decodeFromString(CaptureResponse.serializer(), it.bodyAsText()) }

    @Test fun `avvio confermato dal gestore con pre-autorizzazione`() = withApp { env, c ->
        val r = c.readyUser()
        val b = startBody(r)
        val res = c.start(r, b)
        assertEquals(HttpStatusCode.OK, res.status)
        assertIs<OperatorResult.Confirmed>(res.result())
        assertEquals("ACTIVE", c.view(r, b.sessionId).status)
        // Autorizzazione pari al tetto di spesa predefinito (10,00 €).
        assertEquals(listOf(1000L), env.psp.operations.values.map { (it as PspResult.Succeeded).amountCents })
    }

    @Test fun `ripetizione idempotente non crea sessioni doppie`() = withApp { env, c ->
        val r = c.readyUser()
        val b = startBody(r)
        val first = c.start(r, b).result()
        val second = c.start(r, b).result()
        assertEquals(first, second)
        assertEquals(1, env.operator.createdSessions)
        assertEquals(1, env.psp.operations.size)
        // Stessa chiave, corpo diverso: rifiutato.
        assertEquals(HttpStatusCode.UnprocessableEntity, c.start(r, b.copy(zoneId = "Z2")).status)
    }

    @Test fun `posizione fuori zona, zona ignota e orario implausibile`() = withApp { env, c ->
        val r = c.readyUser()
        val far = c.start(r, startBody(r, lat = 41.95)).result()
        assertEquals("POSITION_OUTSIDE_ZONE", (far as OperatorResult.Rejected).code)
        val unknown = c.start(r, startBody(r).copy(zoneId = "NOPE")).result()
        assertEquals("UNKNOWN_ZONE", (unknown as OperatorResult.Rejected).code)
        assertEquals(HttpStatusCode.UnprocessableEntity, c.start(r, startBody(r, startAt = T0 - 30.minutes)).status)
        assertEquals(0, env.operator.createdSessions)
        assertEquals(0, env.psp.operations.size)
    }

    @Test fun `una sola sosta aperta per veicolo`() = withApp { env, c ->
        val r = c.readyUser()
        assertIs<OperatorResult.Confirmed>(c.start(r, startBody(r)).result())
        val second = c.start(r, startBody(r)).result()
        assertEquals("OPEN_SESSION_EXISTS", (second as OperatorResult.Rejected).code)
        assertEquals(1, env.operator.createdSessions)
    }

    @Test fun `senza metodo di pagamento nessun avvio`() = withApp { env, c ->
        c.importPack()
        val token = c.login()
        val v = c.postJson("/v1/me/vehicles", token, """{"name":"Panda","plate":"AB123CD"}""").bodyAsText()
        val vid = json.decodeFromString(it.smartparking.backend.users.VehicleDto.serializer(), v).id
        val r = Ready(token, vid)
        assertEquals("NO_PAYMENT_METHOD", (c.start(r, startBody(r)).result() as OperatorResult.Rejected).code)
        assertEquals(0, env.operator.createdSessions)
    }

    @Test fun `carta rifiutata - sosta non avviata`() = withApp { env, c ->
        val r = c.readyUser(paymentRef = "sim_declined")
        val b = startBody(r)
        assertEquals("PAYMENT_DECLINED", (c.start(r, b).result() as OperatorResult.Rejected).code)
        assertEquals("FAILED", c.view(r, b.sessionId).status)
        assertEquals(0, env.operator.createdSessions)
    }

    @Test fun `stop, importo del gestore e addebito unico`() = withApp { env, c ->
        val r = c.readyUser()
        val b = startBody(r)
        c.start(r, b)
        env.clock.advance(60.minutes)
        val stop = c.stop(r, b.sessionId, env).result() as OperatorResult.Confirmed
        assertEquals(120L, stop.finalAmountCents) // 1,20 €/h × 60 min
        // Lo stop ripetuto con un'altra chiave non riaddebita né cambia l'importo.
        assertEquals(120L, (c.stop(r, b.sessionId, env, "${b.sessionId}:stop:2").result() as OperatorResult.Confirmed).finalAmountCents)

        // L'importo inviato dal client è ignorato: fa fede quello del gestore.
        val cap = c.capture(r, b.sessionId, 1)
        assertEquals("CAPTURED", cap.status)
        assertEquals(120L, cap.amountCents)
        assertEquals(cap, c.capture(r, b.sessionId, 120))
        assertEquals(1, env.psp.operations.keys.count { it.endsWith(":capture") })
        assertEquals("SETTLED", c.view(r, b.sessionId).status)
        val audit = env.services.db.txBlocking { query("SELECT action FROM audit_log") { it.getString(1) } }
        assertTrue("CLIENT_AMOUNT_MISMATCH" in audit)
    }

    @Test fun `stop nel futuro limitato all ora corrente`() = withApp { env, c ->
        val r = c.readyUser()
        val b = startBody(r)
        c.start(r, b)
        env.clock.advance(30.minutes)
        val res = c.postJson("/v1/sessions/${b.sessionId}/stop", r.token,
            json.encodeToString(StopBody.serializer(), StopBody("k-future-stop", env.clock.now() + 600.minutes))).result()
        assertEquals(60L, (res as OperatorResult.Confirmed).finalAmountCents)
    }

    @Test fun `estensione oltre il limite di durata rifiutata`() = withApp { _, c ->
        val r = c.readyUser()
        c.putJson("/v1/me/policy", r.token, """{"maxDurationMinutes":60,"maxSpendCents":1000}""")
        val b = startBody(r)
        c.start(r, b)
        val res = c.postJson("/v1/sessions/${b.sessionId}/extend", r.token,
            json.encodeToString(ExtendBody.serializer(), ExtendBody("k-extend-1", 90))).result()
        assertEquals("SAFETY_LIMIT", (res as OperatorResult.Rejected).code)
        // Entro i limiti: confermata dal gestore.
        val ok = c.postJson("/v1/sessions/${b.sessionId}/extend", r.token,
            json.encodeToString(ExtendBody.serializer(), ExtendBody("k-extend-2", 60))).result()
        assertEquals(T0 + 60.minutes, (ok as OperatorResult.Confirmed).paidUntil)
    }

    @Test fun `isolamento tra utenti`() = withApp { _, c ->
        val r = c.readyUser()
        val b = startBody(r)
        c.start(r, b)
        val bob = Ready(c.login("bob"), r.vehicleId)
        assertEquals(HttpStatusCode.NotFound, c.getAuth("/v1/sessions/${b.sessionId}", bob.token).status)
        assertEquals(HttpStatusCode.NotFound, c.stop(bob, b.sessionId, TestEnv()).status)
        // Il veicolo non appartiene a bob.
        assertEquals(HttpStatusCode.NotFound, c.start(bob, startBody(bob)).status)
        assertEquals("[]", c.getAuth("/v1/sessions", bob.token).bodyAsText())
    }

    @Test fun `risposta persa - mai dichiarata attiva finche non riconciliata`() = withApp { env, c ->
        val r = c.readyUser()
        val b = startBody(r)
        env.operator.nextLostResponse = true
        assertIs<OperatorResult.Unknown>(c.start(r, b).result())
        assertEquals("UNCERTAIN", c.view(r, b.sessionId).status)
        // Lo stato interroga il gestore: la sosta era partita davvero.
        val st = json.decodeFromString(OperatorSessionStatus.serializer(), c.getAuth("/v1/sessions/${b.sessionId}/status", r.token).bodyAsText())
        assertTrue(st.active)
        assertEquals("ACTIVE", c.view(r, b.sessionId).status)
        // Il nuovo tentativo con la stessa chiave restituisce la conferma, senza duplicati.
        assertIs<OperatorResult.Confirmed>(c.start(r, b).result())
        assertEquals(1, env.operator.createdSessions)
    }

    @Test fun `gestore senza traccia - stato 404 e sosta fallita`() = withApp { env, c ->
        val r = c.readyUser()
        val b = startBody(r)
        env.operator.nextFailure = OperatorResult.Unknown("timeout")
        assertIs<OperatorResult.Unknown>(c.start(r, b).result())
        assertEquals(HttpStatusCode.NotFound, c.getAuth("/v1/sessions/${b.sessionId}/status", r.token).status)
        assertEquals("FAILED", c.view(r, b.sessionId).status)
        // La pre-autorizzazione viene annullata dal riconciliatore.
        env.clock.advance(31.minutes)
        env.services.reconciler.runOnce()
        assertTrue(env.psp.operations.keys.any { it.endsWith(":void") })
    }

    @Test fun `stop di sicurezza dal riconciliatore e addebito`() = withApp { env, c ->
        val r = c.readyUser()
        c.putJson("/v1/me/policy", r.token, """{"maxDurationMinutes":15,"maxSpendCents":1000}""")
        val b = startBody(r)
        c.start(r, b)
        env.clock.advance(20.minutes)
        assertEquals(0, env.services.reconciler.runOnce().safetyStops) // entro la tolleranza
        env.clock.advance(11.minutes)
        assertEquals(1, env.services.reconciler.runOnce().safetyStops)
        val v = c.view(r, b.sessionId)
        assertEquals("STOPPED", v.status)
        assertEquals(T0 + 15.minutes, v.stopAt)
        assertEquals(30L, v.finalAmountCents)
        assertEquals("SAFETY_STOP", (env.services.push as LoggingPushNotifier).sent.single().second)
        env.clock.advance(31.minutes)
        assertEquals(1, env.services.reconciler.runOnce().captured)
        assertEquals("SETTLED", c.view(r, b.sessionId).status)
    }

    @Test fun `cancellazione account - bloccata con sosta aperta, poi anonimizzata`() = withApp { env, c ->
        val r = c.readyUser()
        val b = startBody(r)
        c.start(r, b)
        assertEquals(HttpStatusCode.Conflict, c.delete("/v1/me") { bearerAuth(r.token) }.status)
        env.clock.advance(10.minutes)
        c.stop(r, b.sessionId, env)
        c.capture(r, b.sessionId, 0)
        assertEquals(HttpStatusCode.NoContent, c.delete("/v1/me") { bearerAuth(r.token) }.status)
        val rows = env.services.db.txBlocking {
            query("SELECT user_id, vehicle_id FROM parking_session") { listOf(it.getObject(1), it.getObject(2)) }
        }
        assertNull(rows.single()[0]); assertNull(rows.single()[1])
        assertEquals(0, env.services.db.txBlocking { query("SELECT 1 FROM vehicle") { 1 } }.size)
    }
}
