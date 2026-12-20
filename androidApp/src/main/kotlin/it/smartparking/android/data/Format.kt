package it.smartparking.android.data

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration

object Format {
    private val tz get() = TimeZone.currentSystemDefault()

    fun euro(cents: Long): String {
        val abs = kotlin.math.abs(cents)
        return (if (cents < 0) "-" else "") + "${abs / 100},${(abs % 100).toString().padStart(2, '0')} €"
    }

    /** Cronometro della sosta: "0:42:07". */
    fun clock(d: Duration): String {
        val s = d.inWholeSeconds.coerceAtLeast(0)
        return "${s / 3600}:${((s / 60) % 60).toString().padStart(2, '0')}:${(s % 60).toString().padStart(2, '0')}"
    }

    fun rate(centsPerHour: Long) = "${euro(centsPerHour)}/h"

    fun time(i: Instant): String {
        val l = i.toLocalDateTime(tz)
        return "${l.hour.toString().padStart(2, '0')}:${l.minute.toString().padStart(2, '0')}"
    }

    fun dateTime(i: Instant): String {
        val l = i.toLocalDateTime(tz)
        return "${l.dayOfMonth.toString().padStart(2, '0')}/${l.monthNumber.toString().padStart(2, '0')} ${time(i)}"
    }

    fun duration(d: Duration): String {
        val m = d.inWholeMinutes.coerceAtLeast(0)
        val h = m / 60
        val r = m % 60
        return when {
            h == 0L -> "$r min"
            r == 0L -> if (h == 1L) "1 ora" else "$h ore"
            else -> (if (h == 1L) "1 ora" else "$h ore") + " e $r minuti"
        }
    }
}
