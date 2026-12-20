package io.cobalt.tv

import io.cobalt.profiles.Profile
import io.cobalt.stalker.PortalError

/**
 * Where the user is. One screen at a time; Back moves along these:
 *
 *     Profiles ──► Browse (genres + channels) ──► Player
 *        ▲  ▲          │
 *        │  └ Settings ┘
 *        │  │          └──► Library (a media section) ──► MediaPlayer
 *        └── Editor, Connecting, LoginFailed
 *
 * Diagnostics opens over any of them and Back returns there.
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

    /** A film, episode, station or track, full screen. Back returns to [returnTo]. */
    data class MediaPlayer(val returnTo: Library) : Screen
    data class Diagnostics(val returnTo: Screen) : Screen
}
