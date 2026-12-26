package io.cobalt.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StartPortalTest {

    @Test
    fun `the portal that was open last is opened again`() {
        assertEquals("b", opensAtStart(listOf("a", "b"), "b"))
    }

    @Test
    fun `the only portal there is is opened, whether or not it was open before`() {
        assertEquals("a", opensAtStart(listOf("a"), null))
        assertEquals("a", opensAtStart(listOf("a"), "gone"))
    }

    @Test
    fun `several portals and none of them the last, the list is shown`() {
        assertNull(opensAtStart(listOf("a", "b"), null))
        assertNull(opensAtStart(listOf("a", "b"), "gone"))
    }

    @Test
    fun `no portals, nothing to open`() {
        assertNull(opensAtStart(emptyList(), null))
        assertNull(opensAtStart(emptyList(), "a"))
    }
}
