package it.smartparking.core.zone

import it.smartparking.core.geo.LocationFix

data class ZoneMatcherConfig(
    /**
     * Moltiplicatore del raggio di accuratezza dell'OS. L'accuratezza riportata è ~1σ (68%):
     * con 2.0 il cerchio considerato copre ~95% delle posizioni reali.
     */
    val accuracyFactor: Double = 2.0,
    /** Oltre questa accuratezza (m) la posizione non è mai considerata certa. */
    val maxAccuracyForCertainMeters: Double = 25.0,
)

sealed interface ZoneMatch {
    /** Il cerchio di incertezza è interamente dentro una sola zona. */
    data class Certain(val zone: ParkingZone, val marginMeters: Double) : ZoneMatch

    /**
     * Il cerchio di incertezza tocca una o più zone senza esserne interamente contenuto,
     * oppure l'accuratezza è insufficiente: serve conferma dell'utente.
     */
    data class Ambiguous(val candidates: List<ParkingZone>, val reason: Reason) : ZoneMatch {
        enum class Reason { NEAR_BOUNDARY, LOW_ACCURACY, MULTIPLE_ZONES }
    }

    /** Nessuna zona a pagamento entro il cerchio di incertezza. */
    data object Outside : ZoneMatch
}

/**
 * Matching posizione → zona consapevole dell'accuratezza GPS.
 *
 * Non usa la semplice vicinanza: un punto a 5 m da una zona blu, con accuratezza 20 m,
 * è [ZoneMatch.Ambiguous], non dentro.
 */
class ZoneMatcher(
    private val zones: List<ParkingZone>,
    private val config: ZoneMatcherConfig = ZoneMatcherConfig(),
) {
    fun match(fix: LocationFix, vehicleType: VehicleType = VehicleType.CAR): ZoneMatch {
        val radius = fix.accuracyMeters * config.accuracyFactor
        val relevant = zones.filter { vehicleType in it.vehicleTypes }

        data class Hit(val zone: ParkingZone, val inside: Boolean, val boundaryDist: Double)

        val hits = relevant.mapNotNull { z ->
            val inside = z.polygon.contains(fix.point)
            val dist = z.polygon.distanceToBoundaryMeters(fix.point)
            if (inside || dist <= radius) Hit(z, inside, dist) else null
        }
        if (hits.isEmpty()) return ZoneMatch.Outside

        val fullyInside = hits.filter { it.inside && it.boundaryDist > radius }
        return when {
            fix.accuracyMeters > config.maxAccuracyForCertainMeters ->
                ZoneMatch.Ambiguous(hits.map { it.zone }, ZoneMatch.Ambiguous.Reason.LOW_ACCURACY)
            hits.size > 1 ->
                ZoneMatch.Ambiguous(hits.map { it.zone }, ZoneMatch.Ambiguous.Reason.MULTIPLE_ZONES)
            fullyInside.size == 1 ->
                ZoneMatch.Certain(fullyInside[0].zone, fullyInside[0].boundaryDist - radius)
            else ->
                ZoneMatch.Ambiguous(hits.map { it.zone }, ZoneMatch.Ambiguous.Reason.NEAR_BOUNDARY)
        }
    }
}
