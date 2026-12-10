package it.smartparking.core.safety

import it.smartparking.core.operator.BillingMode
import it.smartparking.core.operator.OperatorCapabilities
import it.smartparking.core.session.AutoStopReason
import it.smartparking.core.session.ParkingSession
import it.smartparking.core.session.SessionEvent
import it.smartparking.core.session.SessionState
import it.smartparking.core.tariff.TariffCalculator
import it.smartparking.core.zone.ParkingZone
import kotlinx.datetime.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** Politica di sicurezza configurabile dall'utente per le soste senza risposta. */
data class UnattendedPolicy(
    val maxDuration: Duration = 4.hours,
    val maxSpendCents: Long = 1_000,
    /** Promemoria dopo la richiesta di fine sosta. */
    val reminderOffsets: List<Duration> = listOf(10.minutes, 30.minutes, 60.minutes),
    /** Anticipo con cui rinnovare una frazione a durata fissa prima della scadenza. */
    val extensionMargin: Duration = 5.minutes,
    /** Chiude la sosta alla fine dell'orario a pagamento (consigliato: nessun rischio di multa). */
    val stopAtPaidWindowEnd: Boolean = true,
    /**
     * Intervallo massimo tra due valutazioni. Il tetto di spesa è verificato in anticipo di
     * questo intervallo, così la valutazione successiva non arriva mai a tetto già superato.
     */
    val supervisionInterval: Duration = 5.minutes,
) {
    init {
        require(maxDuration.isPositive() && maxSpendCents > 0)
        require(reminderOffsets == reminderOffsets.sorted())
    }
}

/**
 * Valuta periodicamente una sessione e produce gli eventi di supervisione (rinnovi, promemoria,
 * stop di sicurezza). Chiamato dal runtime su timer/risveglio e dal Reconciler lato server.
 *
 * Garanzie:
 * - l'importo stimato non supera mai [UnattendedPolicy.maxSpendCents]: un rinnovo che porterebbe
 *   oltre il tetto non viene richiesto e la sosta viene chiusa;
 * - la durata non supera mai il minimo tra la politica utente e la durata massima della zona.
 */
class SessionSupervisor(private val policy: UnattendedPolicy) {

    fun evaluate(s: ParkingSession, zone: ParkingZone, caps: OperatorCapabilities, now: Instant): SessionEvent? {
        if (!s.state.isOperatorConfirmedActive || s.state == SessionState.EXTENDING) return null
        val start = requireNotNull(s.startAt)
        val calc = TariffCalculator(zone)

        val maxDuration = listOfNotNull(policy.maxDuration, zone.maxStayMinutes?.minutes).min()
        val accrued = calc.quote(start, now).amountCents

        // 1. Fine dell'orario a pagamento.
        if (policy.stopAtPaidWindowEnd && !calc.isPaidAt(now)) {
            return SessionEvent.AutoStop(AutoStopReason.PAID_WINDOW_ENDED, now)
        }
        // 2. Tetti di sicurezza.
        if (now - start >= maxDuration) return SessionEvent.AutoStop(AutoStopReason.MAX_DURATION_REACHED, now)
        val accruedAtNextCheck = calc.quote(start, now + policy.supervisionInterval).amountCents
        if (accrued >= policy.maxSpendCents || accruedAtNextCheck > policy.maxSpendCents) return SessionEvent.AutoStop(AutoStopReason.MAX_SPEND_REACHED, now)

        // 3. Rinnovo della frazione (sosta a durata fissa).
        if (caps.billingMode == BillingMode.FIXED_DURATION && s.state != SessionState.ACTIVE_EXTENSION_FAILED) {
            val paidUntil = s.paidUntil
            if (paidUntil != null && paidUntil - now <= policy.extensionMargin) {
                val newEnd = paidUntil + caps.fractionMinutes.minutes
                val costAfter = calc.quote(start, newEnd).amountCents
                return if (newEnd - start > maxDuration || costAfter > policy.maxSpendCents) {
                    SessionEvent.AutoStop(
                        if (costAfter > policy.maxSpendCents) AutoStopReason.MAX_SPEND_REACHED else AutoStopReason.MAX_DURATION_REACHED,
                        now,
                    )
                } else {
                    SessionEvent.ExtensionDue(now)
                }
            }
        }

        // 4. Promemoria per l'utente che non risponde alla richiesta di fine sosta.
        if (s.state == SessionState.END_PROMPTED) {
            val promptedAt = s.endPromptedAt ?: return null
            val nextOffset = policy.reminderOffsets.getOrNull(s.remindersSent)
            if (nextOffset != null && now - promptedAt >= nextOffset) return SessionEvent.ReminderDue(now)
        }
        return null
    }
}
