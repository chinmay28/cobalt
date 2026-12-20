package io.cobalt.tv

import io.cobalt.stalker.Programme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Times as the guide shows them: 24-hour, in the TV's zone. */
class TimeText(private val zone: ZoneId = ZoneId.systemDefault()) {
    private val hm = DateTimeFormatter.ofPattern("HH:mm")
    private val dayMonth = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

    fun clock(millis: Long): String = hm.format(Instant.ofEpochMilli(millis).atZone(zone))

    fun range(p: Programme): String = "${clock(p.startMillis)} – ${clock(p.endMillis)}"

    /** "12 min left", or "Ends 21:00" for anything over an hour. */
    fun remaining(p: Programme, now: Long): String {
        val minutes = ((p.endMillis - now).coerceAtLeast(0) + 59_999) / 60_000
        return if (minutes > 60) "Ends ${clock(p.endMillis)}" else "$minutes min left"
    }

    /** "Tue 14 Nov": the day [millis] falls on. */
    fun day(millis: Long): String = dayMonth.format(Instant.ofEpochMilli(millis).atZone(zone))

    /** "Today", "Yesterday", "Tomorrow", else "Tue 14 Nov". */
    fun dayLabel(day: LocalDate, today: LocalDate): String = when (day) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        today.plusDays(1) -> "Tomorrow"
        else -> dayMonth.format(day)
    }
}
