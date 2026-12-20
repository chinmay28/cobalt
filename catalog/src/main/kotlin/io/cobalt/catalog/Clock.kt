package io.cobalt.catalog

/** Wall-clock milliseconds. Tests pass their own. */
public fun interface Clock {
    public fun now(): Long

    public companion object {
        public val System: Clock = Clock { java.lang.System.currentTimeMillis() }
    }
}
