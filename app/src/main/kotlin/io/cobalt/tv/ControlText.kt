package io.cobalt.tv

import io.cobalt.vps.ClientView
import io.cobalt.vps.Control
import io.cobalt.vps.ControlState
import io.cobalt.vps.Played
import io.cobalt.vps.Policy
import io.cobalt.vps.Standing
import io.cobalt.vps.VpsProxy
import kotlin.math.ceil
import kotlin.math.roundToInt

/** How things stand for this client, in words. */
data class Primacy(val title: String, val body: String, val canClaim: Boolean, val isPrimary: Boolean, val inCharge: Boolean = isPrimary)

/** A row of what was watched: a day's heading, or one thing that was played. */
sealed interface WatchedRow {
    data class Day(val day: String) : WatchedRow
    data class Entry(val entry: Played) : WatchedRow
}

/**
 * The clients that go by one VPS: who is the primary, what a policy leaves
 * of a portal, and what was watched, in words. The same words as the web
 * app's (server/internal/webui/app/js/control.js).
 */
object ControlText {
    private const val DAY = 24 * 3600 * 1000L

    /** How long ago [stamp] was at [now], roughly: "today", "3 days ago"; "never" for none. */
    fun ago(stamp: String, now: Long): String {
        val at = Control.millis(stamp)
        if (at == 0L) return "never"
        val days = Math.floorDiv(now - at, DAY)
        return when {
            days < 1 -> "today"
            days == 1L -> "yesterday"
            days < 60 -> "$days days ago"
            else -> "${(days / 30.0).roundToInt()} months ago"
        }
    }

    /** Who is the primary and whether this client can be. The primary holds its part by what it last accessed, and by nothing else. */
    fun primacy(standing: Standing, now: Long): Primacy {
        val primary = standing.primary
        if (standing.isPrimary) {
            return Primacy(
                "This is the primary client",
                "It writes the policies, says which client is under which, and can read what was watched. Another client can take its " +
                    "place once this one has watched nothing for a week.",
                canClaim = false, isPrimary = true,
            )
        }
        if (primary == null) {
            return Primacy(
                "Nobody is the primary client yet",
                "Until one is, every client can write the policies, say which client is under which, read what was watched, and switch the " +
                    "proxy off. Become the primary to keep that to this client.",
                canClaim = true, isPrimary = false, inCharge = standing.inCharge,
            )
        }
        val name = primary.name.ifEmpty { "Another client" }
        if (standing.canClaim) {
            return Primacy(
                "$name is the primary client",
                if (Control.millis(primary.accessed) == 0L) "It has watched nothing yet, so this client can take its place."
                else "It has watched nothing for over a week (last accessed ${ago(primary.accessed, now)}), so this client can take its place.",
                canClaim = true, isPrimary = false,
            )
        }
        val left = maxOf(1, ceil((Control.millis(primary.heldUntil) - now) / DAY.toDouble()).toInt())
        return Primacy(
            "$name is the primary client",
            "It last accessed something ${ago(primary.accessed, now)}. Its place can be taken only after a week in " +
                "which it watches nothing: ${if (left == 1) "a day" else "$left days"} from now, if it watches nothing more.",
            canClaim = false, isPrimary = false,
        )
    }

    /**
     * What there is to say of one client, for the primary, as names and
     * values; [write] writes a moment out. Last accessed is when it last
     * played something by the VPS, and is what the primary's week is counted
     * from.
     */
    fun metrics(client: ClientView, now: Long, write: (Long) -> String): List<Pair<String, String>> {
        fun at(stamp: String) = Control.millis(stamp).let { if (it == 0L) "Never" else "${write(it)} (${ago(stamp, now)})" }
        val accessed = Control.millis(client.accessed)
        return listOf("Last accessed" to at(client.accessed), "Last seen" to at(client.seen), "First seen" to at(client.since)) +
            if (!client.primary) emptyList() else listOf(
                "Primary" to if (accessed == 0L) "Its place can be taken now: it has watched nothing"
                else "Its place can be taken from ${write(accessed + Control.HELD_FOR_MILLIS)}, if it watches nothing more",
            )
    }

    /** How this client stands, in a line, for the settings; empty when the VPS has not said. */
    fun standingLine(control: ControlState): String {
        val s = control.standing ?: return ""
        val under = s.policy?.let { "Lists and searches are narrowed by “${it.name}”." } ?: "Nothing is narrowed here."
        if (s.isPrimary) return "This is the primary client. $under"
        return (s.primary?.let { "${it.name.ifEmpty { "Another client" }} is the primary client." } ?: "Nobody is the primary client yet, so every client is in charge.") + " " + under
    }

    /** What a policy narrows, in a line: "Live TV to 2 categories · Video club to 1 category". */
    fun narrows(policy: Policy, titles: Map<String, String> = emptyMap()): String {
        if (policy.rules.isEmpty()) return "Narrows nothing yet."
        return policy.rules.joinToString(" · ") { r ->
            val n = r.categories.size
            "${titles[r.section] ?: if (r.section == Control.LIVE) "Live TV" else r.section} to ${if (n == 0) "nothing" else if (n == 1) "1 category" else "$n categories"}"
        }
    }

    private val KINDS = mapOf(
        "channel" to "Channel", "catchup" to "From the archive", "film" to "Film", "episode" to "Episode",
        "radio" to "Radio", "karaoke" to "Karaoke", "audioclub" to "Audio",
    )

    /** What goes under the title of one thing that was watched: "Episode · Harbour Lights · Season 1 · Home". */
    fun played(entry: Played): String =
        listOf(KINDS[entry.kind] ?: entry.kind, entry.under, entry.category, entry.portal).filter { it.isNotEmpty() }.joinToString(" · ")

    /** [entries] with a heading wherever the day changes, by [dayOf] a time. */
    fun byDay(entries: List<Played>, dayOf: (Long) -> String): List<WatchedRow> = buildList {
        var last: String? = null
        for (e in entries) {
            val day = dayOf(Control.millis(e.at))
            if (day != last) add(WatchedRow.Day(day))
            last = day
            add(WatchedRow.Entry(e))
        }
    }

    /** Why the VPS refused, or could not be asked, in a sentence. */
    fun refusal(code: String): String = when (code) {
        "PRIMARY_HELD" -> "Another client is the primary, and has watched something within the week."
        "NOT_PRIMARY" -> "Only the primary client may do that."
        "NO_SUCH_CLIENT" -> "The VPS no longer knows this client."
        "INVALID_POLICY" -> "A policy needs a name."
        "NOT_FOUND" -> "That is no longer there."
        VpsProxy.UNSUPPORTED -> "The Cobalt TV on the VPS is too old for this. Set the VPS up again to upgrade it."
        VpsProxy.UNREACHABLE -> "The VPS cannot be reached just now. This works while the proxy is on and its tunnel is up."
        else -> "The VPS would not do that ($code)."
    }
}
