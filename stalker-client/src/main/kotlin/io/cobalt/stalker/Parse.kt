package io.cobalt.stalker

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Payloads into models. Each function is pure and tested against fixtures. */
internal object Parse {

    data class Handshake(val token: String, val random: String?)

    fun handshake(js: JsonElement): Handshake {
        val o = js.obj() ?: fail(PortalError.Malformed("handshake: no object"))
        val token = o.text("token") ?: fail(PortalError.Malformed("handshake: no token"))
        return Handshake(token, o.text("random"))
    }

    /**
     * The box's profile. A non-zero status means the portal turned the box
     * away; why is in a message whose wording is each portal's own.
     */
    fun profile(js: JsonElement, endpoint: String): AccountInfo {
        val o = js.obj() ?: fail(PortalError.MacNotRegistered)
        val status = o.int("status") ?: 0
        if (status != 0) {
            val msg = o.text("msg")
            val message = listOfNotNull(o.text("block_msg"), msg, o.text("status_msg"))
                .joinToString(" ").lowercase()
            fail(
                when {
                    "expir" in message -> PortalError.AccountExpired
                    DEVICE_MISMATCH.containsMatchIn(message) ->
                        PortalError.DeviceMismatch(msg ?: o.text("status_msg") ?: "device mismatch")
                    else -> PortalError.MacNotRegistered
                },
            )
        }
        val timeout = o.int("watchdog_timeout")?.takeIf { it > 0 } ?: DEFAULT_WATCHDOG_SECONDS
        return AccountInfo(endpoint = endpoint, accountId = o.text("id"), watchdogTimeoutSeconds = timeout)
    }

    fun genres(js: JsonElement): List<Genre> {
        val items = js.arr() ?: fail(PortalError.Malformed("genres: no list"))
        return items.mapNotNull { item ->
            val o = item.obj() ?: return@mapNotNull null
            val id = o.text("id") ?: return@mapNotNull null
            Genre(id = id, title = o.text("title") ?: id, number = o.int("number"))
        }
    }

    data class Page(val channels: List<Channel>, val total: Int?, val pageSize: Int?)

    /** `get_all_channels` and each page of `get_ordered_list`: `{data: [...]}`. */
    fun channelPage(js: JsonElement): Page {
        val o = js.obj() ?: fail(PortalError.Malformed("channels: no object"))
        val data = o["data"].arr() ?: fail(PortalError.Malformed("channels: no data"))
        return Page(
            channels = data.mapNotNull { it.obj()?.let(::channel) },
            total = o.int("total_items"),
            pageSize = o.int("max_page_items"),
        )
    }

    fun channel(o: JsonObject): Channel? {
        val id = o.text("id") ?: return null
        val cmd = o.text("cmd") ?: return null
        return Channel(
            id = id,
            number = o.int("number") ?: 0,
            name = o.text("name") ?: id,
            cmd = cmd,
            logo = o.text("logo")?.takeIf { it.startsWith("http://") || it.startsWith("https://") },
            genreId = o.text("tv_genre_id"),
            catchupDays = catchupDays(o),
        )
    }

    /**
     * `tv_archive` says a channel is kept, `tv_archive_duration` for how many
     * hours. A kept channel with no duration is taken as kept for
     * [DEFAULT_CATCHUP_DAYS], the portal's own default.
     */
    private fun catchupDays(o: JsonObject): Int {
        if (!o.flag("tv_archive")) return 0
        val hours = o.int("tv_archive_duration")?.takeIf { it > 0 } ?: return DEFAULT_CATCHUP_DAYS
        return (hours + 23) / 24
    }

    const val DEFAULT_CATCHUP_DAYS: Int = 7

    /** `get_categories` (VOD, series, audio club) and `get_genres`: `[{id, title}]`. */
    fun mediaCategories(js: JsonElement): List<MediaCategory> {
        val items = js.arr() ?: fail(PortalError.Malformed("categories: no list"))
        return items.mapNotNull { item ->
            val o = item.obj() ?: return@mapNotNull null
            val id = o.text("id") ?: return@mapNotNull null
            MediaCategory(id = id, title = o.text("title") ?: o.text("name") ?: id)
        }
    }

    /** A page of a media list: `{data: [...]}`, each entry read for what it is. */
    fun mediaPage(js: JsonElement, query: MediaQuery, base: String, page: Int = 1): MediaPage {
        fun read(list: List<JsonElement>): List<Pair<MediaItem, Int?>> =
            list.mapNotNull { it.obj() }.mapNotNull { o -> mediaItem(o, query, base)?.let { numberEpisodeFiles(it, episodeNumber(o)) to episodeNumber(o) } }
        // Most send {data: [...]}; a few send the list bare.
        js.arr()?.let { list ->
            return MediaPage(numberSharedEpisodes(read(list), firstPlace = 1), total = list.size, pageSize = null)
        }
        val o = js.obj() ?: fail(PortalError.Malformed("${query.section.type}: no object"))
        val data = o["data"].arr() ?: fail(PortalError.Malformed("${query.section.type}: no data"))
        val pageSize = o.int("max_page_items")
        val read = read(data)
        return MediaPage(
            items = numberSharedEpisodes(read, firstPlace = (page - 1) * (pageSize ?: read.size) + 1),
            total = o.int("total_items"),
            pageSize = pageSize,
        )
    }

