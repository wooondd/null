package it.smartparking.backend.notify

import it.smartparking.core.api.*

import org.slf4j.LoggerFactory
import java.util.UUID

/**
 * Notifiche push dal server (anomalie rilevate dal Reconciler). In Fase 3: APNs (token JWT .p8) e
 * FCM HTTP v1 (service account) — richiedono credenziali degli account sviluppatore.
 */
fun interface PushNotifier {
    suspend fun notify(userId: UUID, kind: String, sessionId: UUID)
}

/** Registra solo tipo e identificativi: nessun contenuto personale nei log. */
class LoggingPushNotifier : PushNotifier {
    private val log = LoggerFactory.getLogger("push")
    val sent = mutableListOf<Pair<UUID, String>>()
    override suspend fun notify(userId: UUID, kind: String, sessionId: UUID) {
        synchronized(sent) { sent += userId to kind }
        log.info("push kind={} session={}", kind, sessionId)
    }
}
