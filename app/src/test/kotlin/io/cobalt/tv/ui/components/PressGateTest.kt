package io.cobalt.tv.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PressGateTest {

    @Test
    fun `the rest of a press made elsewhere is dropped`() {
        val gate = PressGate()
        // Still held: repeats, then the release.
        assertTrue(gate.dropDown(repeatCount = 2))
        assertTrue(gate.dropDown(repeatCount = 3))
        assertTrue(gate.dropUp())
    }

    @Test
    fun `a press made here passes, down, held and up`() {
        val gate = PressGate()
        assertFalse(gate.dropDown(repeatCount = 0))
        assertFalse(gate.dropDown(repeatCount = 1))
        assertFalse(gate.dropUp())
    }

    @Test
    fun `after the tail of the old press, the next press passes`() {
        val gate = PressGate()
        assertTrue(gate.dropDown(repeatCount = 5))
        assertTrue(gate.dropUp())
        assertFalse(gate.dropDown(repeatCount = 0))
        assertFalse(gate.dropUp())
        // And every one after it.
        assertFalse(gate.dropDown(repeatCount = 0))
        assertFalse(gate.dropUp())
    }

    @Test
    fun `a release with no press seen is dropped`() {
        assertTrue(PressGate().dropUp())
    }
}
