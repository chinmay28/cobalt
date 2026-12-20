package io.cobalt.tv.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecentChannelsTest {

    private val store = MemoryKeyValue()

    @Test
    fun `the channel watched last is first, and appears once`() {
        val recent = RecentChannels(store)
        assertEquals(emptyList<String>(), recent.ids("p1").value)
        recent.watched("p1", "101")
        recent.watched("p1", "202")
        recent.watched("p1", "101")
        assertEquals(listOf("101", "202"), recent.ids("p1").value)
    }

    @Test
    fun `the oldest falls off past the limit`() {
        val recent = RecentChannels(store, max = 3)
        listOf("1", "2", "3", "4").forEach { recent.watched("p1", it) }
        assertEquals(listOf("4", "3", "2"), recent.ids("p1").value)
    }

    @Test
    fun `each portal has its own, there for the next process`() {
        RecentChannels(store).apply {
            watched("p1", "101")
            watched("p2", "5")
            watched("p1", "102")
        }
        val next = RecentChannels(store)
        assertEquals(listOf("102", "101"), next.ids("p1").value)
        assertEquals(listOf("5"), next.ids("p2").value)
    }

    @Test
    fun `an id that could not be read back is not kept`() {
        val recent = RecentChannels(store)
        recent.watched("p1", "")
        recent.watched("p1", "1\n2")
        assertEquals(emptyList<String>(), recent.ids("p1").value)
    }

    @Test
    fun `the list a portal was left on is remembered`() {
        val recent = RecentChannels(store)
        assertNull(recent.lastList("p1"))
        recent.setLastList("p1", "7")
        assertEquals("7", RecentChannels(store).lastList("p1"))
        assertNull(recent.lastList("p2"))
    }

    @Test
    fun `forgetting a portal forgets its channels and its list`() {
        val recent = RecentChannels(store)
        val watching = recent.ids("p1")
        recent.watched("p1", "101")
        recent.setLastList("p1", "7")
        recent.watched("p2", "5")
        recent.forget("p1")
        assertEquals(emptyList<String>(), watching.value)
        assertNull(recent.lastList("p1"))
        assertEquals(listOf("5"), RecentChannels(store).ids("p2").value)
    }

    @Test
    fun `push keeps at least one`() {
        assertEquals(listOf("b"), RecentChannels.push(listOf("a"), "b", 0))
        assertEquals(listOf("b", "a"), RecentChannels.push(listOf("a", "b"), "b", 5))
    }

    @Test
    fun `a key-value store forgets by prefix`() {
        store.put("a/1", "x")
        store.put("a/2", "y")
        store.put("b/1", "z")
        store.forget("a/")
        assertEquals(setOf("b/1"), store.keys())
        store.put("b/1", null)
        assertNull(store.get("b/1"))
    }
}
