package io.cobalt.vps.fake

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
        val id = path.substringAfterLast('/')
        return when {
            r.method == "GET" -> MockResponse().setBody(JsonArray(portals.values.toList()).toString())
            r.method == "POST" -> MockResponse().setResponseCode(201).setBody(portals.getValue(put(body)).toString())
            r.method == "PUT" -> { portals[id] = named(body, id); MockResponse().setBody("{}") }
            else -> { portals.remove(id); MockResponse().setResponseCode(204) }
        }
    }

    override fun close(): Unit = server.shutdown()
}
