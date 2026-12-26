package io.cobalt.vps

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The rules of server/internal/control, as its tests have them. */
class ControlTest {
    private val day = 24 * 3600 * 1000L

    @Test
    fun `a portal is known by its address, however it was typed`() {
        assertEquals(Control.portalKey("http://Portal.Example.com/stalker_portal/c/"), Control.portalKey("portal.example.com/stalker_portal/c"))
        assertEquals(Control.portalKey("https://portal.example.com/c/"), Control.portalKey("http://portal.example.com/c/"))
        assertFalse(Control.portalKey("http://portal.example.com/c/").contains("://"))
        assertEquals("", Control.portalKey(""))
    }

    @Test
    fun `the primary's part is held for a week after it last accessed something`() {
        val now = 100 * day
        assertTrue(Control.canClaim(null, 0, "b", now), "nobody is")
        assertTrue(Control.canClaim("b", now, "b", now), "it already is")
        assertFalse(Control.canClaim("a", now - day, "b", now), "watched yesterday")
        assertFalse(Control.canClaim("a", now - 7 * day, "b", now), "a week to the minute")
        assertTrue(Control.canClaim("a", now - 7 * day - 1, "b", now), "a week and a moment")
        assertTrue(Control.canClaim("a", 0, "b", now), "it took the part and has watched nothing")
    }

    @Test
    fun `a rule narrows its own section of its own portal`() {
        val policy = Policy("p", "Kids", listOf(PolicyRule("one/c", "One", Control.LIVE, listOf(PolicyCategory("3", "Kids"), PolicyCategory("5", "Films"), PolicyCategory("3")))))
        val live = policy.scope("one/c", Control.LIVE)
        assertTrue(live.narrowed)
        assertEquals(listOf("3", "5"), live.ids)
        assertTrue(live.has("3"))
        assertFalse(live.has("4"))
        assertFalse(live.has("*"))
        assertFalse(live.has(null))
        // Another section, and another portal, are as the portal has them.
        assertEquals(Scope.OPEN, policy.scope("one/c", "vod"))
        assertEquals(Scope.OPEN, policy.scope("two/c", Control.LIVE))
        assertTrue(Scope.OPEN.has("anything"))
        // A rule with nothing in it lists nothing.
        val none = Policy(name = "None", rules = listOf(PolicyRule("one/c", section = "vod"))).scope("one/c", "vod")
        assertTrue(none.narrowed)
        assertFalse(none.has("1"))
    }

    @Test
    fun `changing one rule leaves the others`() {
        val a = PolicyRule("one/c", "One", Control.LIVE, listOf(PolicyCategory("3")))
        val b = PolicyRule("one/c", "One", "vod", listOf(PolicyCategory("9")))
        val policy = Policy("p", "Kids", listOf(a, b))
        val changed = policy.with("one/c", "One", Control.LIVE, listOf(PolicyCategory("4", "News")))
        assertEquals(listOf(Control.LIVE, "vod"), changed.rules.map { it.section })
        assertEquals(listOf("4"), changed.scope("one/c", Control.LIVE).ids)
        assertEquals(b, changed.rule("one/c", "vod"))
        assertEquals(listOf(b), policy.with("one/c", "One", Control.LIVE, null).rules)
        assertEquals(3, policy.with("two/c", "Two", "vod", emptyList()).rules.size)
        assertNull(policy.rule("two/c", "vod"))
    }

    @Test
    fun `times are read and written as the VPS has them`() {
        assertEquals("1970-01-01T00:00:00Z", Control.stamp(0))
        assertEquals("2026-03-01T20:15:07Z", Control.stamp(1772396107_000))
        assertEquals(1772396107_000, Control.millis("2026-03-01T20:15:07Z"))
        assertEquals(1772396107_123, Control.millis("2026-03-01T20:15:07.123456789Z"))
        assertEquals(1772396107_100, Control.millis("2026-03-01T21:15:07.1+01:00"))
        assertEquals(1709164800_000, Control.millis("2024-02-29T00:00:00Z"))
        assertEquals("2024-02-29T00:00:00Z", Control.stamp(1709164800_000))
        assertEquals(0, Control.millis(""))
        assertEquals(0, Control.millis("0001-01-01T00:00:00Z"))
        assertEquals(0, Control.millis("yesterday"))
    }
}
