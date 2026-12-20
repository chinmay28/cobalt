package io.cobalt.player

import io.cobalt.stalker.Playable
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.Stream
import io.cobalt.stalker.portalError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Where a link comes from: `LiveTv.streamUrl` or `MediaLibrary.mediaStream`, in the app. */
public fun interface StreamSource {
    public suspend fun open(item: Playable): Result<Stream>
}

/** What plays a link: the ExoPlayer, in the app. */
public interface MediaSink {
    public fun load(stream: Stream)
    public fun stop()
}

public sealed interface PlaybackState {
    public data object Idle : PlaybackState
    public data class Opening(val item: Playable) : PlaybackState
    public data class Playing(val item: Playable) : PlaybackState

    /** Waiting before retry number [retry]. */
    public data class Retrying(val item: Playable, val retry: Int, val of: Int) : PlaybackState
    public data class Failed(val item: Playable, val reason: FailReason) : PlaybackState

    /** A film, episode or track played to its end. */
    public data class Ended(val item: Playable) : PlaybackState
}

/** What is playing, or being opened, or last played; null when idle. */
public val PlaybackState.item: Playable?
    get() = when (this) {
        PlaybackState.Idle -> null
        is PlaybackState.Opening -> item
        is PlaybackState.Playing -> item
        is PlaybackState.Retrying -> item
        is PlaybackState.Failed -> item
        is PlaybackState.Ended -> item
    }

public sealed interface FailReason {
    public data class Portal(val error: PortalError) : FailReason
    public data class Player(val message: String) : FailReason
}

/**
 * The playback rules, apart from ExoPlayer so they can be tested:
 *
 * - [play] always asks for a fresh link, and never preloads the next channel:
 *   many portals allow one stream at a time.
 * - A live stream that ends ([onEnded]) has dropped, and is retried as an
 *   error is; anything else that ends is [PlaybackState.Ended].
 * - A player error ([onPlayerError]) asks for a new link and loads it again,
 *   up to [RetryPolicy.maxRetries] times with backoff; then [PlaybackState.Failed].
 * - Reaching [onPlaying] resets the count, so a stream that recovers starts
 *   with all its retries again.
 * - A new [play] or [stop] cancels whatever was under way.
 */
public class PlaybackSupervisor(
    private val source: StreamSource,
    private val sink: MediaSink,
    private val scope: CoroutineScope,
    private val policy: RetryPolicy = RetryPolicy(),
) {
    private val _state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
    public val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var job: Job? = null
    private var retries = 0

    /** What is playing or being opened; null when idle or ended. */
    public val item: Playable?
        get() = _state.value.takeUnless { it is PlaybackState.Ended }?.item

    public fun play(channel: Playable) {
        job?.cancel()
        retries = 0
        _state.value = PlaybackState.Opening(channel)
        job = scope.launch { open(channel) }
    }

    /** The sink has started showing pictures. */
    public fun onPlaying() {
        val channel = item ?: return
        if (_state.value is PlaybackState.Opening) {
            retries = 0
            _state.value = PlaybackState.Playing(channel)
        }
    }

    /** The sink reached the end of the stream. */
    public fun onEnded() {
        val item = item ?: return
        if (item.isLive) return onPlayerError("The stream ended")
        job?.cancel()
        _state.value = PlaybackState.Ended(item)
    }

    /** The sink gave up on the stream. */
    public fun onPlayerError(message: String) {
        val channel = item ?: return
        if (_state.value is PlaybackState.Failed || _state.value is PlaybackState.Retrying) return
        job?.cancel()
        job = scope.launch { retry(channel, FailReason.Player(message)) }
    }

    /**
     * Opens what is playing again, from a fresh link: when it moves to another
     * screen, or back. Nothing if nothing is playing.
     */
    public fun reopen() {
        item?.let(::play)
    }

    public fun stop() {
        job?.cancel()
        job = null
        sink.stop()
        _state.value = PlaybackState.Idle
    }

    private suspend fun open(channel: Playable) {
        val result = source.open(channel)
        val stream = result.getOrNull()
        if (stream != null) {
            _state.value = PlaybackState.Opening(channel)
            sink.load(stream)
            return
        }
        val error = result.portalError() ?: PortalError.Malformed("no link")
        if (policy.isTransient(error)) retry(channel, FailReason.Portal(error))
        else fail(channel, FailReason.Portal(error))
    }

    private suspend fun retry(channel: Playable, reason: FailReason) {
        if (retries >= policy.maxRetries) return fail(channel, reason)
        retries++
        _state.value = PlaybackState.Retrying(channel, retries, policy.maxRetries)
        sink.stop()
        delay(policy.delayBefore(retries))
        open(channel)
    }

    private fun fail(channel: Playable, reason: FailReason) {
        sink.stop()
        _state.value = PlaybackState.Failed(channel, reason)
    }
}
