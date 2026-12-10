package it.smartparking.core.tariff

import it.smartparking.core.zone.HolidayTreatment
import it.smartparking.core.zone.ItalianHolidays
import it.smartparking.core.zone.ParkingZone
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.Instant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

data class TariffQuote(
    /** Minuti a pagamento effettivamente maturati (prima dell'arrotondamento al passo). */
    val paidMinutes: Long,
    /** Minuti fatturati dopo l'arrotondamento a [it.smartparking.core.zone.Tariff.billingStepMinutes]. */
    val billedMinutes: Long,
    val amountCents: Long,
)

/**
 * Calcolo deterministico delle tariffe di una zona.
 *
 * L'importo calcolato è una **stima** per la UI e per i tetti di sicurezza: l'importo legalmente
 * dovuto è quello confermato dal gestore. La risoluzione è il minuto.
 */
class TariffCalculator(private val zone: ParkingZone) {

    private val tariff = zone.tariff

    /** Tariffa oraria (centesimi) in vigore nel minuto che inizia in [at]; 0 = gratuito. */
    fun centsPerHourAt(at: Instant): Long {
        val local = at.toLocalDateTime(zone.timeZone)
        val holiday = ItalianHolidays.isHoliday(local.date, tariff.localHolidays)
        val day = when {
            !holiday -> local.dayOfWeek
            tariff.holidayTreatment == HolidayTreatment.FREE -> return 0
            tariff.holidayTreatment == HolidayTreatment.AS_SUNDAY -> DayOfWeek.SUNDAY
            else -> local.dayOfWeek
        }
        return tariff.bands
            .firstOrNull { day in it.days && local.time >= it.from && local.time < it.to }
            ?.centsPerHour ?: 0
    }

    fun isPaidAt(at: Instant): Boolean = centsPerHourAt(at) > 0

    fun quote(start: Instant, end: Instant): TariffQuote {
        require(end >= start) { "Fine sosta precedente all'inizio" }
        var paidMinutes = 0L
        var centMinutes = 0L // somma di (centesimi/ora) per ogni minuto a pagamento
        var lastRate = 0L
        var t = start
        while (t < end) {
            val rate = centsPerHourAt(t)
            if (rate > 0) {
                paidMinutes++
                centMinutes += rate
                lastRate = rate
            }
            t += 1.minutes
        }
        if (paidMinutes == 0L) return TariffQuote(0, 0, 0)

        val step = tariff.billingStepMinutes
        val billed = ((paidMinutes + step - 1) / step) * step
        centMinutes += (billed - paidMinutes) * lastRate

        val amount = (centMinutes + 30) / 60 // arrotondamento al centesimo (half-up)
        return TariffQuote(paidMinutes, billed, maxOf(amount, tariff.minimumChargeCents))
    }

    fun quoteFor(start: Instant, duration: Duration): TariffQuote = quote(start, start + duration)

    /**
     * Primo istante, a partire da [from], in cui la sosta diventa gratuita (fine dell'orario a
     * pagamento). `null` se la zona è a pagamento per tutto l'orizzonte di ricerca.
     */
    fun paidWindowEnd(from: Instant, horizon: Duration = 8.days): Instant? {
        var t = from
        val limit = from + horizon
        while (t < limit) {
            if (!isPaidAt(t)) return t
            t += 1.minutes
        }
        return null
    }

    /** Primo istante a pagamento a partire da [from] (utile se si parcheggia in orario gratuito). */
    fun nextPaidStart(from: Instant, horizon: Duration = 8.days): Instant? {
        var t = from
        val limit = from + horizon
        while (t < limit) {
            if (isPaidAt(t)) return t
            t += 1.minutes
        }
        return null
    }
}
