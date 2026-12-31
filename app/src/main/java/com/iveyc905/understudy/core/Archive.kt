package com.iveyc905.understudy.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** A stretch of past television to play. */
data class Span(val start: Long, val stop: Long) {
    val minutes: Long get() = ((stop - start) + 59_999) / 60_000
}

/** Builds catch-up addresses in the formats providers use. */
object Archive {
    private const val DAY = 86_400_000L

    fun available(c: Channel, p: Programme, now: Long) =
        c.catchupDays > 0 && p.start < now && p.start >= now - c.catchupDays * DAY

    /** Xtream servers read the start time in their own time zone. */
    fun xtreamStart(start: Long, zone: String): String =
        SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = TimeZone.getTimeZone(zone.ifBlank { "UTC" }) }.format(Date(start))

    fun m3uUrl(c: Channel, span: Span, now: Long): String? {
        val live = c.directUrl
        val source = c.catchupSource
        return when (c.catchup.lowercase(Locale.ROOT)) {
            "default" -> source.takeIf { it.isNotBlank() }?.let { fill(it, span, now) }
            "append" -> source.takeIf { it.isNotBlank() }?.let { live + fill(it, span, now) }
            "shift", "" -> if (c.catchupDays <= 0) null
            else live + (if ('?' in live) "&" else "?") + "utc=${span.start / 1000}&lutc=${now / 1000}"
            else -> null
        }
    }

    private fun fill(template: String, span: Span, now: Long): String {
        val start = span.start / 1000
        val stop = span.stop / 1000
        val values = mapOf(
            "utc" to start, "start" to start, "utcend" to stop, "end" to stop, "lutc" to now / 1000,
            "now" to now / 1000, "timestamp" to now / 1000, "duration" to stop - start, "offset" to now / 1000 - start,
        )
        val date = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(span.start)).split("-")
        val parts = mapOf("Y" to date[0], "m" to date[1], "d" to date[2], "H" to date[3], "M" to date[4], "S" to date[5])
        return Regex("\\$?\\{([A-Za-z]+)\\}").replace(template) { m ->
            val name = m.groupValues[1]
            values[name]?.toString() ?: parts[name] ?: m.value
        }
    }
}