    /** The number a portal gives an episode it lists, under whichever name it uses; null if it gives none. */
    private fun episodeNumber(o: JsonObject): Int? =
        listOf("series_number", "episode_number", "episode_num", "episode").firstNotNullOfOrNull { o.int(it) }?.takeIf { it > 0 }

    /**
     * Some portals list an episode's files, each with a cmd of its own, and
     * still play by number: `create_link` asked with a file's cmd alone plays
     * the same episode, whichever file was chosen. So an episode that opens
     * into its files keeps the portal's [number] for it, its list is asked for
     * with that number, and each file of that list is asked for by it.
     */
    internal fun numberEpisodeFiles(item: MediaItem, number: Int?): MediaItem = when {
        item.kind == MediaKind.EPISODE && !item.playable -> item.copy(number = number)
        item.parent.episodeId != null && item.playable && item.episode == null -> item.copy(episode = item.parent.episodeNumber)
        else -> item
    }

    /**
     * Some portals list a season's episodes one by one and give every one of
     * them the same `cmd`, the season's: the cmd cannot say which episode is
     * meant, and `create_link` asked with it alone plays the first, whichever
     * was chosen. Such episodes are told apart by number, as an older portal's
     * numbered episodes are: the one the portal gives ([items]' second), or
     * failing that the episode's place in the list, counted from [firstPlace].
     *
     * Episodes with a cmd of their own, and everything that is not an episode,
     * are returned as they are.
     */
    internal fun numberSharedEpisodes(items: List<Pair<MediaItem, Int?>>, firstPlace: Int): List<MediaItem> {
        val shared = items.map { it.first }
            .filter { it.kind == MediaKind.EPISODE && it.playable && it.episode == null }
            .groupingBy { it.cmd }.eachCount()
            .filterValues { it > 1 }.keys
        if (shared.isEmpty()) return items.map { it.first }
        return items.mapIndexed { index, (item, number) ->
            if (item.kind == MediaKind.EPISODE && item.episode == null && item.cmd in shared) item.copy(episode = number ?: (firstPlace + index)) else item
        }
    }

    /**
     * A film's files (`{data: [...]}` or a bare list): the cmd of the first
     * that is a file ([fileCmd]) and a video, as Infomir's video club picks
     * one (a file with no type is taken as video). Null if none is.
     */
    fun firstVideoFile(js: JsonElement, fileCmd: Regex): String? {
        val data = js.arr() ?: js.obj()?.get("data").arr() ?: return null
        return data.mapNotNull { it.obj() }
            .filter { o -> o.text("type").let { it == null || it.equals("video", ignoreCase = true) } }
            .firstNotNullOfOrNull { o -> o.text("cmd")?.takeIf { fileCmd.containsMatchIn(it) } }
    }

