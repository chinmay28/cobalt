package io.cobalt.transfers

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/**
 * Runs [block], which blocks on a socket, off the caller's thread. A blocked
 * read cannot be interrupted, so cancelling the coroutine calls [abort],
 * which should make the read fail.
 */
internal suspend fun <T> io(abort: () -> Unit, block: () -> T): T = coroutineScope {
    val work = async(Dispatchers.IO) { block() }
    try {
        work.await()
    } catch (e: CancellationException) {
        abort()
        throw e
    }
}

/** A clock that only goes forward, in milliseconds: for measuring how long things took. */
internal fun now(): Long = System.nanoTime() / 1_000_000

/** What a blocking read came to: how many bytes, and why it stopped short if it did. */
internal class Got(val count: Int, val ended: Boolean, val error: IOException?)

/** A playlist as fetched: where from, after any redirect, and with which headers. */
internal class Text(val url: String, val body: String, val headers: Map<String, String>)

/** What a link turned out to give: bytes, already open, or a playlist. */
internal class Sniffed(val open: Open?, val playlist: Text?, val headers: Map<String, String>) {
    val hls: Boolean get() = open == null
}

/** A response whose body is still to be read. */
internal class Open(private val call: Call, private val response: Response, private val onRead: (Int) -> Unit = {}) {
    val code: Int get() = response.code
    val url: String get() = response.request.url.toString()

    /** The whole length of what this is a response for, when the server said. */
    var total: Long? = null

    private val stream: InputStream = response.body!!.byteStream()

    fun header(name: String): String? = response.header(name)

    /**
     * Reads into [into] from [offset] until [length] bytes are in, the body
     * ends, the connection fails, or [more], asked after each read, says to
     * stop. Blocks.
     */
    fun read(into: ByteArray, offset: Int, length: Int, more: () -> Boolean = { true }): Got {
        var count = 0
        try {
            while (count < length) {
                val n = stream.read(into, offset + count, length - count)
                if (n < 0) return Got(count, ended = true, error = null)
                count += n
                onRead(n)
                if (!more()) break
            }
        } catch (e: IOException) {
            return Got(count, ended = false, error = e)
        }
        return Got(count, ended = false, error = null)
    }

    /** Reads past [bytes] bytes. Blocks. */
    fun skip(bytes: Long) {
        val scratch = ByteArray(64 * 1024)
        var left = bytes
        while (left > 0) {
            val n = stream.read(scratch, 0, minOf(left, scratch.size.toLong()).toInt())
            if (n < 0) throw IOException("the stream ended before byte $bytes")
            left -= n
        }
    }

    /** The first bytes of the body, without taking them. Blocks. */
    fun peek(bytes: Long): ByteArray = response.peekBody(bytes).bytes()

    /** The body as text, up to [limit] bytes of it. Blocks. */
    fun text(limit: Int): String {
        val all = java.io.ByteArrayOutputStream()
        val scratch = ByteArray(16 * 1024)
        while (all.size() < limit) {
            val n = stream.read(scratch, 0, minOf(scratch.size, limit - all.size()))
            if (n < 0) break
            all.write(scratch, 0, n)
        }
        return all.toString(Charsets.UTF_8.name())
    }

    fun abort(): Unit = call.cancel()

    fun close() {
        call.cancel()
        try {
            response.close()
        } catch (_: Exception) {
        }
    }
}

/**
 * The portal's stream server, read the few ways saving needs. [onRead] is
 * told of the bytes of a file or a channel as they arrive, a read at a
 * time; not of playlists, nor of what is read past.
 */
internal class Fetch(http: OkHttpClient, private val onRead: (Int) -> Unit = {}) {
    // No limit on the whole call: a film takes as long as it takes. A read
    // that brings nothing for this long is a stream that has stopped.
    private val client = http.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /** Starts a GET, from byte [range] on if given. Any status comes back; only no answer throws. */
    suspend fun get(url: String, headers: Map<String, String>, range: Long? = null): Open {
        val request = try {
            Request.Builder().url(url).apply {
                headers.forEach { (name, value) -> header(name, value) }
                // Asked for as it is: a compressed answer hides its length.
                header("Accept-Encoding", "identity")
                if (range != null) header("Range", "bytes=$range-")
            }.build()
        } catch (e: IllegalArgumentException) {
            throw IOException("not a link: $url")
        }
        val call = client.newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    // An answer that arrives as its asker gives up reaches nobody:
                    // it is closed here, or its connection would stay open.
                    cont.resume(Open(call, response, onRead)) { _, unwanted, _ -> unwanted.close() }
                }
            })
        }
    }

    /** Opens [url] with its body standing at byte [at], whether or not the server does ranges. */
    suspend fun openAt(url: String, headers: Map<String, String>, at: Long): Open {
        val open = get(url, headers, at.takeIf { it > 0 })
        settle(open, at)
        return open
    }

    /**
     * Checks that [open] is an answer with a body, and leaves that body
     * standing at byte [at]: a server that ignored the range sent the whole
     * file, and the front of it is read past. Closes it and throws if not.
     */
    suspend fun settle(open: Open, at: Long) {
        try {
            when (open.code) {
                206 -> {
                    val range = open.header("Content-Range").orEmpty().removePrefix("bytes").trim()
                    val start = range.substringBefore('-').trim().toLongOrNull()
                    if (start != at) throw IOException("asked for byte $at, was sent \"$range\"")
                    open.total = range.substringAfter('/', "").trim().toLongOrNull()
                }
                200 -> {
                    open.total = open.header("Content-Length")?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
                    if (at > 0) io(open::abort) { open.skip(at) }
                }
                else -> throw HttpStatus(open.code)
            }
        } catch (e: Throwable) {
            open.close()
            throw e
        }
    }

    /** Fetches a playlist. */
    suspend fun text(url: String, headers: Map<String, String>): Text {
        val open = get(url, headers)
        try {
            if (open.code !in 200..299) throw HttpStatus(open.code)
            return Text(open.url, io(open::abort) { open.text(PLAYLIST_LIMIT) }, headers)
        } finally {
            open.close()
        }
    }

    /**
     * Opens a link and looks at what it gives. A playlist says so in its
     * type, its name or its first line; anything else is the bytes
     * themselves, left open at byte [at].
     */
    suspend fun sniff(url: String, headers: Map<String, String>, at: Long): Sniffed {
        val open = get(url, headers, at.takeIf { it > 0 })
        try {
            if (open.code !in 200..299) throw HttpStatus(open.code)
            val playlist = open.header("Content-Type").orEmpty().contains("mpegurl", ignoreCase = true) ||
                isPlaylistName(open.url) ||
                io(open::abort) { String(open.peek(MAGIC.length.toLong()), Charsets.ISO_8859_1) } == MAGIC
            if (!playlist) {
                settle(open, at)
                return Sniffed(open, null, headers)
            }
            // Part of a playlist is no use; whoever wants it fetches it whole.
            val text = if (at > 0) null else Text(open.url, io(open::abort) { open.text(PLAYLIST_LIMIT) }, headers)
            open.close()
            return Sniffed(null, text, headers)
        } catch (e: Throwable) {
            open.close()
            throw e
        }
    }

    companion object {
        const val MAGIC = "#EXTM3U"
        const val PLAYLIST_LIMIT = 2 shl 20

        fun isPlaylistName(url: String): Boolean =
            url.substringBefore('?').substringBefore('#').endsWith(".m3u8", ignoreCase = true)
    }
}

/** The server answered, with a status that is no use. */
internal class HttpStatus(val code: Int) : IOException("HTTP $code")
