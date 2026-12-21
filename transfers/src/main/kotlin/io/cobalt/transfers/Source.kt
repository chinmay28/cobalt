package io.cobalt.transfers

import io.cobalt.stalker.Stream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

/**
 * The job cannot go on, and [message] is why, in words for the person who
 * asked for it. [again] is whether trying it again could end any other way.
 */
internal class TransferFailed(message: String, val again: Boolean = true) : Exception(message)

/** What one read of a source came to. [ended] says there is no more after these. */
internal class Fill(val count: Int, val ended: Boolean)

/**
 * Where a job's bytes come from, in order.
 *
 * A source does its own reconnecting: [fill] returns bytes, or throws
 * [TransferFailed] once it has given up. It is used from one coroutine.
 */
internal interface Source {
    /** The whole length, once known; null for a source that has none. */
    val total: Long?

    /** The source's own note of where the next byte to come falls in it; null if a byte count says it all. */
    val cursor: String?

    /**
     * Stands the source so that the next byte it gives is byte [offset] of
     * the file, and returns [offset]; or, if it cannot find that place
     * again, at the beginning, and returns 0. [cursor] is what [Source.cursor]
     * said when the file had reached [offset], if that is known.
     */
    suspend fun start(offset: Long, cursor: String?): Long

    /** Reads up to [max] bytes into the front of [into]. Returns short only at the end, or when it should not wait. */
    suspend fun fill(into: ByteArray, max: Int): Fill

    fun close()
}

/** The portal gave no link: the trouble is with the portal, not with the stream. */
internal class NoLink(cause: Exception) : Exception(cause.message, cause)

/** Asks for a link, marking a refusal as what it is: the job's end if there is none to be had, else the portal's trouble. */
internal suspend fun (suspend () -> Stream).fresh(): Stream = try {
    this()
} catch (e: CancellationException) {
    throw e
} catch (e: Unobtainable) {
    throw TransferFailed(e.message, again = false)
} catch (e: Exception) {
    throw NoLink(e)
}

/** Counts failures in a row, waits longer after each, and gives up at the limit. */
internal class Trouble(private val timing: Timing, private val log: (String) -> Unit, private val what: String) {
    private var failures = 0

    fun cleared() {
        failures = 0
    }

    /** Notes a failure and waits before the next try; throws once there have been too many. */
    suspend fun after(e: Exception) {
        if (e is CancellationException || e is TransferFailed) throw e
        failures++
        log("$what: ${e.message ?: e::class.simpleName} (failure $failures)")
        if (failures >= timing.sourceFailures) {
            throw TransferFailed(
                when {
                    e is NoLink -> "The portal gave no link to this"
                    e is HttpStatus -> "The portal refused to send this (HTTP ${e.code})"
                    else -> "The portal stopped sending this"
                },
            )
        }
        delay(timing.backoff(failures - 1))
    }
}

/**
 * A film or a file. The first link opened says which kind it is: the bytes
 * themselves, or a playlist of segments to be joined.
 */
internal class FileSource(
    private val fetch: Fetch,
    private val links: suspend () -> Stream,
    private val timing: Timing,
    private val log: (String) -> Unit,
) : Source {
    private var inner: Source? = null

    override val total: Long? get() = inner?.total
    override val cursor: String? get() = inner?.cursor

    override suspend fun start(offset: Long, cursor: String?): Long {
        inner?.let { return it.start(offset, cursor) }
        val trouble = Trouble(timing, log, "opening")
        while (true) {
            // A note of where a playlist had got to means it was one: ask for all of it.
            val at = if (cursor == null) offset else 0
            val sniffed = try {
                val stream = links.fresh()
                fetch.sniff(stream.url, stream.headers, at)
            } catch (e: Exception) {
                trouble.after(e)
                continue
            }
            val source = if (sniffed.open != null) {
                BytesFile(fetch, links, timing, log, sniffed.open, at)
            } else {
                HlsFile(fetch, links, timing, log, sniffed.playlist)
            }
            inner = source
            return if (source is BytesFile && at == offset) offset else source.start(offset, cursor)
        }
    }

    override suspend fun fill(into: ByteArray, max: Int): Fill =
        (inner ?: error("start comes first")).fill(into, max)

    override fun close() {
        inner?.close()
    }
}

