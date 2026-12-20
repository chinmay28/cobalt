package io.ipstb.stalker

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
        )
    }

    fun shortEpg(js: JsonElement): List<Programme> {
        val items = js.arr() ?: return emptyList()
        return items.mapNotNull { item ->
            val o = item.obj() ?: return@mapNotNull null
            val start = o.long("start_timestamp") ?: return@mapNotNull null
            val stop = o.long("stop_timestamp") ?: return@mapNotNull null
            Programme(
                title = o.text("name") ?: return@mapNotNull null,
                startMillis = start * 1000,
                endMillis = stop * 1000,
                description = o.text("descr"),
            )
        }.sortedBy { it.startMillis }
    }

    /** `create_link`: the playable URL, or why there is none. */
    fun link(js: JsonElement): String {
        val o = js.obj() ?: fail(PortalError.Malformed("create_link: no object"))
        o.text("error")?.let { error ->
            val e = error.lowercase()
            fail(
                if ("limit" in e || "max" in e || "connections" in e) PortalError.TooManyConnections
                else PortalError.Malformed("create_link: $error"),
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
