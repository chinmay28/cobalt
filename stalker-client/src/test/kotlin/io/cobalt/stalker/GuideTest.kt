package io.cobalt.stalker

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.LocalDate

class GuideParseTest {

    private fun js(name: String): JsonElement = (readReply(200, fixture(name)) as Reply.Payload).js

    @Test
    fun `a channel says how many days it is kept for catch-up`() {
        val channels = Parse.channelPage(js("catchup_channels.json")).channels
        assertEquals(listOf(3, Parse.DEFAULT_CATCHUP_DAYS, 0), channels.map { it.catchupDays })
    }

    @Test
    fun `a channel without archive fields has no catch-up`() {
        assertTrue(Parse.channelPage(js("all_channels.json")).channels.all { it.catchupDays == 0 })
    }

    @Test
    fun `the full guide is read per channel, skipping the empty and the untitled`() {
        val guide = Parse.epgInfo(js("epg_info.json"))
        assertEquals(setOf("101", "103"), guide.keys)
        val news = guide.getValue("101")
        assertEquals(listOf("Morning News", "Weather"), news.map { it.title })
        assertEquals(Programme("Morning News", 1_700_000_000_000, 1_700_003_600_000, "Headlines", id = "9001", archived = true), news[0])
        assertEquals(null, news[1].description, "a blank description is none")
        assertFalse(news[1].archived)
        assertEquals(listOf("Cartoons"), guide.getValue("103").map { it.title })
    }

    @Test
    fun `a portal with no guide answers an empty list`() {
        assertEquals(emptyMap<String, List<Programme>>(), Parse.epgInfo(js("epg_info_empty.json")))
    }

    @Test
    fun `a day page is ordered by start, with its paging`() {
        val page = Parse.programmePage(js("epg_day_p1.json"))
        assertEquals(listOf("7001", "7002"), page.programmes.map { it.id })
        assertEquals(3, page.total)
        assertEquals(2, page.pageSize)
    }

    @Test
    fun `favourite ids are read as text, once each, whatever their type`() {
        assertEquals(listOf("101", "103"), Parse.favouriteIds(js("fav_ids.json")))
    }

    @Test
    fun `a programme can be replayed once begun, if recorded and known`() {
        val p = Programme("News", 1_000, 2_000, id = "1", archived = true)
        assertTrue(p.replayable(1_500))
        assertTrue(p.replayable(5_000))
        assertFalse(p.replayable(500), "not yet begun")
        assertFalse(p.copy(archived = false).replayable(5_000))
        assertFalse(p.copy(id = null).replayable(5_000))
    }

    @Test
    fun `catch-up needs the programme's id`() {
        val channel = Channel("101", 1, "News", "cmd", catchupDays = 3)
        val c = Catchup(channel, Programme("News", 1, 2, id = "7001", archived = true))
        assertEquals("catchup:101:7001", c.id)
        assertFalse(c.isLive)
        assertThrows<IllegalArgumentException> { Catchup(channel, Programme("News", 1, 2)) }
    }
}

class GuideTest {

    private val endpoint = "http://h/stalker_portal/server/load.php"
    private val config = PortalConfig("http://h/stalker_portal/c/", Fixtures.identity, resolvedEndpoint = endpoint)

    private fun portal(extra: suspend (Seen) -> HttpResponse?): FakePortal =
        FakePortal { call -> extra(call) ?: FakePortal.defaultRoute(call) }

    @Test
    fun `the full guide asks for the period`() = runTest {
        val fake = portal { if (it.action == "get_epg_info") FakePortal.ok("epg_info.json") else null }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        assertEquals(2, s.guide(6).getOrThrow().size)
        val q = fake.seen.last().query
        assertEquals("itv", q["type"])
        assertEquals("6", q["period"])
    }

    @Test
    fun `a day is every page, for the channel and date`() = runTest {
        val fake = portal {
            if (it.action == "get_simple_data_table") FakePortal.ok(if (it.query["p"] == "1") "epg_day_p1.json" else "epg_day_p2.json") else null
        }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        val day = s.day("101", LocalDate.of(2023, 11, 14)).getOrThrow()
        assertEquals(listOf("7001", "7002", "7003"), day.map { it.id })
        val asked = fake.seen.filter { it.action == "get_simple_data_table" }
        assertEquals(listOf("1", "2"), asked.map { it.query["p"] }, "stops once it has every item")
        assertEquals("epg", asked[0].query["type"])
        assertEquals("101", asked[0].query["ch_id"])
        assertEquals("2023-11-14", asked[0].query["date"])
    }

    @Test
    fun `a day stops at a short page, or one that brings nothing new`() = runTest {
        val short = portal { if (it.action == "get_simple_data_table") FakePortal.ok("epg_day_p2.json") else null }
        val s = StalkerPortal(config, short).also { it.open().getOrThrow() }
        assertEquals(1, s.day("101", LocalDate.of(2023, 11, 14)).getOrThrow().size)
        assertEquals(1, short.seen.count { it.action == "get_simple_data_table" })

        // A portal that ignores p and sends page one for ever.
        val stuck = portal { if (it.action == "get_simple_data_table") FakePortal.ok("epg_day_p1.json") else null }
        val t = StalkerPortal(config, stuck).also { it.open().getOrThrow() }
        assertEquals(2, t.day("101", LocalDate.of(2023, 11, 14)).getOrThrow().size)
        assertEquals(2, stuck.seen.count { it.action == "get_simple_data_table" })
    }

    @Test
    fun `catch-up links the programme through the archive`() = runTest {
        val fake = portal { if (it.action == "create_link" && it.query["type"] == "tv_archive") FakePortal.ok("archive_link.json") else null }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        val c = Catchup(Channel("101", 1, "News", "cmd", catchupDays = 3), Programme("News", 1, 2, id = "7001", archived = true))
        assertEquals("http://archive.example/7001.mpg?token=abc", s.catchupStream(c).getOrThrow().url)
        assertEquals("auto /media/7001.mpg", fake.seen.last().query["cmd"])
    }

    @Test
    fun `favourites are read and replaced whole`() = runTest {
        val fake = portal {
            when (it.action) {
                "get_fav_ids" -> FakePortal.ok("fav_ids.json")
                "set_fav" -> FakePortal.ok("set_fav.json")
                else -> null
            }
        }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        assertEquals(listOf("101", "103"), s.favouriteIds().getOrThrow())
        s.setFavourites(listOf("103", "101", "7")).getOrThrow()
        assertEquals("103,101,7", fake.seen.last().query["fav_ch"])
        s.setFavourites(emptyList()).getOrThrow()
        assertEquals("", fake.seen.last().query["fav_ch"])
    }
}