/** A file served as itself: found again by a byte count, with a Range. */
private class BytesFile(
    private val fetch: Fetch,
    private val links: suspend () -> Stream,
    timing: Timing,
    log: (String) -> Unit,
    private var open: Open?,
    private var position: Long,
) : Source {
    private val trouble = Trouble(timing, log, "reading the file")

    override var total: Long? = open?.total
        private set
    override val cursor: String? get() = null

    override suspend fun start(offset: Long, cursor: String?): Long {
        val at = if (offset in 0..(total ?: Long.MAX_VALUE)) offset else 0
        if (at != position || open == null) {
            close()
            position = at
        }
        return at
    }

    override suspend fun fill(into: ByteArray, max: Int): Fill {
        var count = 0
        while (count < max) {
            val whole = total
            if (whole != null && position >= whole) return Fill(count, ended = true)
            val from = open ?: try {
                connect()
            } catch (e: Exception) {
                trouble.after(e)
                continue
            }
            val got = io(from::abort) { from.read(into, count, max - count) }
            count += got.count
            position += got.count
            if (got.count > 0) trouble.cleared()
            when {
                got.error != null -> {
                    close()
                    trouble.after(got.error)
                }
                got.ended -> {
                    close()
                    // With no length to go by, the end of the stream is the end of the file.
                    if (whole == null) return Fill(count, ended = true)
                    if (position < whole) trouble.after(IOException("the stream ended at byte $position of $whole"))
                }
            }
        }
        return Fill(count, ended = total?.let { position >= it } ?: false)
    }

    /** A new link, opened where the last one left off. */
    private suspend fun connect(): Open {
        val stream = links.fresh()
        val next = fetch.openAt(stream.url, stream.headers, position)
        if (total == null) total = next.total
        open = next
        return next
    }

    override fun close() {
        open?.close()
        open = null
    }
}

/**
 * A film served as a playlist of segments: the init segment if there is
 * one, then every segment of the best variant, end to end. There is no
 * length to know, and a byte count does not say which segment it falls in,
 * so the place is kept as "segment:bytes into it".
 */
