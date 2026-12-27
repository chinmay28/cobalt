package io.cobalt.webdav.fake

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import java.io.ByteArrayOutputStream
import java.util.Base64

/**
 * SAND Harbor's WebDAV share, as far as saving a file in parts goes, in
 * memory: the contract in SandHarbor's `internal/davfs/partial.go`, with
 * switches for the things that go wrong on a real one.
 *
 * The share is mounted at `/dav/`, with folders and files inside it; [url]
 * names a folder there the way a person would type it into Settings.
 */
public class FakeShare(
    /** The password that opens it. Any user name does. */
    public val password: String = "open sesame",
) : AutoCloseable {

    /** What to do with a part, for the next parts sent. */
    public enum class Fault {
        /** Refuse it as cut short: 400, and the share is where it was. */
        DISCARD,

        /** Hang up without an answer, having taken nothing. */
        DROP,

        /** Take it, and hang up before answering: the answer that got lost. */
        LOSE_ANSWER,
    }

    /** One request the share has seen. */
    public data class Seen(val method: String, val path: String, val contentRange: String?, val bodySize: Long)

    public val server: MockWebServer = MockWebServer()

    /** Whether OPTIONS says this is WebDAV at all. */
    @Volatile public var dav: Boolean = true

    /** Whether the share takes a file in parts. */
    @Volatile public var takesParts: Boolean = true

    /** The most one part may hold. */
    @Volatile public var maxPartSize: Long = 64L shl 20

    /** The largest file the share takes; 0 for no limit. */
    @Volatile public var uploadLimit: Long = 0

    /** How many more times a whole file is answered "still being stored" before it is. */
    @Volatile public var storingAsks: Int = 0

    /** How many more times storing a whole file fails with 502. */
    @Volatile public var storeFailures: Int = 0

    /** When set, every request is answered with this status: the share refusing everything. */
    @Volatile public var answerAll: Int? = null

    private val lock = Any()
    private val folders = HashSet<String>().apply { add("/") }
    private val files = HashMap<String, ByteArray>()
    private val uploads = HashMap<String, Upload>()
    private val faults = ArrayDeque<Fault>()
    private val seen = ArrayList<Seen>()

    private class Upload {
        val bytes = ByteArrayOutputStream()
        var total: Long = -1
        var storing = false
    }

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = synchronized(lock) { answer(request) }
        }
        server.start()
    }

    /** The share's own address: `http://127.0.0.1:port/dav/`. */
    public val root: String get() = server.url(PREFIX).toString()

    /** The address of [folder] on the share, e.g. `…/dav/Cobalt/`. */
    public fun url(folder: String = ""): String =
        root + folder.trim('/').let { if (it.isEmpty()) "" else "$it/" }

    /** Makes the next parts go wrong, each as said, in order. */
    public fun fail(vararg next: Fault): Unit = synchronized(lock) { faults.addAll(next) }

    /** Drops every upload under way, as locking the vault does. */
    public fun forget(): Unit = synchronized(lock) { uploads.clear() }

    /** A stored file, by its path on the share (`/Cobalt/film.mkv`), or null. */
    public fun file(path: String): ByteArray? = synchronized(lock) { files[clean(path)] }

    /** Every stored file's path. */
    public fun stored(): Set<String> = synchronized(lock) { files.keys.toSet() }

    public fun hasFolder(path: String): Boolean = synchronized(lock) { clean(path) in folders }

    /** Puts a file on the share as if it had been stored before. */
    public fun put(path: String, bytes: ByteArray): Unit = synchronized(lock) {
        mkdirs(clean(path).substringBeforeLast('/').ifEmpty { "/" })
        files[clean(path)] = bytes
    }

    /** Makes a folder and those above it. */
    public fun mkdirs(path: String): Unit = synchronized(lock) {
        var at = ""
        for (name in clean(path).split('/').filter { it.isNotEmpty() }) {
            at += "/$name"
            folders += at
        }
    }

    /** How many bytes of an upload under way at [path] have arrived, or null if none is. */
    public fun arrived(path: String): Long? = synchronized(lock) { uploads[clean(path)]?.bytes?.size()?.toLong() }

    /** Every request so far, oldest first. */
    public fun requests(): List<Seen> = synchronized(lock) { seen.toList() }

    /** The sizes of the parts that were sent to [path], landed or not, in order. */
    public fun partSizes(path: String): List<Long> = requests()
        .filter { it.method == "PUT" && it.path == clean(path) && it.contentRange?.startsWith("bytes */") == false }
        .map { it.bodySize }

    override fun close() {
        server.shutdown()
    }

    // ---------------------------------------------------------------------

    private fun answer(request: RecordedRequest): MockResponse {
        val path = request.requestUrl?.pathSegments?.filter { it.isNotEmpty() }.orEmpty()
        if (path.firstOrNull() != PREFIX.trim('/')) return text(404, "not the share")
        val clean = "/" + path.drop(1).joinToString("/")
        val range = request.getHeader("Content-Range")
        val method = request.method.orEmpty()
        seen += Seen(method, clean, range, request.bodySize)

        if (!authorized(request)) {
            return text(401, "the vault password is required").addHeader("WWW-Authenticate", "Basic realm=\"SAND Vault\"")
        }
        answerAll?.let { return text(it, "refused") }

        return when (method) {
            "OPTIONS" -> MockResponse().setResponseCode(200).apply {
                if (dav) addHeader("DAV", "1, 2")
                if (dav && takesParts) addHeader("Upload-Parts", "max-size=$maxPartSize")
                addHeader("Allow", "OPTIONS, LOCK, PUT, MKCOL")
            }
            "MKCOL" -> when {
                clean in folders || clean in files -> text(405, "something is there already")
                parent(clean) !in folders -> text(409, "the folder above is not there")
                else -> {
                    folders += clean
                    MockResponse().setResponseCode(201)
                }
            }
            "DELETE" -> {
                val upload = uploads.remove(clean) != null
                val file = files.remove(clean) != null
                val folder = clean != "/" && folders.remove(clean)
                if (folder) {
                    folders.removeAll { it.startsWith("$clean/") }
                    files.keys.removeAll { it.startsWith("$clean/") }
                }
                if (upload || file || folder) MockResponse().setResponseCode(204) else text(404, "nothing there")
            }
            "GET" -> files[clean]?.let { MockResponse().setResponseCode(200).setBody(Buffer().write(it)) } ?: text(404, "nothing there")
            // The headers a GET would have, and no body.
            "HEAD" -> files[clean]?.let { MockResponse().setResponseCode(200).setHeader("Content-Length", it.size) }
                ?: MockResponse().setResponseCode(404)
            // A file takes another name, over whatever had it: how a server
            // that takes no parts is given a file that is whole or not there.
            "MOVE" -> {
                val file = files[clean] ?: return text(404, "nothing there")
                val to = request.getHeader("Destination")?.toHttpUrlOrNull()?.pathSegments?.filter { it.isNotEmpty() }.orEmpty()
                if (to.size < 2 || to.first() != PREFIX.trim('/')) return text(502, "the destination is not on the share")
                val dest = "/" + to.drop(1).joinToString("/")
                if (parent(dest) !in folders) return text(409, "the folder is not there")
                val replaced = dest in files
                files.remove(clean)
                files[dest] = file
                MockResponse().setResponseCode(if (replaced) 204 else 201)
            }
            "PUT" -> if (range == null) putWhole(clean, request) else putPart(clean, range, request)
            else -> text(405, "not a method the share takes")
        }
    }

    private fun putWhole(clean: String, request: RecordedRequest): MockResponse {
        if (parent(clean) !in folders) return text(409, "the folder is not there")
        val replaced = clean in files
        files[clean] = request.body.readByteArray()
        return MockResponse().setResponseCode(if (replaced) 204 else 201)
    }

    private fun putPart(clean: String, header: String, request: RecordedRequest): MockResponse {
        if (!takesParts) return text(400, "a partial PUT is not supported; send the whole file")
        val range = Range.parse(header) ?: return text(400, "that Content-Range makes no sense")
        if (clean == "/" || clean in folders) return text(405, "that is a folder, not a file")
        if (parent(clean) !in folders) return text(409, "the folder is not there")
        if (uploadLimit > 0 && range.total > uploadLimit) return text(413, "that file is over what this machine takes")

        if (range.query) {
            if (request.bodySize > 0) return text(400, "a question carries no body")
            return question(clean, range.total)
        }
        if (range.length > maxPartSize) return text(413, "one part may be at most $maxPartSize bytes")
        if (request.bodySize != range.length) return text(400, "the body is not the length its range covers")
        if (uploadLimit > 0 && range.start + range.length > uploadLimit) return text(413, "that file is over what this machine takes")

        var upload = uploads[clean]
        val fault = faults.removeFirstOrNull()
        if (fault == Fault.DROP) return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
        if (fault == Fault.DISCARD) return offset(400, upload?.bytes?.size()?.toLong() ?: 0, "the part did not arrive whole, and was discarded")

        if (range.start == 0L && upload?.storing != true) {
            upload = Upload().also { uploads[clean] = it }
        }
        if (upload == null) return offset(409, 0, "that does not start where the upload has got to")
        val received = upload.bytes.size().toLong()
        if (upload.storing || range.start != received) return offset(409, received, "that does not start where the upload has got to")
        if (range.total >= 0) {
            if (upload.total >= 0 && upload.total != range.total) return offset(400, received, "that is not the length this file was said to have")
            upload.total = range.total
        }
        upload.bytes.write(request.body.readByteArray())
        val now = upload.bytes.size().toLong()

        val answer = if (range.total < 0 || now < range.total) offset(202, now, "") else finish(clean, upload, range.total)
        return if (fault == Fault.LOSE_ANSWER) MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) else answer
    }

    private fun question(clean: String, total: Long): MockResponse {
        val upload = uploads[clean]
        if (upload == null) {
            if (total >= 0 && files[clean]?.size?.toLong() == total) return MockResponse().setResponseCode(204)
            return offset(202, 0, "")
        }
        val received = upload.bytes.size().toLong()
        if (total < 0 || (!upload.storing && received != total)) {
            return offset(if (total in 0 until received) 409 else 202, received, "")
        }
        return finish(clean, upload, total)
    }

    /** Stores a file all of whose bytes are here — or not yet, or not this time, as the switches say. */
    private fun finish(clean: String, upload: Upload, total: Long): MockResponse {
        if (upload.total >= 0 && upload.total != total) return offset(400, total, "that is not the length this file was said to have")
        upload.total = total
        if (storeFailures > 0) {
            storeFailures--
            upload.storing = false
            return offset(502, total, "storing ${clean.substringAfterLast('/')}: an account is not answering")
        }
        if (storingAsks > 0) {
            storingAsks--
            upload.storing = true
            return offset(202, total, "").addHeader("Retry-After", "5")
        }
        val replaced = clean in files
        files[clean] = upload.bytes.toByteArray()
        uploads.remove(clean)
        return MockResponse().setResponseCode(if (replaced) 204 else 201)
    }

    private fun authorized(request: RecordedRequest): Boolean {
        val header = request.getHeader("Authorization") ?: return false
        if (!header.startsWith("Basic ")) return false
        val decoded = runCatching { String(Base64.getDecoder().decode(header.removePrefix("Basic ").trim()), Charsets.UTF_8) }.getOrNull()
            ?: return false
        return decoded.substringAfter(':', "\u0000") == password
    }

    private fun parent(clean: String): String = clean.substringBeforeLast('/').ifEmpty { "/" }

    private fun clean(path: String): String = "/" + path.trim('/')

    private fun text(code: Int, message: String): MockResponse = MockResponse().setResponseCode(code).setBody(message + "\n")

    private fun offset(code: Int, received: Long, message: String): MockResponse =
        MockResponse().setResponseCode(code).addHeader("Upload-Offset", received.toString())
            .apply { if (message.isNotEmpty()) setBody(message + "\n") }

    /** A PUT's Content-Range, read as SAND reads it. */
    private class Range(val start: Long, val length: Long, val total: Long, val query: Boolean) {
        companion object {
            fun parse(header: String): Range? {
                val rest = header.trim().removePrefix("bytes ").takeIf { it.length < header.trim().length }?.trim() ?: return null
                val span = rest.substringBefore('/')
                val size = rest.substringAfter('/', "")
                val total = if (size == "*") -1 else size.toLongOrNull()?.takeIf { it >= 0 } ?: return null
                if (span == "*") return Range(0, 0, total, query = true)
                val start = span.substringBefore('-').toLongOrNull()?.takeIf { it >= 0 } ?: return null
                val end = span.substringAfter('-', "").toLongOrNull()?.takeIf { it >= start } ?: return null
                if (total in 0..end) return null
                return Range(start, end - start + 1, total, query = false)
            }
        }
    }

    private companion object {
        const val PREFIX = "/dav/"
    }
}
