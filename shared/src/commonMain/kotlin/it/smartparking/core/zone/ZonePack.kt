package it.smartparking.core.zone

import it.smartparking.core.geo.GeoPoint
import it.smartparking.core.geo.GeoPolygon
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Formato di scambio dei pacchetti zone (uno per comune), scaricati dal dispositivo.
 * Il matching avviene sul dispositivo: il server non riceve la posizione per decidere la zona.
 *
 * In Fase 3 i pacchetti saranno firmati dal Zone Service e la firma verificata prima del caricamento.
 */
@Serializable
data class ZonePack(
    val formatVersion: Int = 1,
    val packId: String,
    val dataVersion: String,
    val municipalityCode: String,
    val municipalityName: String,
    val zones: List<ZoneDto>,
    /** Attribuzione richiesta dalla licenza dei dati (es. OpenStreetMap, ODbL). */
    val attribution: String? = null,
) {
    fun toDomain(): List<ParkingZone> = zones.map { it.toDomain(this) }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        fun parse(text: String): ZonePack = json.decodeFromString(serializer(), text).also {
            require(it.formatVersion == 1) { "Formato pacchetto zone non supportato: ${it.formatVersion}" }
        }
        fun encode(pack: ZonePack): String = json.encodeToString(serializer(), pack)
    }
}

@Serializable
data class ZoneDto(
    val id: String,
    val name: String,
    val operatorId: String,
    /** Anello esterno come coppie [lat, lon]. */
    val outer: List<List<Double>>,
    val holes: List<List<List<Double>>> = emptyList(),
    val bands: List<BandDto>,
    val holidayTreatment: HolidayTreatment = HolidayTreatment.FREE,
    val billingStepMinutes: Int = 1,
    val minimumChargeCents: Long = 0,
    /** Festività locali come "MM-DD". */
    val localHolidays: List<String> = emptyList(),
    val maxStayMinutes: Int? = null,
    val vehicleTypes: Set<VehicleType> = setOf(VehicleType.CAR),
    val source: ZoneDataSource,
    val timeZone: String = "Europe/Rome",
    /** Provenienza di tariffa/orari se stimati o di comunità; mostrata all'utente. */
    val tariffNote: String? = null,
    /** Solo per la mappa: posizione reale della sosta lungo la via (lato, disposizione). Non usata per il rilevamento. */
    val street: StreetLayoutDto? = null,
) {
    fun toDomain(pack: ZonePack) = ParkingZone(
        id = id,
        name = name,
        operatorId = operatorId,
        municipalityCode = pack.municipalityCode,
        polygon = GeoPolygon(outer.map(::point), holes.map { h -> h.map(::point) }),
        tariff = Tariff(
            bands = bands.map { it.toDomain() },
            holidayTreatment = holidayTreatment,
            billingStepMinutes = billingStepMinutes,
            minimumChargeCents = minimumChargeCents,
            localHolidays = localHolidays.map { md ->
                val (m, d) = md.split("-").map(String::toInt)
                MonthDay(m, d)
            }.toSet(),
        ),
        maxStayMinutes = maxStayMinutes,
        vehicleTypes = vehicleTypes,
        source = source,
        dataVersion = pack.dataVersion,
        timeZone = TimeZone.of(timeZone),
        tariffNote = tariffNote,
        street = street?.toDomain(),
    )

    private fun point(c: List<Double>): GeoPoint {
        require(c.size == 2) { "Coordinata non valida: $c" }
        return GeoPoint(c[0], c[1])
    }
}

@Serializable
data class BandDto(
    /** Giorni ISO: 1 = lunedì … 7 = domenica. */
    val days: Set<Int>,
    /** "HH:MM" */
    val from: String,
    val to: String,
    val centsPerHour: Long,
) {
    fun toDomain() = TariffBand(
        days = days.map { DayOfWeek(it) }.toSet(),
        from = LocalTime.parse(from),
        to = LocalTime.parse(to),
        centsPerHour = centsPerHour,
    )
}
