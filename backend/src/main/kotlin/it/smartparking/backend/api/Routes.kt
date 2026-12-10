package it.smartparking.backend.api

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import it.smartparking.backend.AppConfig
import it.smartparking.backend.auth.AuthService
import it.smartparking.backend.sessions.CaptureBody
import it.smartparking.backend.sessions.ExtendBody
import it.smartparking.backend.sessions.SessionService
import it.smartparking.backend.sessions.StartBody
import it.smartparking.backend.sessions.StopBody
import it.smartparking.backend.users.NewVehicle
import it.smartparking.backend.users.NotFoundException
import it.smartparking.backend.users.PolicyUpdate
import it.smartparking.backend.users.PushTokenUpdate
import it.smartparking.backend.users.UserService
import it.smartparking.backend.users.ValidationException
import it.smartparking.backend.zones.ZoneService
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.util.UUID

@Serializable
data class LoginBody(val idToken: String)

@Serializable
data class RefreshBody(val refreshToken: String)

@Serializable
data class PaymentMethodBody(val paymentMethodRef: String, val label: String)

val AUTH_LIMIT = RateLimitName("auth")
val API_LIMIT = RateLimitName("api")

fun ApplicationCall.userId(): UUID = UUID.fromString(principal<JWTPrincipal>()!!.subject)

private fun ApplicationCall.uuidParam(name: String): UUID =
    try { UUID.fromString(parameters[name]) } catch (e: Exception) { throw NotFoundException() }

fun Route.apiRoutes(config: AppConfig, auth: AuthService, users: UserService, zones: ZoneService, sessions: SessionService) {
    get("/health") { call.respond(mapOf("status" to "ok", "simulation" to config.simulation.toString())) }

    route("/v1") {
        rateLimit(AUTH_LIMIT) {
            post("/auth/login") { call.respond(auth.login(call.receive<LoginBody>().idToken)) }
            post("/auth/refresh") { call.respond(auth.refresh(call.receive<RefreshBody>().refreshToken)) }
        }

        // Pacchetti zone: pubblici, nessuna posizione richiesta.
        get("/zones/packs") { call.respond(zones.list()) }
        get("/zones/packs/{id}") { call.respond(zones.get(call.parameters["id"]!!)) }
        get("/zones/signing-key") { call.respond(zones.publicKey()) }

        post("/admin/zones/packs") {
            val token = call.request.headers["Authorization"]?.removePrefix("Bearer ")
            if (token == null || !MessageDigest.isEqual(token.toByteArray(), config.adminToken.toByteArray())) {
                return@post call.respond(HttpStatusCode.Forbidden, ErrorBody("FORBIDDEN", "Accesso amministrativo negato"))
            }
            call.respond(HttpStatusCode.Created, zones.import(call.receiveText()))
        }

        authenticate("app") {
            rateLimit(API_LIMIT) {
                get("/me") { call.respond(users.profile(call.userId())) }
                delete("/me") {
                    users.deleteAccount(call.userId())
                    call.respond(HttpStatusCode.NoContent)
                }
                post("/auth/logout") {
                    auth.logoutAll(call.userId())
                    call.respond(HttpStatusCode.NoContent)
                }
                put("/me/policy") {
                    users.updatePolicy(call.userId(), call.receive<PolicyUpdate>())
                    call.respond(users.profile(call.userId()))
                }
                put("/me/push-token") {
                    users.setPushToken(call.userId(), call.receive<PushTokenUpdate>())
                    call.respond(HttpStatusCode.NoContent)
                }
                put("/me/payment-method") {
                    // Fase 2: solo riferimenti simulati. In Fase 3 il riferimento arriva dal PSP (SetupIntent confermato).
                    val b = call.receive<PaymentMethodBody>()
                    if (!config.simulation || !b.paymentMethodRef.startsWith("sim_")) throw ValidationException("Metodo di pagamento non supportato")
                    users.setPaymentMethod(call.userId(), b.paymentMethodRef, b.label)
                    call.respond(users.profile(call.userId()))
                }
                post("/me/vehicles") { call.respond(HttpStatusCode.Created, users.addVehicle(call.userId(), call.receive<NewVehicle>())) }
                delete("/me/vehicles/{id}") {
                    users.deleteVehicle(call.userId(), call.uuidParam("id"))
                    call.respond(HttpStatusCode.NoContent)
                }

                route("/sessions") {
                    get { call.respond(sessions.history(call.userId(), call.request.queryParameters["limit"]?.toIntOrNull() ?: 50)) }
                    post("/start") { call.respond(sessions.start(call.userId(), call.receive<StartBody>())) }
                    get("/{id}") { call.respond(sessions.view(call.userId(), call.uuidParam("id"))) }
                    get("/{id}/status") {
                        val st = sessions.status(call.userId(), call.uuidParam("id"))
                        if (st == null) call.respond(HttpStatusCode.NotFound, ErrorBody("NOT_FOUND", "Sosta non presente presso il gestore"))
                        else call.respond(st)
                    }
                    post("/{id}/extend") { call.respond(sessions.extend(call.userId(), call.uuidParam("id"), call.receive<ExtendBody>())) }
                    post("/{id}/stop") { call.respond(sessions.stop(call.userId(), call.uuidParam("id"), call.receive<StopBody>())) }
                    post("/{id}/capture") { call.respond(sessions.capture(call.userId(), call.uuidParam("id"), call.receive<CaptureBody>())) }
                }
            }
        }
    }
}

@Serializable
data class ErrorBody(val code: String, val message: String)
