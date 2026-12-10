package it.smartparking.core.session

import it.smartparking.core.detection.VehicleEvidence
import it.smartparking.core.operator.BillingMode
import it.smartparking.core.operator.OperatorCapabilities
import it.smartparking.core.tariff.TariffCalculator
import it.smartparking.core.zone.ZoneDataSource
import it.smartparking.core.zone.ZoneMatch
import kotlinx.datetime.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

data class StartPolicyConfig(
    /** Interruttore utente per l'avvio automatico (default: richiesto consenso esplicito). */
    val autoStartEnabled: Boolean,
    /** Mandato di pagamento valido (SetupIntent/metodo autorizzato per addebiti automatici). */
    val paymentMandateValid: Boolean,
    /** Oltre questo ritardo tra arresto e rilevamento, si chiede conferma all'utente. */
    val maxDetectionDelay: Duration = 10.minutes,
)

/**
 * Decide cosa fare di una sosta appena rilevata. Restituisce l'evento da applicare alla
 * [SessionMachine]. Le condizioni per l'avvio automatico sono TUTTE obbligatorie.
 */
object StartPolicy {

    fun decide(
        session: ParkingSession,
        match: ZoneMatch,
        capabilitiesOf: (operatorId: String) -> OperatorCapabilities?,
        config: StartPolicyConfig,
        now: Instant,
    ): SessionEvent {
        if (!config.paymentMandateValid) return SessionEvent.Discarded(DiscardReason.NO_PAYMENT_MANDATE, now)

        val zone = when (match) {
            ZoneMatch.Outside -> return SessionEvent.Discarded(DiscardReason.OUTSIDE_PAID_ZONE, now)
            is ZoneMatch.Ambiguous -> return SessionEvent.ConfirmationNeeded(
                when (match.reason) {
                    ZoneMatch.Ambiguous.Reason.NEAR_BOUNDARY -> ConfirmationReason.ZONE_NEAR_BOUNDARY
                    ZoneMatch.Ambiguous.Reason.LOW_ACCURACY -> ConfirmationReason.ZONE_LOW_ACCURACY
                    ZoneMatch.Ambiguous.Reason.MULTIPLE_ZONES -> ConfirmationReason.MULTIPLE_ZONES
                },
                match.candidates.map { it.id },
                now,
            )
            is ZoneMatch.Certain -> match.zone
        }

        val calc = TariffCalculator(zone)
        val paidStart = if (calc.isPaidAt(session.parkedAt)) session.parkedAt else calc.nextPaidStart(session.parkedAt)
            ?: return SessionEvent.Discarded(DiscardReason.NO_PAID_PERIOD_AHEAD, now)

        val caps = capabilitiesOf(zone.operatorId)
        val reason = when {
            !config.autoStartEnabled -> ConfirmationReason.AUTO_START_DISABLED
            zone.source != ZoneDataSource.OPERATOR_VERIFIED -> ConfirmationReason.ZONE_NOT_OPERATOR_VERIFIED
            session.evidence != VehicleEvidence.LINKED_VEHICLE -> ConfirmationReason.VEHICLE_NOT_CONFIRMED
            now - session.parkedAt > config.maxDetectionDelay -> ConfirmationReason.DETECTION_DELAYED
            caps == null || !caps.supportsAutomaticSessions -> ConfirmationReason.OPERATOR_NEEDS_DURATION
            else -> null
        }
        if (reason != null) return SessionEvent.ConfirmationNeeded(reason, listOf(zone.id), now)

        return if (paidStart > session.parkedAt) {
            SessionEvent.StartScheduled(zone.id, zone.operatorId, paidStart, now)
        } else {
            SessionEvent.AutoStartDecided(zone.id, zone.operatorId, now)
        }
    }

    /** Durata da richiedere al gestore all'avvio: prima frazione per sosta a durata fissa. */
    fun initialDurationMinutes(caps: OperatorCapabilities): Int? =
        if (caps.billingMode == BillingMode.FIXED_DURATION) caps.fractionMinutes else null
}
