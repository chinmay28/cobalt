package io.cobalt.stalker

/** A channel category. The portal's "All" genre has id `*`. */
public data class Genre(val id: String, val title: String, val number: Int? = null) {
    public companion object {
        public const val ALL: String = "*"
    }
}

public data class Channel(
    override val id: String,
    val number: Int,
    val name: String,
    /** What `create_link` is asked about; never played as it stands. */
    val cmd: String,
    /** An absolute logo URL, if the portal gave one. */
    val logo: String? = null,
    val genreId: String? = null,
    /** How many days back the portal keeps the channel for catch-up; 0 for none. */
    val catchupDays: Int = 0,
) : Playable {
    override val title: String get() = name
    override val isLive: Boolean get() = true
}

/** One programme in the guide. Times are epoch milliseconds. */
public data class Programme(
    val title: String,
    val startMillis: Long,
    val endMillis: Long,
    val description: String? = null,
    /** The portal's id for it: what catch-up asks for. */
    val id: String? = null,
    /** Whether the portal has kept a recording of it to play back. */
    val archived: Boolean = false,
) {
    /** Whether it can be watched again: recorded, and over or under way, by [nowMillis]. */
    public fun replayable(nowMillis: Long): Boolean = archived && id != null && startMillis < nowMillis

    /** How far through the programme [nowMillis] is, 0 to 1. */
    public fun progress(nowMillis: Long): Float {
        val length = endMillis - startMillis
        if (length <= 0) return 0f
        return ((nowMillis - startMillis).toFloat() / length).coerceIn(0f, 1f)
    }
}

/** A playable link, with the headers the stream server wants. */
public data class Stream(val url: String, val headers: Map<String, String>)

/** Where a portal's API lives. */
public data class ResolvedPortal(val base: String, val endpoint: String)

/** What a successful login tells us. */
public data class AccountInfo(
    /** The endpoint that answered: persist it to skip discovery next time. */
    val endpoint: String,
    val accountId: String?,
    val watchdogTimeoutSeconds: Int,
)

public sealed interface SessionState {
    public data object Idle : SessionState
    public data object Authenticating : SessionState
    public data class Ready(val account: AccountInfo) : SessionState
    public data class Failed(val error: PortalError) : SessionState
}
