package it.smartparking.backend

import com.auth0.jwk.Jwk
import com.auth0.jwk.JwkProvider
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import it.smartparking.backend.auth.AuthException
import it.smartparking.backend.auth.OidcIdentityVerifier
import it.smartparking.backend.auth.TokenPair
import kotlinx.coroutines.runBlocking
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.hours

class AuthTest {
    private suspend fun io.ktor.client.HttpClient.loginPair(sub: String) =
        post("/v1/auth/login") { contentType(ContentType.Application.Json); setBody(mapOf("idToken" to "dev:$sub")) }
            .let { json.decodeFromString(TokenPair.serializer(), it.bodyAsText()) }

    private suspend fun io.ktor.client.HttpClient.refresh(token: String) =
        post("/v1/auth/refresh") { contentType(ContentType.Application.Json); setBody(mapOf("refreshToken" to token)) }

    @Test fun `login emette token e protegge le API`() = withApp { _, c ->
        assertEquals(HttpStatusCode.Unauthorized, c.get("/v1/me").status)
        val p = c.loginPair("alice")
        assertEquals(HttpStatusCode.OK, c.getAuth("/v1/me", p.accessToken).status)
        // Stesso soggetto → stesso utente.
        val me1 = c.getAuth("/v1/me", p.accessToken).bodyAsText()
        val me2 = c.getAuth("/v1/me", c.loginPair("alice").accessToken).bodyAsText()
        assertEquals(me1, me2)
    }

    @Test fun `token di accesso scaduto rifiutato`() = withApp { env, c ->
        val p = c.loginPair("alice")
        env.clock.advance(25.hours)
        assertEquals(HttpStatusCode.Unauthorized, c.getAuth("/v1/me", p.accessToken).status)
    }

    @Test fun `token non dev rifiutato senza provider`() = withApp { _, c ->
        val r = c.post("/v1/auth/login") { contentType(ContentType.Application.Json); setBody(mapOf("idToken" to "garbage")) }
        assertEquals(HttpStatusCode.Unauthorized, r.status)
    }

    @Test fun `rotazione del refresh e revoca della famiglia al riuso`() = withApp { _, c ->
        val p1 = c.loginPair("alice")
        val r2 = c.refresh(p1.refreshToken)
        assertEquals(HttpStatusCode.OK, r2.status)
        val p2 = json.decodeFromString(TokenPair.serializer(), r2.bodyAsText())
        // Riuso del vecchio token: indice di furto → famiglia revocata.
        assertEquals(HttpStatusCode.Unauthorized, c.refresh(p1.refreshToken).status)
        // Anche il token "buono" più recente ora è revocato.
        assertEquals(HttpStatusCode.Unauthorized, c.refresh(p2.refreshToken).status)
    }

    @Test fun `logout revoca i refresh token`() = withApp { _, c ->
        val p = c.loginPair("alice")
        assertEquals(HttpStatusCode.NoContent, c.postJson("/v1/auth/logout", p.accessToken, "{}").status)
        assertEquals(HttpStatusCode.Unauthorized, c.refresh(p.refreshToken).status)
    }

    @Test fun `verifica OIDC con JWKS`(): Unit = runBlocking {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.genKeyPair()
        val pub = kp.public as RSAPublicKey
        fun b64(b: java.math.BigInteger) = Base64.getUrlEncoder().withoutPadding().encodeToString(b.toByteArray().dropWhile { it == 0.toByte() }.toByteArray())
        val jwk = Jwk.fromValues(mapOf("kty" to "RSA", "kid" to "k1", "alg" to "RS256", "use" to "sig", "n" to b64(pub.modulus), "e" to b64(pub.publicExponent)))
        val provider = OidcProvider("https://idp.example.test", "https://idp.example.test/jwks", "app-client")
        val verifier = OidcIdentityVerifier(listOf(provider)) { JwkProvider { kid -> if (kid == "k1") jwk else error("kid") } }
        val alg = Algorithm.RSA256(pub, kp.private as RSAPrivateKey)
        fun token(aud: String, exp: Date = Date(System.currentTimeMillis() + 60_000)) =
            JWT.create().withKeyId("k1").withIssuer(provider.issuer).withAudience(aud).withSubject("sub-42").withExpiresAt(exp).sign(alg)

        assertEquals("sub-42", verifier.verify(token("app-client")).subject)
        assertFailsWith<AuthException> { verifier.verify(token("altra-app")) }
        assertFailsWith<AuthException> { verifier.verify(token("app-client", Date(System.currentTimeMillis() - 120_000))) }
        val other = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.genKeyPair()
        val forged = JWT.create().withKeyId("k1").withIssuer(provider.issuer).withAudience("app-client").withSubject("x")
            .sign(Algorithm.RSA256(other.public as RSAPublicKey, other.private as RSAPrivateKey))
        assertFailsWith<AuthException> { verifier.verify(forged) }
    }
}
