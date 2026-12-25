package io.cobalt.stalker

/*
 * Everything a portal offers besides live TV. The Stalker API serves each
 * section the same way: categories, then a paged list (get_ordered_list),
 * then create_link for something to play. Series nest: a series holds
 * seasons, a season episodes, and on some portals an episode holds files.
 * Older portals list a series' episodes as numbers instead, played by asking
 * create_link for that number.
 */

/** Something the player can play: a [Channel] or a [MediaItem]. */
public sealed interface Playable {
    public val id: String
    public val title: String

    /** Live streams have no end: one that ends has dropped. */
    public val isLive: Boolean
}

/** A part of the portal, with the `type` its API calls use. */
public enum class MediaSection(
    public val type: String,
    public val title: String,
    /** Whether the section has categories to choose from. */
    public val hasCategories: Boolean,
    /** Whether what it plays is a live stream, as radio is. */
    public val live: Boolean = false,
) {
    VOD("vod", "Video club", hasCategories = true),
    SERIES("series", "Series", hasCategories = true),
    RADIO("radio", "Radio", hasCategories = false, live = true),
    KARAOKE("karaoke", "Karaoke", hasCategories = false),
    AUDIO_CLUB("audioclub", "Audio club", hasCategories = true),
}

public data class MediaCategory(val id: String, val title: String) {
    public companion object {
        public const val ALL: String = "*"
    }
}

/**
 * One list a portal can be asked for: a section's category, or the seasons of
 * a series, the episodes of a season, the files of an episode, the tracks of
 * an album.
 */
public data class MediaQuery(
    val section: MediaSection,
    val categoryId: String = MediaCategory.ALL,
    val search: String? = null,
    val movieId: String? = null,
    val seasonId: String? = null,
    val episodeId: String? = null,
    val albumId: String? = null,
    /**
     * The portal's own number for the episode [episodeId] is, where it listed
     * one: what `create_link` is asked for along with one of the episode's files.
     */
    val episodeNumber: Int? = null,
)

public enum class MediaKind {
    /** Plays as it is: a film, a station, a track, an episode file. */
    PLAYABLE,

    /** Opens into seasons, or into numbered [MediaItem.episodes]. */
    SERIES,
    SEASON,

    /** Plays if it has a cmd; otherwise opens into its files. */
    EPISODE,

    /** Opens into what it holds, as an album holds tracks. */
    FOLDER,
}

public data class MediaItem(
    val section: MediaSection,
    override val id: String,
    val name: String,
    /** What `create_link` is asked about. */
    val cmd: String?,
    val kind: MediaKind,
    /** The list this came from, for working out what it opens into. */
    val parent: MediaQuery,
    val description: String? = null,
    val year: String? = null,
    /** An absolute poster or cover URL. */
    val poster: String? = null,
    val rating: String? = null,
    /** Running time as the portal gives it, e.g. "112 min". */
    val duration: String? = null,
    val genres: String? = null,
    val people: String? = null,
    /** An older portal's numbered episodes of a series, each asked for through this item's [cmd]. */
    val episodes: List<Int> = emptyList(),
    /** The episode number to ask `create_link` for: on such a series, and for a file of an episode the portal numbered. */
    val episode: Int? = null,
    /** The portal's own number for an episode that opens into its files: the files are asked for by it, as [episode] says. */
    val number: Int? = null,
) : Playable {
    override val title: String get() = name
    override val isLive: Boolean get() = section.live

    /** True when OK plays this rather than opening it. */
    val playable: Boolean
        get() = when (kind) {
            MediaKind.PLAYABLE -> !cmd.isNullOrBlank()
            MediaKind.EPISODE -> !cmd.isNullOrBlank()
            else -> false
        }

    /**
     * The list this opens into, or null if it plays or holds numbered
     * episodes. Null too for one of [episodeItems] with nothing to play it
     * through: its id is made up here, and is not the portal's to look up.
     *
     * The list is asked for by what holds it and never by [MediaQuery.search]:
     * a title found by searching holds what it holds, and a portal sent both
     * may answer the search again, or look for the words among the seasons.
     */
    public fun children(): MediaQuery? {
        if (playable || episodes.isNotEmpty()) return null
        // One of episodeItems() whose title gave no cmd: nothing to play, and nothing to open.
        if (kind == MediaKind.EPISODE && episode != null) return null
        val within = parent.copy(search = null)
        return when (kind) {
            MediaKind.SERIES -> within.copy(movieId = id, seasonId = null, episodeId = null, episodeNumber = null)
            MediaKind.SEASON -> within.copy(seasonId = id, episodeId = null, episodeNumber = null)
            MediaKind.EPISODE -> within.copy(episodeId = id, episodeNumber = number)
            MediaKind.FOLDER -> within.copy(albumId = id)
            MediaKind.PLAYABLE -> null
        }
    }

    /**
     * An older portal's numbered episodes, as items to play. Each is asked
     * for with this item's [cmd] and its own number, so they play only if
     * this item has a cmd; [Parse] keeps no numbers for one that has none.
     */
    public fun episodeItems(): List<MediaItem> = episodes.map { n ->
        copy(
            id = "$id:$n",
            name = "Episode $n",
            kind = MediaKind.EPISODE,
            episodes = emptyList(),
            episode = n,
        )
    }
}

public data class MediaPage(val items: List<MediaItem>, val total: Int?, val pageSize: Int?)

public interface MediaLibrary {
    /** A section's categories. Empty for sections that have none. */
    public suspend fun categories(section: MediaSection): Result<List<MediaCategory>>

    /** One page (from 1) of [query]. */
    public suspend fun items(query: MediaQuery, page: Int): Result<MediaPage>

    /** A fresh link for [item], which must be [MediaItem.playable]. */
    public suspend fun mediaStream(item: MediaItem): Result<Stream>

    /** The account as the portal describes it: name and value, in its order. */
    public suspend fun accountInfo(): Result<List<Pair<String, String>>>
}
