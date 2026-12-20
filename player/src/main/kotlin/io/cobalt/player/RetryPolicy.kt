package io.cobalt.player

import io.cobalt.stalker.PortalError

/**
 * How a failing stream is retried: a fresh link each time (the old one may
 * have expired), up to [maxRetries] times, waiting longer before each.
 */
public class RetryPolicy(
    public val maxRetries: Int = 3,
    public val firstDelayMillis: Long = 1_000,
) {
    init {
        require(maxRetries >= 0) { "maxRetries must not be negative" }
        require(firstDelayMillis >= 0) { "firstDelayMillis must not be negative" }
    }

    /** The wait before retry number [retry] (1-based): 1 s, 2 s, 4 s… */
    public fun delayBefore(retry: Int): Long {
        require(retry >= 1) { "retry is 1-based" }
        return firstDelayMillis shl (retry - 1).coerceAtMost(16)
    }

    /**
     * Whether a portal error is worth another try. A refused MAC or device, an expired
     * account or the stream limit will say the same again.
     */
    public fun isTransient(error: PortalError): Boolean = when (error) {
        PortalError.MacNotRegistered, PortalError.AccountExpired, PortalError.TooManyConnections -> false
        is PortalError.DeviceMismatch -> false
        else -> true
    }
}
