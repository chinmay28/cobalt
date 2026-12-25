package io.cobalt.stalker

import java.time.LocalDate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import java.io.IOException

/**
 * One login to one portal: a [StalkerSession] and the [LiveTv] it opens.
 *
 * Token refresh: when an authenticated call is answered 401/403, "Authorization
 * failed", or with an empty payload, the session logs in again (handshake and
 * profile, at the endpoint it already knows) and retries that call once.
 * Calls that fail together share one refresh: each remembers which login it
 * used, and only the first to reach the lock with a stale one logs in again.
 */
public class StalkerPortal(
    private val config: PortalConfig,
    private val http: HttpClient,
    private val resolver: PortalResolver = DefaultPortalResolver(http),
    private val log: (String) -> Unit = {},
) : StalkerSession, LiveTv, MediaLibrary, Guide, Archive, Favourites {

    private class Login(
        val base: String,
        val endpoint: String,
        val token: String,
        val account: AccountInfo,
        val generation: Int,
    )

    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    override val state: StateFlow<SessionState> = _state.asStateFlow()

    private val loginLock = Mutex()

    @Volatile
    private var login: Login? = null
    private var generation = 0

    override suspend fun open(): Result<AccountInfo> {
        _state.value = SessionState.Authenticating
        val result = try {
            portalResult { loginLock.withLock { logIn(rediscover = false).account } }
        } catch (e: CancellationException) {
            _state.value = SessionState.Idle
            throw e
        }
        _state.value = result.fold(
            onSuccess = { SessionState.Ready(it) },
            onFailure = { SessionState.Failed(result.portalError()!!) },
        )
        return result
    }

    override suspend fun close() {
        loginLock.withLock { login = null }
        _state.value = SessionState.Idle
    }

    override suspend fun keepAlive(): Nothing {
        while (true) {
            val current = login ?: error("keepAlive() needs an open session")
            delay(current.account.watchdogTimeoutSeconds * 1000L)
            val result = portalResult { call(WATCHDOG) }
            result.portalError()?.let { log("watchdog failed: $it") }
        }
    }

    override suspend fun genres(): Result<List<Genre>> = portalResult {
        Parse.genres(call(listOf("type" to "itv", "action" to "get_genres")))
    }

    override suspend fun channels(): Result<List<Channel>> = portalResult {
        val all = try {
            Parse.channelPage(call(listOf("type" to "itv", "action" to "get_all_channels"))).channels
        } catch (e: PortalException) {
            if (e.error is PortalError.Network) throw e
            log("get_all_channels failed (${e.error}); paging instead")
            emptyList()
        }
        all.ifEmpty { pagedChannels() }.sortedBy { it.number }
    }

    override suspend fun streamUrl(channel: Channel): Result<Stream> = portalResult {
        val js = call(
            listOf(
                "type" to "itv",
                "action" to "create_link",
                "cmd" to channel.cmd,
                "series" to "",
                "forced_storage" to "0",
                "disable_ad" to "0",
                "download" to "0",
            ),
        )
        Stream(Parse.link(js), MagRequest.streamHeaders(config.identity))
    }

    override suspend fun shortEpg(channelId: String): Result<List<Programme>> = portalResult {
        Parse.shortEpg(
            call(listOf("type" to "itv", "action" to "get_short_epg", "ch_id" to channelId, "size" to "2")),
        )
    }

    override suspend fun guide(hours: Int): Result<Map<String, List<Programme>>> = portalResult {
        require(hours in 1..24) { "the portal gives 1 to 24 hours of guide at once" }
        Parse.epgInfo(call(listOf("type" to "itv", "action" to "get_epg_info", "period" to hours.toString())))
    }

    override suspend fun day(channelId: String, date: LocalDate): Result<List<Programme>> = portalResult {
        val out = LinkedHashMap<Long, Programme>()
        for (page in 1..MAX_PAGES) {
            val result = Parse.programmePage(
                call(
                    listOf(
                        "type" to "epg",
                        "action" to "get_simple_data_table",
                        "ch_id" to channelId,
                        "date" to date.toString(),
                        "p" to page.toString(),
                    ),
                ),
            )
            val before = out.size
            result.programmes.forEach { out.putIfAbsent(it.startMillis, it) }
            if (result.programmes.isEmpty() || out.size == before) break
            val total = result.total
            if (total != null && out.size >= total) break
            val size = result.pageSize
            if (size != null && result.programmes.size < size) break
        }
        out.values.sortedBy { it.startMillis }
    }

    override suspend fun catchupStream(catchup: Catchup): Result<Stream> = portalResult {
        val js = call(
            listOf(
                "type" to "tv_archive",
                "action" to "create_link",
                "cmd" to "auto /media/${catchup.programme.id}.mpg",
                "series" to "",
                "forced_storage" to "",
                "disable_ad" to "0",
                "download" to "0",
                "force_ch_link_check" to "0",
            ),
        )
        Stream(Parse.link(js), MagRequest.streamHeaders(config.identity))
    }

    override suspend fun favouriteIds(): Result<List<String>> = portalResult {
        Parse.favouriteIds(call(listOf("type" to "itv", "action" to "get_fav_ids")))
    }

    override suspend fun setFavourites(ids: List<String>): Result<Unit> = portalResult {
        call(listOf("type" to "itv", "action" to "set_fav", "fav_ch" to ids.joinToString(",")))
        Unit
    }

    override suspend fun categories(section: MediaSection): Result<List<MediaCategory>> = portalResult {
        if (!section.hasCategories) return@portalResult emptyList()
        Parse.mediaCategories(call(listOf("type" to section.type, "action" to "get_categories")))
    }

    /** A list's request, as a MAG box asks for it: get_ordered_list, or an album's get_track_list. */
    private fun listParams(query: MediaQuery, page: Int): List<Pair<String, String>> =
        if (query.albumId != null) {
            // An audio club album: its tracks.
            listOf("type" to query.section.type, "action" to "get_track_list", "album_id" to query.albumId, "p" to page.toString())
        } else {
            buildList {
                add("type" to query.section.type)
                add("action" to "get_ordered_list")
                // As a MAG box asks: the category, and every genre within it.
                // (genre narrows a category by genre; given the category's id
                // too, most categories come back empty.)
                if (query.section.hasCategories) {
                    add("category" to query.categoryId)
                    add("genre" to "*")
                }
                add("abc" to "*")
                add("years" to "*")
                add("p" to page.toString())
                add("sortby" to "added")
                add("fav" to "0")
                add("hd" to "0")
                add("not_ended" to "0")
                add("movie_id" to (query.movieId ?: "0"))
                add("season_id" to (query.seasonId ?: "0"))
                add("episode_id" to (query.episodeId ?: "0"))
                add("row" to "0")
                query.search?.takeIf { it.isNotBlank() }?.let { add("search" to it) }
            }
        }

    override suspend fun items(query: MediaQuery, page: Int): Result<MediaPage> = portalResult {
        require(page >= 1) { "pages count from 1" }
        val base = login?.base ?: error("open() the session first")
        val params = listParams(query, page)
        val js = try {
            call(params)
        } catch (e: PortalException) {
            // An empty category, on portals that say so with no payload.
            if (e.error != PortalError.NotOffered) throw e
            return@portalResult MediaPage(emptyList(), total = 0, pageSize = null)
        }
        Parse.mediaPage(js, query, base, page)
    }

    override suspend fun mediaStream(item: MediaItem): Result<Stream> = portalResult {
        require(item.playable) { "${item.kind} ${item.id} does not play" }
        val cmd = item.cmd!!
        val direct = Parse.playableUrl(cmd)
        // A station's cmd is its stream: nothing to ask the portal.
        if (item.section == MediaSection.RADIO && direct != null) {
            return@portalResult Stream(direct, MagRequest.streamHeaders(config.identity))
        }
        // Series files are linked through the VOD module, on every portal that has one.
        val type = if (item.section == MediaSection.SERIES) MediaSection.VOD.type else item.section.type
        suspend fun link(cmd: String): String = Parse.link(
            call(
                listOf(
                    "type" to type,
                    "action" to "create_link",
                    "cmd" to cmd,
                    "series" to (item.episode?.toString() ?: ""),
                    "forced_storage" to "",
                    "disable_ad" to "0",
                    "download" to "0",
                    "force_ch_link_check" to "0",
                ),
            ),
        )
        val url = try {
            link(cmd)
        } catch (e: PortalException) {
            if (e.error !is PortalError.NoStream && e.error !is PortalError.Malformed && e.error !is PortalError.Http) throw e
            // A server finds a film by /media/<id>.mpg in cmd; a list that
            // gave the cmd some other shape gets "nothing to play". Ask as a
            // MAG would, by the film's id, then fall back to a cmd that is
            // already a link.
            val byId = byIdCmd(item)?.takeIf { it != cmd }
            val again = byId?.let { runCatching { link(it) }.getOrNull() }
            // A film kept as files (has_files): the film itself has none
            // on storage; its first file does.
            val file = if (again == null) fileCmd(item)?.let { runCatching { link(it) }.getOrNull() } else null
            again ?: file ?: direct ?: throw e
        }
        Stream(url, MagRequest.streamHeaders(config.identity))
    }

    /**
     * The first file of a film kept as files, as a MAG finds it: the film's
     * list (movie_id), taking only entries that are files
     * (`/media/file_<n>.mpg`), so a portal that ignores movie_id cannot hand
     * over some other title. Null for anything but a film, or with no files.
     */
    private val fileCmdPattern = Regex("/media/file_\\d+\\.mpg")

    private suspend fun fileCmd(item: MediaItem): String? {
        if (!item.isFilm) return null
        val js = try {
            call(listParams(MediaQuery(MediaSection.VOD, movieId = item.id), page = 1))
        } catch (e: PortalException) {
            return null
        }
        return Parse.firstVideoFile(js, fileCmdPattern)
    }

    /** The cmd a MAG asks for a film by: `/media/<id>.mpg`. Null for anything but a film in the video club. */
    private fun byIdCmd(item: MediaItem): String? =
        if (item.isFilm && item.id.all(Char::isDigit)) "/media/${item.id}.mpg" else null

    /**
     * A film in the video club's own lists, whose id is a film's id. Not an
     * episode's file inside a series, which is listed the same way but whose
     * id is a file's: asked about as a film, it would play some other title.
     */
    private val MediaItem.isFilm: Boolean
        get() = section == MediaSection.VOD && kind == MediaKind.PLAYABLE && episode == null &&
            parent.movieId == null && parent.seasonId == null && parent.episodeId == null && parent.albumId == null

    override suspend fun accountInfo(): Result<List<Pair<String, String>>> = portalResult {
        Parse.accountInfo(call(listOf("type" to "account_info", "action" to "get_main_info")))
    }

    /** `get_ordered_list`, a page at a time, for portals without `get_all_channels`. */
    private suspend fun pagedChannels(): List<Channel> {
        val out = LinkedHashMap<String, Channel>()
        for (page in 1..MAX_PAGES) {
            val js = call(
                listOf(
                    "type" to "itv",
                    "action" to "get_ordered_list",
                    "genre" to Genre.ALL,
                    "force_ch_link_check" to "",
                    "fav" to "0",
                    "sortby" to "number",
                    "hd" to "0",
                    "p" to page.toString(),
                ),
            )
            val result = Parse.channelPage(js)
            val before = out.size
            result.channels.forEach { out.putIfAbsent(it.id, it) }
            val total = result.total
            if (result.channels.isEmpty() || out.size == before) break
            if (total != null && out.size >= total) break
        }
        return out.values.toList()
    }

    /**
     * An authenticated call, refreshing the login once if the portal has
     * forgotten it. Refused again after a good login, the box is not
     * welcome; answered with nothing again, the portal has nothing for this.
     */
    private suspend fun call(params: List<Pair<String, String>>): JsonElement {
        val first = login ?: error("open() the session first")
        (request(first, params) as? Answer.Js)?.let { return it.js }
        val second = refresh(first)
        return when (val again = request(second, params)) {
            is Answer.Js -> again.js
            Answer.Refused -> fail(PortalError.MacNotRegistered)
            Answer.Nothing -> fail(PortalError.NotOffered)
        }
    }

    private sealed interface Answer {
        data class Js(val js: JsonElement) : Answer
        /** 401, 403 or "Authorization failed". */
        data object Refused : Answer
        /** No payload: a forgotten token, or nothing to say. */
        data object Nothing : Answer
    }

    private suspend fun request(with: Login, params: List<Pair<String, String>>): Answer {
        val response = get(MagRequest.url(with.endpoint, params), MagRequest.headers(config.identity, with.base, with.token))
        return when (val reply = readReply(response.code, response.body)) {
            Reply.Unauthorized -> Answer.Refused
            is Reply.Payload -> if (reply.js.isEmptyPayload()) Answer.Nothing else Answer.Js(reply.js)
        }
    }

    private suspend fun refresh(stale: Login): Login = loginLock.withLock {
        val current = login ?: error("session closed")
        if (current.generation != stale.generation) return@withLock current
        log("token refused; logging in again")
        logIn(rediscover = false)
    }

    /** Handshake and profile. Call with [loginLock] held. */
    private suspend fun logIn(rediscover: Boolean): Login {
        val target = if (rediscover) config.copy(resolvedEndpoint = null) else config
        val resolved = resolver.resolve(target).getOrElse { throw it }
        val handshake = try {
            handshake(resolved)
        } catch (e: PortalException) {
            // A remembered endpoint that has moved: look for it again, once.
            val moved = e.error is PortalError.Http || e.error is PortalError.Malformed
            if (!rediscover && config.resolvedEndpoint != null && moved) return logIn(rediscover = true)
            throw e
        }
        val account = profile(resolved, handshake)
        return Login(resolved.base, resolved.endpoint, handshake.token, account, ++generation).also { login = it }
    }

    private suspend fun handshake(at: ResolvedPortal): Parse.Handshake {
        val response = get(
            MagRequest.url(at.endpoint, Handshake.params),
            MagRequest.headers(config.identity, at.base, token = null),
        )
        return Handshake.read(response)
    }

    private suspend fun profile(at: ResolvedPortal, handshake: Parse.Handshake): AccountInfo {
        val id = config.identity
        val params = buildList {
            add("type" to "stb")
            add("action" to "get_profile")
            add("hd" to "1")
            add("ver" to VER)
            add("num_banks" to "2")
            add("stb_type" to id.model)
            add("client_type" to "STB")
            add("image_version" to "218")
            add("video_out" to "hdmi")
            add("auth_second_step" to "1")
            add("hw_version" to "1.7-BD-00")
            add("not_valid_token" to "0")
            add("api_signature" to "262")
            id.serial?.let { add("sn" to it) }
            id.deviceId?.let { add("device_id" to it) }
            (id.deviceId2 ?: id.deviceId)?.let { add("device_id2" to it) }
            id.signature?.let { add("signature" to it) }
            handshake.random?.let { add("random" to it) }
        }
        val response = get(MagRequest.url(at.endpoint, params), MagRequest.headers(id, at.base, handshake.token))
        return when (val reply = readReply(response.code, response.body)) {
            Reply.Unauthorized -> fail(PortalError.MacNotRegistered)
            is Reply.Payload -> Parse.profile(reply.js, at.endpoint)
        }
    }

    private suspend fun get(url: String, headers: Map<String, String>): HttpResponse = try {
        http.get(url, headers)
    } catch (e: IOException) {
        log("request failed: ${Redact.url(url)}: ${e.javaClass.simpleName}")
        fail(PortalError.Network(e))
    }

    private companion object {
        const val MAX_PAGES = 500
        const val VER = "ImageDescription: 0.2.18-r23-250; ImageDate: Thu Sep 13 11:31:16 EEST 2018; " +
            "PORTAL version: 5.6.2; API Version: JS API version: 343; STB API version: 146; " +
            "Player Engine version: 0x58c"
        val WATCHDOG = listOf(
            "type" to "watchdog",
            "action" to "get_events",
            "cur_play_type" to "1",
            "event_active_id" to "0",
            "init" to "0",
        )
    }

}