private class HlsFile(
    private val fetch: Fetch,
    private val links: suspend () -> Stream,
    private val timing: Timing,
    private val log: (String) -> Unit,
    private var first: Text?,
) : Source {
    private val trouble = Trouble(timing, log, "reading the stream")
    private var items: List<String> = emptyList()
    private var headers: Map<String, String> = emptyMap()
    private var index = 0
    private var into = 0L
    private var open: Open? = null

    override val total: Long? get() = null
    override val cursor: String get() = "$index:$into"

    override suspend fun start(offset: Long, cursor: String?): Long {
        close()
        while (items.isEmpty()) {
            try {
                load()
            } catch (e: Exception) {
                trouble.after(e)
            }
        }
        val place = cursor?.takeIf { offset > 0 }?.let(::place)
        index = place?.first ?: 0
        into = place?.second ?: 0
        return if (place == null) 0 else offset
    }

    private fun place(cursor: String): Pair<Int, Long>? {
        val item = cursor.substringBefore(':').toIntOrNull() ?: return null
        val bytes = cursor.substringAfter(':', "").toLongOrNull() ?: return null
        return if (item in 0..items.size && bytes >= 0) item to bytes else null
    }

    private suspend fun load() {
        val text = first ?: links.fresh().let { fetch.text(it.url, it.headers) }
        first = null
        var playlist = Playlist.parse(text.body, text.url) ?: throw IOException("the link gave no playlist")
        if (playlist is Playlist.Master) {
            val best = playlist.best ?: throw IOException("the playlist lists nothing")
            val media = fetch.text(best.url, text.headers)
            playlist = Playlist.parse(media.body, media.url) ?: throw IOException("the link gave no playlist")
        }
        if (playlist !is Playlist.Media) throw IOException("a playlist of playlists of playlists")
        if (playlist.encrypted) throw TransferFailed("This stream is encrypted, and cannot be saved")
        if (playlist.ranged) throw TransferFailed("This kind of stream cannot be saved yet")
        if (!playlist.ended) throw TransferFailed("The portal gave a live stream where a file was expected")
        if (playlist.segments.isEmpty()) throw IOException("the playlist lists nothing")
        headers = text.headers
        items = listOfNotNull(playlist.init) + playlist.segments.map { it.url }
    }

    override suspend fun fill(into: ByteArray, max: Int): Fill {
        var count = 0
        var failures = 0
        while (count < max) {
            if (index >= items.size) return Fill(count, ended = true)
            val from = open ?: try {
                fetch.openAt(items[index], headers, this.into).also { open = it }
            } catch (e: Exception) {
                // Segment links can go stale along with the one they came from.
                if (++failures % 3 == 0) refresh()
                trouble.after(e)
                continue
            }
            val got = io(from::abort) { from.read(into, count, max - count) }
            count += got.count
            this.into += got.count
            if (got.count > 0) trouble.cleared()
            when {
                got.error != null -> {
                    close()
                    trouble.after(got.error)
                }
                got.ended -> {
                    close()
                    index++
                    this.into = 0
                }
            }
        }
        return Fill(count, ended = index >= items.size)
    }

    /** Reads the playlist again from a new link, and takes its addresses if it lists the same segments. */
    private suspend fun refresh() {
        val before = items
        try {
            load()
        } catch (e: TransferFailed) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("reading the playlist again: ${e.message}")
        }
        if (items.size != before.size) items = before
    }

    override fun close() {
        open?.close()
        open = null
    }
}

/**
 * A channel, until [endsAt] by [clock]. Whatever the channel sends is the
 * recording: a stream of bytes as it comes, or a live playlist's segments
 * as each appears. It never gives up before the time is up, since the next
 * minute of a programme may still be had; a gap is better than no end.
 *
 * [endsAt] is asked each time, so the end can be brought forward while the
 * recording runs; [wake] then makes a read that is waiting notice.
 */
