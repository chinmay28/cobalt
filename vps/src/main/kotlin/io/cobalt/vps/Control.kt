package io.cobalt.vps

import io.cobalt.stalker.PortalUrl
import kotlinx.serialization.Serializable
import java.io.IOException

// The clients that go by one VPS: which of them is the primary, the policies
// the primary writes and which client is under which, and what each watched.
// The Cobalt on the VPS keeps all of it (server/internal/control and
// server/internal/audit); this is a client's side, by the same rules.

/** A category a policy lets through, with its name as it was when chosen. */
@Serializable
public data class PolicyCategory(val id: String, val title: String = "")

/** Narrows one section of one portal to the categories it names; none lists nothing. */
@Serializable
public data class PolicyRule(
    /** The portal's key: [Control.portalKey]. */
    val portal: String,
    /** What the client that wrote the rule calls the portal. */
    val portalName: String = "",
    /** [Control.LIVE], or a section of the library as the portal names it ("vod", "series"). */
    val section: String,
    val categories: List<PolicyCategory> = emptyList(),
)

/**
 * A set of rules with a name, to be given to clients.
 *
 * A section of a portal that it has a rule for lists the rule's categories
 * and searches within them, and nothing else of it; one it has no rule for
 * is as the portal has it. It says nothing of what may be played.
 */
@Serializable
public data class Policy(val id: String = "", val name: String, val rules: List<PolicyRule> = emptyList()) {
    /** What is left of [section] at the portal with key [portal]. */
    public fun scope(portal: String, section: String): Scope =
        rules.firstOrNull { it.portal == portal && it.section == section }?.let { rule -> Scope(true, rule.categories.map { it.id }.distinct()) } ?: Scope.OPEN

    /** The rule for [section] of [portal], or null. */
    public fun rule(portal: String, section: String): PolicyRule? = rules.firstOrNull { it.portal == portal && it.section == section }

    /**
     * This policy with [section] of [portal] narrowed to [categories], or as
     * the portal has it for null. Nothing else of it changes.
     */
    public fun with(portal: String, portalName: String, section: String, categories: List<PolicyCategory>?): Policy {
        val at = rules.indexOfFirst { it.portal == portal && it.section == section }
        val rest = rules.filterNot { it.portal == portal && it.section == section }
        if (categories == null) return copy(rules = rest)
        val rule = PolicyRule(portal, portalName, section, categories)
        return copy(rules = rest.toMutableList().apply { add(if (at < 0) size else at, rule) })
    }
}

/** What a policy leaves of one section of one portal. */
public class Scope(
    /** There is a rule: only what [has] is listed. */
    public val narrowed: Boolean,
    /** The categories of a narrowed section, in the rule's order. */
    public val ids: List<String>,
) {
    private val set = ids.toHashSet()

    /** Whether the category with this id is listed. The one that holds everything is not one of a narrowed section's. */
    public fun has(id: String?): Boolean = !narrowed || id in set

    override fun equals(other: Any?): Boolean = other is Scope && other.narrowed == narrowed && other.ids == ids
    override fun hashCode(): Int = ids.hashCode() * 31 + narrowed.hashCode()

    public companion object {
        /** A section with no rule. */
        public val OPEN: Scope = Scope(false, emptyList())
    }
}

/** A client as others see it. Times are as the VPS writes them (RFC 3339); empty for never. */
@Serializable
public data class ClientView(
    val id: String = "",
    val name: String = "",
    /** The id of the policy it is under; empty for none. */
    val policy: String = "",
    /** The primary lets it reach the portals with the proxy off. */
    val direct: Boolean = false,
    val since: String = "",
    val seen: String = "",
    /** Last accessed: when it last played something by the VPS. What the primary's week is counted from. */
    val accessed: String = "",
    val primary: Boolean = false,
)

/** The primary, by name, and until when its part is held. */
@Serializable
public data class PrimaryView(val id: String = "", val name: String = "", val since: String = "", val accessed: String = "", val heldUntil: String = "")

/** How things stand for one client. */
@Serializable
public data class Standing(
    val client: ClientView = ClientView(),
    /** Null when nobody is. */
    val primary: PrimaryView? = null,
    val isPrimary: Boolean = false,
    /** Whether this client has the primary's rights: it is the primary, or nobody is, and then every client has them. */
    val inCharge: Boolean = false,
    /** The part is this client's for the asking. */
    val canClaim: Boolean = false,
    /** This client may switch the proxy off: it is the primary, or the primary has said it may. */
    val direct: Boolean = false,
    /** The policy this client is under; null for none. */
    val policy: Policy? = null,
)

/** One thing a client played. */
@Serializable
public data class Played(
    /** "channel", "catchup", "film", "episode", or another section's name. */
    val kind: String,
    val title: String,
    /** What it belongs to: the series and season, or a programme's channel. */
    val under: String = "",
    /** The name of the category it was in, where that is known. */
    val category: String = "",
    /** The portal as the client calls it, and its key. */
    val portal: String = "",
    val portalKey: String = "",
    /** When, as RFC 3339. */
    val at: String = "",
    val seq: Long = 0,
    val client: String = "",
    val clientName: String = "",
)

