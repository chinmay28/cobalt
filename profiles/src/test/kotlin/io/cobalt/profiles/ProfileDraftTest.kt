package io.cobalt.profiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileDraftTest {

    private val good = ProfileDraft(name = " Home ", portalUrl = " http://portal.example/c/ ", mac = "00-1a-79-12-34-56", serial = " ")

    @Test
    fun `a fresh draft offers the MAG prefix but is not yet valid`() {
        val fresh = ProfileDraft()
        assertEquals("00:1A:79:", fresh.mac)
        assertEquals(
            mapOf(Field.NAME to FieldError.REQUIRED, Field.PORTAL_URL to FieldError.REQUIRED, Field.MAC to FieldError.INVALID_MAC),
            fresh.errors(),
        )
    }

    @Test
    fun `bad url and model`() {
        val errors = good.copy(portalUrl = "ftp://x", model = " ").errors()
        assertEquals(FieldError.INVALID_URL, errors[Field.PORTAL_URL])
        assertEquals(FieldError.REQUIRED, errors[Field.MODEL])
    }

    @Test
    fun `overlong optional fields`() {
        assertEquals(FieldError.TOO_LONG, good.copy(signature = "x".repeat(513)).errors()[Field.SIGNATURE])
    }

    @Test
    fun `toProfile tidies`() {
        val p = good.toProfile("id1")
        assertEquals("Home", p.name)
        assertEquals("http://portal.example/c/", p.portalUrl)
        assertEquals("00:1A:79:12:34:56", p.mac)
        assertNull(p.serial)
        assertTrue(good.validate() is ProfileDraft.Result.Valid)
    }

    @Test
    fun `editing keeps the endpoint only while portal and MAC stay`() {
        val saved = good.toProfile("id1").copy(resolvedEndpoint = "http://portal.example/portal.php", lastChannelId = "7")
        assertEquals("http://portal.example/portal.php", saved.toDraft().copy(name = "Renamed").toProfile("id1", saved).resolvedEndpoint)
        val moved = saved.toDraft().copy(mac = "00:1A:79:00:00:02").toProfile("id1", saved)
        assertNull(moved.resolvedEndpoint)
        assertNull(moved.lastChannelId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `toProfile refuses an invalid draft`() {
        ProfileDraft().toProfile("x")
    }

    @Test
    fun `round trip through the editor`() {
        val p = good.toProfile("id1")
        assertEquals(p, p.toDraft().toProfile("id1", p))
        assertEquals("00:1A:79:12:34:56", p.identity("UTC").mac.value)
    }
}
