package io.cobalt.tv

import io.cobalt.stalker.Favourites
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.PortalException
import io.cobalt.stalker.portalError
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FavouritesBookTest {

    private class FakeFavourites(var kept: List<String> = listOf("1", "2")) : Favourites {
        val sent = mutableListOf<List<String>>()
        var refuse = false

        override suspend fun favouriteIds() =
            if (refuse) Result.failure(PortalException(PortalError.Http(500))) else Result.success(kept)

        override suspend fun setFavourites(ids: List<String>): Result<Unit> {
            sent += ids
            if (refuse) return Result.failure(PortalException(PortalError.Http(500)))
            kept = ids
            return Result.success(Unit)
        }
    }

    @Test
    fun `load shows what the portal keeps`() = runTest {
        val book = FavouritesBook(FakeFavourites())
        assertEquals(emptyList<String>(), book.ids.value)
        book.load()
        assertEquals(listOf("1", "2"), book.ids.value)
        assertTrue(book.contains("2"))
    }

    @Test
    fun `a toggle adds at the end, or removes, and sends the whole set`() = runTest {
        val portal = FakeFavourites()
        val book = FavouritesBook(portal).also { it.load() }

        assertEquals(true, book.toggle("3").getOrThrow())
        assertEquals(listOf("1", "2", "3"), book.ids.value)
        assertEquals(false, book.toggle("1").getOrThrow())
        assertEquals(listOf("2", "3"), book.ids.value)
        assertEquals(listOf(listOf("1", "2", "3"), listOf("2", "3")), portal.sent)
    }

    @Test
    fun `a refused toggle is put back, and says why`() = runTest {
        val portal = FakeFavourites()
        val book = FavouritesBook(portal).also { it.load() }
        portal.refuse = true

        val added = book.toggle("3")
        assertEquals(PortalError.Http(500), added.portalError())
        assertEquals(listOf("1", "2"), book.ids.value)

        book.toggle("1")
        assertEquals(listOf("1", "2").toSet(), book.ids.value.toSet())
    }

    @Test
    fun `a failed load keeps what is shown`() = runTest {
        val portal = FakeFavourites()
        val book = FavouritesBook(portal).also { it.load() }
        portal.refuse = true
        assertTrue(book.load().isFailure)
        assertEquals(listOf("1", "2"), book.ids.value)
    }

    @Test
    fun `toggling before the load works from empty`() = runTest {
        val portal = FakeFavourites()
        val book = FavouritesBook(portal)
        book.toggle("9")
        assertEquals(listOf(listOf("9")), portal.sent)
        assertFalse(book.contains("1"))
    }
}
