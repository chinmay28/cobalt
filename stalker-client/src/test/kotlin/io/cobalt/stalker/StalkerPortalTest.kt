package io.cobalt.stalker

import app.cash.turbine.test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException

class StalkerPortalTest {

    private val endpoint = "http://h/stalker_portal/server/load.php"
    private val config = PortalConfig("http://h/stalker_portal/c/", Fixtures.identity, resolvedEndpoint = endpoint)

    private fun session(portal: FakePortal, cfg: PortalConfig = config) = StalkerPortal(cfg, portal)

    @Test
    fun `open logs in with handshake then profile`() = runTest {
        val portal = FakePortal()
        val s = session(portal)
        val account = s.open().getOrThrow()

        assertEquals(listOf("handshake", "get_profile"), portal.actions())
        assertEquals(endpoint, account.endpoint)
        assertEquals(120, account.watchdogTimeoutSeconds)
        assertEquals(SessionState.Ready(account), s.state.value)

        val profile = portal.seen[1]
        assertEquals("Bearer TOKEN-ONE", profile.headers["Authorization"])
        assertEquals("http://h/stalker_portal/c/", profile.headers["Referer"])
        assertEquals("SN123", profile.query["sn"])
        assertEquals("MAG250", profile.query["stb_type"])
        assertEquals("5f1c0e9a", profile.query["random"])
        assertFalse("device_id" in profile.query, "optional identity is sent only when set")
        assertFalse("Authorization" in portal.seen[0].headers)
    }

    @Test
    fun `state goes through authenticating`() = runTest {
        val s = session(FakePortal())
        s.state.test {
            assertEquals(SessionState.Idle, awaitItem())
            launch { s.open() }
            assertEquals(SessionState.Authenticating, awaitItem())
            assertTrue(awaitItem() is SessionState.Ready)
        }
    }

    @Test
    fun `a blocked mac is mac not registered`() = runTest {
        val portal = FakePortal()
        portal.route = { if (it.action == "get_profile") FakePortal.ok("profile_blocked.json") else FakePortal.defaultRoute(it) }
        val s = session(portal)
        assertEquals(PortalError.MacNotRegistered, s.open().portalError())
        assertEquals(SessionState.Failed(PortalError.MacNotRegistered), s.state.value)
    }

    @Test
    fun `no network is a network error, not a throw`() = runTest {
        val s = session(FakePortal { throw IOException("down") })
        assertTrue(s.open().portalError() is PortalError.Network)
    }

    @Test
    fun `live tv before open is a programmer error`() = runTest {
        assertThrows<IllegalStateException> { session(FakePortal()).genres() }
    }

    @Test
    fun `channels come sorted by number`() = runTest {
        val s = session(FakePortal()).apply { open() }
        assertEquals(listOf(1, 2, 3), s.channels().getOrThrow().map { it.number })
    }

    @Test
    fun `channels fall back to pages when get_all_channels fails`() = runTest {
        val portal = FakePortal()
        portal.route = {
            when (it.action) {
                "get_all_channels" -> HttpResponse(404, "")
                "get_ordered_list" -> FakePortal.ok(if (it.query["p"] == "1") "ordered_list_p1.json" else "ordered_list_p2.json")
                else -> FakePortal.defaultRoute(it)
            }
        }
        val s = session(portal).apply { open() }
        assertEquals(listOf("1", "2", "3"), s.channels().getOrThrow().map { it.id })
        assertEquals(listOf("1", "2"), portal.seen.filter { it.action == "get_ordered_list" }.map { it.query["p"] })
        assertEquals("*", portal.seen.last().query["genre"])
    }

    @Test
    fun `stream url strips the prefix and is never cached`() = runTest {
        val portal = FakePortal()
        val s = session(portal).apply { open() }
        val channel = s.channels().getOrThrow().first()
        val one = s.streamUrl(channel).getOrThrow()
        val two = s.streamUrl(channel).getOrThrow()

        assertEquals("http://stream.example.invalid/live/play/abc.ts?token=SECRET", one.url)
        assertEquals(one, two)
        val links = portal.seen.filter { it.action == "create_link" }
        assertEquals(2, links.size)
        assertEquals(channel.cmd, links[0].query["cmd"])
        assertEquals(MagRequest.USER_AGENT, one.headers["User-Agent"])
        assertFalse("Authorization" in one.headers)
    }

    @Test
    fun `stream limit is too many connections`() = runTest {
        val portal = FakePortal()
        portal.route = { if (it.action == "create_link") FakePortal.ok("create_link_limit.json") else FakePortal.defaultRoute(it) }
        val s = session(portal).apply { open() }
        val channel = Channel("1", 1, "One", "ffmpeg http://x")
        assertEquals(PortalError.TooManyConnections, s.streamUrl(channel).portalError())
    }

