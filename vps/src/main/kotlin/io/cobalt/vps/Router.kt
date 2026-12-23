package io.cobalt.vps

import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import kotlin.concurrent.thread

/** One connection opened somewhere else: what it says, what is said to it. */
public interface Far : AutoCloseable {
    public val input: InputStream
    public val output: OutputStream
}

/** Opens connections somewhere else. Blocks until one is open, or throws an [IOException]. */
public fun interface Dialer {
    public fun dial(host: String, port: Int): Far
}

/** How a connection left. */
public enum class Way {
    /** From this device to the internet. */
    DIRECT,

    /** Through the other machine. */
    VPS,

    /** Never left the house: this device, or one on its network. */
    HOME,
}

/** A connection that was opened, or, with [failure], that could not be. */
public data class Connection(val atMillis: Long, val host: String, val port: Int, val way: Way, val failure: String? = null)

/** What has gone which way since the way out last changed. Counts are of connections tried. */
public data class Ways(
    val sinceMillis: Long,
    val viaVps: Boolean,
    val direct: Int = 0,
    val vps: Int = 0,
    val home: Int = 0,
    /** The last of them, oldest first. */
    val recent: List<Connection> = emptyList(),
)

/**
 * The one way out: every connection made on a portal's behalf (its API, its
 * streams, its pictures) is opened by a Router, which sends it straight from
 * this device or through another machine, and remembers which.
 *
 * - After [through] returns, no connection goes to the internet but by the
 *   dialer it was given. Those that were open are closed, and one being
 *   opened fails, so nothing carries on the old way.
 * - When the dialer cannot open a connection, it fails. It is never tried
 *   straight from here instead.
 * - The name of a host is given to the dialer as it is, never looked up here:
 *   a lookup would tell this network what is being watched.
 * - What is plainly at home ([atHome]) is always opened from here, for no
 *   other machine could reach it.
 * - It is safe for use by many threads at once.
 */
public class Router(private val clock: () -> Long = System::currentTimeMillis) {
    private val lock = Any()
    private var via: Dialer? = null
    private var turn = 0
    private val open = HashSet<Socket>()
    private var ways = Ways(clock(), viaVps = false)

    /** Sends everything by [dialer] from now on; straight out when null. */
    public fun through(dialer: Dialer?) {
        val was = synchronized(lock) {
            via = dialer
            turn++
            ways = Ways(clock(), viaVps = dialer != null)
            open.toList().also { open.clear() }
        }
        was.forEach { runCatching { it.close() } }
    }

    /** What has gone which way since [through] was last called. */
    public fun ways(): Ways = synchronized(lock) { ways }

    /** [client], with every connection it makes the Router's. */
    public fun route(client: OkHttpClient): OkHttpClient = client.newBuilder()
        .socketFactory(sockets)
        .dns(names)
        // A proxy set on the device would be a second way out.
        .proxySelector(NoProxy { synchronized(lock) { via != null } })
        .build()

