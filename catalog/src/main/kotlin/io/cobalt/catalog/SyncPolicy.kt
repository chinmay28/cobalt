package io.cobalt.catalog

/**
 * When the cached channel list is old enough to fetch again. A sync stamped
 * in the future (the clock was moved back) is treated as stale.
 */
public class SyncPolicy(public val maxAgeMillis: Long = TWELVE_HOURS) {
    init {
        require(maxAgeMillis > 0) { "maxAgeMillis must be positive" }
    }

    public fun isStale(lastSync: Long?, now: Long): Boolean =
        lastSync == null || now < lastSync || now - lastSync >= maxAgeMillis

    public companion object {
        public const val TWELVE_HOURS: Long = 12 * 60 * 60 * 1000L
    }
}
