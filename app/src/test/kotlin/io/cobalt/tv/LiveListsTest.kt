package io.cobalt.tv

import io.cobalt.stalker.Channel
import io.cobalt.stalker.Genre
import io.cobalt.tv.browse.RecentChannels
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveListsTest {
    private val channel = Channel(id = "7", number = 7, name = "Seven", cmd = "", genreId = "n")

    @Test
    fun `a channel is in All, in Recent and in its own genre`() {
        assertEquals(listOf(Genre.ALL, RecentChannels.GENRE_ID, "n"), liveLists(channel, emptySet(), emptySet()))
    }

    @Test
    fun `a favourite is in the favourites, and a channel of a hidden genre is not in All`() {
        assertEquals(listOf(FavouritesBook.GENRE_ID, RecentChannels.GENRE_ID, "n"), liveLists(channel, setOf("7"), setOf("n")))
    }

    @Test
    fun `a channel with no genre, and one that has gone`() {
        assertEquals(listOf(Genre.ALL, RecentChannels.GENRE_ID), liveLists(channel.copy(genreId = null), emptySet(), emptySet()))
        assertEquals(emptyList<String>(), liveLists(null, emptySet(), emptySet()))
    }
}
