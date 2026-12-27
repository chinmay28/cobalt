package io.cobalt.webdav

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * One share, and the few requests saving a file to it takes.
 *
 * - No method returns for a failure: each throws a [DavException], an
 *   [IOException] whose [DavException.error] says which kind.
 * - Every method is main-safe, and cancelling the coroutine cancels the
 *   request.
 * - Paths are lists of names under the share's folder, as people would read
 *   them; the client does the escaping.
 */
public class WebDavClient(private val share: Share, http: OkHttpClient) : Sink {

    /** For the requests that carry nothing: an answer is seconds away or not coming. */
    private val control: OkHttpClient = http.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()

    /**
     * For a part: up to 16 MiB over Wi-Fi that may be poor, and an answer
     * the share may hold back a little while it starts storing the file.
     * A part that fails is not quietly sent again: whoever is sending the
     * file needs to know, to ask where the share has got to.
     */
    private val parts: OkHttpClient = http.newBuilder()
        .retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.MINUTES)
        .build()

    private val credentials = Credentials.basic(share.user, share.password, Charsets.UTF_8)

    /** Does nothing: nothing is held between requests. */
    override fun close() {}

    /**
     * Asks the share what it is, and makes its folder if it is not there:
     * what the Test button does. Throws [DavError.NotWebDav] or
     * [DavError.NoParts] for a server files cannot be saved to this way.
     */
    override suspend fun probe(): ShareInfo {
        val base = base()
        val answer = send(control, request(base).method("OPTIONS", null))
        refuse(answer)
        if (answer.header("DAV") == null) fail(DavError.NotWebDav)
        val max = answer.header(PARTS)?.let(::maxSize) ?: fail(DavError.NoParts)
        ensure(base, depth = 0)
        return ShareInfo(max)
    }

    /**
     * Makes [folders], one inside the next, under the share's folder. Those
     * already there are left as they are.
     */
    override suspend fun mkdirs(folders: List<String>) {
        var at = base()
        ensure(at, depth = 0)
        for (name in folders) {
            at = at.child(name)
            make(at)
        }
    }

    /**
     * Sends bytes [start] until [start] + [length] of the file at [path],
     * from the front of [bytes]. [total] is the file's whole length, or null
     * while nobody knows. A part at 0 begins the file again.
     *
     * The answer is where the share is, whatever it thought of the part: at
     * the end of it if it landed, at [start] if it was discarded, somewhere
     * else if the two had lost track of each other.
     *
     * [sent], if given, is told of the bytes as they go out, some tens of
     * kilobytes at a time and from another thread: for showing a speed, not
     * for counting what arrived, which only the answer says.
     */
    override suspend fun putPart(
        path: List<String>,
        start: Long,
        bytes: ByteArray,
        length: Int,
        total: Long?,
        sent: ((Int) -> Unit)?,
    ): PartAnswer {
        require(length in 1..bytes.size) { "a part holds at least one byte" }
        val range = "bytes $start-${start + length - 1}/${total ?: "*"}"
        val body = if (sent == null) bytes.toRequestBody(OCTETS, 0, length) else Counted(bytes, length, sent)
        return read(send(parts, request(file(path)).header("Content-Range", range).put(body)))
    }

    /**
     * Asks how far the file at [path] has got. If [total] is given and that
     * is all of it, the share stores it: how a file of unknown length ends.
     */
    override suspend fun ask(path: List<String>, total: Long?): PartAnswer {
        val answer = send(
            control,
            request(file(path)).header("Content-Range", "bytes */${total ?: "*"}").put(EMPTY),
        )
        return read(answer)
    }

    /** Gives up the upload to [path], and removes the file if one is stored there. Neither being there is fine. */
    override suspend fun delete(path: List<String>) {
        val answer = send(control, request(file(path)).delete())
        if (answer.code == 404) return
        refuse(answer)
    }

    // --- what WholeDavClient borrows: the same folders, addresses and refusals ---

    /** Asks the server whether it is a WebDAV share at all, and makes the share's folder. */
    internal suspend fun probeFolder() {
        val base = base()
        val answer = send(control, request(base).method("OPTIONS", null))
        refuse(answer)
        if (answer.header("DAV") == null) fail(DavError.NotWebDav)
        ensure(base, depth = 0)
    }

    /** A request for the file at [path], with the password on it. */
    internal fun toFile(path: List<String>): Request.Builder = request(file(path))

    /** Whether the share takes a file in parts. Nothing else is asked of it: no folder is made. */
    internal suspend fun takesParts(): Boolean {
        val answer = send(control, request(base()).method("OPTIONS", null))
        refuse(answer)
        return answer.header(PARTS)?.let(::maxSize) != null
    }

    /** Gives the file at [from] the name at [to], over whatever has it. */
    internal suspend fun move(from: List<String>, to: List<String>) {
        val answer = send(
            control,
            request(file(from)).header("Destination", file(to).toString()).header("Overwrite", "T").method("MOVE", null),
        )
        when (answer.code) {
            409 -> fail(DavError.NoFolder)
            403 -> fail(DavError.Denied)
            507 -> fail(DavError.Full)
            404, 405, 501 -> fail(DavError.Refused(answer.code, "this server would not give the file its name once it had it"))
            else -> refuse(answer)
        }
    }

    /** How long the file at [path] is on the share; null if it is not there. */
    internal suspend fun length(path: List<String>): Long? {
        val answer = send(control, request(file(path)).head())
        return when {
            answer.code == 200 -> answer.header("Content-Length")?.trim()?.toLongOrNull()
            answer.code == 401 -> fail(DavError.WrongPassword)
            answer.code >= 500 || answer.code == 429 -> {
                refuse(answer)
                null
            }
            else -> null
        }
    }

    /** The failure an answer comes to; null for 2xx. */
    internal fun refusal(code: Int, body: String): DavError? = when (code) {
        in 200..299 -> null
        401 -> DavError.WrongPassword
        404, 405 -> DavError.NotWebDav
        413 -> DavError.TooLarge
        423 -> DavError.Locked
        429 -> DavError.Busy
        502 -> DavError.StoreFailed(body)
        else -> DavError.Refused(code, body)
    }

    // ---------------------------------------------------------------------

    /** A part's bytes, written a piece at a time so that each piece can be counted as it goes. */
    private class Counted(private val bytes: ByteArray, private val length: Int, private val sent: (Int) -> Unit) : RequestBody() {
        override fun contentType() = OCTETS

        override fun contentLength(): Long = length.toLong()

        override fun writeTo(sink: BufferedSink) {
            var at = 0
            while (at < length) {
                val piece = minOf(PIECE, length - at)
                sink.write(bytes, at, piece)
                // Out to the socket, or the count would run ahead of the bytes.
                sink.flush()
                at += piece
                sent(piece)
            }
        }
    }

    private class Answer(val code: Int, val headers: okhttp3.Headers, val body: String) {
        fun header(name: String): String? = headers[name]
    }

    private fun read(answer: Answer): PartAnswer {
        val offset = answer.header(OFFSET)?.trim()?.toLongOrNull()
        return when (answer.code) {
            200, 201, 204 -> PartAnswer.Stored
            202 -> PartAnswer.At(offset ?: fail(DavError.Refused(202, "no $OFFSET in the answer")))
            // A part out of place, or one that was discarded: either way the
            // share says where it is. Without that, 409 is WebDAV's word for
            // a folder that is not there.
            409 -> offset?.let { PartAnswer.At(it) } ?: fail(DavError.NoFolder)
            400 -> offset?.let { PartAnswer.At(it) } ?: fail(DavError.Refused(400, answer.body))
            else -> {
                refuse(answer)
                fail(DavError.Refused(answer.code, answer.body))
            }
        }
    }

    /** Throws for an answer that is a refusal; returns for 2xx. */
    private fun refuse(answer: Answer) {
        refusal(answer.code, answer.body)?.let { fail(it) }
    }

    /**
     * Makes the folder at [url] and, if it has to, the ones above it. MKCOL
     * makes one level, and says 409 when the level above is missing.
     */
    private suspend fun ensure(url: HttpUrl, depth: Int) {
        val answer = send(control, request(url).method("MKCOL", null))
        when (answer.code) {
            201, 405 -> return
            409 -> {
                val parent = url.parent() ?: fail(DavError.NoFolder)
                if (depth >= MAX_DEPTH) fail(DavError.NoFolder)
                ensure(parent, depth + 1)
                val again = send(control, request(url).method("MKCOL", null))
                if (again.code != 201 && again.code != 405) fail(DavError.NoFolder)
            }
            401 -> fail(DavError.WrongPassword)
            403, 404 -> fail(DavError.NoFolder)
            else -> refuse(answer)
        }
    }

    private suspend fun make(url: HttpUrl) {
        val answer = send(control, request(url).method("MKCOL", null))
        when (answer.code) {
            // 405: something is there already, which for a folder is the point.
            201, 405 -> return
            409, 403, 404 -> fail(DavError.NoFolder)
            else -> refuse(answer)
        }
    }

    private fun base(): HttpUrl {
        val url = share.folder.toHttpUrlOrNull()
            ?: fail(DavError.Unreachable(IOException("${share.url} is not a web address")))
        // "…/Cobalt/" ends in an empty segment; names are added in its place.
        val builder = url.newBuilder().query(null).fragment(null)
        if (url.pathSegments.last().isEmpty()) builder.removePathSegment(url.pathSize - 1)
        return builder.build()
    }

    private fun file(path: List<String>): HttpUrl {
        require(path.isNotEmpty()) { "a file has a name" }
        return path.fold(base()) { at, name -> at.child(name) }
    }

    private fun HttpUrl.child(name: String): HttpUrl = newBuilder().addPathSegment(name).build()

    private fun HttpUrl.parent(): HttpUrl? {
        val segments = pathSegments.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null
        return newBuilder().removePathSegment(pathSize - 1).build()
    }

    private fun request(url: HttpUrl): Request.Builder = Request.Builder().url(url).header("Authorization", credentials)

    private suspend fun send(client: OkHttpClient, request: Request.Builder): Answer {
        val call = client.newCall(request.build())
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(DavException(DavError.Unreachable(e)))
                }

                override fun onResponse(call: Call, response: Response) {
                    val answer = try {
                        response.use { Answer(it.code, it.headers, it.peekBody(MAX_MESSAGE).string().trim().lineSequence().firstOrNull().orEmpty()) }
                    } catch (e: IOException) {
                        if (cont.isActive) cont.resumeWithException(DavException(DavError.Unreachable(e)))
                        return
                    }
                    cont.resume(answer)
                }
            })
        }
    }

    private companion object {
        const val PARTS = "Upload-Parts"
        const val OFFSET = "Upload-Offset"
        const val MAX_MESSAGE = 4096L
        const val MAX_DEPTH = 8
        const val PIECE = 32 * 1024
        val OCTETS = "application/octet-stream".toMediaType()
        val EMPTY: RequestBody = ByteArray(0).toRequestBody(null)

        /** `max-size=67108864`, among whatever else the header comes to say. */
        fun maxSize(header: String): Long? = header.split(',', ';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("max-size=") }
            ?.substringAfter('=')?.trim()?.toLongOrNull()?.takeIf { it > 0 }

        fun fail(error: DavError): Nothing = throw DavException(error)
    }
}
