package io.cobalt.vps

import io.cobalt.stalker.DeviceIdentity
import io.cobalt.stalker.MacAddress
import io.cobalt.stalker.PortalConfig
import io.cobalt.vps.fake.FakeVps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** A device with one portal, out on the internet, and a VPS. */
class VpsProxyTest {
    private val mac = "00:1A:79:12:34:56"
    private val portal = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val at = "http://$HOST:$port"
                val js = when (request.requestUrl!!.queryParameter("action")) {
                    "handshake" -> """{"token":"T"}"""
                    "get_profile" -> """{"id":"1","status":0}"""
                    "get_all_channels" -> """{"data":[{"id":"1","number":"1","name":"One","cmd":"ffmpeg http://localhost/ch/1"}],"total_items":1,"max_page_items":14}"""
                    "create_link" -> """{"cmd":"ffmpeg $at/live.ts"}"""
                    else -> return MockResponse().setBody("picture")
                }
                return MockResponse().setBody("""{"js":$js}""")
            }
        }
    }
    private val vps = FakeVps()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = object : VpsStore {
        var on = false
        var text: String? = null
        override fun read() = on to text
        override fun write(on: Boolean, text: String?) { this.on = on; this.text = text }
    }
    @Volatile private var mine = listOf(Mirrored("a", "Ours", "http://$HOST:${portal.port}/stalker_portal/c/", mac, "MAG250", serial = "SN1", deviceId = "D1"))
    private val turns = AtomicInteger()
    private var router = Router()
    private var others = mutableListOf<AutoCloseable>()

    private fun open(): VpsProxy {
        router = Router()
        return VpsProxy(
            scope, router, store, mirrored = { mine },
            portals = { mine.take(1).map { Named(it.name, PortalConfig(it.portalUrl, DeviceIdentity(MacAddress.parse(mac)!!, timezone = "Europe/London"))) } },
            version = "v1", timezone = { "Europe/London" }, keyName = "cobalt-tv@test",
            turned = { turns.incrementAndGet() }, pack = { it.write(ByteArray(3_000_000)) }, mirrorEveryMillis = 20,
        )
    }
    private var proxy = open()

    @AfterEach
    fun close() {
        scope.cancel()
        router.through(null)
        vps.close()
        others.forEach { it.close() }
        portal.shutdown()
    }

    private fun aim(user: String = "root", host: FakeVps = vps) {
        proxy.aim(Target("127.0.0.1", host.port, user))
        host.authorize(user, proxy.status.value.publicKey)
    }

    private fun eventually(what: String, seconds: Long = 15, yes: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (System.nanoTime() < end) if (yes()) return else Thread.sleep(10)
        throw AssertionError("never: $what (${proxy.status.value})")
    }

    /** Goes through setting up, agreeing to the machine, and returns how it ended. */
    private fun setUp(): Setup {
        proxy.setUp()
        var least = 0
        eventually("setup ends") {
            val s = proxy.status.value.setup!!
            assertTrue(s.percent >= least, "the bar went back from $least to ${s.percent}")
            least = s.percent
            if (s.phase == Setup.Phase.ASKING) proxy.trust()
            !s.running
        }
        return proxy.status.value.setup!!
    }

    private fun fetch(): String = router.route(OkHttpClient()).newCall(Request.Builder().url("http://$HOST:${portal.port}/x").build()).execute().use { it.body!!.string() }

    @Test
    fun `setting up`() {
        aim()
        assertTrue(proxy.status.value.publicKey.matches(Regex("ecdsa-sha2-nistp256 AAAA\\S+ cobalt-tv@test")), proxy.status.value.publicKey)
        val end = setUp()
        assertEquals(Setup.Phase.DONE, end.phase, "$end")
        assertEquals(100, end.percent)
        assertFalse(end.keyLeft)
        assertEquals(listOf("check", "receive", "install", "tunnel", "seal"), vps.ran)
        assertEquals(3_000_000, vps.received)
        assertEquals("OursSN1", vps.cobalt.names())

        // Everything goes by it, by name, and nothing has gone straight out since.
        vps.asked.clear()
        assertEquals("picture", fetch())
        assertTrue(HOST in vps.asked, "${vps.asked}")
        val ways = router.ways()
        assertTrue(ways.viaVps && ways.direct == 0 && ways.vps > 0, "$ways")
        assertTrue(turns.get() > 0)

        // The key can carry connections now, and no longer change the machine.
        assertFalse(vps.authorized("root"))
        assertTrue(vps.authorized("cobalt-tunnel"))
        val s = proxy.status.value
        assertTrue(s.on && s.ready && s.tunnel!!.up && s.fingerprint.startsWith("SHA256:"), "$s")
    }

    @Test
    fun `it is on from the start`() {
        aim()
        setUp()
        proxy = open()
        assertEquals("picture", fetch())
        assertEquals(0, router.ways().direct)
        assertTrue(router.ways().vps > 0)
    }

    @Test
    fun `what can no longer be read lets nothing out, until it is forgotten`() {
        aim()
        setUp()
        store.text = null
        proxy = open()
        assertTrue(proxy.status.value.lost)
        assertThrows(IOException::class.java) { fetch() }
        assertEquals(0, router.ways().direct)
        proxy.forget()
        assertEquals("picture", fetch())
        assertFalse(store.on)
    }

    @Test
    fun `when the tunnel drops nothing goes straight, and it comes back by itself`() {
        val key = FakeVps.ecKey()
        val first = FakeVps(hostKey = key).also { others += it }
        aim(host = first)
        assertEquals(Setup.Phase.DONE, setUp().phase)
        first.stop()
        eventually("it is seen to be down") { !proxy.status.value.tunnel!!.up }
        assertThrows(IOException::class.java) { fetch() }
        val again = FakeVps(first.port, key).also { others += it }
        again.authorize("cobalt-tunnel", proxy.status.value.publicKey)
        eventually("it is back") { runCatching { fetch() }.isSuccess }
        assertEquals(0, router.ways().direct)
    }

    @Test
    fun `switching it off and on, and forgetting it`() {
        proxy.switch(true)
        assertFalse(proxy.status.value.on)
        aim()
        setUp()
        proxy.switch(false)
        fetch()
        assertEquals(1, router.ways().direct)
        proxy.switch(true)
        fetch()
        assertEquals(0, router.ways().direct)
        // Another machine is not to be aimed at while this one carries it all.
        proxy.aim(Target("vps.example.com"))
        assertEquals("127.0.0.1", proxy.status.value.target.host)
        val key = proxy.status.value.publicKey
        proxy.forget()
        assertEquals(VpsStatus(), proxy.status.value)
        aim()
        assertNotEquals(key, proxy.status.value.publicKey)
    }

    @Test
    fun `what is changed here is changed there`() {
        // A portal someone put there by hand is theirs.
        vps.cobalt.put("""{"name":"Theirs","portalUrl":"http://other.example.com/c/","mac":"$mac","model":"MAG250"}""")
        aim()
        setUp()
        val ours = mine.single()
        mine = listOf(ours.copy(name = "Renamed", serial = "SN2"), ours.copy(id = "b", name = "Second", portalUrl = "http://two.example.com/c/", serial = ""))
        eventually("the changes are there") { vps.cobalt.names() == "Theirs,RenamedSN2,Second" }
        mine = mine.take(1)
        eventually("a portal removed here is removed there") { vps.cobalt.names() == "Theirs,RenamedSN2" }
        assertNull(proxy.status.value.copyFailure)
    }

    private fun stops(problem: Problem, vararg ran: String) {
        val end = setUp()
        assertEquals(problem, end.problem, "$end")
        assertEquals(ran.toList(), vps.ran.toList())
        // Everything still goes the way it went.
        assertFalse(proxy.status.value.on)
        assertFalse(router.ways().viaVps)
        assertEquals("picture", fetch())
    }

    @Test fun `the key is not there`() { proxy.aim(Target("127.0.0.1", vps.port)); stops(Problem.KEY_REFUSED) }
    @Test fun `no way to be root`() { vps.root = false; aim("pi"); stops(Problem.NO_ROOT) }
    @Test fun `no systemd`() { vps.systemd = false; aim(); stops(Problem.NO_SYSTEMD, "check") }
    @Test fun `no connections for anyone`() { vps.reaches = { false }; aim(); stops(Problem.NO_FORWARDING, "check") }
    @Test fun `the provider blocks the VPS`() { vps.reaches = { it != HOST }; aim(); stops(Problem.PROVIDER_BLOCKED, "check") }
    @Test
    fun `the portal works from nowhere`() {
        mine = listOf(mine.single().copy(portalUrl = "http://$HOST:9/c/"))
        aim()
        stops(Problem.PORTAL_FAILED, "check")
    }

    @Test fun `the installer fails`() { vps.fails = "install"; aim(); stops(Problem.INSTALL_FAILED, "check", "receive", "install") }
    @Test fun `the tunnel's user fails`() { vps.fails = "tunnel"; aim(); stops(Problem.TUNNEL_FAILED, "check", "receive", "install", "tunnel") }

    @Test
    fun `a user who can use sudo will do`() {
        aim("pi")
        assertEquals(Setup.Phase.DONE, setUp().phase)
    }

    @Test
    fun `another machine at the same address is not trusted`() {
        val first = FakeVps().also { others += it; it.fails = "install" }
        aim(host = first)
        setUp()
        first.stop()
        val impostor = FakeVps(first.port).also { others += it }
        impostor.authorize("root", proxy.status.value.publicKey)
        assertEquals(Problem.HOST_CHANGED, setUp().problem)
        assertTrue(impostor.ran.isEmpty())
    }

    @Test
    fun `tried again it does not install twice, and says when the key is left`() {
        vps.fails = "tunnel"
        aim()
        setUp()
        vps.fails = "seal"
        val end = setUp()
        assertEquals(Setup.Phase.DONE, end.phase, "$end")
        assertTrue(end.keyLeft)
        assertEquals("check receive install tunnel check tunnel seal", vps.ran.joinToString(" "))
    }

    @Test
    fun `it can be stopped while it asks`() {
        aim()
        proxy.setUp()
        eventually("it asks") { proxy.status.value.setup!!.phase == Setup.Phase.ASKING }
        proxy.cancel()
        eventually("it stops") { proxy.status.value.setup!!.problem == Problem.CANCELLED }
    }

    @Test
    fun `a slow connection holds up no other`() {
        val quiet = java.net.ServerSocket(0).also { others += it }
        aim()
        setUp()
        val client = router.route(OkHttpClient())
        val slow = client.newCall(Request.Builder().url("http://$HOST:${quiet.localPort}/").build())
        slow.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: IOException) = Unit
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) = response.close()
        })
        assertEquals("picture", fetch())
        slow.cancel()
    }

    @Test
    fun `machines that make no sense`() {
        for (bad in listOf(Target(""), Target("a b"), Target("http://x"), Target("x", 70000), Target("x", user = "a;b"), Target("-oProxyCommand=x"))) {
            assertTrue(VpsProxy.problems(bad).isNotEmpty(), "$bad")
        }
        assertTrue(VpsProxy.problems(Target("2001:db8::1")).isEmpty())
    }

    @Test
    fun `the server is packed with it, as a checkout`() {
        val packed = java.io.ByteArrayOutputStream().also(Remote::pack).toByteArray()
        val tar = java.util.zip.GZIPInputStream(packed.inputStream()).readBytes().decodeToString()
        for (name in listOf("scripts/quickstart.sh", "server/go.mod", "server/go.sum", "server/source.go", "server/deploy/quickstart.sh", "server/deploy/cobalt.service", "server/internal/webui/app/index.html")) {
            assertTrue(name in tar, name)
        }
        assertFalse("_test.go\u0000" in tar)
    }

    private companion object { const val HOST = "portal.example.com" }
}