/** A page of what was watched, newest first; [next] is what to ask the page after by, 0 for none. */
@Serializable
public data class WatchedPage(val entries: List<Played> = emptyList(), val next: Long = 0)

/** What the VPS's Cobalt refused, by its code ("PRIMARY_HELD", "NOT_PRIMARY"), or "UNREACHABLE" when it could not be asked. */
public class ControlException(public val code: String, message: String = code) : IOException(message)

/** The VPS's Cobalt, asked as this client. Every call waits on the network, and throws [ControlException]. */
public interface ControlLink {
    public suspend fun standing(): Standing

    /** Takes the primary's part; PRIMARY_HELD while another holds it. */
    public suspend fun claim(): Standing
    public suspend fun resign(): Standing

    // For the primary alone, or for every client while nobody is; NOT_PRIMARY for anyone else.
    public suspend fun clients(): List<ClientView>

    /** Puts a client under [policy] (an id; "" for none) and/or says whether it may go [direct]. */
    public suspend fun setClient(id: String, policy: String? = null, direct: Boolean? = null)
    public suspend fun removeClient(id: String)
    public suspend fun policies(): List<Policy>

    /** Keeps a policy, new when it has no id, and returns it as kept. */
    public suspend fun savePolicy(policy: Policy): Policy
    public suspend fun deletePolicy(id: String)
    public suspend fun watched(client: String = "", before: Long = 0, limit: Int = 50): WatchedPage
}

public object Control {
    /** The section a rule names for live TV. */
    public const val LIVE: String = "live"

    /** How long after the primary last accessed something nobody else can take its part. */
    public const val HELD_FOR_MILLIS: Long = 7 * 24 * 3600 * 1000L

    /**
     * What a rule knows a portal by: its address without the scheme, in
     * lower case, the same however it was typed and whichever MAC is used
     * there. Empty for what is no address.
     */
    public fun portalKey(address: String): String = PortalUrl.normalize(address)?.substringAfter("://")?.lowercase().orEmpty()

    /**
     * Whether [claimant] may be the primary at [now]: when nobody is, when it
     * already is, and when the one who is has accessed nothing for a week.
     * [accessed] is when the primary last played something by the VPS; 0 for
     * never, and then the part is anyone's. Taking the part is not accessing.
     */
    public fun canClaim(primary: String?, accessed: Long, claimant: String, now: Long): Boolean =
        primary == null || primary == claimant || accessed == 0L || now - accessed > HELD_FOR_MILLIS

    /** [millis] as the VPS writes a time: "2026-03-01T20:15:00Z". */
    public fun stamp(millis: Long): String {
        val days = Math.floorDiv(millis, DAY)
        val inDay = Math.floorMod(millis, DAY) / 1000
        // Days to a date, by Howard Hinnant's civil_from_days.
        val z = days + 719468
        val era = Math.floorDiv(z, 146097L)
        val doe = z - era * 146097
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val day = doy - (153 * mp + 2) / 5 + 1
        val month = if (mp < 10) mp + 3 else mp - 9
        val year = yoe + era * 400 + if (month <= 2) 1 else 0
        return "%04d-%02d-%02dT%02d:%02d:%02dZ".format(year, month, day, inDay / 3600, inDay / 60 % 60, inDay % 60)
    }

    /** The moment a time from the VPS names, in milliseconds; 0 for none, and for what is no time. */
    public fun millis(stamp: String): Long {
        val m = STAMP.matchEntire(stamp) ?: return 0
        val (year, month, day, hour, minute, second) = m.destructured
        val y = year.toLong() - if (month.toInt() <= 2) 1 else 0
        val era = Math.floorDiv(y, 400L)
        val yoe = y - era * 400
        val doy = (153 * (month.toInt() + (if (month.toInt() > 2) -3 else 9)) + 2) / 5 + day.toInt() - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        val days = era * 146097 + doe - 719468
        if (year.toInt() <= 1) return 0 // Go's zero time.
        val fraction = m.groupValues[7].padEnd(3, '0').take(3).ifEmpty { "0" }.toLong()
        val zone = m.groupValues[8]
        val offset = if (zone == "Z" || zone == "z") 0 else (zone.substring(1, 3).toLong() * 60 + zone.substring(4, 6).toLong()) * (if (zone[0] == '-') -1 else 1)
        return days * DAY + (hour.toLong() * 3600 + minute.toLong() * 60 + second.toLong()) * 1000 + fraction - offset * 60_000
    }

    private const val DAY = 86_400_000L
    private val STAMP = Regex("""(\d{4})-(\d\d)-(\d\d)[Tt](\d\d):(\d\d):(\d\d)(?:\.(\d+))?([Zz]|[+-]\d\d:\d\d)""")
}

/** How this client stands, as far as is known here. */
public data class ControlState(
    /** As the VPS last gave it; null if it never has. */
    val standing: Standing? = null,
    /** The Cobalt on the VPS is too old for any of this: setting it up again upgrades it. */
    val unsupported: Boolean = false,
    /** The proxy may be switched off here. */
    val mayLeave: Boolean = true,
    /** Why the VPS could not be asked last time; null when it was. */
    val failure: String? = null,
)

/** Where what was played and is not yet told to the VPS is kept, as text. */
public interface PlayedStore {
    public fun read(): String?
    public fun write(text: String?)
}