    fun mediaItem(o: JsonObject, query: MediaQuery, base: String): MediaItem? {
        val id = o.text("id") ?: return null
        val cmd = o.text("cmd")
        val numbers = (o["series"].arr() ?: emptyList()).mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() }
        // A numbered episode is asked for through its title's cmd. A title
        // that lists numbers and gives no cmd has nothing to ask through: it
        // is what its flags say, and its episodes are the portal's to list.
        val episodes = if (cmd.isNullOrBlank()) emptyList() else numbers
        val kind = when {
            episodes.isNotEmpty() || o.flag("is_series") -> MediaKind.SERIES
            o.flag("is_season") -> MediaKind.SEASON
            o.flag("is_episode") -> MediaKind.EPISODE
            !cmd.isNullOrBlank() -> MediaKind.PLAYABLE
            numbers.isNotEmpty() -> MediaKind.SERIES
            else -> MediaKind.FOLDER
        }
        val minutes = o.text("time")?.toIntOrNull()?.takeIf { it > 0 }
        return MediaItem(
            section = query.section,
            id = id,
            name = o.text("name") ?: o.text("o_name") ?: o.text("title") ?: id,
            cmd = cmd,
            kind = kind,
            parent = query,
            description = o.text("description") ?: o.text("descr"),
            year = o.text("year")?.takeUnless { it == "0" || it == "N/A" },
            poster = listOf("screenshot_uri", "cover_big", "cover", "logo", "pic").firstNotNullOfOrNull { o.text(it) }
                ?.let { absolute(it, base) },
            rating = (o.text("rating_imdb") ?: o.text("rating_kinopoisk"))?.takeUnless { it == "0" || it == "N/A" },
            duration = minutes?.let { "$it min" } ?: o.text("duration"),
            genres = o.text("genres_str"),
            people = listOfNotNull(o.text("director")?.let { "Director: $it" }, o.text("actors")?.let { "Cast: $it" }, o.text("performer"))
                .joinToString("\n").ifEmpty { null },
            episodes = episodes,
        )
    }

    /** `account_info/get_main_info`: the portal's fields that say something, in its order. */
    fun accountInfo(js: JsonElement): List<Pair<String, String>> {
        val o = js.obj() ?: return emptyList()
        return o.keys.mapNotNull { key ->
            val value = o.text(key) ?: return@mapNotNull null
            if (value == "0000-00-00 00:00:00") return@mapNotNull null
            key.replace('_', ' ').replaceFirstChar { it.uppercase() } to value
        }
    }

    /** A URL the portal gave relative to itself, made absolute. Null if it is neither. */
    fun absolute(url: String, base: String): String? = when {
        url.startsWith("http://") || url.startsWith("https://") -> url
        url.startsWith("/") -> base.substringBefore("://") + "://" + base.substringAfter("://").substringBefore('/') + url
        else -> null
    }

    fun shortEpg(js: JsonElement): List<Programme> {
        val items = js.arr() ?: return emptyList()
        return programmes(items)
    }

    /** One guide entry; null when it lacks a title or times. */
    fun programme(o: JsonObject): Programme? {
        val start = o.long("start_timestamp") ?: return null
        val stop = o.long("stop_timestamp") ?: return null
        if (stop <= start) return null
        return Programme(
            title = o.text("name") ?: return null,
            startMillis = start * 1000,
            endMillis = stop * 1000,
            description = o.text("descr")?.takeIf { it.isNotBlank() },
            id = o.text("id"),
            archived = o.flag("mark_archive"),
        )
    }

    private fun programmes(items: List<JsonElement>): List<Programme> =
        items.mapNotNull { it.obj()?.let(::programme) }.sortedBy { it.startMillis }

    /** `itv/get_epg_info`: `{data: {channelId: [programme]}}`. */
    fun epgInfo(js: JsonElement): Map<String, List<Programme>> {
        val o = js.obj() ?: fail(PortalError.Malformed("epg info: no object"))
        // A portal with no guide at all answers an empty list, not an object.
        val data = o["data"].obj() ?: if (o["data"].arr()?.isEmpty() == true) return emptyMap() else fail(PortalError.Malformed("epg info: no data"))
        return data.mapNotNull { (channelId, list) ->
            val items = list.arr() ?: return@mapNotNull null
            channelId to programmes(items)
        }.filter { it.second.isNotEmpty() }.toMap()
    }

    /** A page of `epg/get_simple_data_table`. */
    data class ProgrammePage(val programmes: List<Programme>, val total: Int?, val pageSize: Int?)

    fun programmePage(js: JsonElement): ProgrammePage {
        val o = js.obj() ?: fail(PortalError.Malformed("programmes: no object"))
        val data = o["data"].arr() ?: fail(PortalError.Malformed("programmes: no data"))
        return ProgrammePage(programmes(data), o.int("total_items"), o.int("max_page_items"))
    }

    /** `itv/get_fav_ids`: a list of ids, numbers or strings; or `{data: [...]}`. */
    fun favouriteIds(js: JsonElement): List<String> {
        val list = js.arr() ?: js.obj()?.get("data").arr() ?: return emptyList()
        return list.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim()?.takeIf { id -> id.isNotEmpty() && id != "null" } }
            .distinct()
    }

    /** `create_link`: the playable URL, or why there is none. */
    fun link(js: JsonElement): String {
        val o = js.obj() ?: fail(PortalError.Malformed("create_link: no object"))
        o.text("error")?.let { error ->
            val e = error.lowercase()
            fail(
                if ("limit" in e || "max" in e || "connections" in e) PortalError.TooManyConnections
                else PortalError.NoStream(error),
            )
        }
        val cmd = o.text("cmd") ?: fail(PortalError.Malformed("create_link: no cmd"))
        return playableUrl(cmd) ?: fail(PortalError.Malformed("create_link: no URL in cmd"))
    }

    private val PLAYER_PREFIX = Regex("^(ffmpeg|ffrt\\d*|auto)\\s+", RegexOption.IGNORE_CASE)
    private val HAS_SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://\\S+")

    /**
     * A `cmd` with the player prefix a MAG uses to pick its player
     * (`ffmpeg `, `auto `, `ffrt2 `) taken off. Null if what is left is no URL.
     */
    fun playableUrl(cmd: String): String? {
        val url = cmd.trim().replaceFirst(PLAYER_PREFIX, "").trim()
        return url.takeIf { HAS_SCHEME.matches(it) }
    }

    const val DEFAULT_WATCHDOG_SECONDS = 60

    /** How portals word "this MAC belongs to another box": a device id, serial or signature that does not match. */
    private val DEVICE_MISMATCH = Regex("(device|serial|signature|\\bsn\\b)[^.]*(mismatch|conflict|not match|invalid)|device conflict")
}
