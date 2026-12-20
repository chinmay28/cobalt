package io.cobalt.tv.save

import java.util.Locale

/** Sizes, speeds and lengths of time, as a person reads them. */
object Sizes {
    private const val KB = 1024.0
    private const val MB = KB * 1024
    private const val GB = MB * 1024

    /** "1.4 GB", "730 MB", "12 KB". */
    fun bytes(n: Long): String = when {
        n >= GB -> one(n / GB) + " GB"
        n >= 10 * MB -> "${Math.round(n / MB)} MB"
        n >= MB -> one(n / MB) + " MB"
        n >= KB -> "${Math.round(n / KB)} KB"
        else -> "$n B"
    }

    /** "3.2 MB/s". */
    fun speed(bytesPerSecond: Long): String = bytes(bytesPerSecond) + "/s"

    /** "45 min", "1 h", "2 h 30 min". */
    fun minutes(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h == 0 -> "$m min"
            m == 0 -> "$h h"
            else -> "$h h $m min"
        }
    }

    /** How long is left, to the nearest minute above: "under a minute", "12 min", "1 h 5 min". */
    fun left(millis: Long): String {
        val minutes = ((millis + 59_999) / 60_000).toInt()
        return if (minutes <= 1) "under a minute" else minutes(minutes)
    }

    private fun one(value: Double): String = String.format(Locale.US, "%.1f", value)
}
