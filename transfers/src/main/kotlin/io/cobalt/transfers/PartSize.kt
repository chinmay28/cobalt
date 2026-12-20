package io.cobalt.transfers

import kotlin.math.max
import kotlin.math.min

/**
 * How much of a file to send at a time.
 *
 * A part is what is lost and sent again when the link drops, and what is
 * held in memory, so it should be small; each part is also a request, so
 * not too small. About eight seconds of what the link carries is the
 * balance: on slow Wi-Fi an interruption costs seconds, on a fast one a
 * film is not ten thousand requests.
 */
public object PartSize {
    private const val MIB = 1L shl 20
    private const val SECONDS = 8L
    private const val UNMEASURED = 4 * MIB
    private const val LARGEST = 16 * MIB
    private const val MOST_PARTS = 2000L

    /**
     * The size for the next part of a file of [total] bytes (null if
     * unknown) over a link last measured at [bytesPerSecond] (null before
     * any measure), for a share that takes at most [max] in one part.
     *
     * Between 1 MiB and 16 MiB, never over [max] or the file itself, and
     * never so small that the file would take more than 2000 parts.
     */
    public fun choose(total: Long?, bytesPerSecond: Long?, max: Long): Int {
        val ceiling = min(max, LARGEST).coerceAtLeast(1)
        val floor = min(MIB, ceiling)
        var size = if (bytesPerSecond != null && bytesPerSecond > 0) bytesPerSecond * SECONDS else UNMEASURED
        if (total != null && total > 0) size = max(size, (total + MOST_PARTS - 1) / MOST_PARTS)
        size = size.coerceIn(floor, ceiling)
        if (total != null && total > 0) size = min(size, total)
        return size.toInt()
    }
}
