package it.smartparking.backend.auth

import com.auth0.jwk.JwkProvider
import com.auth0.jwk.JwkProviderBuilder
import com.auth0.jwt.JWT
import com.auth0.jwt.JWTVerifier
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.JWTVerificationException
import it.smartparking.backend.AppConfig
import it.smartparking.backend.Hashing
import it.smartparking.backend.OidcProvider
import it.smartparking.backend.db.Database
import it.smartparking.backend.db.instant
import it.smartparking.backend.db.queryOne
import it.smartparking.backend.db.update
import it.smartparking.backend.db.uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.Clock
import kotlinx.datetime.toJavaInstant
import kotlinx.serialization.Serializable
import java.net.URI
import java.security.interfaces.RSAPublicKey
import java.util.Date
import java.util.UUID
import java.util.concurrent.TimeUnit

data class VerifiedIdentity(val issuer: String, val subject: String)

class AuthException(message: String) : Exception(message)

/** Verifica di un ID token emesso da un provider di identità (Sign in with Apple, Google…). */
fun interface IdentityVerifier {
    suspend fun verify(idToken: String): VerifiedIdentity
}

/**
 * Verifica OIDC: firma RS256 con le chiavi pubblicate dal provider (JWKS), issuer, audience e
 * scadenza. Solo i provider configurati sono accettati.
 */
class OidcIdentityVerifier(
    private val providers: List<OidcProvider>,
    private val jwkProviderFor: (OidcProvider) -> JwkProvider = { p ->
        JwkProviderBuilder(URI(p.jwksUrl).toURL()).cached(10, 24, TimeUnit.HOURS).rateLimited(10, 1, TimeUnit.MINUTES).build()
    },
) : IdentityVerifier {
    private val jwks = providers.associate { it.issuer to lazy { jwkProviderFor(it) } }

    override suspend fun verify(idToken: String): VerifiedIdentity = withContext(Dispatchers.IO) {
        val decoded = try { JWT.decode(idToken) } catch (e: Exception) { throw AuthException("Token non valido") }
        val provider = providers.firstOrNull { it.issuer == decoded.issuer } ?: throw AuthException("Provider non ammesso")
        val key = try {
            jwks.getValue(provider.issuer).value.get(decoded.keyId).publicKey as RSAPublicKey
        } catch (e: Exception) {
            throw AuthException("Chiave del provider non trovata")
        }
        try {
            JWT.require(Algorithm.RSA256(key, null))
                .withIssuer(provider.issuer)
                .withAudience(provider.audience)
                .acceptLeeway(30)
                .build()
                .verify(idToken)
        } catch (e: JWTVerificationException) {
            throw AuthException("Token rifiutato: ${e.message}")
        }
        VerifiedIdentity(provider.issuer, decoded.subject ?: throw AuthException("Subject mancante"))
    }
}

/** SOLO SVILUPPO/TEST: "dev:<id>" senza alcuna verifica. Vietato in produzione da [AppConfig]. */
class DevIdentityVerifier(private val delegate: IdentityVerifier) : IdentityVerifier {
    override suspend fun verify(idToken: String): VerifiedIdentity =
        if (idToken.startsWith("dev:")) VerifiedIdentity("dev", idToken.removePrefix("dev:")) else delegate.verify(idToken)
}

@Serializable
data class TokenPair(val accessToken: String, val refreshToken: String, val expiresInSeconds: Long)

class TokenService(private val config: AppConfig, private val clock: Clock) {
    private val algorithm = Algorithm.HMAC256(config.jwtSecret)

    /** Verifica con lo stesso orologio usato per emettere i token (iniettabile nei test). */
    val verifier: JWTVerifier = (JWT.require(algorithm).withIssuer(config.jwtIssuer).withAudience(AUDIENCE) as JWTVerifier.BaseVerification)
        .build(object : java.time.Clock() {
            override fun getZone(): java.time.ZoneId = java.time.ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?): java.time.Clock = this
            override fun instant(): java.time.Instant = clock.now().toJavaInstant()
        })

    fun accessToken(userId: UUID): String {
        val now = clock.now()
        return JWT.create()
            .withIssuer(config.jwtIssuer)
            .withAudience(AUDIENCE)
            .withSubject(userId.toString())
            .withIssuedAt(Date.from(now.toJavaInstant()))
            .withExpiresAt(Date.from((now + config.accessTokenTtl).toJavaInstant()))
            .sign(algorithm)
    }

    companion object { const val AUDIENCE = "smartparking-app" }
}

/**
 * Accesso e rinnovo dei token. I refresh token sono ruotati a ogni uso; il riuso di un token già
 * usato (indice di furto) revoca l'intera famiglia e costringe a un nuovo accesso.
 */
class AuthService(
    private val db: Database,
    private val identity: IdentityVerifier,
    private val tokens: TokenService,
    private val config: AppConfig,
    private val clock: Clock,
) {
    suspend fun login(idToken: String): TokenPair {
        val id = identity.verify(idToken)
        val userId = db.tx {
            queryOne("SELECT id FROM app_user WHERE identity_issuer = ? AND identity_subject = ?", id.issuer, id.subject) { it.uuid("id") }
                ?: UUID.randomUUID().also {
                    update(
                        "INSERT INTO app_user(id, identity_issuer, identity_subject, created_at) VALUES (?, ?, ?, ?)",
                        it, id.issuer, id.subject, clock.now(),
                    )
                }
        }!!
        return issue(userId, UUID.randomUUID())
    }

    suspend fun refresh(refreshToken: String): TokenPair {
        val hash = Hashing.sha256(refreshToken)
        val now = clock.now()
        val (userId, family) = db.tx {
            data class Row(val user: UUID, val family: UUID, val expires: kotlinx.datetime.Instant, val used: Boolean, val revoked: Boolean)
            val row = queryOne("SELECT * FROM refresh_token WHERE token_hash = ? FOR UPDATE", hash) {
                Row(it.uuid("user_id")!!, it.uuid("family_id")!!, it.instant("expires_at")!!, it.instant("used_at") != null, it.instant("revoked_at") != null)
            } ?: throw AuthException("Refresh token sconosciuto")
            when {
                row.revoked -> throw AuthException("Sessione revocata")
                row.used -> {
                    update("UPDATE refresh_token SET revoked_at = ? WHERE family_id = ? AND revoked_at IS NULL", now, row.family)
                    commit() // la revoca deve persistere anche se la richiesta fallisce
                    throw AuthException("Riuso del refresh token: sessione revocata")
                }
                row.expires < now -> throw AuthException("Refresh token scaduto")
            }
            update("UPDATE refresh_token SET used_at = ? WHERE token_hash = ?", now, hash)
            row.user to row.family
        }
        return issue(userId, family)
    }

    suspend fun logoutAll(userId: UUID) = db.tx {
        update("UPDATE refresh_token SET revoked_at = ? WHERE user_id = ? AND revoked_at IS NULL", clock.now(), userId)
    }

    private suspend fun issue(userId: UUID, family: UUID): TokenPair {
        val refresh = Hashing.randomToken()
        db.tx {
            update(
                "INSERT INTO refresh_token(token_hash, user_id, family_id, expires_at) VALUES (?, ?, ?, ?)",
                Hashing.sha256(refresh), userId, family, clock.now() + config.refreshTokenTtl,
            )
        }
        return TokenPair(tokens.accessToken(userId), refresh, config.accessTokenTtl.inWholeSeconds)
    }
}
