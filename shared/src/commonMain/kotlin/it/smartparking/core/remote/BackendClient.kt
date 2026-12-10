package it.smartparking.core.remote

import it.smartparking.core.api.ErrorBody
import it.smartparking.core.api.LoginBody
import it.smartparking.core.api.RefreshBody
import it.smartparking.core.api.TokenPair
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Risposta HTTP grezza: il trasporto non interpreta lo stato. */
class HttpResponse(val status: Int, val body: String)

/**
 * Trasporto HTTP fornito dalla piattaforma (HttpURLConnection su Android, client Ktor nei test).
 * Lancia un'eccezione SOLO se la richiesta non ha ricevuto risposta (rete assente, timeout):
 * in quel caso l'esito presso il server è sconosciuto.
 */
fun interface HttpTransport {
    suspend fun send(method: String, path: String, body: String?, bearerToken: String?): HttpResponse
}

@Serializable
data class StoredTokens(val accessToken: String, val refreshToken: String)

/** Custodia dei token: su Android è cifrata con una chiave dell'Android Keystore. */
interface CredentialStore {
    fun load(): StoredTokens?
    fun save(tokens: StoredTokens?)
}

class InMemoryCredentialStore : CredentialStore {
    private var tokens: StoredTokens? = null
    override fun load() = tokens
    override fun save(tokens: StoredTokens?) { this.tokens = tokens }
}

/** Risposta di errore del server (stato ≥ 400): non è un problema di rete, l'esito è noto. */
class BackendException(val status: Int, val code: String, message: String) : Exception(message)

val apiJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

/**
 * Client autenticato del backend. Gestisce accesso e rinnovo dei token: i rinnovi sono serializzati
 * perché il server tratta il riuso di un refresh token come furto e revoca l'intera famiglia.
 *
 * [identityToken] fornisce il token di identità per l'accesso (OIDC in produzione;
 * "dev:<id>" solo verso un server di sviluppo con DEV_AUTH attivo).
 */
class BackendClient(
    private val transport: HttpTransport,
    private val credentials: CredentialStore,
    private val identityToken: suspend () -> String,
) {
    private val authLock = Mutex()

    /** Richiesta autenticata; un 401 provoca un solo rinnovo (o nuovo accesso) e un solo nuovo tentativo. */
    suspend fun call(method: String, path: String, body: String? = null): HttpResponse {
        val tokens = credentials.load() ?: renew(null)
        val first = transport.send(method, path, body, tokens.accessToken)
        if (first.status != 401) return first
        return transport.send(method, path, body, renew(tokens).accessToken)
    }

    suspend fun <T> get(path: String, ser: KSerializer<T>): T = call("GET", path).decode(ser)

    suspend fun <B, T> send(method: String, path: String, bodySer: KSerializer<B>, body: B, ser: KSerializer<T>): T =
        call(method, path, apiJson.encodeToString(bodySer, body)).decode(ser)

    /** Richiesta pubblica, senza token. */
    suspend fun <T> getPublic(path: String, ser: KSerializer<T>): T = transport.send("GET", path, null, null).decode(ser)

    /** Forza un nuovo accesso (es. verifica della connessione dalle impostazioni). */
    suspend fun signIn() { authLock.withLock { login() } }

    fun signOut() = credentials.save(null)

    val isSignedIn: Boolean get() = credentials.load() != null

    private suspend fun renew(stale: StoredTokens?): StoredTokens = authLock.withLock {
        val current = credentials.load()
        // Un'altra richiesta ha già rinnovato mentre aspettavamo.
        if (current != null && current != stale) return@withLock current
        if (current != null) {
            val r = transport.send("POST", "/v1/auth/refresh", apiJson.encodeToString(RefreshBody.serializer(), RefreshBody(current.refreshToken)), null)
            if (r.status == 200) return@withLock store(r)
            credentials.save(null)
        }
        login()
    }

    private suspend fun login(): StoredTokens {
        val r = transport.send("POST", "/v1/auth/login", apiJson.encodeToString(LoginBody.serializer(), LoginBody(identityToken())), null)
        return store(r)
    }

    private fun store(r: HttpResponse): StoredTokens {
        val pair = r.decode(TokenPair.serializer())
        return StoredTokens(pair.accessToken, pair.refreshToken).also(credentials::save)
    }
}

fun HttpResponse.error(): BackendException {
    val e = runCatching { apiJson.decodeFromString(ErrorBody.serializer(), body) }.getOrNull()
    return BackendException(status, e?.code ?: "HTTP_$status", e?.message ?: "Errore del server ($status)")
}

fun <T> HttpResponse.decode(ser: KSerializer<T>): T {
    if (status !in 200..299) throw error()
    return apiJson.decodeFromString(ser, body)
}
