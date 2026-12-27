package io.cobalt.webdav

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A WebDAV share that does not take a file in parts: a NAS, or any server
 * that speaks plain WebDAV. The file goes in one PUT, whose body is fed a
 * part at a time as the parts are given.
 *
 * The contract is [Sink]'s, as far as one request for one file allows:
 *
 * - The file is sent under another name, ".name.part", and given its own
 *   with a MOVE once the server has all of it: a server may keep what it had
 *   of a PUT that was cut off, and a file with a film's name is a whole film.
 * - A part at 0 begins the file: whatever was on its way is given up, and a
 *   new PUT is opened. A part anywhere else is taken only where the PUT has
 *   got to; otherwise the answer says where that is.
 * - A file whose PUT was interrupted is not carried on with: nothing of it
 *   is kept here, so the answer to [ask] is at 0, and it begins again.
 * - The file is stored when its last byte has gone and the server has said
 *   so: after the part that completes a known length, or when [ask] is given
 *   the length a file of unknown length came to.
 * - The offsets are what has been handed to the server, not what it has
 *   confirmed: a plain server confirms nothing until the end.
 * - [close] gives up a PUT that is under way.
 *
 * It is for one sender at a time.
 */
public class WholeDavClient(share: Share, http: OkHttpClient) : Sink {

    private val dav = WebDavClient(share, http)

    /** For the one long request: no limit on the whole of it, only on each silence. */
    private val stream: OkHttpClient = http.newBuilder()
        .retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(STORED_WITHIN, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val lock = Mutex()
    @Volatile
    private var open: Put? = null

    /** What the writer is handed: a part, or the word that there are no more. */
    private sealed interface Piece {
        class Part(val bytes: ByteArray, val length: Int, val sent: ((Int) -> Unit)?, val written: CompletableDeferred<Unit>) : Piece
        data object End : Piece
        data object GivenUp : Piece
    }

    /** One PUT under way. */
    private class Put(val path: List<String>, val total: Long?) {
        var offset = 0L
        val pieces = LinkedBlockingQueue<Piece>()
        /** The server's answer: its status and the first line of what it said. */
        val done = CompletableDeferred<Pair<Int, String>>()
        lateinit var call: Call
    }

    private class Body(private val put: Put) : RequestBody() {
        override fun contentType() = OCTETS
        override fun contentLength(): Long = put.total ?: -1
        override fun isOneShot(): Boolean = true

        override fun writeTo(sink: BufferedSink) {
            while (true) {
                when (val piece = put.pieces.take()) {
                    Piece.End -> return
                    Piece.GivenUp -> throw IOException("the file was given up")
                    is Piece.Part -> try {
                        var at = 0
                        while (at < piece.length) {
                            val next = minOf(PIECE, piece.length - at)
                            sink.write(piece.bytes, at, next)
                            sink.flush()
                            at += next
                            piece.sent?.invoke(next)
                        }
                        piece.written.complete(Unit)
                    } catch (e: IOException) {
                        piece.written.completeExceptionally(e)
                        throw e
                    }
                }
            }
        }
    }

    override suspend fun probe(): ShareInfo {
        dav.probeFolder()
        return ShareInfo(MAX_PART, whole = true)
    }

    override suspend fun mkdirs(folders: List<String>): Unit = dav.mkdirs(folders)

    override suspend fun putPart(
        path: List<String>,
        start: Long,
        bytes: ByteArray,
        length: Int,
        total: Long?,
        sent: ((Int) -> Unit)?,
    ): PartAnswer = lock.withLock {
        require(length in 1..bytes.size) { "a part holds at least one byte" }
        if (start == 0L) {
            abandon()
            open = begin(path, total)
        }
        val put = open
        if (put == null || put.path != path) return PartAnswer.At(0)
        if (put.offset != start) return PartAnswer.At(put.offset)
        feed(put, bytes, length, sent)
        if (put.total != null && put.offset >= put.total) finish(put) else PartAnswer.At(put.offset)
    }

    override suspend fun ask(path: List<String>, total: Long?): PartAnswer = lock.withLock {
        val put = open
        if (put != null && put.path == path) {
            return if (total != null && put.offset == total) finish(put) else PartAnswer.At(put.offset)
        }
        if (total == null) return PartAnswer.At(0)
        if (dav.length(path) == total) PartAnswer.Stored else PartAnswer.At(0)
    }

    override suspend fun delete(path: List<String>) {
        lock.withLock { if (open?.path == path) abandon() }
        // The one on its way first, and whatever comes of that: it is the
        // file with the film's name that someone would miss.
        try {
            dav.delete(partial(path))
        } catch (e: DavException) {
            // The next request says it better.
        }
        dav.delete(path)
    }

    /** Where the file at [path] is kept while it is on its way. */
    private fun partial(path: List<String>): List<String> = path.dropLast(1) + ("." + path.last() + ".part")

    override fun close() {
        // Not under the lock: whoever holds it is waiting on the request this ends.
        open?.let(::giveUp)
    }

    private fun begin(path: List<String>, total: Long?): Put {
        val put = Put(path, total)
        put.call = stream.newCall(dav.toFile(partial(path)).put(Body(put)).build())
        put.call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                put.done.completeExceptionally(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val said = response.use { it.code to it.peekBody(MAX_MESSAGE).string().trim().lineSequence().firstOrNull().orEmpty() }
                    put.done.complete(said)
                } catch (e: IOException) {
                    put.done.completeExceptionally(e)
                }
            }
        })
        return put
    }

    private fun abandon() {
        open?.let(::giveUp)
        open = null
    }

    private fun giveUp(put: Put) {
        put.pieces.offer(Piece.GivenUp)
        put.call.cancel()
    }

    /** Hands a part to [put]'s request. A request that ended before taking it is the failure. */
    private suspend fun feed(put: Put, bytes: ByteArray, length: Int, sent: ((Int) -> Unit)?) {
        val written = CompletableDeferred<Unit>()
        put.pieces.put(Piece.Part(bytes, length, sent, written))
        val wrote = try {
            withTimeout(PART_WITHIN) {
                select {
                    written.onAwait { true }
                    // An answer before the part was taken: the server has said no.
                    put.done.onJoin { false }
                }
            }
        } catch (e: TimeoutCancellationException) {
            abandon()
            fail(DavError.Unreachable(IOException("the share stopped taking the file")))
        } catch (e: IOException) {
            false
        } catch (e: Throwable) {
            // Cancelled: the part's bytes must not be read after this returns.
            abandon()
            throw e
        }
        if (wrote) {
            put.offset += length
            return
        }
        val why = ended(put, WHY_WITHIN)
        abandon()
        fail(why ?: DavError.Unreachable(IOException("the share answered before the file was all sent")))
    }

    /** Ends [put]'s body and waits for the server to say the file is stored. */
    private suspend fun finish(put: Put): PartAnswer {
        put.pieces.put(Piece.End)
        val why = try {
            ended(put, STORED_WITHIN)
        } catch (e: Throwable) {
            abandon()
            throw e
        }
        open = null
        if (why != null) fail(why)
        dav.move(partial(put.path), put.path)
        return PartAnswer.Stored
    }

    /** What [put]'s request came to: null if the file is stored, else why it is not. */
    private suspend fun ended(put: Put, within: Long): DavError? {
        val said = try {
            withTimeoutOrNull(within) { put.done.await() }
                ?: return DavError.Unreachable(IOException("the share did not say what became of the file"))
        } catch (e: IOException) {
            return DavError.Unreachable(e)
        }
        val (code, body) = said
        return when (code) {
            in 200..299 -> if (put.total == null || put.offset >= put.total) null else
                DavError.Unreachable(IOException("the share answered before the file was all sent"))
            409 -> DavError.NoFolder
            507 -> DavError.Full
            403 -> DavError.Denied
            411 -> DavError.Refused(411, "this server takes no file whose length is not known beforehand, which a recording is")
            else -> dav.refusal(code, body)
        }
    }

    private companion object {
        /** The most a part holds on its way into the file: the sender's to choose. */
        const val MAX_PART = 16L shl 20
        const val PIECE = 32 * 1024
        const val MAX_MESSAGE = 4096L
        const val PART_WITHIN = 10 * 60_000L
        const val STORED_WITHIN = 10 * 60_000L
        const val WHY_WITHIN = 2_000L
        val OCTETS = "application/octet-stream".toMediaType()

        fun fail(error: DavError): Nothing = throw DavException(error)
    }
}

