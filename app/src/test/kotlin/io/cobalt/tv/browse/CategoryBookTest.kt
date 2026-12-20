package io.cobalt.tv.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryBookTest {

    private val store = MemoryKeyValue()
    private val live = CategoryBook.liveScope("p1")
    private val vod = CategoryBook.mediaScope("p1", "vod")

    @Test
    fun `a toggle pins, then unpins, and says which`() {
        val book = CategoryBook(store)
        assertEquals(CategoryPrefs(), book.prefs(live).value)
        assertTrue(book.togglePin(live, "7"))
        assertEquals(listOf("7"), book.prefs(live).value.pinned)
        assertFalse(book.togglePin(live, "7"))
        assertEquals(CategoryPrefs(), book.prefs(live).value)
    }

    @Test
    fun `a toggle hides, then shows, and hiding unpins`() {
        val book = CategoryBook(store)
        book.togglePin(live, "7")
        assertTrue(book.toggleHidden(live, "7"))
        assertEquals(CategoryPrefs(hidden = setOf("7")), book.prefs(live).value)
        assertFalse(book.toggleHidden(live, "7"))
        assertEquals(CategoryPrefs(), book.prefs(live).value)
    }

    @Test
    fun `each list of categories has its own pins`() {
        val book = CategoryBook(store)
        book.togglePin(live, "7")
        book.togglePin(vod, "8")
        book.togglePin(CategoryBook.liveScope("p2"), "9")
        assertEquals(listOf("7"), book.prefs(live).value.pinned)
        assertEquals(listOf("8"), book.prefs(vod).value.pinned)
        assertEquals(listOf("9"), book.prefs(CategoryBook.liveScope("p2")).value.pinned)
    }

    @Test
    fun `what is pinned and hidden is there for the next process`() {
        CategoryBook(store).apply {
            togglePin(live, "3")
            togglePin(live, "1")
            toggleHidden(live, "5")
        }
        assertEquals(CategoryPrefs(pinned = listOf("3", "1"), hidden = setOf("5")), CategoryBook(store).prefs(live).value)
    }

    @Test
    fun `nothing pinned or hidden keeps nothing`() {
        val book = CategoryBook(store)
        book.togglePin(live, "3")
        book.togglePin(live, "3")
        assertNull(store.get(live))
    }

    @Test
    fun `forgetting a portal forgets its lists and no other's`() {
        val book = CategoryBook(store)
        val other = CategoryBook.liveScope("p2")
        val watching = book.prefs(live)
        book.togglePin(live, "7")
        book.toggleHidden(vod, "8")
        book.togglePin(other, "9")
        book.forget("p1")
        assertEquals(CategoryPrefs(), watching.value)
        assertEquals(CategoryPrefs(), book.prefs(vod).value)
        assertEquals(listOf("9"), book.prefs(other).value.pinned)
        assertEquals(setOf(other), store.keys())
    }

    @Test
    fun `a portal whose id starts as another's is not forgotten with it`() {
        val book = CategoryBook(store)
        val longer = CategoryBook.liveScope("p10")
        book.togglePin(CategoryBook.liveScope("p1"), "7")
        book.togglePin(longer, "8")
        book.forget("p1")
        assertEquals(listOf("8"), book.prefs(longer).value.pinned)
    }

    @Test
    fun `a pin is moved, kept, and says whether it moved`() {
        val book = CategoryBook(store)
        listOf("a", "b", "c").forEach { book.togglePin(live, it) }
        assertTrue(book.move(live, "c", -1))
        assertFalse(book.move(live, "a", -1))
        assertEquals(listOf("a", "c", "b"), CategoryBook(store).prefs(live).value.pinned)
    }
}