internal class LiveSource(
    private val fetch: Fetch,
    private val links: suspend () -> Stream,
    private val endsAt: () -> Long,
    private val clock: () -> Long,
    private val timing: Timing,
    private val log: (String) -> Unit,
) : Source {
    @Volatile private var open: Open? = null
    private var segments: LiveSegments? = null
    private var failures = 0

    override val total: Long? get() = null
    override val cursor: String? get() = null

    /**
     * Stops a read that is waiting on the channel, so that a changed
     * [endsAt] is seen now and not when the channel next sends something.
     * What was read stays read. Safe from any thread.
     */
    fun wake() {
        open?.abort()
    }

    /** A channel has no place to go back to: what comes next goes wherever the file has got to. */
    override suspend fun start(offset: Long, cursor: String?): Long = offset

    override suspend fun fill(into: ByteArray, max: Int): Fill {
        var count = 0
        val began = now()
        // What has been read is sent on after a while even if the part is not
        // full, so that a slow channel's recording is not all in one basket.
        val due = { now() - began >= timing.liveFlushAfter }
        while (count < max) {
            if (clock() >= endsAt()) return Fill(count, ended = true)
            if (count > 0 && due()) break
            try {
                val list = segments
                val from = open
                when {
                    from != null -> {
                        val got = io(from::abort) { from.read(into, count, max - count) { clock() < endsAt() && !due() } }
                        count += got.count
                        if (got.count > 0) failures = 0
                        if (got.ended || got.error != null) {
                            closeStream()
                            // A segment ends; a channel's own stream should not.
                            if (list == null) throw got.error ?: IOException("the channel's stream ended")
                        }
                    }
                    list == null || list.stale -> connect()
                    else -> {
                        val next = list.next()
                        if (next == null && list.ended) return Fill(count, ended = true)
                        if (next == null) delay(min(list.wait(), SLICE)) else open = list.open(next)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: TransferFailed) {
                throw e
            } catch (e: Exception) {
                closeStream()
                // Whatever went wrong, the next try is through a new link.
                segments?.stale = true
                failures++
                log("recording: ${e.message ?: e::class.simpleName} (failure $failures)")
                pause(timing.backoff(failures - 1))
            }
        }
        return Fill(count, ended = false)
    }

    /** Waits, but not past the end of the recording, wherever that has moved to. */
    private suspend fun pause(millis: Long) {
        val until = now() + millis
        while (now() < until && clock() < endsAt()) delay(min(SLICE, max(1, until - now())))
    }

    /** A new link: the channel's bytes, or its playlist. */
    private suspend fun connect() {
        val stream = links.fresh()
        val sniffed = fetch.sniff(stream.url, stream.headers, at = 0)
        if (sniffed.open != null) {
            open = sniffed.open
            return
        }
        val text = sniffed.playlist ?: fetch.text(stream.url, stream.headers)
        segments = (segments ?: LiveSegments(fetch, timing)).also { it.adopt(text) }
    }

    private fun closeStream() {
        open?.close()
        open = null
    }

    override fun close(): Unit = closeStream()

    private companion object {
        /** The longest the recording goes without looking at the clock. */
        const val SLICE = 250L
    }
}

/**
 * A live playlist, read again and again: each segment it lists is handed
 * out once, in order, however many times it is listed.
 */
private class LiveSegments(private val fetch: Fetch, private val timing: Timing) {
    private var url: String? = null
    private var headers: Map<String, String> = emptyMap()
    private val queue = ArrayDeque<String>()
    private var last = -1L
    private var init: String? = null
    private var readAgainAt = 0L

    /** The playlist said it is over: what is queued is the last of it. */
    var ended = false
        private set

    /** Something would not read; the playlist is to be had through a new link before it is read again. */
    var stale = false

    /** Takes a playlist just fetched through a new link. */
    suspend fun adopt(text: Text) {
        stale = false
        headers = text.headers
        take(text)
    }

    /** How long until the playlist is worth reading again. */
    fun wait(): Long = max(1, readAgainAt - now())

    /** The next segment not yet handed out, reading the playlist again if it is time; null if there is none yet. */
    suspend fun next(): String? {
        queue.removeFirstOrNull()?.let { return it }
        if (ended || now() < readAgainAt) return null
        val from = url ?: throw IOException("no playlist has been read")
        take(fetch.text(from, headers))
        return queue.removeFirstOrNull()
    }

    suspend fun open(segment: String): Open = fetch.openAt(segment, headers, 0)

    private suspend fun take(text: Text) {
        var playlist = Playlist.parse(text.body, text.url) ?: throw IOException("the link gave no playlist")
        var from = text.url
        if (playlist is Playlist.Master) {
            val best = playlist.best ?: throw IOException("the playlist lists nothing")
            val media = fetch.text(best.url, headers)
            from = media.url
            playlist = Playlist.parse(media.body, media.url) ?: throw IOException("the link gave no playlist")
        }
        if (playlist !is Playlist.Media) throw IOException("a playlist of playlists of playlists")
        if (playlist.encrypted) throw TransferFailed("This channel is encrypted, and cannot be recorded")
        if (playlist.ranged) throw TransferFailed("This kind of stream cannot be recorded yet")
        url = from
        if (playlist.init != null && playlist.init != init) {
            init = playlist.init
            queue += playlist.init
        }
        // A list that has gone back to the start is a stream that was begun again.
        val newest = playlist.segments.lastOrNull()?.sequence
        if (newest != null && newest < last) last = -1
        for (segment in playlist.segments) {
            if (segment.sequence > last) {
                queue += segment.url
                last = segment.sequence
            }
        }
        ended = playlist.ended
        readAgainAt = now() + max(timing.reloadSoonest, (playlist.targetSeconds * 1000 * timing.reloadShare).toLong())
    }
}
