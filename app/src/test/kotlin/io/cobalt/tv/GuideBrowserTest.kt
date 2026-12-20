package io.cobalt.tv

import io.cobalt.stalker.Channel
import io.cobalt.stalker.Guide
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.PortalException
import io.cobalt.stalker.Programme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class GuideBrowserTest {

    // 2023-11-14 22:13:20 UTC.
    private val now = 1_700_000_000_000L
    private val today = LocalDate.of(2023, 11, 14)
    private val news = Channel("1", 1, "News", "cmd", catchupDays = 3)
    private val sport = Channel("2", 2, "Sport", "cmd")

    private class FakeGuide : Guide {
        val asked = mutableListOf<Pair<String, LocalDate>>()
        var gate: CompletableDeferred<Unit>? = null
        var fail = false

        override suspend fun guide(hours: Int) = Result.success(emptyMap<String, List<Programme>>())

        override suspend fun day(channelId: String, date: LocalDate): Result<List<Programme>> {
            asked += channelId to date
            gate?.await()
            if (fail) return Result.failure(PortalException(PortalError.Http(500)))
            return Result.success(listOf(Programme("$channelId on $date", 1, 2, id = "p")))
        }
    }

    private fun TestScope.browser(guide: FakeGuide = FakeGuide(), clock: () -> Long = { now }) =
        GuideBrowser(guide, this, clock, ZoneOffset.UTC) to guide

    @Test
    fun `days run back as far as catch-up keeps, and one ahead`() = runTest {
        val (b, _) = browser()
        assertEquals((-3L..1L).map { today.plusDays(it) }, b.days(news))
        assertEquals(listOf(today, today.plusDays(1)), b.days(sport))
        assertEquals(GuideBrowser.MAX_DAYS_BACK + 2, b.days(news.copy(catchupDays = 90)).size)
    }

    @Test
    fun `showing a channel loads today`() = runTest {
        val (b, guide) = browser()
        b.show(news)
        assertTrue(b.ui.value!!.loading)
        runCurrent()
        val ui = b.ui.value!!
        assertEquals(today, ui.day)
        assertEquals(listOf("1 on $today"), ui.programmes!!.map { it.title })
        assertEquals(listOf("1" to today), guide.asked)
    }

    @Test
    fun `a day outside the channel's is today`() = runTest {
        val (b, _) = browser()
        b.show(sport, today.minusDays(2))
        assertEquals(today, b.ui.value!!.day)
    }

    @Test
    fun `a day seen is not asked for again`() = runTest {
        val (b, guide) = browser()
        b.show(news); runCurrent()
        b.selectDay(today.minusDays(1)); runCurrent()
        b.selectDay(today); runCurrent()
        assertEquals(listOf("1" to today, "1" to today.minusDays(1)), guide.asked)
        assertEquals("1 on $today", b.ui.value!!.programmes!!.single().title)
    }

    @Test
    fun `a kept day is asked again once stale`() = runTest {
        var t = now
        val (b, guide) = browser(clock = { t })
        b.show(news); runCurrent()
        b.show(sport); runCurrent()
        t += 31 * 60 * 1000L
        b.show(news); runCurrent()
        assertEquals(3, guide.asked.size)
    }

    @Test
    fun `an answer for a channel no longer on show is not shown`() = runTest {
        val (b, guide) = browser()
        guide.gate = CompletableDeferred()
        b.show(news)
        runCurrent()
        b.show(sport)
        guide.gate!!.complete(Unit)
        runCurrent()
        assertEquals(sport, b.ui.value!!.channel)
        assertEquals("2 on $today", b.ui.value!!.programmes!!.single().title)
    }

    @Test
    fun `a failure is shown, not kept, and retried`() = runTest {
        val (b, guide) = browser()
        guide.fail = true
        b.show(news); runCurrent()
        assertEquals(PortalError.Http(500), b.ui.value!!.error)
        assertNull(b.ui.value!!.programmes)
        guide.fail = false
        b.retry(); runCurrent()
        assertNull(b.ui.value!!.error)
        assertEquals(2, guide.asked.size)
    }

    @Test
    fun `OK on a programme does what its time allows`() {
        val over = Programme("Over", now - 7_200_000, now - 3_600_000, id = "a", archived = true)
        val on = Programme("On", now - 600_000, now + 600_000, id = "b", archived = true)
        val later = Programme("Later", now + 600_000, now + 1_200_000, id = "c")
        assertEquals(GuideAction.PlayBack, GuideAction.of(over, now, catchup = true))
        assertEquals(GuideAction.Gone, GuideAction.of(over, now, catchup = false))
        assertEquals(GuideAction.Gone, GuideAction.of(over.copy(archived = false), now, catchup = true))
        assertEquals(GuideAction.WatchLive, GuideAction.of(on, now, catchup = true))
        assertEquals(GuideAction.NotYet(later.startMillis), GuideAction.of(later, now, catchup = true))
    }

    @Test
    fun `on now is the programme under way`() {
        val a = Programme("A", now - 10, now + 10)
        val ui = GuideUi(news, listOf(today), today, today, programmes = listOf(Programme("B", 0, now - 10), a))
        assertEquals(a, ui.onNow(now))
        assertNull(ui.copy(programmes = null).onNow(now))
    }
}
