package io.cobalt.stalker

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class ParseTest {

    private fun js(name: String): JsonElement = (readReply(200, fixture(name)) as Reply.Payload).js

    private fun errorOf(block: () -> Unit): PortalError = assertThrows<PortalException> { block() }.error

    @Test
    fun `genres read ids of either type and skip the broken`() {
        assertEquals(
            listOf(Genre("*", "All"), Genre("10", "News", 1), Genre("11", "Sports")),
            Parse.genres(js("genres.json")),
        )
    }

    @Test
    fun `channels read leniently`() {
        val page = Parse.channelPage(js("all_channels.json"))
        assertEquals(listOf("203", "101", "102"), page.channels.map { it.id })
        val news = page.channels[1]
        assertEquals(1, news.number)
        assertEquals("10", news.genreId)
        assertNull(news.logo, "a relative logo is dropped")
        assertEquals("http://example.invalid/logos/203.png", page.channels[0].logo)
        assertEquals(3, page.total)
    }

    @Test
    fun `short epg in order, in milliseconds`() {
        val epg = Parse.shortEpg(js("short_epg.json"))
        assertEquals(listOf("Evening News", "Late Bulletin"), epg.map { it.title })
        assertEquals(1_700_000_000_000L, epg[0].startMillis)
        assertNull(epg[0].description)
    }

    @ParameterizedTest
    @CsvSource(
        "ffmpeg http://a/b.ts, http://a/b.ts",
        "auto http://a/b.m3u8, http://a/b.m3u8",
        "FFMPEG   http://a/b, http://a/b",
        "ffrt2 http://a/b, http://a/b",
        "http://a/b, http://a/b",
        "rtmp://a/b, rtmp://a/b",
    )
    fun `player prefixes come off`(cmd: String, url: String) {
        assertEquals(url, Parse.playableUrl(cmd))
    }

    @Test
    fun `a cmd without a URL is not playable`() {
        assertNull(Parse.playableUrl("ffmpeg "))
        assertNull(Parse.playableUrl("ffmpeg /ch/1"))
    }

    @Test
    fun `create_link limit is too many connections`() {
        assertEquals(PortalError.TooManyConnections, errorOf { Parse.link(js("create_link_limit.json")) })
        // The portal's own refusal for one channel is no stream, not an unreadable answer.
        val none = Json.parseToJsonElement("""{"id":"","cmd":"","error":"nothing_to_play"}""")
        assertEquals(PortalError.NoStream("nothing_to_play"), errorOf { Parse.link(none) })
    }

    @Test
    fun `profile statuses`() {
        assertEquals(120, Parse.profile(js("profile_ok.json"), "e").watchdogTimeoutSeconds)
        assertEquals(PortalError.MacNotRegistered, errorOf { Parse.profile(js("profile_blocked.json"), "e") })
        assertEquals(PortalError.AccountExpired, errorOf { Parse.profile(js("profile_expired.json"), "e") })
        assertEquals(
            PortalError.DeviceMismatch("Device conflict - device_id mismatch"),
            errorOf { Parse.profile(js("profile_device_mismatch.json"), "e") },
        )
        assertEquals(PortalError.MacNotRegistered, errorOf { Parse.profile(Json.parseToJsonElement("null"), "e") })
    }

    @Test
    fun `envelopes`() {
        assertEquals(Reply.Unauthorized, readReply(401, ""))
        assertEquals(Reply.Unauthorized, readReply(200, "Authorization failed."))
        assertEquals(PortalError.Http(500), errorOf { readReply(500, "") })
        assertEquals(PortalError.Malformed::class, errorOf { readReply(200, "<html>") }::class)
        assertEquals(true, (readReply(200, """{"js":""}""") as Reply.Payload).js.isEmptyPayload())
        assertEquals(false, (readReply(200, """{"js":[]}""") as Reply.Payload).js.isEmptyPayload())
    }
}
