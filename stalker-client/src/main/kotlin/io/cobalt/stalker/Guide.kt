package io.cobalt.stalker

import java.time.LocalDate

/**
 * A programme a channel has already shown, played back from the portal's
 * archive. Seekable, unlike the channel itself.
 */
public data class Catchup(val channel: Channel, val programme: Programme) : Playable {
    init {
        require(programme.id != null) { "a programme without an id cannot be played back" }
    }

    override val id: String get() = "catchup:${channel.id}:${programme.id}"
    override val title: String get() = programme.title
    override val isLive: Boolean get() = false
}

/** The full programme guide, beyond now and next. */
public interface Guide {
    /**
     * Every channel's programmes from now to [hours] ahead, by channel id
     * (`itv/get_epg_info`). Channels the portal has no guide for are absent.
     */
    public suspend fun guide(hours: Int): Result<Map<String, List<Programme>>>

    /**
     * One channel's programmes on [date], in the portal's day, ordered by
     * start, each saying whether it can be played back
     * (`epg/get_simple_data_table`, every page).
     */
    public suspend fun day(channelId: String, date: LocalDate): Result<List<Programme>>
}

/** Catch-up: programmes played back from the portal's archive. */
public interface Archive {
    /** A fresh link for [catchup] (`tv_archive/create_link`). */
    public suspend fun catchupStream(catchup: Catchup): Result<Stream>
}

/** The channels the user marked, kept on the portal, so every box of the account shares them. */
public interface Favourites {
    /** The ids of the favourite channels, in the portal's order (`itv/get_fav_ids`). */
    public suspend fun favouriteIds(): Result<List<String>>

    /** Replaces the whole set (`itv/set_fav`): the portal keeps no other kind of edit. */
    public suspend fun setFavourites(ids: List<String>): Result<Unit>
}
