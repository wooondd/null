package it.smartparking.backend

import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import it.smartparking.core.api.*
import it.smartparking.core.detection.VehicleEvidence
import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.geo.LocationFix
import it.smartparking.core.persistence.JvmDatabase
import it.smartparking.core.persistence.SessionStore
import it.smartparking.core.remote.AccountSpec
import it.smartparking.core.remote.BackendAccount
import it.smartparking.core.remote.BackendClient
import it.smartparking.core.remote.BackendOperatorGateway
import it.smartparking.core.remote.BackendPaymentProcessor
import it.smartparking.core.remote.HttpResponse
import it.smartparking.core.remote.HttpTransport
import it.smartparking.core.remote.InMemoryCredentialStore
import it.smartparking.core.remote.StartContext
import it.smartparking.core.runtime.DefaultCommandExecutor
import it.smartparking.core.runtime.Notifier
import it.smartparking.core.runtime.SessionRuntime
import it.smartparking.core.session.NotificationKind
import it.smartparking.core.session.ParkingSession
import it.smartparking.core.session.SessionEvent
import it.smartparking.core.session.SessionId
import it.smartparking.core.session.SessionState
import it.smartparking.core.session.UserNotification
import it.smartparking.core.zone.VehicleType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/**
 * Dispositivo completo (macchina a stati, database locale, outbox, client HTTP) contro il server
 * reale: verifica che il contratto condiviso funzioni nei due sensi.
 */
class DeviceIntegrationTest {

    /** Trasporto verso il server di test, con guasti di rete iniettabili. */
    private class TestTransport(private val http: HttpClient) : HttpTransport {
        var offline = false
        /** La richiesta arriva al server ma la risposta si perde (il caso più insidioso). */
        var loseResponseFor: String? = null
        override suspend fun send(method: String, path: String, body: String?, bearerToken: String?): HttpResponse {
            if (offline) throw java.io.IOException("rete assente (simulata)")
            val r = http.request(path) {
                this.method = HttpMethod.parse(method)
                bearerToken?.let { bearerAuth(it) }
                if (body != null) { contentType(ContentType.Application.Json); setBody(body) }
            }
            if (loseResponseFor != null && path.endsWith(loseResponseFor!!)) {
                loseResponseFor = null
                throw java.io.IOException("risposta persa (simulata)")
            }
            return HttpResponse(r.status.value, r.bodyAsText())
        }
    }

    private class Device(env: TestEnv, http: HttpClient, val spec: AccountSpec) {
        val transport = TestTransport(http)
        val client = BackendClient(transport, InMemoryCredentialStore()) { "dev:device-user" }
        val store = SessionStore(JvmDatabase.open())
        val shown = mutableListOf<NotificationKind>()
        val gateway = BackendOperatorGateway(
            client, BackendAccount(client),
            contextFor = { id ->
                store.load(SessionId(id))?.first?.let {
                    StartContext("Panda", it.plate, VehicleType.CAR, it.parkFix.point.lat, it.parkFix.point.lon, it.parkFix.accuracyMeters, spec)
                }
            },
            operatorId = "SIMULATED", serverSimulation = { true },
        )
        val runtime = SessionRuntime(
            store,
            DefaultCommandExecutor({ gateway }, BackendPaymentProcessor(client) { true },
                object : Notifier { override suspend fun show(notification: UserNotification, id: String) { shown += notification.kind } },
                env.clock),
            env.clock,
        )

        fun newSession(lat: Double = 41.9, lon: Double = 12.5) = ParkingSession(
            id = SessionId.random(), vehicleId = "local-1", plate = "ab 123 cd",
            parkFix = LocationFix(GeoPoint(lat, lon), 8.0, T0), parkedAt = T0, evidence = VehicleEvidence.LINKED_VEHICLE,
        )
    }

    private val authorized = AccountSpec(240, 1000, "sim_card", "Carta simulata")

