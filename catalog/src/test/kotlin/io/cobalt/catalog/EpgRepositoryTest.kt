package io.cobalt.catalog

import io.cobalt.stalker.PortalError
import io.cobalt.stalker.Programme
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpgRepositoryTest {

    private val tv = FakeLiveTv()
    private val base = 10_000_000L

    /** Time is the test scheduler's, offset so programmes sit in a sensible place. */
    private fun TestScope.repo() = EpgRepository(tv, Clock { base + testScheduler.currentTime }, ttlMillis = 15 * 60_000L)

    private fun show(title: String, start: Long, end: Long) = Programme(title, start, end)

    @Test
    fun `cached for fifteen minutes`() = runTest {
        tv.epg = { Result.success(listOf(show("Now", base, base + 3_600_000))) }
        val r = repo()
        assertEquals("Now", r.nowNext("1").single().title)
        assertEquals(1, tv.epgCalls.size)
        r.nowNext("1")
        assertEquals(1, tv.epgCalls.size)
        testScheduler.advanceTimeBy(15 * 60_000L)
        r.nowNext("1")
        assertEquals(2, tv.epgCalls.size)
    }

    @Test
    fun `expires when the current programme ends`() = runTest {
        tv.epg = { Result.success(listOf(show("Short", base, base + 5 * 60_000), show("Next", base + 5 * 60_000, base + 60 * 60_000))) }
        val r = repo()
        assertEquals(2, r.nowNext("1").size)
        testScheduler.advanceTimeBy(5 * 60_000L)
        assertNull("ended programme ends the cache entry", r.peek("1"))
    }

    @Test
    fun `failures are remembered briefly`() = runTest {
        tv.epg = { failure(PortalError.Http(500)) }
        val r = repo()
        assertEquals(emptyList<Programme>(), r.nowNext("1"))
        r.nowNext("1")
        assertEquals(1, tv.epgCalls.size)
        testScheduler.advanceTimeBy(60_000)
        r.nowNext("1")
        assertEquals(2, tv.epgCalls.size)
    }

    @Test
    fun `same channel at once is one request`() = runTest {
        val r = repo()
        (1..5).map { async { r.nowNext("7") } }.awaitAll()
        assertEquals(listOf("7"), tv.epgCalls)
    }

    @Test
    fun `scrolling is rate limited`() = runTest {
        val r = repo()
        val started = testScheduler.currentTime
        (1..10).map { async { r.nowNext("$it") } }.awaitAll()
        assertEquals(10, tv.epgCalls.size)
        assertTrue("at most two at once, saw ${tv.epgPeak}", tv.epgPeak <= 2)
        // Ten one-second requests, two at a time: at least five seconds.
        assertTrue(testScheduler.currentTime - started >= 5_000)
    }

    @Test
    fun `peek never fetches`() = runTest {
        val r = repo()
        assertNull(r.peek("1"))
        assertTrue(tv.epgCalls.isEmpty())
    }
}
