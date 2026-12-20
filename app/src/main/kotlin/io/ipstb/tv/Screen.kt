package io.ipstb.tv

import io.ipstb.profiles.Profile
import io.ipstb.stalker.PortalError

/**
 * Where the user is. One screen at a time; Back moves along these:
 *
 *     Profiles ──► Browse (genres + channels) ──► Player
 *        ▲  ▲          │
 *        │  └ Settings ┘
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
    data class Diagnostics(val returnTo: Screen) : Screen
}
