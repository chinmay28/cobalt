package io.cobalt.vps.fake

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.apache.sshd.common.session.Session
import org.apache.sshd.common.util.net.SshdSocketAddress
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.forward.ForwardingFilter
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A pretend VPS: a real SSH server on this machine that takes the scripts and
 * answers as one would, and opens the connections it is asked for. The Cobalt
 * it "installs" is [cobalt], which keeps portals.
 */
public class FakeVps(port: Int = 0, hostKey: KeyPair = ecKey()) : AutoCloseable {
    // Lines for authorized_keys taken so far, by user.
    private val keys = HashMap<String, MutableList<String>>()
    /** The scripts it was given, in order. */
    public val ran: MutableList<String> = CopyOnWriteArrayList()

    /** Every host asked for by name or address. */
    public val asked: MutableList<String> = CopyOnWriteArrayList()
    /** Which hosts it can, or will, reach. */
    @Volatile public var reaches: (String) -> Boolean = { true }
    /** A script that does not work. */
    @Volatile public var fails: String? = null
    @Volatile public var systemd: Boolean = true
    @Volatile public var root: Boolean = true

    /** How long each part of the installing takes. */
    @Volatile public var pauseMillis: Long = 0

    /** How much it was sent to unpack. */
    @Volatile public var received: Long = 0
    public val cobalt: FakeCobalt = FakeCobalt()

    private val server = SshServer.setUpDefaultServer().apply {
        host = "127.0.0.1"
        this.port = port
        keyPairProvider = KeyPairProvider.wrap(hostKey)
        setPublickeyAuthenticator { user, key, _ -> synchronized(keys) { keys[user].orEmpty().any { line(it) == blob(key) } } }
        commandFactory = org.apache.sshd.server.command.CommandFactory { channel, command -> Script(command, channel.session.username) }
        forwardingFilter = object : ForwardingFilter {
            override fun canConnect(type: org.apache.sshd.server.forward.TcpForwardingFilter.Type?, address: SshdSocketAddress, session: Session?): Boolean {
                asked += address.hostName
                return reaches(address.hostName)
            }
            override fun canListen(address: SshdSocketAddress?, session: Session?) = false
            override fun canForwardAgent(session: Session?, requestType: String?) = false
            override fun canForwardX11(session: Session?, requestType: String?) = false
        }
        start()
    }
    public val port: Int get() = server.port

    public fun authorize(user: String, line: String): Unit = synchronized(keys) { keys.getOrPut(user) { mutableListOf() } += line; Unit }
    public fun authorized(user: String): Boolean = synchronized(keys) { keys[user].orEmpty().isNotEmpty() }

    /** Hangs up on everyone, and answers no more. */
    public fun stop() { server.stop(true) }

    override fun close() {
        stop()
        cobalt.close()
    }

    private fun line(line: String) = line.split(' ')[1]
    private fun blob(key: PublicKey): String = org.apache.sshd.common.util.buffer.ByteArrayBuffer().run {
        putRawPublicKey(key)
        Base64.getEncoder().encodeToString(compactData)
    }

    private inner class Script(private val command: String, private val user: String) : Command {
        private lateinit var input: InputStream
        private lateinit var out: OutputStream
        private lateinit var exit: ExitCallback
        override fun setInputStream(value: InputStream) { input = value }
        override fun setOutputStream(value: OutputStream) { out = value }
        override fun setErrorStream(value: OutputStream) = Unit
        override fun setExitCallback(value: ExitCallback) { exit = value }
        override fun destroy(channel: ChannelSession?) = Unit
        override fun start(channel: ChannelSession?, env: Environment?) {
            thread {
                val said = StringBuilder()
                val code = answer(said)
                out.write(said.toString().toByteArray())
                out.flush()
                exit.onExit(code)
            }
        }

        private fun answer(say: StringBuilder): Int {
            if (command == "id -u") { say.append(if (user == "root") "0\n" else "1000\n"); return 0 }
            if (command.startsWith("sudo -n id")) { if (root) say.append("0\n"); return if (root) 0 else 1 }
            val bytes = input.readBytes()
            if ("tar -xzf -" in command) {
                ran += "receive"
                received = bytes.size.toLong()
                say.append("dir=/tmp/sent\n")
                return 0
            }
            val text = bytes.decodeToString()
            val vars = Regex("(?m)^([A-Z_]+)='(.*)'$").findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
            val name = when {
                "ready=yes" in text -> "check"
                "COBALT_BINARY=" in text -> "install"
                "useradd --system" in text -> "tunnel"
                "sealed=yes" in text -> "seal"
                else -> return 127
            }
            ran += name
            if (fails == name) { say.append("something is wrong with $name\n"); return 1 }
            when (name) {
                "check" -> say.append(if (systemd) "arch=x86_64\nready=yes\n" else "problem=no-systemd\n")
                "install" -> {
                    for (i in 1..7) {
                        out.write("\n[$i/7] ${PARTS[i - 1]}\n".toByteArray())
                        out.flush()
                        Thread.sleep(pauseMillis)
                    }
                    if (cobalt.password.isEmpty()) cobalt.password = vars.getValue("NEW_PASSWORD")
                    say.append("port=${cobalt.port}\npassword=${cobalt.password}\ninstalled=${vars["VERSION"]}\n")
                }
                "tunnel" -> { authorize("cobalt-tunnel", vars.getValue("PUBLIC_KEY")); say.append("user=cobalt-tunnel\n") }
                "seal" -> synchronized(keys) { keys[user]?.removeAll { line(it) == line(vars.getValue("PUBLIC_KEY")) }; say.append("sealed=yes\n") }
            }
            return 0
        }
    }

