package io.cobalt.tv.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryShelfTest {

    private val all = CategoryEntry("*", "All", 10)
    private val favourites = CategoryEntry("fav", "★ Favourites", 2)
    private val news = CategoryEntry("1", "News", 3)
    private val sports = CategoryEntry("2", "Sports", 3)
    private val films = CategoryEntry("3", "Films", 2)
    private val kids = CategoryEntry("4", "Kids and family", 1)
    private val entries = listOf(all, favourites, news, sports, films, kids)
    private val fixed = setOf("*", "fav")

    private fun titles(list: List<CategoryEntry>) = list.map { it.title }

    @Test
    fun `with nothing pinned or hidden the portal's order stands`() {
        val shelf = CategoryShelf.arrange(entries, CategoryPrefs(), fixed)
        assertEquals(listOf(all, favourites), shelf.fixed)
        assertEquals(emptyList<CategoryEntry>(), shelf.pinned)
        assertEquals(listOf(news, sports, films, kids), shelf.rest)
        assertEquals(entries, shelf.shown)
        assertFalse(shelf.isEmpty)
    }

    @Test
    fun `pinned categories follow the fixed ones, in the order they were pinned`() {
        val prefs = CategoryPrefs().withPinned("3", true).withPinned("1", true)
        val shelf = CategoryShelf.arrange(entries, prefs, fixed)
        assertEquals(listOf("All", "★ Favourites", "Films", "News", "Sports", "Kids and family"), titles(shelf.shown))
        assertTrue(shelf.isPinned("3"))
        assertFalse(shelf.isPinned("2"))
    }

    @Test
    fun `hidden categories leave the list and are kept apart`() {
        val shelf = CategoryShelf.arrange(entries, CategoryPrefs().withHidden("2", true), fixed)
        assertEquals(listOf("All", "★ Favourites", "News", "Films", "Kids and family"), titles(shelf.shown))
        assertEquals(listOf(sports), shelf.hidden)
        assertNull(shelf.find("2"))
        assertEquals(news, shelf.find("1"))
    }

    @Test
    fun `a fixed category is neither pinned nor hidden, whatever the prefs say`() {
        val prefs = CategoryPrefs(pinned = listOf("fav"), hidden = setOf("*"))
        val shelf = CategoryShelf.arrange(entries, prefs, fixed)
        assertEquals(listOf(all, favourites), shelf.fixed)
        assertEquals(emptyList<CategoryEntry>(), shelf.pinned)
        assertEquals(emptyList<CategoryEntry>(), shelf.hidden)
        assertTrue(shelf.isFixed("*"))
    }

    @Test
    fun `a pin for a category the portal no longer has is ignored, not lost`() {
        val prefs = CategoryPrefs(pinned = listOf("99", "2"), hidden = setOf("98"))
        val shelf = CategoryShelf.arrange(entries, prefs, fixed)
        assertEquals(listOf(sports), shelf.pinned)
        assertEquals(emptyList<CategoryEntry>(), shelf.hidden)
        // The prefs still name it, for when it comes back.
        assertTrue(prefs.isPinned("99"))
    }

    @Test
    fun `pinning shows a hidden category and hiding unpins a pinned one`() {
        val hidden = CategoryPrefs().withHidden("1", true)
        assertTrue(hidden.isHidden("1"))
        val pinned = hidden.withPinned("1", true)
        assertTrue(pinned.isPinned("1"))
        assertFalse(pinned.isHidden("1"))
        val hiddenAgain = pinned.withHidden("1", true)
        assertFalse(hiddenAgain.isPinned("1"))
        assertTrue(hiddenAgain.isHidden("1"))
        assertEquals(CategoryPrefs(), hiddenAgain.withHidden("1", false))
    }

    @Test
    fun `pinning twice pins once and unpinning what is not pinned changes nothing`() {
        val once = CategoryPrefs().withPinned("1", true)
        assertEquals(once, once.withPinned("1", true))
        assertEquals(CategoryPrefs(), CategoryPrefs().withPinned("1", false))
    }

    @Test
    fun `prefs survive being written down and read back`() {
        val prefs = CategoryPrefs(pinned = listOf("3", "1", "cobalt:x"), hidden = setOf("7", "2"))
        assertEquals(prefs, CategoryPrefs.decode(prefs.encode()))
        assertEquals("", CategoryPrefs().encode())
    }

    @Test
    fun `reading back skips what it does not know`() {
        assertEquals(CategoryPrefs(), CategoryPrefs.decode(null))
        assertEquals(CategoryPrefs(), CategoryPrefs.decode(""))
        assertEquals(CategoryPrefs(pinned = listOf("1"), hidden = setOf("2")), CategoryPrefs.decode("+1\n\n?3\n-2\n+\n-"))
        // Named both ways: pinned.
        assertEquals(CategoryPrefs(pinned = listOf("1")), CategoryPrefs.decode("-1\n+1"))
    }

    @Test
    fun `matching keeps the categories with every word, in any case`() {
        val shelf = CategoryShelf.arrange(entries, CategoryPrefs().withPinned("4", true).withHidden("3", true), fixed)
        assertEquals(shelf, shelf.matching("  "))
        val found = shelf.matching("FAM kids")
        assertEquals(listOf(kids), found.shown)
        assertEquals(listOf(kids), found.pinned)
        assertEquals(listOf(films), shelf.matching("fil").hidden)
        assertTrue(shelf.matching("nothing like it").isEmpty)
    }

    @Test
    fun `a pin moves up and down among the pinned, and stops at the ends`() {
        val prefs = CategoryPrefs(pinned = listOf("a", "b", "c"))
        assertEquals(listOf("b", "a", "c"), prefs.moved("b", -1).pinned)
        assertEquals(listOf("a", "c", "b"), prefs.moved("b", +1).pinned)
        assertEquals(prefs, prefs.moved("a", -1))
        assertEquals(prefs, prefs.moved("c", +1))
        assertEquals(prefs, prefs.moved("b", 0))
        assertEquals(prefs, prefs.moved("not pinned", -1))
    }

    @Test
    fun `a move steps over pins the portal no longer sends`() {
        val prefs = CategoryPrefs(pinned = listOf("a", "gone", "b", "c"))
        val present = { id: String -> id != "gone" }
        assertEquals(listOf("b", "a", "gone", "c"), prefs.moved("b", -1, present).pinned)
        assertEquals(listOf("gone", "b", "a", "c"), prefs.moved("a", +1, present).pinned)
        // Nothing on show above it: it stays.
        val top = CategoryPrefs(pinned = listOf("gone", "a"))
        assertEquals(top, top.moved("a", -1, present))
    }
}
