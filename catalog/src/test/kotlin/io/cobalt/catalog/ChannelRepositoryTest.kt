package io.cobalt.catalog

import io.cobalt.stalker.Genre
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.portalError
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelRepositoryTest {

    private var now = 1_000_000L
    private val clock = Clock { now }
    private val store = MemoryCatalogStore()
    private val tv = FakeLiveTv()
    private fun repo(profile: String = "p1", live: FakeLiveTv = tv) = ChannelRepository(profile, store, live, clock, SyncPolicy(1_000))

    @Test
    fun `first open fetches, a fresh cache does not`() = runTest {
        val r = repo()
        assertEquals(Result.success(true), r.refresh())
        assertEquals(Result.success(false), r.refresh())
        now += 999
        assertEquals(Result.success(false), r.refresh())
        now += 1
        assertEquals(Result.success(true), r.refresh())
        assertEquals(2, tv.channelCalls)
    }

    @Test
    fun `force always fetches`() = runTest {
        val r = repo()
        r.refresh()
        assertEquals(Result.success(true), r.refresh(force = true))
    }

    @Test
    fun `channels by genre, all first in genres`() = runTest {
        val r = repo()
        r.refresh()
        assertEquals(listOf("1", "2"), r.channels().first().map { it.id })
        assertEquals(listOf("1", "2"), r.channels(Genre.ALL).first().map { it.id })
        assertEquals(listOf("1"), r.channels("10").first().map { it.id })
        assertEquals(listOf("*", "10"), r.genres.first().map { it.id })
    }

    @Test
    fun `a portal without genres still gets All`() = runTest {
        tv.genres = failure(PortalError.Http(404))
        val r = repo()
        assertTrue(r.refresh().isSuccess)
        assertEquals(listOf(Genre("*", "All")), r.genres.first())
        assertEquals(2, r.channels().first().size)
    }

    @Test
    fun `a failed fetch keeps the old cache`() = runTest {
        val r = repo()
        r.refresh()
        tv.channels = failure(PortalError.Http(500))
        assertEquals(PortalError.Http(500), r.refresh(force = true).portalError())
        assertEquals(2, r.channels().first().size)
    }

    @Test
    fun `profiles never mix`() = runTest {
        val other = FakeLiveTv().apply {
            channels = Result.success(listOf(io.cobalt.stalker.Channel("9", 9, "Nine", "c9")))
        }
        repo("p1").refresh()
        repo("p2", other).refresh()
        assertEquals(listOf("1", "2"), repo("p1").channels().first().map { it.id })
        assertEquals(listOf("9"), repo("p2", other).channels().first().map { it.id })
        store.clear("p1")
        assertEquals(emptyList<Any>(), repo("p1").channels().first())
        assertEquals(1, repo("p2", other).channels().first().size)
    }
}
