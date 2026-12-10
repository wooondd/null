package it.smartparking.backend

import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.callid.CallId
import io.ktor.server.plugins.callid.callIdMdc
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import it.smartparking.backend.api.API_LIMIT
import it.smartparking.backend.api.AUTH_LIMIT
import it.smartparking.backend.api.ErrorBody
import it.smartparking.backend.api.apiRoutes
import it.smartparking.backend.auth.AuthException
import it.smartparking.backend.auth.AuthService
import it.smartparking.backend.auth.DevIdentityVerifier
import it.smartparking.backend.auth.IdentityVerifier
import it.smartparking.backend.auth.OidcIdentityVerifier
import it.smartparking.backend.auth.TokenService
import it.smartparking.backend.db.Database
import it.smartparking.backend.notify.LoggingPushNotifier
import it.smartparking.backend.notify.PushNotifier
import it.smartparking.backend.payments.PaymentGateway
import it.smartparking.backend.payments.SimulatedPaymentGateway
import it.smartparking.backend.reconcile.Reconciler
import it.smartparking.backend.sessions.RetryLaterException
import it.smartparking.backend.sessions.SessionService
import it.smartparking.backend.users.ConflictException
import it.smartparking.backend.users.NotFoundException
import it.smartparking.backend.users.UserService
import it.smartparking.backend.users.ValidationException
import it.smartparking.backend.zones.ZoneService
import it.smartparking.core.operator.ParkingOperatorGateway
import it.smartparking.core.operator.SimulatedParkingOperator
import it.smartparking.core.tariff.TariffCalculator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.datetime.Clock
import kotlinx.serialization.json.Json
import org.slf4j.event.Level
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Grafo delle dipendenze del backend; i test sostituiscono orologio, identità, gestori e PSP. */
class Services(
    val config: AppConfig,
    val db: Database,
    val clock: Clock = Clock.System,
    identityOverride: IdentityVerifier? = null,
    operatorsOverride: Map<String, ParkingOperatorGateway>? = null,
    paymentsOverride: PaymentGateway? = null,
    val push: PushNotifier = LoggingPushNotifier(),
) {
    val cipher = DataCipher(config.dataKeyBase64)
    val tokens = TokenService(config, clock)
    val identity: IdentityVerifier = identityOverride ?: OidcIdentityVerifier(config.oidcProviders).let {
        if (config.devAuthEnabled) DevIdentityVerifier(it) else it
    }
    val auth = AuthService(db, identity, tokens, config, clock)
    val users = UserService(db, cipher, clock)
    val zones = ZoneService(db, ZoneSigner(config.zoneSigningKeyBase64, config.zoneSigningPublicKeyBase64), clock)

    val operators: Map<String, ParkingOperatorGateway> = operatorsOverride ?: if (config.simulation) {
        // SIMULAZIONE: in Fase 3 qui si registrano gli adattatori dei gestori convenzionati.
        mapOf(
            "SIMULATED" to SimulatedParkingOperator(
                operatorId = "SIMULATED",
                pricing = { zoneId, start, end -> zones.cached(zoneId)?.let { TariffCalculator(it).quote(start, end).amountCents } ?: 0 },
            ),
        )
    } else emptyMap()

    val payments: PaymentGateway = paymentsOverride ?: if (config.simulation) SimulatedPaymentGateway()
    else error("Nessun PSP configurato: integrazione prevista in Fase 3")

    val sessions = SessionService(db, users, zones, operators, payments, push, clock)
    val reconciler = Reconciler(sessions, clock, config.parkPointRetention)
}

fun Application.smartParking(s: Services, runReconciler: Boolean = true) {
    install(DefaultHeaders) {
        header("X-Content-Type-Options", "nosniff")
        header("Strict-Transport-Security", "max-age=31536000; includeSubDomains")
        header("Cache-Control", "no-store")
    }
    install(CallId) {
        generate { UUID.randomUUID().toString() }
        replyToHeader("X-Request-Id")
    }
    install(CallLogging) {
        level = Level.INFO
        callIdMdc("requestId")
        // Solo metodo, percorso e stato: mai corpi, query string o coordinate.
        format { call -> "${call.request.httpMethod.value} ${call.request.path()} -> ${call.response.status()?.value}" }
    }
    install(ContentNegotiation) {
        json(Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false })
    }
    install(RateLimit) {
        register(AUTH_LIMIT) { rateLimiter(limit = 20, refillPeriod = 60.seconds) }
        register(API_LIMIT) {
            rateLimiter(limit = 120, refillPeriod = 60.seconds)
            requestKey { call -> call.request.headers["Authorization"] ?: "anon" }
        }
    }
    install(Authentication) {
        jwt("app") {
            verifier(s.tokens.verifier)
            validate { cred -> cred.payload.subject?.let { JWTPrincipal(cred.payload) } }
            challenge { _, _ -> call.respond(HttpStatusCode.Unauthorized, ErrorBody("UNAUTHORIZED", "Token mancante o scaduto")) }
        }
    }
    install(StatusPages) {
        exception<AuthException> { call, e -> call.respond(HttpStatusCode.Unauthorized, ErrorBody("UNAUTHORIZED", e.message ?: "")) }
        exception<ValidationException> { call, e -> call.respond(HttpStatusCode.UnprocessableEntity, ErrorBody("INVALID", e.message ?: "")) }
        exception<BadRequestException> { call, _ -> call.respond(HttpStatusCode.BadRequest, ErrorBody("BAD_REQUEST", "Richiesta non valida")) }
        exception<NotFoundException> { call, e -> call.respond(HttpStatusCode.NotFound, ErrorBody("NOT_FOUND", e.message ?: "")) }
        exception<ConflictException> { call, e -> call.respond(HttpStatusCode.Conflict, ErrorBody("CONFLICT", e.message ?: "")) }
        exception<RetryLaterException> { call, e ->
            call.response.headers.append("Retry-After", "10")
            call.respond(HttpStatusCode.ServiceUnavailable, ErrorBody("RETRY_LATER", e.message ?: ""))
        }
        exception<Throwable> { call, e ->
            call.application.environment.log.error("Errore non gestito", e)
            call.respond(HttpStatusCode.InternalServerError, ErrorBody("INTERNAL", "Errore interno"))
        }
    }
    routing { apiRoutes(s.config, s.auth, s.users, s.zones, s.sessions) }

    if (runReconciler) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        s.reconciler.start(scope, s.config.reconcileInterval)
        monitor.subscribe(ApplicationStopped) { scope.cancel() }
    }
}

fun main() {
    val config = AppConfig.fromEnv()
    val db = Database(config.dbUrl, config.dbUser, config.dbPassword).apply { migrate() }
    val services = Services(config, db)
    embeddedServer(Netty, port = System.getenv("PORT")?.toIntOrNull() ?: 8080) { smartParking(services) }.start(wait = true)
}