/**
 * A WebDAV share of whichever sort it turns out to be: one that takes a file
 * in parts, as SAND Harbor's does, is sent parts ([WebDavClient]); any other
 * is sent the file whole ([WholeDavClient]). Which it is, is asked of the
 * share the first time it matters, and again at each [probe].
 */
public class DavSink(share: Share, http: OkHttpClient) : Sink {
    private val parts = WebDavClient(share, http)
    private val whole = WholeDavClient(share, http)

    @Volatile
    private var plain: Boolean? = null

    override suspend fun probe(): ShareInfo {
        val info = try {
            parts.probe()
        } catch (e: DavException) {
            if (e.error != DavError.NoParts) throw e
            whole.probe()
        }
        plain = info.whole
        return info
    }

    private suspend fun sink(): Sink = if (plain ?: probe().whole) whole else parts

    override suspend fun mkdirs(folders: List<String>): Unit = parts.mkdirs(folders)

    override suspend fun putPart(
        path: List<String>,
        start: Long,
        bytes: ByteArray,
        length: Int,
        total: Long?,
        sent: ((Int) -> Unit)?,
    ): PartAnswer = sink().putPart(path, start, bytes, length, total, sent)

    override suspend fun ask(path: List<String>, total: Long?): PartAnswer = sink().ask(path, total)

    /**
     * Where the share cannot be asked which sort it is, both sorts' names
     * for a file on its way are removed.
     */
    override suspend fun delete(path: List<String>) {
        val whole = plain ?: try {
            !parts.takesParts()
        } catch (e: DavException) {
            true
        }
        if (whole) this.whole.delete(path) else parts.delete(path)
    }

    override fun close(): Unit = whole.close()
}
