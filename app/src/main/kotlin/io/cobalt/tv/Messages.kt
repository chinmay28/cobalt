package io.cobalt.tv

import io.cobalt.player.FailReason
import io.cobalt.profiles.FieldError
import io.cobalt.stalker.PortalError

/** A headline and a sentence or two: how every problem is put to the user. */
data class Message(val title: String, val body: String)

/** What each [PortalError] means to someone holding a remote. */
object Messages {

    fun portal(error: PortalError, host: String? = null): Message = when (error) {
        PortalError.PortalNotFound -> Message(
            "No portal at this address",
            "Nothing at ${host ?: "this address"} answered as a Stalker portal. Check the address your " +
                "provider gave you — it usually ends in /c/.",
        )
        PortalError.MacNotRegistered -> Message(
            "This MAC address isn't registered",
            "The portal turned away the box below. Ask your provider to register this exact MAC address, " +
                "or correct it in the portal's settings.",
        )
        PortalError.AccountExpired -> Message(
            "Your subscription has expired",
            "The portal says this account has expired. Renew it with your provider, then try again.",
        )
        is PortalError.DeviceMismatch -> Message(
            "This MAC is registered to another box",
            "The portal knows this MAC but not this box's IDs (it said: \u201c${error.message.take(80)}\u201d). " +
                "Enter the serial number, device IDs and signature it was registered with, from the box or " +
                "app that works. In STBEmu: Settings \u2192 Profiles \u2192 STB Configuration.",
        )
        PortalError.NotOffered -> Message(
            "Nothing here on this portal",
            "The portal took this box but sent nothing back for this.",
        )
        is PortalError.NoStream -> Message(
            "Nothing to play here right now",
            "The portal has no stream for this at the moment (it said \u201c${error.reason.take(40)}\u201d). " +
                "It may be off air or not in your package. Try again in a moment, or pick another.",
        )
        PortalError.TooManyConnections -> Message(
            "Too many screens",
            "This account is already streaming on as many devices as it allows. Stop playback on " +
                "another one and try again.",
        )
        is PortalError.Http -> Message(
            "The portal answered with an error",
            "It replied HTTP ${error.code}. It may be down for a while; try again later.",
        )
        is PortalError.Network -> Message(
            "Can't reach the portal",
            "Check this TV's network connection, then try again.",
        )
        is PortalError.Malformed -> Message(
            "The portal sent something unexpected",
            "Its answer could not be read (${error.detail.take(80)}). It may not be a Stalker portal.",
        )
    }

    /** Why something will not play: a channel if [live], else a film, episode or track. */
    fun playback(reason: FailReason, live: Boolean = true): Message {
        val title = if (live) "This channel won't play" else "This won't play"
        return when (reason) {
            is FailReason.Portal -> portal(reason.error).let {
                if (reason.error is PortalError.TooManyConnections || reason.error is PortalError.NoStream) it else Message(title, it.body)
            }
            is FailReason.Player -> Message(
                title,
                "${reason.message}. " + if (live) "The portal may have it off the air." else "The portal may not have the file.",
            )
        }
    }

    fun field(error: FieldError): String = when (error) {
        FieldError.REQUIRED -> "Required"
        FieldError.INVALID_URL -> "Not a web address — try http://portal.example.com/c/"
        FieldError.INVALID_MAC -> "Twelve hex digits, like 00:1A:79:12:34:56"
        FieldError.TOO_LONG -> "Too long"
    }
}
