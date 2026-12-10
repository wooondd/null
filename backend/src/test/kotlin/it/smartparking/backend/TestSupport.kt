package it.smartparking.backend

import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import it.smartparking.backend.auth.TokenPair
import it.smartparking.backend.db.Database
import it.smartparking.backend.db.update
import it.smartparking.backend.payments.SimulatedPaymentGateway
import it.smartparking.backend.sessions.StartBody
import it.smartparking.backend.users.VehicleDto
import it.smartparking.core.operator.SimulatedParkingOperator
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.Json
import java.util.Base64
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

class MutableClock(var now: Instant) : Clock {
    override fun now() = now
    fun advance(d: Duration) { now += d }
}

object TestDb {
    val db: Database by lazy {
        Database(System.getenv("TEST_DATABASE_URL"), System.getenv("TEST_DATABASE_USER"), System.getenv("TEST_DATABASE_PASSWORD"), poolSize = 4)
            .apply { migrate() }
    }

    fun reset() = db.txBlocking {
        update("TRUNCATE audit_log, idempotency_record, payment, parking_session, zone, zone_pack, vehicle, refresh_token, app_user CASCADE")
    }
}

val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

/** Pacchetto zone SINTETICO (non rappresenta zone reali): quadrato di ~220 m attorno a 41.9000, 12.5000. */
const val TEST_PACK = """
{"packId":"TEST-ROMA","dataVersion":"2026-12-01","municipalityCode":"000000","municipalityName":"Comune di prova",
 "zones":[{"id":"Z1","name":"Zona test","operatorId":"SIMULATED",
   "outer":[[41.899,12.499],[41.899,12.501],[41.901,12.501],[41.901,12.499]],
   "bands":[{"days":[1,2,3,4,5],"from":"08:00","to":"20:00","centsPerHour":120}],
   "source":"OPERATOR_VERIFIED"}]}
"""

/** Mercoledì 9 dicembre 2026, 10:30 ora di Roma. */
val T0: Instant = LocalDateTime(2026, 12, 9, 10, 30).toInstant(TimeZone.of("Europe/Rome"))

class TestEnv(val clock: MutableClock = MutableClock(T0)) {
    val config = AppConfig(
        dbUrl = "", dbUser = "", dbPassword = "",
        jwtSecret = "test-secret-test-secret-test-secret-0123",
        devAuthEnabled = true,
        dataKeyBase64 = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() }),
        adminToken = "admin-token-for-tests",
        // I test spostano l'orologio di ore: il token di accesso deve sopravvivere.
        accessTokenTtl = 1.days,
    )
    val services = Services(config, TestDb.db, clock)
    val operator get() = services.operators.getValue("SIMULATED") as SimulatedParkingOperator
    val psp get() = services.payments as SimulatedPaymentGateway
}

fun withApp(env: TestEnv = TestEnv(), block: suspend ApplicationTestBuilder.(TestEnv, HttpClient) -> Unit) {
    TestDb.reset()
    testApplication {
        application { smartParking(env.services, runReconciler = false) }
        val client = createClient { install(ContentNegotiation) { json(json) } }
        block(env, client)
    }
}

suspend fun HttpClient.login(subject: String = "user-1"): String =
    post("/v1/auth/login") { contentType(ContentType.Application.Json); setBody(mapOf("idToken" to "dev:$subject")) }
        .let { json.decodeFromString(TokenPair.serializer(), it.bodyAsText()).accessToken }

suspend fun HttpClient.importPack(pack: String = TEST_PACK): HttpResponse =
    post("/v1/admin/zones/packs") { bearerAuth("admin-token-for-tests"); contentType(ContentType.Application.Json); setBody(pack) }

data class Ready(val token: String, val vehicleId: String)

/** Utente con veicolo, metodo di pagamento simulato e zone importate. */
suspend fun HttpClient.readyUser(subject: String = "user-1", importZones: Boolean = true, paymentRef: String = "sim_card"): Ready {
    if (importZones) importPack()
    val token = login(subject)
    val v = post("/v1/me/vehicles") {
        bearerAuth(token); contentType(ContentType.Application.Json)
        setBody(mapOf("name" to "Panda", "plate" to "AB123CD"))
    }.let { json.decodeFromString(VehicleDto.serializer(), it.bodyAsText()) }
    put("/v1/me/payment-method") {
        bearerAuth(token); contentType(ContentType.Application.Json)
        setBody(mapOf("paymentMethodRef" to paymentRef, "label" to "Carta simulata"))
    }
    return Ready(token, v.id)
}

fun startBody(r: Ready, sessionId: UUID = UUID.randomUUID(), key: String = "$sessionId:start:1", lat: Double = 41.9, lon: Double = 12.5, startAt: Instant = T0) =
    StartBody(key, sessionId.toString(), r.vehicleId, "Z1", startAt, null, lat, lon, 8.0)

suspend fun HttpClient.postJson(path: String, token: String, body: String): HttpResponse =
    post(path) { bearerAuth(token); contentType(ContentType.Application.Json); setBody(body) }

suspend fun HttpClient.getAuth(path: String, token: String): HttpResponse = get(path) { bearerAuth(token) }

suspend fun HttpClient.putJson(path: String, token: String, body: String): HttpResponse =
    put(path) { bearerAuth(token); contentType(ContentType.Application.Json); setBody(body) }
