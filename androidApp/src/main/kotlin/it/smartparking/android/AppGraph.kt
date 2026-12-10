package it.smartparking.android

import android.content.Context
import it.smartparking.android.data.AppSettings
import it.smartparking.android.data.ZoneRepository
import it.smartparking.android.monitoring.MonitoringEngine
import it.smartparking.android.notifications.AndroidNotifier
import it.smartparking.core.operator.OperatorCapabilities
import it.smartparking.core.operator.ParkingOperatorGateway
import it.smartparking.core.operator.SimulatedParkingOperator
import it.smartparking.core.payment.PaymentProcessor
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
 * In Fase 2 gestore e pagamenti sono SIMULATI ([BuildConfig.SIMULATION_MODE]). In Fase 3 i
 * gateway diventano client del backend, che parla con i gestori convenzionati.
 */
class AppGraph(val context: Context) {
    val simulationMode: Boolean = BuildConfig.SIMULATION_MODE
    val clock: Clock = Clock.System
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settings = AppSettings(context)
    val zones = ZoneRepository(context)

    private val simulatedOperator = SimulatedParkingOperator(
        operatorId = ZoneRepository.SIMULATED_OPERATOR_ID,
        // Il gestore simulato calcola l'importo con la tariffa della zona della sosta.
        pricing = { zoneId, start, end -> zones.zone(zoneId)?.let { TariffCalculator(it).quote(start, end).amountCents } ?: 0 },
    )

    private val gateways: Map<String, ParkingOperatorGateway> =
        if (simulationMode) mapOf(simulatedOperator.operatorId to simulatedOperator) else emptyMap()

    fun gateway(operatorId: String): ParkingOperatorGateway? = gateways[operatorId]
    fun capabilities(operatorId: String): OperatorCapabilities? = gateways[operatorId]?.capabilities
    fun operatorName(operatorId: String?): String = when (operatorId) {
        null -> "—"
        ZoneRepository.SIMULATED_OPERATOR_ID -> "Gestore simulato"
        else -> operatorId
    }

    val payments: PaymentProcessor = SimulatedPaymentProcessor()

    val store = SessionStore(AndroidDatabase.open(context))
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
        store.wipe()
        zones.deleteDownloaded()
        settings.clear()
        bump()
    }
}