    @Test
    fun `an expired token is refreshed and the call retried exactly once`() = runTest {
        val portal = FakePortal()
        var tokens = 0
        portal.route = {
            when (it.action) {
                "handshake" -> HttpResponse(200, """{"js":{"token":"T${++tokens}"}}""")
                // The portal forgets T1 after the login.
                "get_genres" -> if (it.headers["Authorization"] == "Bearer T1") HttpResponse(401, "") else FakePortal.ok("genres.json")
                else -> FakePortal.defaultRoute(it)
            }
        }
        val s = session(portal).apply { open() }
        assertEquals(3, s.genres().getOrThrow().size)
        assertEquals(
            listOf("handshake", "get_profile", "get_genres", "handshake", "get_profile", "get_genres"),
            portal.actions(),
        )
    }

    @Test
    fun `an empty payload also means log in again`() = runTest {
        val portal = FakePortal()
        var genresAsked = 0
        portal.route = {
            if (it.action == "get_genres" && genresAsked++ == 0) HttpResponse(200, """{"js":""}""") else FakePortal.defaultRoute(it)
        }
        val s = session(portal).apply { open() }
        assertTrue(s.genres().isSuccess)
        assertEquals(2, portal.actions().count { it == "handshake" })
    }

    @Test
    fun `nothing twice, after a good login, is nothing offered rather than a bad MAC`() = runTest {
        val portal = FakePortal()
        portal.route = { if (it.action == "get_genres") HttpResponse(200, """{"js":null}""") else FakePortal.defaultRoute(it) }
        val s = session(portal).apply { open() }
        assertEquals(PortalError.NotOffered, s.genres().portalError())
        assertEquals(2, portal.actions().count { it == "get_genres" })
    }

    @Test
    fun `a token refused twice is a failure, not a loop`() = runTest {
        val portal = FakePortal()
        portal.route = { if (it.action == "get_genres") HttpResponse(403, "") else FakePortal.defaultRoute(it) }
        val s = session(portal).apply { open() }
        assertEquals(PortalError.MacNotRegistered, s.genres().portalError())
        assertEquals(2, portal.actions().count { it == "get_genres" })
    }

    @Test
    fun `concurrent failures share one refresh`() = runTest {
        val portal = FakePortal()
        var tokens = 0
        val gate = CompletableDeferred<Unit>()
        portal.route = {
            when (it.action) {
                "handshake" -> HttpResponse(200, """{"js":{"token":"T${++tokens}"}}""")
                "get_short_epg" -> {
                    if (it.headers["Authorization"] == "Bearer T1") {
                        gate.await() // all three fail together
                        HttpResponse(401, "")
                    } else {
                        FakePortal.ok("short_epg.json")
                    }
                }
                else -> FakePortal.defaultRoute(it)
            }
        }
        val s = session(portal).apply { open() }
        val calls = (1..3).map { async { s.shortEpg("101") } }
        runCurrent()
        gate.complete(Unit)
        calls.awaitAll().forEach { assertTrue(it.isSuccess) }
        assertEquals(2, portal.actions().count { it == "handshake" }, "one login, one refresh")
    }

    @Test
    fun `a remembered endpoint that moved is found again`() = runTest {
        val portal = FakePortal()
        portal.route = {
            when {
                it.path == "/stalker_portal/server/load.php" -> HttpResponse(404, "")
                it.path == "/portal.php" -> FakePortal.defaultRoute(it)
                else -> HttpResponse(404, "")
            }
        }
        val moved = PortalConfig("http://h/c/", Fixtures.identity, resolvedEndpoint = endpoint)
        val account = session(portal, moved).open().getOrThrow()
        assertEquals("http://h/portal.php", account.endpoint)
    }

    @Test
    fun `the watchdog ticks at the portal's interval until cancelled`() = runTest {
        val portal = FakePortal()
        val s = session(portal).apply { open() }
        val job = launch { s.keepAlive() }

        advanceTimeBy(119_000); runCurrent()
        assertEquals(0, portal.actions().count { it == "get_events" })
        advanceTimeBy(1_000); runCurrent()
        assertEquals(1, portal.actions().count { it == "get_events" })
        advanceTimeBy(240_000); runCurrent()
        assertEquals(3, portal.actions().count { it == "get_events" })

        val watchdog = portal.seen.last { it.action == "get_events" }
        assertEquals("watchdog", watchdog.query["type"])
        assertEquals("1", watchdog.query["cur_play_type"])

        job.cancel()
        advanceTimeBy(600_000); runCurrent()
        assertEquals(3, portal.actions().count { it == "get_events" })
    }

    @Test
    fun `a failing watchdog keeps going`() = runTest {
        val portal = FakePortal()
        val s = session(portal).apply { open() }
        portal.route = { if (it.action == "get_events") throw IOException("blip") else FakePortal.defaultRoute(it) }
        val job = launch { s.keepAlive() }
        advanceTimeBy(360_001); runCurrent()
        assertEquals(3, portal.actions().count { it == "get_events" })
        job.cancel()
    }

    @Test
    fun `close forgets the login`() = runTest {
        val s = session(FakePortal()).apply { open() }
        s.close()
        assertEquals(SessionState.Idle, s.state.value)
        assertThrows<IllegalStateException> { s.genres() }
    }
}
