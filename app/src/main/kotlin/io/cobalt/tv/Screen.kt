package io.cobalt.tv

import io.cobalt.profiles.Profile
import io.cobalt.stalker.PortalError

/**
 * Where the user is. One screen at a time; Back moves along these:
 *
 *     Profiles ──► Browse (genres + channels) ──► Player
 *        ▲  ▲          │
 *        │  └ Settings ┘
 *        │  │          ├──► Library (a media section) ──► MediaPlayer
 *        │  │          ├──► Guide (a channel's days) ──► MediaPlayer (catch-up)
 *        │  │          └──► Search ──► MediaPlayer, Library, Player
 *        └── Editor, Connecting, LoginFailed
 *
 * Diagnostics, Vps (going by a VPS), Control (its clients) and Transfers (what is being saved to
 * SAND) open over any of them and Back returns there.
 */
sealed interface Screen {
    data object Profiles : Screen
    data class Editor(val profileId: String?) : Screen
    data class Connecting(val profile: Profile) : Screen
    data class LoginFailed(val profile: Profile, val error: PortalError) : Screen
    data object Browse : Screen
    data object Player : Screen
    data class Settings(val returnTo: Screen) : Screen

    /** A media section: Video club, Series, Radio, Karaoke or Audio club. */
    data class Library(val section: io.cobalt.stalker.MediaSection) : Screen

    /** A film, episode, station, track or catch-up programme, full screen. Back returns to [returnTo]. */
    data class MediaPlayer(val returnTo: Screen) : Screen

    /** The full guide, a channel at a time, with catch-up. */
    data object Guide : Screen

    /** Channels, films and series, by name. */
    data object Search : Screen
    data class Diagnostics(val returnTo: Screen) : Screen

    /** What is being saved to SAND, and what has been. Opens over any screen; Back returns there. */
    data class Transfers(val returnTo: Screen) : Screen

    /** Going by a VPS: setting it up, and how it stands. Opens over any screen; Back returns there. */
    data class Vps(val returnTo: Screen) : Screen

    /** The clients that go by the VPS: the primary, policies, and what was watched. Opens over any screen; Back returns there. */
    data class Control(val returnTo: Screen) : Screen

    /** Video over the whole screen: a phone turns sideways and hides its bars for it. */
    val isFullScreen: Boolean get() = this == Player || this is MediaPlayer

    /** Where the floating cast button shows: wherever there is something to play. */
    val offersCast: Boolean
        get() = isFullScreen || this == Browse || this is Library || this == Guide || this == Search
}
