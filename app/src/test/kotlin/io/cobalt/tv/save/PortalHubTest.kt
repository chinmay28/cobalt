package io.cobalt.tv.save

import io.cobalt.profiles.Profile
import io.cobalt.stalker.OkHttpTransport
import io.cobalt.stalker.StalkerPortal
import io.cobalt.transfers.Kind
import io.cobalt.transfers.Origin
import io.cobalt.transfers.TransferJob
import io.cobalt.transfers.Unobtainable
import io.cobalt.tv.ui.FakePortalServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class PortalHubTest {
    private val server = FakePortalServer()
    private val http = OkHttpTransport()
    private val opened = mutableListOf<StalkerPortal>()

    private val profile = Profile(id = "p1", name = "Living room", portalUrl = server.url, mac = "00:1A:79:00:00:01")
    private fun portal(p: Profile) = StalkerPortal(p.portalConfig("UTC"), http)

    private val hub = PortalHub(
        profile = { id -> profile.takeIf { it.id == id } },
        open = { p -> portal(p).also { opened += it } },
    )

    @After
    fun stop() = server.close()

    /** Logins the portal has seen: each asks for the profile once. */
    private fun logins() = generateSequence { server.server.takeRequest(0, java.util.concurrent.TimeUnit.MILLISECONDS) }
        .count { it.requestUrl?.queryParameter("action") == "get_profile" }

    @Test
    fun `with none lent the hub logs in once, and keeps that session`() = runBlocking {
        val first = hub.portal("p1")
        val second = hub.portal("p1")
        assertSame(first, second)
        assertEquals(1, opened.size)
        assertEquals(1, logins())
    }

    @Test
    fun `a lent session is the one used, and the hub's own is let go`() = runBlocking {
        val own = hub.portal("p1")
        val apps = portal(profile).also { it.open() }
        hub.lend("p1", apps)
        assertSame(apps, hub.portal("p1"))

        // Taken back, the hub logs in again rather than use the session it dropped.
        hub.takeBack(apps)
        val again = hub.portal("p1")
        assertNotSame(apps, again)
        assertNotSame(own, again)
        assertEquals(2, opened.size)
    }

    @Test
    fun `a session lent for another portal is not used for this one`() = runBlocking {
        val other = portal(profile.copy(id = "p2")).also { it.open() }
        hub.lend("p2", other)
        assertNotSame(other, hub.portal("p1"))
        // Taking back a session that is not the one lent changes nothing.
        hub.takeBack(portal(profile))
        assertSame(other, hub.portal("p2"))
    }

    @Test
    fun `a portal that is gone or turns the box away is an error to read`() = runBlocking {
        val links = PortalLinks(hub)
        val gone = job(Origin.Live("101", 101, "Harbour News 24", "ffmpeg http://localhost/ch/101")).copy(profileId = "nobody")
        try {
            links.link(gone)
            fail("no profile, no link")
        } catch (e: IOException) {
            assertTrue(e.message!!.isNotBlank())
        }
    }

    @Test
    fun `links come from whichever session the hub has, and a closed one is replaced`() = runBlocking {
        val links = PortalLinks(hub)
        val live = links.link(job(Origin.Live("101", 101, "Harbour News 24", "ffmpeg http://localhost/ch/101")))
        assertTrue(live.url.endsWith("/live/stream.ts"))

        val film = links.link(job(Origin.Media("VOD", "11", "The Long Harbour", "film11", "PLAYABLE")))
        assertTrue(film.url.contains("/vod/"))

        // The hub's session closed under it: the next link logs in afresh.
        opened.single().close()
        val after = links.link(job(Origin.Media("VOD", "11", "The Long Harbour", "film11", "PLAYABLE")))
        assertTrue(after.url.contains("/vod/"))
        assertEquals(2, opened.size)
    }

    @Test
    fun `a job with nothing to ask the portal for says so, and the portal is not asked`() = runBlocking {
        val links = PortalLinks(hub)
        // As queued from a title that listed its episodes by number and gave no cmd.
        for (cmd in listOf(null, "", "  ")) {
            try {
                links.link(job(Origin.Media("VOD", "1276966:6", "Episode 6", cmd, "EPISODE", episode = 6)))
                fail("nothing to ask for, no link")
            } catch (e: Unobtainable) {
                assertEquals(PortalLinks.NOT_ASKABLE, e.message)
            }
        }
        assertTrue(opened.isEmpty())
        assertEquals(0, logins())
    }

    private fun job(origin: Origin) = TransferJob(
        id = "j", kind = if (origin is Origin.Live) Kind.LIVE else Kind.FILE, title = "t", folder = "f",
        profileId = "p1", origin = origin, path = listOf("x"), createdAt = 0,
    )
}
