package io.cobalt.player

import io.cobalt.stalker.Playable
import io.cobalt.stalker.Stream

/**
 * A screen elsewhere that fetches and plays a link itself: a Chromecast, in
 * the app. While one is attached ([PlayerController.castTo]) every link the
 * supervisor opens goes to it instead of the local player, so zapping, fresh
 * links and retries work as they do here.
 *
 * It reports back through [Listener], on the main thread.
 */
public interface RemoteSink {
    /** The device's name, to show: "Living room TV". */
    public val name: String

    /** Plays [stream] (what [item] is), from [startMillis] if it is not live. */
    public fun load(stream: Stream, item: Playable, startMillis: Long, listener: Listener)

    public fun stop()

    public val isPaused: Boolean

    public fun togglePause()

    /** Where playback is and how long it is, in milliseconds (0 if unknown). */
    public fun position(): Pair<Long, Long>

    public fun seekTo(millis: Long)

    public interface Listener {
        public fun onPlaying()
        public fun onEnded()
        public fun onError(message: String)
    }
}
