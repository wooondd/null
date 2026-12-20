package it.smartparking.android

import android.content.Context
import it.smartparking.android.data.AppSettings
import it.smartparking.android.data.OsmZoneDownloader
import it.smartparking.android.data.TripJournal
import it.smartparking.android.data.ZoneRepository
import it.smartparking.android.monitoring.MonitoringEngine
import it.smartparking.android.notifications.AndroidNotifier
import it.smartparking.core.operator.OperatorCapabilities
import it.smartparking.core.operator.ParkingOperatorGateway
import it.smartparking.core.operator.SimulatedParkingOperator
import it.smartparking.android.remote.BackendConnection
import it.smartparking.android.remote.ConnectionException
import it.smartparking.android.remote.ConnectionMode
import it.smartparking.android.remote.ConnectionSettings
import it.smartparking.android.remote.KeystoreCredentialStore
import it.smartparking.core.payment.PaymentProcessor
import it.smartparking.core.remote.AccountSpec
import it.smartparking.core.remote.StartContext
import it.smartparking.core.zone.VehicleType
import it.smartparking.core.payment.SimulatedPaymentProcessor
import it.smartparking.core.persistence.AndroidDatabase
import it.smartparking.core.persistence.SessionStore
import it.smartparking.core.runtime.DefaultCommandExecutor
import it.smartparking.core.runtime.SessionRuntime
import it.smartparking.core.safety.SessionSupervisor
import it.smartparking.core.session.SessionEvent
import it.smartparking.core.session.SessionId
import it.smartparking.core.tariff.TariffCalculator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.Clock

/**
 * Composizione delle dipendenze dell'app (unica istanza per processo).
 *
 * In Fase 2 gestore e pagamenti sono SIMULATI ([BuildConfig.SIMULATION_MODE]): sul telefono
 * ([ConnectionMode.LOCAL_SIMULATION]) oppure tramite un server di sviluppo ([ConnectionMode.DEV_SERVER]),
 * che in Fase 3 parlerà con i gestori convenzionati.
 */
@android.annotation.SuppressLint("ApplySharedPref")
class AppGraph(val context: Context) {
    val simulationMode: Boolean = BuildConfig.SIMULATION_MODE
    val clock: Clock = Clock.System
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settings = AppSettings(context)
    val zones = ZoneRepository(context)
    val journal = TripJournal(context)
    val osm = OsmZoneDownloader(zones)

    val connection = ConnectionSettings(context)

    /** Stato del gestore simulato locale, salvato a ogni operazione: sopravvive alla chiusura dell'app. */
    private val simPrefs = context.getSharedPreferences("simulated_operator", Context.MODE_PRIVATE)

    private val simulatedOperator = SimulatedParkingOperator(
        operatorId = ZoneRepository.SIMULATED_OPERATOR_ID,
        // Il gestore simulato calcola l'importo con la tariffa della zona della sosta.
        pricing = { zoneId, start, end -> zones.zone(zoneId)?.let { TariffCalculator(it).quote(start, end).amountCents } ?: 0 },
    ).apply {
        simPrefs.getString("state", null)?.let { saved -> runCatching { restore(saved) } }
        onStateChanged = { simPrefs.edit().putString("state", it).commit() }
    }

    private val localGateways: Map<String, ParkingOperatorGateway> =
        if (simulationMode) mapOf(simulatedOperator.operatorId to simulatedOperator) else emptyMap()
    private val localPayments = SimulatedPaymentProcessor()

    val store = SessionStore(AndroidDatabase.open(context))