    private suspend fun HttpClient.serverView(d: Device, id: SessionId): SessionView {
        val token = d.client.call("GET", "/v1/sessions/${id.value}")
        return json.decodeFromString(SessionView.serializer(), token.body)
    }

    @Test fun `sosta completa dal dispositivo al server con addebito unico`() = withApp { env, c ->
        c.importPack()
        val d = Device(env, client, authorized)
        val s = d.newSession()
        d.runtime.create(s)
        d.runtime.dispatch(s.id, SessionEvent.AutoStartDecided("Z1", "SIMULATED", T0))
        d.runtime.processDue()
        assertEquals(SessionState.ACTIVE, d.runtime.session(s.id)!!.state)
        assertEquals("ACTIVE", c.serverView(d, s.id).status)

        env.clock.advance(60.minutes)
        d.runtime.dispatch(s.id, SessionEvent.ReturnDetected(env.clock.now()))
        d.runtime.dispatch(s.id, SessionEvent.UserConfirmedEnd(env.clock.now()))
        d.runtime.processDue()

        val done = d.runtime.session(s.id)!!
        assertEquals(SessionState.SETTLED, done.state)
        assertEquals(120L, done.settledAmountCents)
        val server = c.serverView(d, s.id)
        assertEquals("SETTLED", server.status)
        assertEquals(120L, server.capturedCents)
        assertEquals(1, env.psp.operations.keys.count { it.endsWith(":capture") })
        assertEquals(1, env.operator.createdSessions)
    }

    @Test fun `rifiuto del server - la sosta non risulta mai attiva sul dispositivo`() = withApp { env, c ->
        c.importPack()
        val d = Device(env, client, authorized.copy(paymentMethodRef = null))
        val s = d.newSession()
        d.runtime.create(s)
        d.runtime.dispatch(s.id, SessionEvent.AutoStartDecided("Z1", "SIMULATED", T0))
        d.runtime.processDue()
        val local = d.runtime.session(s.id)!!
        assertEquals(SessionState.START_FAILED, local.state)
        assertTrue(local.lastError.orEmpty().contains("pagamento"), local.lastError)
        assertEquals(0, env.operator.createdSessions)
    }

    @Test fun `risposta persa all'avvio - riconciliata senza duplicati`() = withApp { env, c ->
        c.importPack()
        val d = Device(env, client, authorized)
        val s = d.newSession()
        d.runtime.create(s)
        d.transport.loseResponseFor = "/v1/sessions/start"
        d.runtime.dispatch(s.id, SessionEvent.AutoStartDecided("Z1", "SIMULATED", T0))
        d.runtime.processDue()
        repeat(5) {
            env.clock.advance(1.minutes)
            d.runtime.processDue()
        }
        assertEquals(SessionState.ACTIVE, d.runtime.session(s.id)!!.state)
        assertEquals(1, env.operator.createdSessions)
        assertEquals(1, env.psp.operations.size)
    }

    @Test fun `rete assente all'avvio - nessuna sosta fantasma`() = withApp { env, c ->
        c.importPack()
        val d = Device(env, client, authorized)
        val s = d.newSession()
        d.runtime.create(s)
        d.transport.offline = true
        d.runtime.dispatch(s.id, SessionEvent.AutoStartDecided("Z1", "SIMULATED", T0))
        d.runtime.processDue()
        assertEquals(SessionState.START_UNCERTAIN, d.runtime.session(s.id)!!.state)
        d.transport.offline = false
        repeat(5) {
            env.clock.advance(1.minutes)
            d.runtime.processDue()
        }
        // Il server non ha mai ricevuto l'avvio: il dispositivo lo sa e non dichiara la sosta.
        val st = d.runtime.session(s.id)!!.state
        assertNotEquals(SessionState.ACTIVE, st)
        assertEquals(0, env.operator.createdSessions)
        assertTrue(NotificationKind.values().any { it in d.shown })
    }
}