    private val names = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val away = synchronized(lock) { via != null } && !atHome(hostname)
            return if (away) listOf(InetAddress.getByAddress(hostname, stand(hostname))) else Dns.SYSTEM.lookup(hostname)
        }

        /**
         * Not looked up: an address nobody has (RFC 1112's class E), which
         * only carries the name to the socket. A different one for each host,
         * for OkHttp takes two hosts at one address to be one server, and may
         * send what is for one down its connection to the other.
         */
        private fun stand(hostname: String): ByteArray {
            val n = stands.computeIfAbsent(hostname.lowercase()) { count.incrementAndGet() }
            return byteArrayOf((240 + (n shr 24) % 15).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
        }

        private val stands = ConcurrentHashMap<String, Int>()
        private val count = AtomicInteger()
    }

    private val sockets = object : SocketFactory() {
        override fun createSocket(): Socket = Routed()
        override fun createSocket(host: String, port: Int): Socket = Routed().apply { connect(InetSocketAddress.createUnresolved(host, port)) }
        override fun createSocket(host: InetAddress, port: Int): Socket = Routed().apply { connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = createSocket(host, port)
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = createSocket(host, port)
    }

    /**
     * A socket that opens as the Router says. It is a real one throughout,
     * which TLS on older Androids insists on: one that goes by the VPS is
     * connected to this process, which passes on what it says.
     */
    private inner class Routed : Socket() {
        override fun connect(endpoint: SocketAddress) = connect(endpoint, 0)

        override fun connect(endpoint: SocketAddress, timeout: Int) {
            val to = endpoint as InetSocketAddress
            val host = to.hostString
            val (mine, dialer) = synchronized(lock) { turn to via }
            val way = if (atHome(host)) Way.HOME else if (dialer == null) Way.DIRECT else Way.VPS
            val at = clock()
            val failure = try {
                if (way == Way.VPS) passOn(dialer!!.dial(host, to.port), timeout) else super.connect(resolved(to), timeout)
                null
            } catch (e: IOException) {
                e
            }
            synchronized(lock) {
                if (mine != turn && way != Way.HOME) {
                    runCatching { close() }
                    throw IOException("The way out changed; try again")
                }
                val note = Connection(at, host, to.port, way, failure?.let { it.message ?: it.javaClass.simpleName })
                ways = ways.copy(
                    direct = ways.direct + if (way == Way.DIRECT) 1 else 0,
                    vps = ways.vps + if (way == Way.VPS) 1 else 0,
                    home = ways.home + if (way == Way.HOME) 1 else 0,
                    recent = (ways.recent + note).takeLast(KEEP),
                )
                if (failure == null && way != Way.HOME) open += this
            }
            failure?.let { throw it }
        }

        private fun resolved(to: InetSocketAddress) = if (to.isUnresolved) InetSocketAddress(to.hostString, to.port) else to

        /** Connects this socket to [far], by way of a door on this device that only it goes through. */
        private fun passOn(far: Far, timeout: Int) {
            try {
                val near = ServerSocket(0, 1, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).use { door ->
                    super.connect(door.localSocketAddress, timeout)
                    door.soTimeout = 5_000
                    var came = door.accept()
                    // Another program here may have got to the door first.
                    while (came.port != localPort) {
                        came.close()
                        came = door.accept()
                    }
                    came
                }
                near.tcpNoDelay = true
                tcpNoDelay = true
                thread(isDaemon = true, name = "vps-out") {
                    // What is said here ends when the socket is closed: then all of it is over.
                    pump(near.getInputStream(), far.output)
                    runCatching { far.close() }
                    runCatching { near.close() }
                }
                thread(isDaemon = true, name = "vps-in") {
                    pump(far.input, near.getOutputStream())
                    runCatching { near.shutdownOutput() }
                }
            } catch (e: IOException) {
                runCatching { far.close() }
                throw e
            }
        }

        private fun pump(from: InputStream, to: OutputStream) {
            val buffer = ByteArray(32 * 1024)
            try {
                while (true) {
                    val n = from.read(buffer)
                    if (n < 0) return
                    to.write(buffer, 0, n)
                    to.flush()
                }
            } catch (e: IOException) {
                // Hung up on, by one side or the other.
            }
        }

        override fun close() {
            synchronized(lock) { open -= this }
            super.close()
        }
    }

    public companion object {
        private const val KEEP = 60
        private val HOME_NAMES = listOf(".local", ".lan", ".home.arpa", ".localhost")

        /**
         * Whether [host] is plainly this device or one on its own network,
         * going by what it is called and without looking it up.
         */
        public fun atHome(host: String): Boolean {
            val name = host.trim('[', ']').substringBefore('%').trimEnd('.').lowercase()
            numbers(name)?.let { (a, b) ->
                return a == 0 || a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
                    (a == 169 && b == 254) || (a == 100 && b in 64..127)
            }
            if (':' in name) {
                // Loopback and unspecified, link-local, and unique local addresses.
                return name == "::1" || name == "::" || Regex("^(fe[89ab]|f[cd][0-9a-f]{2}:).*").matches(name)
            }
            return '.' !in name || HOME_NAMES.any(name::endsWith)
        }

        /** The first two numbers of an IPv4 address; null for anything else. */
        private fun numbers(name: String): Pair<Int, Int>? {
            val parts = name.split('.')
            if (parts.size != 4) return null
            val n = parts.map { p -> p.takeIf { it.length in 1..3 && it.all(Char::isDigit) }?.toInt()?.takeIf { it <= 255 } ?: return null }
            return n[0] to n[1]
        }
    }
}

/** The device's own proxy settings, but none at all while [away]. */
private class NoProxy(private val away: () -> Boolean) : java.net.ProxySelector() {
    override fun select(uri: java.net.URI?): List<java.net.Proxy> =
        if (away()) listOf(java.net.Proxy.NO_PROXY) else getDefault()?.select(uri) ?: listOf(java.net.Proxy.NO_PROXY)

    override fun connectFailed(uri: java.net.URI?, address: SocketAddress?, failure: IOException?) {
        if (!away()) getDefault()?.connectFailed(uri, address, failure)
    }
}