    val backend = BackendConnection(connection, KeystoreCredentialStore(context), zones) { id ->
        store.load(SessionId(id))?.first?.let { s ->
            val cur = settings.current
            val v = cur.vehicles.firstOrNull { it.id == s.vehicleId }
            StartContext(
                vehicleName = v?.name ?: "Veicolo", plate = s.plate, vehicleType = v?.type ?: VehicleType.CAR,
                lat = s.parkFix.point.lat, lon = s.parkFix.point.lon, accuracyMeters = s.parkFix.accuracyMeters,
                account = AccountSpec(
                    maxDurationMinutes = cur.maxDurationMinutes,
                    maxSpendCents = cur.maxSpendCents,
                    // Nessun mandato sul telefono → nessun metodo inviato: il server rifiuterà l'avvio.
                    paymentMethodRef = if (cur.paymentMandateValid) "sim_card" else null,
                    paymentMethodLabel = cur.paymentMethodLabel,
                ),
            )
        }
    }

    private val usesServer get() = connection.current.mode == ConnectionMode.DEV_SERVER

    /** In modalità server ogni zona passa dal backend, che sceglie il gestore della zona. */
    fun gateway(operatorId: String): ParkingOperatorGateway? = if (usesServer) backend.gateway else localGateways[operatorId]
    fun capabilities(operatorId: String): OperatorCapabilities? = gateway(operatorId)?.capabilities
    fun operatorName(operatorId: String?): String = when {
        operatorId == null -> "—"
        usesServer -> if (operatorId == ZoneRepository.SIMULATED_OPERATOR_ID) "Gestore simulato (via server)" else "$operatorId (via server)"
        operatorId == ZoneRepository.SIMULATED_OPERATOR_ID -> "Gestore simulato"
        else -> operatorId
    }

    val payments: PaymentProcessor = object : PaymentProcessor {
        override val isSimulation get() = if (usesServer) backend.payments.isSimulation else localPayments.isSimulation
        override suspend fun capture(idempotencyKey: String, sessionId: String, amountCents: Long) =
            (if (usesServer) backend.payments else localPayments).capture(idempotencyKey, sessionId, amountCents)
    }

    /** La modalità si cambia solo senza soste aperte: una sosta va chiusa dove è stata avviata. */
    fun canChangeConnection(): Boolean = runtime.openSessions().isEmpty()

    suspend fun connectServer(url: String): String {
        if (!canChangeConnection()) throw ConnectionException("Chiudi prima la sosta in corso.")
        val changed = url.trim() != connection.current.serverUrl
        if (changed || connection.current.mode != ConnectionMode.DEV_SERVER) backend.disconnect()
        connection.update(mode = ConnectionMode.DEV_SERVER, serverUrl = url.trim())
        return try {
            backend.connect()
        } catch (e: Exception) {
            // Collegamento fallito: si torna alla simulazione locale, mai a metà strada.
            backend.disconnect()
            connection.update(mode = ConnectionMode.LOCAL_SIMULATION)
            throw e
        } finally {
            bump()
        }
    }

    fun useLocalSimulation() {
        if (!canChangeConnection()) throw ConnectionException("Chiudi prima la sosta in corso.")
        backend.disconnect()
        connection.update(mode = ConnectionMode.LOCAL_SIMULATION)
        bump()
    }
    val notifier = AndroidNotifier(context, this)
    val runtime = SessionRuntime(
        store = store,
        executor = DefaultCommandExecutor(
            gatewayFor = ::gateway,
            payments = payments,
            notifier = notifier,
            clock = clock,
        ),
        clock = clock,
    )

    /** Incrementato a ogni cambiamento delle soste: la UI si aggiorna osservandolo. */
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision
    fun bump() { _revision.value++ }

    val engine = MonitoringEngine(this)

    suspend fun dispatch(id: SessionId, event: SessionEvent) {
        runtime.dispatch(id, event)
        processPending()
    }

    /** Esegue i comandi in coda e la supervisione delle soste attive. */
    suspend fun processPending() {
        runtime.tick(SessionSupervisor(settings.current.policy()), zones::zone, ::capabilities)
        bump()
    }

    /** Cancellazione completa dei dati locali (account, soste, zone scaricate, impostazioni). */
    fun wipeAllData() {
        backend.disconnect()
        connection.clear()
        simPrefs.edit().clear().commit()
        journal.clear()
        store.wipe()
        zones.deleteDownloaded()
        settings.clear()
        bump()
    }
}
