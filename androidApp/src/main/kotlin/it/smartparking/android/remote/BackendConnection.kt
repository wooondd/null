package it.smartparking.android.remote

import it.smartparking.android.data.ZoneRepository
import it.smartparking.core.api.PackSummary
import it.smartparking.core.api.PublicKeyInfo
import it.smartparking.core.api.SignedPack
import it.smartparking.core.remote.BackendAccount
import it.smartparking.core.remote.BackendClient
import it.smartparking.core.remote.BackendOperatorGateway
import it.smartparking.core.remote.BackendPaymentProcessor
import it.smartparking.core.remote.CredentialStore
import it.smartparking.core.remote.StartContext
import it.smartparking.core.zone.ZonePack
import kotlinx.datetime.Clock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/** Errore di collegamento mostrato all'utente così com'è (regola: non nascondere gli errori). */
class ConnectionException(message: String) : Exception(message)

/** Client del backend e adattatori verso il runtime della sosta. */
class BackendConnection(
    private val settings: ConnectionSettings,
    private val credentials: CredentialStore,
    private val zones: ZoneRepository,
    contextFor: suspend (String) -> StartContext?,
) {
    val client = BackendClient(AndroidHttpTransport { settings.current.serverUrl }, credentials) {
        // Fase 2: identità di prova accettata solo da un server con DEV_AUTH attivo.
        // In produzione qui arriva il token di Sign in with Apple / Google.
        "dev:${settings.current.installId}"
    }
    val account = BackendAccount(client)
    val gateway = BackendOperatorGateway(client, account, contextFor, operatorId = "BACKEND") { settings.current.serverSimulation }
    val payments = BackendPaymentProcessor(client) { settings.current.serverSimulation }

    /** Verifica il server, accede e scarica le zone. Restituisce un riepilogo per l'utente. */
    suspend fun connect(): String {
        val health = try {
            client.getPublic("/health", MapSerializer(String.serializer(), String.serializer()))
        } catch (e: Exception) {
            throw ConnectionException("Server non raggiungibile (${e.message ?: e::class.simpleName}). Controlla indirizzo e rete.")
        }
        settings.update(serverSimulation = health["simulation"] != "false")
        account.reset()
        try {
            client.signIn()
        } catch (e: Exception) {
            throw ConnectionException("Accesso rifiutato dal server: ${e.message}. Il server di sviluppo deve avere DEV_AUTH=true.")
        }
        val n = syncZones()
        return "Collegato${if (settings.current.serverSimulation) " (server in simulazione)" else ""}. Zone scaricate: $n."
    }

    /** Scarica i pacchetti zone e li accetta solo con firma valida della chiave fissata. */
    suspend fun syncZones(): Int {
        val key = client.getPublic("/v1/zones/signing-key", PublicKeyInfo.serializer())
        val pinned = settings.current.pinnedZoneKey ?: key.publicKey.also { settings.update(pinnedZoneKey = it) }
        if (key.publicKey != pinned) {
            throw ConnectionException("La chiave di firma delle zone del server è cambiata: zone NON aggiornate. Ricollega il server per accettare la nuova chiave.")
        }
        val packs = client.getPublic("/v1/zones/packs", ListSerializer(PackSummary.serializer()))
        val verified = packs.map { summary ->
            val signed = client.getPublic("/v1/zones/packs/${summary.packId}", SignedPack.serializer())
            if (!ZonePackVerifier.verify(pinned, signed.content, signed.signature)) {
                throw ConnectionException("Firma non valida per il pacchetto ${summary.packId}: zone NON aggiornate.")
            }
            ZonePack.parse(signed.content).packId to signed.content
        }
        zones.replaceServerPacks(verified.toMap())
        settings.update(lastSync = Clock.System.now().toString())
        return verified.size
    }

    fun disconnect() {
        client.signOut()
        zones.replaceServerPacks(emptyMap())
        settings.update(pinnedZoneKey = null, lastSync = null)
    }
}
