package io.cobalt.player

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import io.cobalt.stalker.Channel
import io.cobalt.stalker.Playable
import io.cobalt.stalker.MagRequest
import io.cobalt.stalker.Redact
import io.cobalt.stalker.Stream
import io.cobalt.stalker.forOneTitle
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The app's one ExoPlayer, driven by a [PlaybackSupervisor].
 *
 * Each link is played with the headers it came with ([Stream.headers]): the
 * MAG's User-Agent and cookie, which some stream servers check. Everything
 * played here is fetched by [http], and by nothing else.
 */
@OptIn(UnstableApi::class)
public class PlayerController(
    context: Context,
    source: StreamSource,
    scope: CoroutineScope,
    http: OkHttpClient,
    forceSoftwareDecoder: Boolean = false,
    policy: RetryPolicy = RetryPolicy(),
    private val log: (String) -> Unit = {},
) : MediaSink {

    public val player: ExoPlayer = ExoPlayer.Builder(context, renderers(context, forceSoftwareDecoder))
        .setLooper(Looper.getMainLooper())
        .build()
        .apply { playWhenReady = true }

    private val http = http.newBuilder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()

    private val supervisor = PlaybackSupervisor(source, this, scope, policy)

    public val state: StateFlow<PlaybackState> = supervisor.state

    /** What is playing, or being opened. */
    public val item: Playable? get() = supervisor.item

    /** The channel playing, or being opened; null for anything else. */
    public val channel: Channel? get() = supervisor.item as? Channel

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) supervisor.onPlaying()
                // A live stream that ends has dropped; a film has finished.
                if (playbackState == Player.STATE_ENDED) supervisor.onEnded()
            }

            override fun onPlayerError(error: PlaybackException) {
                log("player error ${error.errorCodeName}")
                supervisor.onPlayerError(describe(error))
            }
        })
    }

    public fun play(item: Playable): Unit = supervisor.play(item)

    private var remote: RemoteSink? = null
    private val _castingTo = MutableStateFlow<String?>(null)

    /** The name of the device playing in this player's place; null when playing here. */
    public val castingTo: StateFlow<String?> = _castingTo.asStateFlow()

    /** Where a film should start on the next load: carried to a cast device. */
    private var startAt = 0L

    /**
     * Plays on [device] from now on: what is playing moves there (a film from
     * where it had got to), from a fresh link, and this player stops.
     */
    public fun castTo(device: RemoteSink) {
        if (remote === device) return
        startAt = if (item?.isLive == false) position().first else 0L
        remote?.stop()
        remote = device
        _castingTo.value = device.name
        player.stop()
        supervisor.reopen()
    }

    /** Back to playing here: what was on the cast device carries on, from a fresh link. */
    public fun stopCasting() {
        val device = remote ?: return
        startAt = if (item?.isLive == false) device.position().first else 0L
        remote = null
        _castingTo.value = null
        device.stop()
        supervisor.reopen()
        if (startAt > 0) player.seekTo(startAt)
    }

    /** Paused, here or on the cast device. */
    public val isPaused: Boolean get() = remote?.isPaused ?: !player.playWhenReady

    /** Pauses, or plays on. Live streams play on from where they are now. */
    public fun togglePause() {
        remote?.let { return it.togglePause() }
        player.playWhenReady = !player.playWhenReady
    }

    /** Moves [byMillis] through what is playing, within it. Not for live streams. */
    public fun seekBy(byMillis: Long) {
        if (item?.isLive != false) return
        remote?.let { r ->
            val (at, length) = r.position()
            return r.seekTo((at + byMillis).coerceIn(0, length.takeIf { it > 0 } ?: Long.MAX_VALUE))
        }
        if (!player.isCurrentMediaItemSeekable) return
        val duration = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        player.seekTo((player.currentPosition + byMillis).coerceIn(0, duration))
    }

    /** Where in the item playback is, and how long it is (0 if unknown), in milliseconds. */
    public fun position(): Pair<Long, Long> =
        remote?.position() ?: (player.currentPosition to player.duration.coerceAtLeast(0))

    /** Starts at [millis] once the item is open: to resume where the user left off. */
    public fun seekTo(millis: Long) {
        val at = millis.coerceAtLeast(0)
        remote?.let { startAt = at; return it.seekTo(at) }
        player.seekTo(at)
    }

    private val remoteListener = object : RemoteSink.Listener {
        override fun onPlaying() = supervisor.onPlaying()
        override fun onEnded() = supervisor.onEnded()
        override fun onError(message: String) {
            log("cast error: $message")
            supervisor.onPlayerError(message)
        }
    }

    /** Stops playback and lets go of the stream (and the portal's stream slot). */
    public fun stopPlayback(): Unit = supervisor.stop()

    public fun release() {
        supervisor.stop()
        player.release()
    }

    override fun load(stream: Stream) {
        val device = remote
        val playing = item
        if (device != null && playing != null) {
            log("casting ${Redact.url(stream.url)} to ${device.name}")
            device.load(stream, playing, if (playing.isLive) 0 else startAt, remoteListener)
            startAt = 0
            return
        }
        log("playing ${Redact.url(stream.url)}")
        // Connections of its own: see forOneTitle.
        val http = OkHttpDataSource.Factory(http.forOneTitle())
            .setUserAgent(stream.headers["User-Agent"] ?: MagRequest.USER_AGENT)
            .setDefaultRequestProperties(stream.headers - "User-Agent")
        val item = MediaItem.Builder().setUri(stream.url).apply {
            if (StreamKind.of(stream.url) == StreamKind.HLS) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()
        val media: MediaSource = when (StreamKind.of(stream.url)) {
            StreamKind.HLS -> HlsMediaSource.Factory(http).createMediaSource(item)
            StreamKind.PROGRESSIVE -> ProgressiveMediaSource.Factory(http, extractors()).createMediaSource(item)
        }
        player.setMediaSource(media)
        player.prepare()
        player.playWhenReady = true
    }

    override fun stop() {
        remote?.stop()
        player.stop()
        player.clearMediaItems()
    }

    private companion object {
        /**
         * The TV's decoders first, falling back to FFmpeg for audio it cannot
         * decode; with [forceSoftware], software video decoders ahead of
         * hardware ones, for streams the hardware chokes on.
         */
        fun renderers(context: Context, forceSoftware: Boolean): DefaultRenderersFactory =
            DefaultRenderersFactory(context)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                .setEnableDecoderFallback(true)
                .apply { if (forceSoftware) setMediaCodecSelector(softwareFirst) }

        val softwareFirst = MediaCodecSelector { mime, secure, tunneling ->
            MediaCodecUtil.getDecoderInfos(mime, secure, tunneling).sortedBy { !it.softwareOnly }
        }

        /** Live MPEG-TS from IPTV servers often starts mid-GOP; read it anyway. */
        fun extractors(): DefaultExtractorsFactory = DefaultExtractorsFactory()
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
            )
            .setTsExtractorTimestampSearchBytes(1500 * 188)

        fun describe(error: PlaybackException): String = when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "The stream server refused the stream"
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            -> "Could not reach the stream server"
            PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> "Fell behind the live stream"
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            -> "The stream could not be read"
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            -> "This TV cannot decode the stream"
            else -> "Playback failed (${error.errorCodeName})"
        }

    }
}
