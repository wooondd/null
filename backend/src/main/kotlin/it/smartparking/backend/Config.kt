package it.smartparking.backend

import it.smartparking.core.api.*

import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

data class OidcProvider(val issuer: String, val jwksUrl: String, val audience: String)

data class AppConfig(
    val dbUrl: String,
    val dbUser: String,
    val dbPassword: String,
    /** Segreto HMAC (≥ 32 byte) per i token di accesso. */
    val jwtSecret: String,
    val jwtIssuer: String = "smartparking",
    val accessTokenTtl: Duration = 10.minutes,
    val refreshTokenTtl: Duration = 60.days,
    val oidcProviders: List<OidcProvider> = emptyList(),
    /**
     * SOLO SVILUPPO/TEST: accetta un identificativo senza verifica. Mai abilitato in produzione:
     * l'avvio fallisce se attivo insieme a [production].
     */
    val devAuthEnabled: Boolean = false,
    val production: Boolean = false,
    /** Chiave AES-256 (base64) per cifrare le targhe; in produzione da KMS. */
    val dataKeyBase64: String,
    /** Chiave privata Ed25519 PKCS#8 (base64) per firmare i pacchetti zone; null = generata all'avvio (solo sviluppo). */
    val zoneSigningKeyBase64: String? = null,
    /** Chiave pubblica Ed25519 X.509 (base64) corrispondente, pubblicata ai dispositivi. */
    val zoneSigningPublicKeyBase64: String? = null,
    val adminToken: String,
    /** Gestori e pagamenti simulati (Fase 2). */
    val simulation: Boolean = true,
    val reconcileInterval: Duration = 1.minutes,
    /** Conservazione del punto di sosta dopo la chiusura (proposta: 13 mesi, da validare con il DPO). */
    val parkPointRetention: Duration = 395.days,
) {
    init {
        require(jwtSecret.length >= 32) { "JWT secret troppo corto" }
        require(!(production && devAuthEnabled)) { "devAuth non può essere attivo in produzione" }
        require(!(production && simulation)) { "La simulazione non può essere attiva in produzione" }
        require(!(production && zoneSigningKeyBase64 == null)) { "In produzione serve la chiave di firma delle zone" }
    }

    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()): AppConfig {
            fun req(k: String) = env[k] ?: error("Variabile d'ambiente mancante: $k")
            return AppConfig(
                dbUrl = req("DATABASE_URL"),
                dbUser = req("DATABASE_USER"),
                dbPassword = req("DATABASE_PASSWORD"),
                jwtSecret = req("JWT_SECRET"),
                oidcProviders = env["OIDC_PROVIDERS"].orEmpty().split(';').filter { it.isNotBlank() }.map {
                    val (iss, jwks, aud) = it.split('|')
                    OidcProvider(iss, jwks, aud)
                },
                devAuthEnabled = env["DEV_AUTH"] == "true",
                production = env["PRODUCTION"] == "true",
                dataKeyBase64 = req("DATA_KEY"),
                zoneSigningKeyBase64 = env["ZONE_SIGNING_KEY"],
                zoneSigningPublicKeyBase64 = env["ZONE_SIGNING_PUBLIC_KEY"],
                adminToken = req("ADMIN_TOKEN"),
                simulation = env["SIMULATION"] != "false",
            )
        }
    }
}
