package io.cobalt.tv.cast

import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastState
import io.cobalt.player.StreamKind

/** What the cast button shows. */
sealed interface CastUi {
    /** No Google Cast here: a TV, or a phone without Google Play services. */
    data object Unavailable : CastUi

    /** Not casting; [nearby] when a cast device has been seen on the network. */
    data class Idle(val nearby: Boolean) : CastUi

    data object Connecting : CastUi

    data class Connected(val device: String) : CastUi

    companion object {
        /** From the Cast framework's [CastState], and the device a session is on. */
        fun of(castState: Int, device: String?): CastUi = when (castState) {
            CastState.CONNECTED -> Connected(device ?: "TV")
            CastState.CONNECTING -> Connecting
            CastState.NOT_CONNECTED -> Idle(nearby = true)
            else -> Idle(nearby = false)
        }
    }
}

/** What a receiver's status means for playback: the cast side of the player's events. */
enum class RemoteEvent {
    PLAYING, ENDED, FAILED;

    companion object {
        /** From [MediaStatus] player state and idle reason; null for states that change nothing. */
        fun of(playerState: Int, idleReason: Int): RemoteEvent? = when (playerState) {
            MediaStatus.PLAYER_STATE_PLAYING -> PLAYING
            MediaStatus.PLAYER_STATE_IDLE -> when (idleReason) {
                MediaStatus.IDLE_REASON_FINISHED -> ENDED
                MediaStatus.IDLE_REASON_ERROR -> FAILED
                else -> null
            }
            else -> null
        }
    }
}

/** How a link is described to a cast receiver. */
object CastFormat {
    /**
     * The content type a receiver needs to pick its player: HLS, DASH and MP4
     * by their look; anything else from an IPTV server is taken as MPEG-TS.
     */
    fun contentType(url: String): String {
        if (StreamKind.of(url) == StreamKind.HLS) return "application/x-mpegURL"
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".mpd") -> "application/dash+xml"
            path.endsWith(".mp4") || path.endsWith(".m4v") -> "video/mp4"
            path.endsWith(".mkv") -> "video/x-matroska"
            path.endsWith(".webm") -> "video/webm"
            path.endsWith(".mp3") -> "audio/mpeg"
            path.endsWith(".aac") -> "audio/aac"
            else -> "video/mp2t"
        }
    }
}

object CastRules {
    /** Why there is no casting while the VPS proxy is on. */
    const val OFF_BY_VPS = "Casting is off while the VPS proxy is on. A Chromecast fetches video directly, which would bypass your VPS."
}
