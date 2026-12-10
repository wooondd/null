package it.smartparking.android.remote

import it.smartparking.core.remote.HttpResponse
import it.smartparking.core.remote.HttpTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/** Trasporto HTTP di piattaforma. Le eccezioni (rete assente, timeout) significano "esito ignoto". */
class AndroidHttpTransport(private val baseUrl: () -> String) : HttpTransport {
    override suspend fun send(method: String, path: String, body: String?, bearerToken: String?): HttpResponse = withContext(Dispatchers.IO) {
        val c = URL(baseUrl().trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 20_000
            c.requestMethod = method
            c.useCaches = false
            c.setRequestProperty("Accept", "application/json")
            bearerToken?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            HttpResponse(code, text)
        } finally {
            c.disconnect()
        }
    }
}
