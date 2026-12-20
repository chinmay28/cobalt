package io.ipstb.tv

import io.ipstb.player.FailReason
import io.ipstb.stalker.PortalError
import io.ipstb.stalker.Programme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class ChannelNumberEntryTest {
    @Test
    fun `gathers digits until complete`() {
        val e = ChannelNumberEntry(maxDigits = 3)
        assertFalse(e.push(1))
        assertFalse(e.push(0))
        assertTrue(e.push(5))
        assertEquals(105, e.take())
        assertTrue(e.isEmpty)
    }

    @Test
    fun `a leading zero is ignored`() {
        val e = ChannelNumberEntry()
        e.push(0)
        e.push(7)
        assertEquals("7", e.digits)
    }

    @Test
    fun `typing past complete starts over`() {
        val e = ChannelNumberEntry(maxDigits = 2)
        e.push(1); e.push(2); e.push(3)
        assertEquals("3", e.digits)
    }

    @Test
    fun `nothing typed is null`() {
        assertNull(ChannelNumberEntry().take())
    }
}

class MacEntryTest {
    @Test
    fun keypad() {
        var d = ""
        "001a79".forEach { d = MacEntry.append(d, it) }
        assertEquals("001A79", d)
        assertEquals(listOf("00", "1A", "79", "", "", ""), MacEntry.boxes(d))
        assertEquals("00:1A:79", MacEntry.format(d))
        assertEquals("001A79", MacEntry.append(d, 'G'))
        val full = "001A79123456"
        assertEquals(full, MacEntry.append(full, '7'))
    }

    @Test
    fun prefix() {
        assertEquals("001A79", MacEntry.withPrefix(""))
        assertEquals("001A79345678", MacEntry.withPrefix("AABBCC345678"))
        assertEquals("001A79", MacEntry.withPrefix("12"))
    }

    @Test
    fun `digits of a stored mac`() {
        assertEquals("001A79123456", MacEntry.digitsOf("00:1a:79:12:34:56"))
    }
}

class TimeTextTest {
    private val t = TimeText(ZoneId.of("UTC"))
    private val p = Programme("News", 1_700_000_000_000, 1_700_003_600_000)

    @Test
    fun times() {
        assertEquals("22:13", t.clock(1_700_000_000_000))
        assertEquals("22:13 – 23:13", t.range(p))
        assertEquals("30 min left", t.remaining(p, 1_700_001_800_000))
        assertEquals("1 min left", t.remaining(p, 1_700_003_599_000))
        assertEquals("Ends 00:13", t.remaining(p.copy(endMillis = p.endMillis + 3_600_000), p.startMillis))
    }
}

class MessagesTest {
    @Test
    fun `every portal error has words`() {
        val errors = listOf(
            PortalError.PortalNotFound, PortalError.MacNotRegistered, PortalError.AccountExpired,
            PortalError.TooManyConnections, PortalError.Http(503), PortalError.Network(java.io.IOException()),
            PortalError.Malformed("x"),
        )
        errors.forEach {
            val m = Messages.portal(it, "portal.example")
            assertTrue(m.title.isNotBlank() && m.body.isNotBlank())
        }
        assertTrue(Messages.portal(PortalError.PortalNotFound, "portal.example").body.contains("portal.example"))
        assertTrue(Messages.portal(PortalError.Http(503)).body.contains("503"))
    }

    @Test
    fun `the stream limit keeps its own headline when playing`() {
        assertEquals("Too many screens", Messages.playback(FailReason.Portal(PortalError.TooManyConnections)).title)
        assertEquals("This channel won't play", Messages.playback(FailReason.Player("Stalled")).title)
    }
}

class DiagnosticsTextTest {
    private val text = DiagnosticsText(ZoneId.of("UTC"))

    @Test
    fun `an exchange shows its call, status, query, headers and answer`() {
        val log = io.ipstb.stalker.DiagnosticsLog(clock = { 3_723_000L })
        log.exchange(
            "http://h/portal.php?type=stb&action=get_profile&sn=SN1",
            mapOf("Cookie" to "mac=00%3A1A"),
            startedAtMillis = 3_723_000L,
            response = io.ipstb.stalker.HttpResponse(200, """{"js":{"status":1}}"""),
            failure = null,
        )
        val card = text.card(log.entries().single())
        assertEquals("01:02:03", card.time)
        assertEquals("stb · get_profile", card.title)
        assertEquals("HTTP 200 · 0 ms", card.status)
        assertFalse(card.failed)
        val sections = card.sections.toMap()
        assertEquals(listOf("GET http://h/portal.php"), sections["Request"])
        assertEquals(listOf("type=stb   action=get_profile   sn=SN1"), sections["Query"])
        assertEquals(listOf("Answer", "Request", "Query", "Headers sent"), card.sections.map { it.first })
        assertEquals(listOf("Cookie: mac=00%3A1A"), sections["Headers sent"])
        assertEquals(listOf("""{"js":{"status":1}}"""), sections["Answer"])
    }

    @Test
    fun `a request with no answer is marked failed`() {
        val log = io.ipstb.stalker.DiagnosticsLog(clock = { 0L })
        log.exchange("http://h/x", emptyMap(), 0L, response = null, failure = java.io.IOException("refused"))
        val card = text.card(log.entries().single())
        assertTrue(card.failed)
        assertEquals("no answer · 0 ms", card.status)
        assertEquals(listOf("IOException: refused"), card.sections.toMap()["Failure"])
        assertNull(card.sections.toMap()["Answer"])
    }

    @Test
    fun `a note is its text`() {
        val log = io.ipstb.stalker.DiagnosticsLog(clock = { 0L })
        log.note("Login failed: MacNotRegistered")
        val card = text.card(log.entries().single())
        assertEquals("Login failed: MacNotRegistered", card.title)
        assertNull(card.status)
        assertTrue(card.sections.isEmpty())
    }
}