    public companion object {
        private val PARTS = listOf("What it needs", "The user 'cobalt'", "The source, and a build of it", "The service's unit and settings", "A copy of the data, then the new binary", "The service", "Is it running?")

        public fun ecKey(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    }
}

/** The VPS's Cobalt, as far as portals go: server/internal/api's own endpoints. */
public class FakeCobalt : AutoCloseable {
    @Volatile public var password: String = ""
    private val portals = LinkedHashMap<String, JsonObject>()
    private var next = 0
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = synchronized(portals) { answer(request) }
        }
    }
    public val port: Int get() = server.port

    /** Adds a portal, as JSON of its fields, and returns its id. */
    public fun put(portal: String): String = synchronized(portals) { "far${next++}".also { portals[it] = named(portal, it) } }

    private fun named(portal: String, id: String) = JsonObject(Json.parseToJsonElement(portal).jsonObject + ("id" to JsonPrimitive(id)))

    public fun names(): String = synchronized(portals) { portals.values.joinToString(",") { it["name"]!!.jsonPrimitive.content + (it["serial"]?.jsonPrimitive?.content ?: "") } }

    private fun answer(r: RecordedRequest): MockResponse {
        val path = r.path.orEmpty()
        val body = r.body.readUtf8()
        if (path == "/api/login") {
            val right = body == """{"password":"$password"}"""
            return MockResponse().setResponseCode(if (right) 204 else 401).also { if (right) it.addHeader("Set-Cookie", "cobalt_session=yes; Path=/; HttpOnly") }
        }
        if (r.getHeader("Cookie") != "cobalt_session=yes") return MockResponse().setResponseCode(401)
        if (path.startsWith("/api/control/")) return if (old) refuse(404, "NOT_FOUND") else control(r.method.orEmpty(), path.removePrefix("/api/control/"), body, r.getHeader("X-Cobalt-Client").orEmpty())
        val id = path.substringAfterLast('/')
        return when {
            r.method == "GET" -> MockResponse().setBody(JsonArray(portals.values.toList()).toString())
            r.method == "POST" -> MockResponse().setResponseCode(201).setBody(portals.getValue(put(body)).toString())
            r.method == "PUT" -> { portals[id] = named(body, id); MockResponse().setBody("{}") }
            else -> { portals.remove(id); MockResponse().setResponseCode(204) }
        }
    }

    // --- The clients that go by this VPS: server/internal/control and audit, as much as a test needs. ---

    /** Answers as a Cobalt from before there were clients: nothing under /api/control. */
    @Volatile public var old: Boolean = false

    /** The time here, for a test to move. */
    @Volatile public var now: () -> Long = System::currentTimeMillis

    private class Client(val id: String, val token: String, val name: String, val since: Long) {
        var policy = ""
        var direct = false
        var accessed = 0L
    }

    private val clients = LinkedHashMap<String, Client>()
    private val policies = LinkedHashMap<String, JsonObject>()
    private val played = ArrayList<JsonObject>()
    private var primary: String? = null
    private var primarySince = 0L

    /** The names of the clients, in the order they came. */
    public fun clients(): List<String> = synchronized(portals) { clients.values.map { it.name } }

    /** What was played, oldest first, as "client: kind title". */
    public fun played(): List<String> = synchronized(portals) { played.map { "${it.text("clientName")}: ${it.text("kind")} ${it.text("title")}" } }

    /** Another client comes, called [name], and is the primary from now. */
    public fun primaryIs(name: String): Unit = synchronized(portals) {
        val c = Client("c${clients.size + 1}x", "t", name, now())
        clients[c.id] = c
        primary = c.id
        primarySince = now()
    }

    /** Forgets every client, as a VPS installed afresh has. */
    public fun forgetClients(): Unit = synchronized(portals) {
        clients.clear()
        primary = null
    }

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.content.orEmpty()

    private fun iso(millis: Long) = java.time.Instant.ofEpochMilli(millis).toString()

    private fun refuse(status: Int, code: String) = MockResponse().setResponseCode(status).setBody("""{"code":"$code","message":"$code"}""")

    private fun held(): Boolean = primary?.let { clients[it] }?.let { it.accessed > 0 && now() - it.accessed <= WEEK } ?: false

    private fun view(c: Client) = buildJsonObject {
        put("id", c.id); put("name", c.name)
        if (c.policy.isNotEmpty()) put("policy", c.policy)
        if (c.direct) put("direct", true)
        put("since", iso(c.since)); put("seen", iso(now()))
        if (c.accessed > 0) put("accessed", iso(c.accessed))
        if (c.id == primary) put("primary", true)
    }

    private fun standing(c: Client) = MockResponse().setBody(buildJsonObject {
        val first = primary?.let { clients[it] }
        put("client", view(c))
        put("primary", first?.let {
            buildJsonObject {
                put("id", it.id); put("name", it.name); put("since", iso(primarySince))
                if (it.accessed > 0) put("accessed", iso(it.accessed))
                if (it.accessed > 0) put("heldUntil", iso(it.accessed + WEEK))
            }
        } ?: JsonNull)
        put("isPrimary", c.id == primary)
        put("inCharge", primary == null || c.id == primary)
        put("canClaim", c.id == primary || !held())
        put("direct", primary == null || c.id == primary || c.direct)
        put("policy", policies[c.policy] ?: JsonNull)
    }.toString())

    private fun control(method: String, path: String, body: String, who: String): MockResponse {
        if (method == "POST" && path == "clients") {
            val c = Client("c${clients.size + 1}x$next", "t${next++}", Json.parseToJsonElement(body).jsonObject.text("name"), now())
            clients[c.id] = c
            return MockResponse().setResponseCode(201).setBody("""{"id":"${c.id}","token":"${c.token}"}""")
        }
        val me = clients[who.substringBefore(' ')]?.takeIf { it.token == who.substringAfter(' ') } ?: return refuse(401, "NO_SUCH_CLIENT")
        val id = path.substringAfter('/', "").substringBefore('?')
        val what = "$method ${path.substringBefore('/').substringBefore('?')}"
        when (what) {
            "GET standing" -> return standing(me)
            "POST primary" -> {
                if (me.id != primary && held()) return refuse(409, "PRIMARY_HELD")
                if (me.id != primary) primarySince = now()
                primary = me.id
                return standing(me)
            }
            "DELETE primary" -> {
                if (me.id == primary) primary = null
                return standing(me)
            }
            "POST audit" -> {
                for (e in Json.parseToJsonElement(body).jsonObject.getValue("entries").jsonArray) {
                    played += JsonObject(e.jsonObject + mapOf("seq" to JsonPrimitive(played.size + 1), "client" to JsonPrimitive(me.id), "clientName" to JsonPrimitive(me.name)))
                    me.accessed = now()
                }
                return MockResponse().setResponseCode(204)
            }
        }
        if (primary != null && me.id != primary) return refuse(403, "NOT_PRIMARY")
        when (what) {
            "GET clients" -> return MockResponse().setBody(JsonArray(clients.values.map(::view)).toString())
            "PUT clients" -> {
                val c = clients[id] ?: return refuse(404, "NOT_FOUND")
                val said = Json.parseToJsonElement(body).jsonObject
                (said["policy"] as? JsonPrimitive)?.let { c.policy = it.content }
                (said["direct"] as? JsonPrimitive)?.let { c.direct = it.boolean }
            }
            "DELETE clients" -> {
                clients.remove(id) ?: return refuse(404, "NOT_FOUND")
                if (id == primary) primary = null
            }
            "GET policies" -> return MockResponse().setBody(JsonArray(policies.values.toList()).toString())
            "POST policies", "PUT policies" -> {
                val said = Json.parseToJsonElement(body).jsonObject
                if (said.text("name").isBlank()) return refuse(422, "INVALID_POLICY")
                val key = id.ifEmpty { "p${next++}" }
                policies[key] = JsonObject(said + ("id" to JsonPrimitive(key)))
                return MockResponse().setBody(policies.getValue(key).toString())
            }
            "DELETE policies" -> {
                policies.remove(id) ?: return refuse(404, "NOT_FOUND")
                clients.values.forEach { if (it.policy == id) it.policy = "" }
            }
            "GET audit" -> {
                val query = path.substringAfter('?', "").split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
                val before = query["before"]?.toLongOrNull()?.takeIf { it > 0 } ?: Long.MAX_VALUE
                val limit = query["limit"]?.toIntOrNull() ?: 50
                val all = played.filter { (query["client"].isNullOrEmpty() || it.text("client") == query["client"]) && it.text("seq").toLong() < before }.reversed()
                val page = all.take(limit)
                return MockResponse().setBody(buildJsonObject {
                    put("entries", JsonArray(page))
                    put("next", if (all.size > limit) page.last().text("seq").toLong() else 0L)
                }.toString())
            }
            else -> return refuse(404, "NOT_FOUND")
        }
        return MockResponse().setResponseCode(204)
    }

    override fun close(): Unit = server.shutdown()

    private companion object {
        const val WEEK = 7 * 24 * 3600 * 1000L
    }
}
