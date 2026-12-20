package io.cobalt.transfers

import kotlin.math.min

/**
 * How long to wait for what. Kept in one place so that tests can run a
 * day's worth of trouble in a second.
 */
internal data class Timing(
    /** How long to wait before try number n (from 0) of something that just failed. */
    val backoff: (Int) -> Long = { n -> min(30_000L, 1_000L shl min(n, 5)) },
    /** How long the share may fail to take a part of a file before the job gives up. */
    val sinkPatience: Long = 5 * 60_000L,
    /** How long a part of a recording is held on to: the channel does not wait, so its bytes pile up. */
    val livePartPatience: Long = 20_000L,
    /** How often to ask whether a file that is all there has been stored. */
    val storingPoll: Long = 5_000L,
    /** How many times the share may fail to store a file before the job gives up. */
    val storeTries: Int = 4,
    /** How long a recording's bytes wait for a part to fill before they are sent anyway. */
    val liveFlushAfter: Long = 15_000L,
    /** How often a running job says how fast it is going. */
    val speedEvery: Long = 1_000L,
    /** How often, at most, progress is written down. */
    val checkpointEvery: Long = 1_000L,
    /** How many times in a row a file's source may fail, with nothing read in between. */
    val sourceFailures: Int = 10,
    /** How many times a file is begun again because the share lost it. */
    val restarts: Int = 3,
    /** How soon a live playlist is read again, as a share of its segment length; and the soonest. */
    val reloadShare: Double = 0.5,
    val reloadSoonest: Long = 500L,
)
