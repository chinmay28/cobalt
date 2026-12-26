package io.cobalt.vps

import io.cobalt.stalker.DeviceIdentity
import io.cobalt.stalker.MacAddress
import io.cobalt.stalker.PortalConfig
import io.cobalt.vps.fake.FakeVps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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

    private val waiting = object : PlayedStore {
        var text: String? = null
        override fun read() = text
        override fun write(text: String?) { this.text = text }
    }

    private var every = 300L

    private fun open(store: VpsStore = this.store, name: String = "cobalt-tv@test"): VpsProxy {
        router = Router()
        return VpsProxy(
            scope, router, store, mirrored = { mine }, played = waiting, controlEveryMillis = every,
            portals = { mine.take(1).map { Named(it.name, PortalConfig(it.portalUrl, DeviceIdentity(MacAddress.parse(mac)!!, timezone = "Europe/London"))) } },
            version = "v1", timezone = { "Europe/London" }, keyName = name,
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
        // Nobody is the primary, so this client is in charge, and may reach the portals without the proxy.
        eventually("the VPS says how this client stands") { proxy.status.value.control.standing != null }
        assertTrue(proxy.status.value.control.standing!!.inCharge)
        assertTrue(proxy.status.value.control.mayLeave)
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

    private class Kept : VpsStore {
        var on = false
        var text: String? = null
        override fun read() = on to text
        override fun write(on: Boolean, text: String?) { this.on = on; this.text = text }
    }

    @Test
    fun `two clients of one VPS`() = runBlocking {
        aim()
        setUp()
        val first = proxy
        assertTrue(first.control.claim().isPrimary)
        // It holds the part by watching.
        first.report(Played("channel", "Weather"))
        eventually("the first is seen to have watched") { vps.cobalt.played().size == 1 }
        // A second device, set up on the same machine.
        val second = open(Kept(), "cobalt-tv@second").also { proxy = it }
        aim()
        setUp()
        eventually("the second hears how it stands") { second.status.value.control.standing != null }
        assertEquals(listOf("cobalt-tv@test", "cobalt-tv@second"), vps.cobalt.clients())
        assertTrue(first.control.standing().inCharge)
        second.status.value.control.standing!!.let {
            assertFalse(it.isPrimary)
            assertFalse(it.inCharge)
            assertFalse(it.canClaim)
            assertEquals("cobalt-tv@test", it.primary?.name)
        }
        assertEquals("PRIMARY_HELD", runCatching { second.control.claim() }.exceptionOrNull().let { (it as ControlException).code })
        assertEquals("NOT_PRIMARY", runCatching { second.control.clients() }.exceptionOrNull().let { (it as ControlException).code })
        second.switch(false)
        assertTrue(second.status.value.on, "one that is not the primary stays behind the proxy")

        // The primary writes a policy and puts the second under it.
        val policy = first.control.savePolicy(Policy(name = "Kids", rules = listOf(PolicyRule("one/c", "One", Control.LIVE, listOf(PolicyCategory("3", "Kids"))))))
        val other = first.control.clients().single { !it.primary }
        first.control.setClient(other.id, policy = policy.id)
        eventually("the second hears of its policy") { second.status.value.control.standing?.policy == policy }
        assertEquals(listOf(policy), first.control.policies())
        assertNull(first.status.value.control.standing?.policy)

        // What each plays is told to the VPS, and only the primary reads it.
        second.report(Played("film", "Northbound", category = "Drama", portal = "One", portalKey = "one/c"))
        first.report(Played("channel", "News 1"))
        eventually("both are told") { vps.cobalt.played().size == 3 }
        val page = first.control.watched(limit = 1)
        assertEquals(1, page.entries.size)
        assertTrue(page.next > 0)
        val all = page.entries + first.control.watched(before = page.next).entries
        assertEquals(setOf("cobalt-tv@second: film Northbound", "cobalt-tv@test: channel News 1", "cobalt-tv@test: channel Weather"), all.map { "${it.clientName}: ${it.kind} ${it.title}" }.toSet())
        assertEquals(listOf("Northbound"), first.control.watched(client = other.id).entries.map { it.title })
        assertNull(waiting.text)

        // Let go straight by the primary, the second may leave.
        first.control.setClient(other.id, direct = true)
        eventually("the second hears it may leave") { second.status.value.control.mayLeave }
        second.switch(false)
        assertFalse(second.status.value.on)
        // What is watched with the proxy off goes nowhere near the VPS.
        second.report(Played("film", "Unseen"))
        assertNull(waiting.text)

        // A week after the primary last watched, its part is anyone's.
        second.switch(true)
        vps.cobalt.now = { System.currentTimeMillis() + 8 * 24 * 3600 * 1000L }
        eventually("the tunnel is up again") { runCatching { runBlocking { second.control.standing() } }.isSuccess }
        assertTrue(second.control.claim().isPrimary)
        eventually("the first hears it is not the primary") { first.status.value.control.standing?.isPrimary == false }
    }

    @Test
    fun `how a client stands outlasts the app and a VPS that cannot be asked`() {
        aim()
        setUp()
        runBlocking {
            proxy.control.claim()
            val policy = proxy.control.savePolicy(Policy(name = "Kids", rules = listOf(PolicyRule("one/c", section = "vod"))))
            proxy.control.setClient(proxy.control.standing().client.id, policy = policy.id)
            // Another takes the part, and this one is no longer in charge.
            vps.cobalt.primaryIs("cobalt-tv@elsewhere")
            assertFalse(proxy.control.standing().inCharge)
        }
        assertFalse(proxy.status.value.control.mayLeave)
        vps.reaches = { false }
        proxy.close()
        proxy = open()
        val control = proxy.status.value.control
        assertEquals("Kids", control.standing?.policy?.name)
        assertFalse(control.mayLeave)
        proxy.forget()
        assertTrue(proxy.status.value.on)
        // What is played meanwhile waits, through another restart, for the VPS to be back.
        proxy.report(Played("episode", "Pilot", under = "The Show, Season 1"))
        assertEquals(VpsProxy.UNREACHABLE, runCatching { runBlocking { proxy.control.standing() } }.exceptionOrNull().let { (it as ControlException).code })
        assertTrue(waiting.text!!.contains("Pilot"))
        proxy.close()
        proxy = open()
        vps.reaches = { true }
        eventually("it is told once the VPS is back") { vps.cobalt.played() == listOf("cobalt-tv@test: episode Pilot") }
        eventually("and waits no more") { waiting.text == null }
    }

    @Test
    fun `what is played is told at once, not at the next look`() {
        every = 3_600_000
        proxy = open()
        aim()
        setUp()
        eventually("the VPS says how this client stands") { proxy.status.value.control.standing != null }
        Thread.sleep(300)
        proxy.report(Played("film", "Northbound"))
        eventually("it is told") { vps.cobalt.played() == listOf("cobalt-tv@test: film Northbound") }
    }

    @Test
    fun `what is played is told once, however many are telling`() = runBlocking {
        every = 30 // The look that comes round and the one a play asks for fall over each other.
        aim()
        setUp()
        eventually("it hears how it stands") { proxy.status.value.control.standing != null }
        repeat(40) {
            proxy.report(Played("film", "Film $it"))
            Thread.sleep(5)
        }
        eventually("all of it is told") { waiting.text == null && vps.cobalt.played().size >= 40 }
        Thread.sleep(200)
        assertEquals((0 until 40).map { "cobalt-tv@test: film Film $it" }, vps.cobalt.played())
    }

    @Test
    fun `a VPS from before there were clients holds nobody`() {
        vps.cobalt.old = true
        aim()
        setUp()
        eventually("it is found to be old") { proxy.status.value.control.unsupported }
        assertEquals(VpsProxy.UNSUPPORTED, runCatching { runBlocking { proxy.control.claim() } }.exceptionOrNull().let { (it as ControlException).code })
        proxy.report(Played("film", "Northbound"))
        assertNull(waiting.text)
        assertTrue(proxy.status.value.control.mayLeave)
        proxy.switch(false)
        assertFalse(proxy.status.value.on)
    }

    @Test
    fun `a client the VPS no longer knows is made known again`() = runBlocking {
        aim()
        setUp()
        proxy.control.claim()
        vps.cobalt.forgetClients()
        val standing = proxy.control.standing()
        assertFalse(standing.isPrimary)
        assertTrue(standing.canClaim)
        // Nobody is the primary there now, so every client has its rights.
        assertTrue(standing.inCharge)
        assertEquals(1, proxy.control.clients().size)
        assertEquals(listOf("cobalt-tv@test"), vps.cobalt.clients())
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
