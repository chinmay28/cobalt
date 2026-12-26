package io.cobalt.tv

import io.cobalt.vps.ClientView
import io.cobalt.vps.Control
import io.cobalt.vps.ControlState
import io.cobalt.vps.Played
import io.cobalt.vps.Policy
import io.cobalt.vps.PolicyCategory
import io.cobalt.vps.PolicyRule
import io.cobalt.vps.PrimaryView
import io.cobalt.vps.Standing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same words as the web app's control.test.js. */
class ControlTextTest {
    private val now = Control.millis("2026-12-20T12:00:00Z")

    @Test
    fun `how long ago`() {
        assertEquals("never", ControlText.ago("", now))
        assertEquals("today", ControlText.ago("2026-12-20T01:00:00Z", now))
        assertEquals("yesterday", ControlText.ago("2026-12-19T11:00:00Z", now))
        assertEquals("10 days ago", ControlText.ago("2026-12-10T12:00:00Z", now))
        assertEquals("6 months ago", ControlText.ago("2026-06-20T12:00:00Z", now))
    }

    @Test
    fun `who is the primary, and whether its place can be taken`() {
        val none = ControlText.primacy(Standing(canClaim = true), now)
        assertEquals("Nobody is the primary client yet", none.title)
        assertTrue(none.canClaim)
        assertFalse(none.inCharge)
        val open = ControlText.primacy(Standing(canClaim = true, inCharge = true), now)
        assertTrue(open.inCharge && !open.isPrimary && open.canClaim)
        assertTrue(open.body, "every client can" in open.body)
        val mine = ControlText.primacy(Standing(primary = PrimaryView(name = "Here"), isPrimary = true), now)
        assertEquals("This is the primary client", mine.title)
        assertFalse(mine.canClaim)
        val held = ControlText.primacy(Standing(primary = PrimaryView(name = "Living room", accessed = "2026-12-18T12:00:00Z", heldUntil = "2026-12-25T12:00:00Z")), now)
        assertEquals("Living room is the primary client", held.title)
        assertTrue(held.body, "2 days ago" in held.body && "5 days from now" in held.body)
        assertFalse(held.canClaim)
        val lapsed = ControlText.primacy(Standing(primary = PrimaryView(name = "Living room", accessed = "2026-12-01T12:00:00Z", heldUntil = "2026-12-08T12:00:00Z"), canClaim = true), now)
        assertTrue(lapsed.canClaim)
        assertTrue("can take its place" in lapsed.body)
        // One that took the part and has watched nothing holds nothing.
        val idle = ControlText.primacy(Standing(primary = PrimaryView(name = "Living room", since = "2026-12-20T11:00:00Z"), canClaim = true), now)
        assertTrue(idle.body, "watched nothing yet" in idle.body)
    }

    @Test
    fun `what the primary sees of a client`() {
        val write = { millis: Long -> Control.stamp(millis).take(16) }
        assertEquals(
            listOf("Last accessed" to "2026-12-18T12:00 (2 days ago)", "Last seen" to "2026-12-20T11:00 (today)", "First seen" to "2026-06-20T12:00 (6 months ago)"),
            ControlText.metrics(ClientView(accessed = "2026-12-18T12:00:00Z", seen = "2026-12-20T11:00:00Z", since = "2026-06-20T12:00:00Z"), now, write),
        )
        assertEquals("Last accessed" to "Never", ControlText.metrics(ClientView(primary = true), now, write)[0])
        assertTrue("taken now" in ControlText.metrics(ClientView(primary = true), now, write)[3].second)
        assertEquals(
            "Its place can be taken from 2026-12-25T12:00, if it watches nothing more",
            ControlText.metrics(ClientView(primary = true, accessed = "2026-12-18T12:00:00Z"), now, write)[3].second,
        )
    }

    @Test
    fun `how this client stands, for the settings`() {
        assertEquals("", ControlText.standingLine(ControlState()))
        assertEquals("This is the primary client. Nothing is narrowed here.", ControlText.standingLine(ControlState(Standing(isPrimary = true))))
        assertEquals(
            "Living room is the primary client. Lists and searches are narrowed by “Kids”.",
            ControlText.standingLine(ControlState(Standing(primary = PrimaryView(name = "Living room"), policy = Policy("p", "Kids")))),
        )
        assertTrue(ControlText.standingLine(ControlState(Standing())).startsWith("Nobody is the primary client yet, so every client is in charge."))
    }

    @Test
    fun `what a policy narrows, in a line`() {
        val kids = Policy("p1", "Kids", listOf(
            PolicyRule("tv.example", "Ours", Control.LIVE, listOf(PolicyCategory("4", "Kids"))),
            PolicyRule("tv.example", "Ours", "vod"),
            PolicyRule("far.example", "Theirs", "series", listOf(PolicyCategory("1", "A"), PolicyCategory("2", "B"))),
        ))
        assertEquals("Live TV to 1 category · Video club to nothing · Series to 2 categories", ControlText.narrows(kids, mapOf("vod" to "Video club", "series" to "Series")))
        assertEquals("Narrows nothing yet.", ControlText.narrows(Policy(name = "New")))
    }

    @Test
    fun `what was watched, for a row`() {
        assertEquals("Channel · News · Ours", ControlText.played(Played("channel", "News 24", category = "News", portal = "Ours")))
        assertEquals("Episode · Harbour Lights · Season 1", ControlText.played(Played("episode", "Episode 3", under = "Harbour Lights · Season 1")))
        assertEquals("opera", ControlText.played(Played("opera", "X")))
    }

    @Test
    fun `what was watched is headed by its day`() {
        val rows = ControlText.byDay(listOf(Played("film", "A", at = "2026-12-20T10:00:00Z"), Played("film", "B", at = "2026-12-20T09:00:00Z"), Played("film", "C", at = "2026-12-19T09:00:00Z"))) {
            Control.stamp(it).take(10)
        }
        assertEquals(listOf("2026-12-20", "A", "B", "2026-12-19", "C"), rows.map { if (it is WatchedRow.Day) it.day else (it as WatchedRow.Entry).entry.title })
    }

    @Test
    fun `a refusal is said in words`() {
        assertTrue("within the week" in ControlText.refusal("PRIMARY_HELD"))
        assertTrue("TEAPOT" in ControlText.refusal("TEAPOT"))
    }
}
