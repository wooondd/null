package it.smartparking.core.zone

import it.smartparking.core.geo.GeoPolygon
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone

/** Provenienza del dato di zona. Solo [OPERATOR_VERIFIED] abilita l'avvio automatico. */
enum class ZoneDataSource { OPERATOR_VERIFIED, MUNICIPAL_OPEN_DATA, COMMUNITY }

enum class VehicleType { CAR, MOTORCYCLE }

/** Come trattare i giorni festivi. */
enum class HolidayTreatment {
    /** Nei festivi la sosta è gratuita. */
    FREE,
    /** Nei festivi si applicano le regole della domenica. */
    AS_SUNDAY,
    /** I festivi non hanno trattamento speciale. */
    AS_NORMAL_DAY,
}

/**
 * Fascia tariffaria: nei [days] indicati, tra [from] (incluso) e [to] (escluso), si paga
 * [centsPerHour]. Fasce che attraversano la mezzanotte vanno spezzate in due regole.
 */
data class TariffBand(
    val days: Set<DayOfWeek>,
    val from: LocalTime,
    val to: LocalTime,
    val centsPerHour: Long,
) {
    init {
        require(from < to) { "Fascia non valida: $from-$to (spezzare le fasce a cavallo della mezzanotte)" }
        require(centsPerHour >= 0)
    }
}

data class Tariff(
    val bands: List<TariffBand>,
    val holidayTreatment: HolidayTreatment = HolidayTreatment.FREE,
    /** Granularità di addebito: i minuti a pagamento sono arrotondati per eccesso a multipli di questo valore. */
    val billingStepMinutes: Int = 1,
    /** Importo minimo addebitato per una sosta con almeno un minuto a pagamento. */
    val minimumChargeCents: Long = 0,
    /** Festività locali (es. santo patrono) in aggiunta a quelle nazionali. */
    val localHolidays: Set<MonthDay> = emptySet(),
) {
    init {
        require(billingStepMinutes >= 1)
        require(minimumChargeCents >= 0)
    }
}

data class ParkingZone(
    val id: String,
    val name: String,
    val operatorId: String,
    /** Codice ISTAT del comune. */
    val municipalityCode: String,
    val polygon: GeoPolygon,
    val tariff: Tariff,
    val maxStayMinutes: Int? = null,
    val vehicleTypes: Set<VehicleType> = setOf(VehicleType.CAR),
    val source: ZoneDataSource,
    /** Versione del pacchetto dati da cui proviene la zona (per audit e contestazioni). */
    val dataVersion: String,
    val timeZone: TimeZone = TimeZone.of("Europe/Rome"),
    /** Provenienza di tariffa e orari quando non sono dati del gestore (es. "Tariffa indicativa"): sempre mostrata. */
    val tariffNote: String? = null,
    /** Solo per la mappa: dove sono gli stalli lungo la via. Il rilevamento usa sempre [polygon]. */
    val street: StreetLayout? = null,
)

/** Giorno dell'anno senza anno (es. patrono). [month] 1–12. */
data class MonthDay(val month: Int, val dayOfMonth: Int) {
    init {
        require(month in 1..12 && dayOfMonth in 1..31) { "MonthDay non valido: $month/$dayOfMonth" }
    }
}
