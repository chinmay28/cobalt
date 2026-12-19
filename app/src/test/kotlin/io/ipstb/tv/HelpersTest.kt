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
