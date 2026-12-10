package it.smartparking.core.zone

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/**
 * Festività nazionali italiane (L. 260/1949 e successive modifiche).
 * Le festività locali (patrono) sono specificate per zona in [Tariff.localHolidays].
 *
 * Nota: una legge approvata nel 2025 ha reintrodotto il 4 ottobre (San Francesco d'Assisi e Santa Caterina
 * da Siena) come festività nazionale a partire dal 2026 (verificare il testo in Gazzetta Ufficiale). Le delibere comunali sulla sosta possono
 * comunque fare riferimento a elenchi propri: il dato del gestore prevale e va verificato.
 */
object ItalianHolidays {

    private val fixed = listOf(
        MonthDay(1, 1),   // Capodanno
        MonthDay(1, 6),   // Epifania
        MonthDay(4, 25),  // Liberazione
        MonthDay(5, 1),   // Festa del lavoro
        MonthDay(6, 2),   // Festa della Repubblica
        MonthDay(8, 15),  // Ferragosto
        MonthDay(11, 1),  // Ognissanti
        MonthDay(12, 8),  // Immacolata
        MonthDay(12, 25), // Natale
        MonthDay(12, 26), // Santo Stefano
    )

    private val sanFrancescoFromYear = 2026

    /** Domenica di Pasqua (algoritmo gregoriano anonimo, Meeus/Jones/Butcher). */
    fun easterSunday(year: Int): LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val f = (b + 8) / 25
        val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val month = (h + l - 7 * m + 114) / 31
        val day = ((h + l - 7 * m + 114) % 31) + 1
        return LocalDate(year, month, day)
    }

    fun nationalHolidays(year: Int): Set<LocalDate> = buildSet {
        fixed.forEach { add(LocalDate(year, it.month, it.dayOfMonth)) }
        if (year >= sanFrancescoFromYear) add(LocalDate(year, 10, 4))
        val easter = easterSunday(year)
        add(easter)
        add(easter.plus(DatePeriod(days = 1))) // Lunedì dell'Angelo
    }

    fun isHoliday(date: LocalDate, local: Set<MonthDay> = emptySet()): Boolean =
        date in nationalHolidays(date.year) ||
            local.any { it.month == date.monthNumber && it.dayOfMonth == date.dayOfMonth }
}
