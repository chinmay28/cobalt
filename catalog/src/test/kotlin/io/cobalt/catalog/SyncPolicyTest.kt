package io.cobalt.catalog

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPolicyTest {
    private val p = SyncPolicy(maxAgeMillis = 100)

    @Test
    fun staleness() {
        assertTrue("never synced", p.isStale(null, 0))
        assertFalse(p.isStale(1_000, 1_099))
        assertTrue(p.isStale(1_000, 1_100))
        assertTrue("clock went back", p.isStale(1_000, 999))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `max age must be positive`() {
        SyncPolicy(0)
    }
}
