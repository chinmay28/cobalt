package io.cobalt.transfers

import io.cobalt.stalker.Stream
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** A portal's stream server: files with ranges, playlists, and links that are new each time. */
class Portal : AutoCloseable {
    data class Hit(val path: String, val token: String?, val range: String?)

    val server = MockWebServer()
    val seen = CopyOnWriteArrayList<Hit>()
    private val routes = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
    private val tokens = AtomicInteger()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                seen += Hit(url.encodedPath, url.queryParameter("token"), request.getHeader("Range"))
                return routes[url.encodedPath]?.invoke(request) ?: MockResponse().setResponseCode(404)
            }
        }
        server.start()
    }

    /** How many links have been handed out. */
    val linksGiven: Int get() = tokens.get()

    fun hits(path: String): List<Hit> = seen.filter { it.path == path }

    /** A link to [path] that no earlier call gave. */
    fun link(path: String): Stream =
        Stream(server.url(path).toString() + "?token=" + tokens.incrementAndGet(), mapOf("X-Portal" to "yes"))

    /** Jobs are served from the path named after them. */
    val links = LinkSource { job -> link("/" + job.id) }

    fun route(path: String, handler: (RecordedRequest) -> MockResponse) {
        routes[path] = handler
    }

    fun text(path: String, body: String, type: String = "application/vnd.apple.mpegurl") {
        route(path) { MockResponse().addHeader("Content-Type", type).setBody(body) }
    }

    /**
     * A file at [path]. [cuts] is how many of the first requests are hung
     * up on half-way through; [slow] is bytes per that many milliseconds.
     */
    fun file(
        path: String,
        bytes: ByteArray,
        type: String = "video/x-matroska",
        ranges: Boolean = true,
        cuts: Int = 0,
        slow: Pair<Long, Long>? = null,
        length: Boolean = true,
    ) {
        val left = AtomicInteger(cuts)
        route(path) { request -> serve(request, bytes, type, ranges, left.getAndDecrement() > 0, slow, length) }
    }

    fun serve(
        request: RecordedRequest,
        bytes: ByteArray,
        type: String = "video/mp2t",
        ranges: Boolean = true,
        cut: Boolean = false,
        slow: Pair<Long, Long>? = null,
        length: Boolean = true,
    ): MockResponse {
        val from = request.getHeader("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull()
        val response = MockResponse().addHeader("Content-Type", type)
        val body = Buffer()
        if (from != null && ranges) {
            response.setResponseCode(206).addHeader("Content-Range", "bytes $from-${bytes.size - 1}/${bytes.size}")
            body.write(bytes, from, bytes.size - from)
        } else {
            body.write(bytes)
        }
        if (length) response.setBody(body) else response.setChunkedBody(body, 8 * 1024)
        if (cut) response.setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        slow?.let { response.throttleBody(it.first, it.second, TimeUnit.MILLISECONDS) }
        return response
    }

    override fun close() {
        server.shutdown()
    }
}
