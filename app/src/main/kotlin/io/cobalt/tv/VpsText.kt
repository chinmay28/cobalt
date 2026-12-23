package io.cobalt.tv

import io.cobalt.vps.Problem
import io.cobalt.vps.Setup
import io.cobalt.vps.TunnelState
import io.cobalt.vps.VpsStatus
import io.cobalt.vps.Ways

/** What the VPS screen is for just now. */
enum class VpsStage {
    /** Ask which machine. */
    AIM,

    /** Show the key to add. */
    KEY,
    RUNNING,

    /** Is this your machine? */
    ASKING,
    FAILED,

    /** Everything goes by the VPS. */
    ON,

    /** It is set up, and switched off. */
    OFF,
    ;

    companion object {
        /**
         * The stage [status] puts it at; or [want], what the person asked for
         * instead, which gives way to a setup that is under way.
         */
        fun of(status: VpsStatus, want: VpsStage? = null): VpsStage = when (status.setup?.phase) {
            Setup.Phase.RUNNING -> RUNNING
            Setup.Phase.ASKING -> ASKING
            else -> want ?: when {
                status.setup?.phase == Setup.Phase.FAILED -> FAILED
                status.on -> ON
                status.ready -> OFF
                status.publicKey.isNotEmpty() -> KEY
                else -> AIM
            }
        }
    }
}

/** Which way things went, in words. [good] only when it can be said that nothing went straight out. */
data class Verdict(val title: String, val body: String, val good: Boolean, val bad: Boolean)

object VpsText {

    /** How the proxy stands, in a line, for the settings; empty before there is any. */
    fun summary(status: VpsStatus): String = when (VpsStage.of(status)) {
        VpsStage.RUNNING, VpsStage.ASKING -> "Setting up… ${status.setup?.percent}%"
        VpsStage.FAILED -> if (status.on) "On. The last setup did not finish." else "Setup did not finish."
        VpsStage.ON -> when {
            status.lost -> "On, but how to reach the VPS can no longer be read. Nothing plays until it is set up again."
            status.tunnel?.up == true -> "On. Everything for your portals goes by ${status.target.host}."
            else -> "On, but the tunnel is down. Nothing plays until it is back; nothing goes round it."
        }
        VpsStage.OFF -> "Set up, and switched off. Your portals are reached straight from here."
        else -> ""
    }

    /** The command that adds [key] to authorized_keys, to paste into the VPS's shell. */
    fun addCommand(key: String): String =
        "mkdir -p ~/.ssh && chmod 700 ~/.ssh && echo '$key' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys"

    fun verdict(ways: Ways, tunnel: TunnelState?): Verdict {
        fun n(count: Int) = if (count == 1) "1 connection" else "$count connections"
        val up = tunnel?.up == true
        // A portal on one's own network is reached there, VPS or no: said, so that nothing is unaccounted for.
        val home = if (ways.home > 0) " On your own network: ${ways.home}." else ""
        return when {
            !ways.viaVps -> Verdict("Straight from here", "${n(ways.direct)} made straight to your portals and their servers. No VPS is in use.", good = false, bad = false)
            ways.direct > 0 -> Verdict("Some connections went straight out", "${n(ways.direct)} did not go by the VPS. This should not happen.", good = false, bad = true)
            up -> Verdict("Everything goes by the VPS", "By the VPS: ${ways.vps}. Straight from here: 0.$home", good = true, bad = false)
            else -> Verdict(
                "The tunnel is down",
                "By the VPS: ${ways.vps}. Straight from here: 0.$home Nothing plays until the tunnel is back; it is being tried again.",
                good = false, bad = true,
            )
        }
    }

    /** Why setting up stopped, and what to do about it. [detail] is the machine's own words. */
    fun problem(problem: Problem, detail: String = ""): Message {
        val said = "It said: ${detail.take(300).ifBlank { "nothing" }}"
        return when (problem) {
            Problem.UNREACHABLE -> Message(
                "Can't reach the VPS",
                "Nothing answered SSH at that address and port. Check both, that the VPS is on, and that its firewall lets SSH in.",
            )
            Problem.KEY_REFUSED -> Message(
                "The VPS doesn't know the key",
                "Add the public key to ~/.ssh/authorized_keys of the user you gave, then try again. After a setup that worked the key " +
                    "is taken out again, so to upgrade it has to be added once more.",
            )
            Problem.HOST_CHANGED -> Message(
                "This is not the same VPS",
                "The machine at that address shows another key than the one you agreed to. If you reinstalled the VPS, forget it here and " +
                    "set it up again. If you did not, something may be pretending to be it.",
            )
            Problem.NOTHING_IN_COMMON -> Message(
                "This device is too old for that VPS",
                "The VPS shows only a kind of key that came to Android with version 13. Run “sudo ssh-keygen -A” on it, see that " +
                    "/etc/ssh/sshd_config lists ssh_host_ecdsa_key if it lists any HostKey, restart ssh, and try again.",
            )
            Problem.NO_ROOT -> Message(
                "That user can't install anything",
                "Setting up needs root, or a user who can use sudo without a password. Use root, or allow that user.",
            )
            Problem.NO_SYSTEMD -> Message("This VPS has no systemd", "Cobalt TV runs there as a systemd service. Use a VPS with Debian or Ubuntu.")
            Problem.NO_CURL -> Message(
                "Something is missing on the VPS",
                "It has no apt, and curl or tar is not installed. Use a VPS with Debian or Ubuntu, or install them by hand.",
            )
            Problem.NO_FORWARDING -> Message(
                "The VPS won't carry connections",
                "Its SSH server has AllowTcpForwarding switched off. Switch it on in /etc/ssh/sshd_config, restart ssh, and try again.",
            )
            Problem.PROVIDER_BLOCKED -> Message(
                "Your portal doesn't answer this VPS",
                "Your provider may be turning away addresses like this one, as some do for hosting companies. Nothing was installed. " +
                    "Try again with nothing else playing, or try a VPS somewhere else." + if (detail.isBlank()) "" else " (${detail.take(160)})",
            )
            Problem.PORTAL_FAILED -> Message(
                "Your portal isn't answering",
                "It worked neither from the VPS nor from here, so there is nothing to tell the two apart by. Nothing was installed. " +
                    "See that a channel plays first, then stop it and try again." + if (detail.isBlank()) "" else " (${detail.take(160)})",
            )
            Problem.INSTALL_FAILED -> Message("Cobalt TV could not be installed on the VPS", said)
            Problem.SETTINGS_FAILED -> Message("Your settings could not be copied", "Cobalt TV is on the VPS, and did not take them. $said")
            Problem.TUNNEL_FAILED -> Message(
                "The tunnel did not come up",
                "If the VPS lets only some users in (AllowUsers in /etc/ssh/sshd_config), add cobalt-tunnel to them. $said",
            )
            Problem.VERIFY_FAILED -> Message(
                "It could not be seen to work",
                "So it was switched back, and your portal is reached straight from here as before. $said",
            )
            Problem.CANCELLED -> Message(
                "Stopped",
                "Your portal is reached the way it was before. What was already done on the VPS is still there; setting up again carries on from it.",
            )
        }
    }
}
