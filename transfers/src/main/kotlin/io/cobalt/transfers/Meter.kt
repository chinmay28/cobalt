package io.cobalt.transfers

import kotlin.math.exp

/**
 * How fast a job is going, now.
 *
 * A job moves bytes in two turns: a part is read from the portal, then sent
 * to the share. Each turn has its own speed, measured only while it is that
 * turn's go and smoothed over the last few seconds. What a job manages end
 * to end is what the two allow between them: a part takes its size over one
 * speed and then its size over the other, so the whole goes at
 * read × send / (read + send). Said that way the number holds steady from
 * one turn to the next, and drops when either side stalls.
 *
 * Until something has been sent, the reading speed stands for the whole:
 * that is all there is to go by, and with the share on the same network it
 * is nearly the truth.
 *
 * Safe from any thread: bytes are counted where they are read and written.
 */
internal class Meter(private val clock: () -> Long = ::now) {
    private val reading = Lane()
    private val sending = Lane()

    /** A part is being read from the portal, from now. */
    @Synchronized
    fun reading() {
        sending.rest(clock())
        reading.go(clock())
    }

    /** A part is being sent to the share, from now. */
    @Synchronized
    fun sending() {
        reading.rest(clock())
        sending.go(clock())
    }

    /** Neither, from now: time that passes is not held against either speed. */
    @Synchronized
    fun idle() {
        reading.rest(clock())
        sending.rest(clock())
    }

    /** [bytes] arrived from the portal. */
    @Synchronized
    fun read(bytes: Int) {
        reading.add(bytes, clock())
    }

    /** [bytes] went to the share. */
    @Synchronized
    fun sent(bytes: Int) {
        sending.add(bytes, clock())
    }

    /** Bytes a second, end to end; 0 before anything has moved. */
    @Synchronized
    fun rate(): Long {
        val read = reading.rate(clock())
        val sent = sending.rate(clock())
        return when {
            read == null -> sent ?: 0.0
            sent == null -> read
            read + sent <= 0.0 -> 0.0
            else -> read * sent / (read + sent)
        }.toLong()
    }

    /** One turn's speed: bytes over the time it was that turn's go, lately. */
    private class Lane {
        private var rate: Double? = null
        private var bytes = 0L
        private var millis = 0L
        private var since: Long? = null

        fun go(now: Long) {
            if (since == null) since = now
        }

        fun rest(now: Long) {
            settle(now)
            since = null
        }

        fun add(count: Int, now: Long) {
            bytes += count
            settle(now)
        }

        fun rate(now: Long): Double? {
            settle(now)
            // Before the first stretch is up, what there is so far is better than nothing.
            return rate ?: if (millis >= SOON && bytes > 0) bytes * 1000.0 / millis else null
        }

        /** Counts the time gone by, and folds each full stretch into the speed: recent ones count for more. */
        private fun settle(now: Long) {
            since?.let {
                millis += (now - it).coerceAtLeast(0)
                since = now
            }
            if (millis < STRETCH) return
            val latest = bytes * 1000.0 / millis
            // The longer the stretch, the more of the old speed it replaces.
            val weight = 1 - exp(-millis.toDouble() / MEMORY)
            rate = rate?.let { it * (1 - weight) + latest * weight } ?: latest
            bytes = 0
            millis = 0
        }
    }

    private companion object {
        /** How much time makes one measure. */
        const val STRETCH = 500L

        /** How far back the speed remembers: it is mostly the last second or two. */
        const val MEMORY = 1_000.0

        /** The least time worth a first guess. */
        const val SOON = 100L
    }
}
