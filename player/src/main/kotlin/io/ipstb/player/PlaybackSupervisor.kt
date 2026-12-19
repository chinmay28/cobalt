package io.ipstb.player

import io.ipstb.stalker.Channel
import io.ipstb.stalker.PortalError
import io.ipstb.stalker.Stream
import io.ipstb.stalker.portalError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Where a link comes from: `LiveTv.streamUrl`, in the app. */
public fun interface StreamSource {
    public suspend fun open(channel: Channel): Result<Stream>
}

/** What plays a link: the ExoPlayer, in the app. */
public interface MediaSink {
    public fun load(stream: Stream)
    public fun stop()
}

public sealed interface PlaybackState {
    public data object Idle : PlaybackState
    public data class Opening(val channel: Channel) : PlaybackState
    public data class Playing(val channel: Channel) : PlaybackState

    /** Waiting before retry number [retry]. */
    public data class Retrying(val channel: Channel, val retry: Int, val of: Int) : PlaybackState
    public data class Failed(val channel: Channel, val reason: FailReason) : PlaybackState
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

    public val channel: Channel?
        get() = when (val s = _state.value) {
            PlaybackState.Idle -> null
            is PlaybackState.Opening -> s.channel
            is PlaybackState.Playing -> s.channel
            is PlaybackState.Retrying -> s.channel
            is PlaybackState.Failed -> s.channel
        }

    public fun play(channel: Channel) {
        job?.cancel()
        retries = 0
        _state.value = PlaybackState.Opening(channel)
        job = scope.launch { open(channel) }
    }

    /** The sink has started showing pictures. */
    public fun onPlaying() {
        val channel = channel ?: return
        if (_state.value is PlaybackState.Opening) {
            retries = 0
            _state.value = PlaybackState.Playing(channel)
        }
    }

    /** The sink gave up on the stream. */
    public fun onPlayerError(message: String) {
        val channel = channel ?: return
        if (_state.value is PlaybackState.Failed || _state.value is PlaybackState.Retrying) return
        job?.cancel()
        job = scope.launch { retry(channel, FailReason.Player(message)) }
    }

    public fun stop() {
        job?.cancel()
        job = null
        sink.stop()
        _state.value = PlaybackState.Idle
    }

    private suspend fun open(channel: Channel) {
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

    private suspend fun retry(channel: Channel, reason: FailReason) {
        if (retries >= policy.maxRetries) return fail(channel, reason)
        retries++
        _state.value = PlaybackState.Retrying(channel, retries, policy.maxRetries)
        sink.stop()
        delay(policy.delayBefore(retries))
        open(channel)
    }

    private fun fail(channel: Channel, reason: FailReason) {
        sink.stop()
        _state.value = PlaybackState.Failed(channel, reason)
    }
}
