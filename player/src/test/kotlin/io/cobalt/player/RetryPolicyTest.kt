package io.cobalt.player

import io.cobalt.stalker.PortalError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryPolicyTest {
    @Test
    fun backoff() {
        val p = RetryPolicy(firstDelayMillis = 1_000)
        assertEquals(listOf(1_000L, 2_000L, 4_000L), (1..3).map(p::delayBefore))
    }

    @Test
    fun transience() {
        val p = RetryPolicy()
        assertTrue(p.isTransient(PortalError.Http(502)))
        assertTrue(p.isTransient(PortalError.Network(java.io.IOException())))
        assertFalse(p.isTransient(PortalError.TooManyConnections))
        assertFalse(p.isTransient(PortalError.DeviceMismatch("Device conflict - device_id mismatch")))
        assertFalse(p.isTransient(PortalError.MacNotRegistered))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `retries are counted from one`() {
        RetryPolicy().delayBefore(0)
    }
}
