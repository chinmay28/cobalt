package io.cobalt.tv.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TilesTest {

    @Test
    fun `a title keeps its tint, and the tints are the web app's`() {
        // The same figures as the page's tiles.test.js: the two apps must agree.
        val titles = listOf("Sport", "News", "Kids", "World News", "★ Favourites", "All", "Кино", "")
        assertEquals(listOf(4, 3, 5, 1, 5, 1, 7, 0), titles.map(Tiles::tint))
        assertEquals("space around it does not count", Tiles.tint("Sport"), Tiles.tint("  Sport "))
        listOf("a", "b", "Drama", "Documentaries 4K").forEach { assertTrue(Tiles.tint(it) in 0 until Tiles.TINTS) }
    }

    @Test
    fun `a monogram, two words give their first letters, one gives its first two`() {
        assertEquals("WN", Tiles.monogram("World News"))
        assertEquals("Sp", Tiles.monogram("sport"))
        assertEquals("X", Tiles.monogram("X"))
        assertEquals("HN", Tiles.monogram("harbour news 24"))
        assertEquals("4F", Tiles.monogram("4K films"))
    }

    @Test
    fun `a monogram passes over marks and symbols`() {
        assertEquals("Fa", Tiles.monogram("★ Favourites"))
        assertEquals("US", Tiles.monogram("| UK | Sport"))
        assertEquals("Ки", Tiles.monogram("🎬 Кино"))
        assertEquals("", Tiles.monogram("★ ★"))
        assertEquals("", Tiles.monogram(""))
    }

    @Test
    fun `live TV opens on the list it was left on, or on the wall of categories`() {
        assertEquals(BrowseLevel.WALL, BrowseLevel.startsOn(null))
        assertEquals(BrowseLevel.WALL, BrowseLevel.startsOn(""))
        assertEquals(BrowseLevel.LIST, BrowseLevel.startsOn("3"))
        assertEquals(BrowseLevel.LIST, BrowseLevel.startsOn("*"))
    }

    @Test
    fun `channels are tiles on a phone unless a list was chosen, and never on a TV`() {
        assertTrue(channelTiles(null, phone = true))
        assertTrue(channelTiles(true, phone = true))
        assertFalse(channelTiles(false, phone = true))
        assertFalse(channelTiles(null, phone = false))
        assertFalse(channelTiles(true, phone = false))
    }
}
