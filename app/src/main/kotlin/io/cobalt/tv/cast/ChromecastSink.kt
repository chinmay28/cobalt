package io.cobalt.tv.cast

import android.net.Uri
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.images.WebImage
import io.cobalt.player.RemoteSink
import io.cobalt.stalker.Catchup
import io.cobalt.stalker.Channel
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.Playable
import io.cobalt.stalker.Stream

/**
 * A Chromecast (or any Google Cast device) running the Default Media
 * Receiver, as a [RemoteSink]. It fetches the link itself, so it cannot send
 * the MAG's headers: a stream server that insists on them will refuse it.
 */
class ChromecastSink(private val session: CastSession) : RemoteSink {

    override val name: String = session.castDevice?.friendlyName?.takeIf { it.isNotBlank() } ?: "TV"

    private val client: RemoteMediaClient? get() = session.remoteMediaClient

    /** Who hears about the item loaded last; null when nothing is ours to report. */
    private var listener: RemoteSink.Listener? = null
    private var playingReported = false

    private val callback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            val to = listener ?: return
            val status = client?.mediaStatus ?: return
            when (RemoteEvent.of(status.playerState, status.idleReason)) {
                RemoteEvent.PLAYING -> if (!playingReported) {
                    playingReported = true
                    to.onPlaying()
                }
                RemoteEvent.ENDED -> {
                    listener = null
                    to.onEnded()
                }
                RemoteEvent.FAILED -> {
                    listener = null
                    to.onError("$name could not play this stream")
                }
                null -> Unit
            }
        }
    }

    init {
        client?.registerCallback(callback)
    }

    override fun load(stream: Stream, item: Playable, startMillis: Long, listener: RemoteSink.Listener) {
        val client = client ?: return listener.onError("Lost touch with $name")
        this.listener = listener
        playingReported = false
        val metadata = MediaMetadata(if (item.isLive) MediaMetadata.MEDIA_TYPE_GENERIC else MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            putString(MediaMetadata.KEY_TITLE, item.title)
            subtitle(item)?.let { putString(MediaMetadata.KEY_SUBTITLE, it) }
            picture(item)?.let { addImage(WebImage(Uri.parse(it))) }
        }
        val info = MediaInfo.Builder(stream.url)
            .setStreamType(if (item.isLive) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(CastFormat.contentType(stream.url))
            .setMetadata(metadata)
            .build()
        val request = MediaLoadRequestData.Builder()
            .setMediaInfo(info)
            .setAutoplay(true)
            .setCurrentTime(startMillis.coerceAtLeast(0))
            .build()
        client.load(request).setResultCallback { result ->
            if (!result.status.isSuccess && this.listener === listener) {
                this.listener = null
                listener.onError("$name could not open this stream")
            }
        }
    }

    override fun stop() {
        listener = null
        client?.stop()
    }

    override val isPaused: Boolean get() = client?.isPaused == true

    override fun togglePause() {
        client?.togglePlayback()
    }

    override fun position(): Pair<Long, Long> {
        val c = client ?: return 0L to 0L
        return c.approximateStreamPosition.coerceAtLeast(0) to c.streamDuration.coerceAtLeast(0)
    }

    override fun seekTo(millis: Long) {
        client?.seek(MediaSeekOptions.Builder().setPosition(millis.coerceAtLeast(0)).build())
    }

    /** Lets go of the receiver's updates: the session has ended. */
    fun release() {
        listener = null
        client?.unregisterCallback(callback)
    }

    private fun subtitle(item: Playable): String? = when (item) {
        is Channel -> "Live · ${item.number}"
        is Catchup -> item.channel.name
        is MediaItem -> listOfNotNull(item.year, item.genres).joinToString(" · ").ifBlank { null }
        else -> null
    }

    private fun picture(item: Playable): String? = when (item) {
        is Channel -> item.logo
        is Catchup -> item.channel.logo
        is MediaItem -> item.poster
        else -> null
    }
}
