package io.cobalt.tv.ui

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest

/**
 * A Stalker portal on MockWebServer, at `/stalker_portal/server/load.php`:
 * a handful of channels in three genres, with a guide around the time now.
 * The MAC [BLOCKED_MAC] is turned away, as an unregistered box would be.
 */
class FakePortalServer : AutoCloseable {
    val server = MockWebServer()

    val url: String get() = server.url("/stalker_portal/c/").toString()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val u = request.requestUrl!!
                if (u.encodedPath != "/stalker_portal/server/load.php") return MockResponse().setResponseCode(404)
                val blocked = request.getHeader("Cookie")?.contains(BLOCKED_MAC.replace(":", "%3A")) == true
                val type = u.queryParameter("type")
                if (type == "vod" || type == "series") return MockResponse().setBody(vod(u))
                val body = when (u.queryParameter("action")) {
                    "handshake" -> """{"js":{"token":"T1"}}"""
                    "get_profile" -> if (blocked) """{"js":{"id":null,"status":1,"block_msg":"blocked"}}""" else """{"js":{"id":"1","status":0,"watchdog_timeout":120}}"""
                    "get_genres" -> genres()
                    "get_all_channels" -> channels()
                    "get_short_epg" -> epg(u.queryParameter("ch_id") ?: "")
                    "create_link" -> """{"js":{"cmd":"ffmpeg ${server.url("/live/stream.ts")}"}}"""
                    "get_events" -> """{"js":{"data":{}}}"""
                    "get_main_info" -> """{"js":{"phone":"Gold, 2 screens","end_date":"2027-06-30 23:59:59"}}"""
                    else -> return MockResponse().setResponseCode(400)
                }
                return MockResponse().setBody(body)
            }
        }
        server.start()
    }

    override fun close() = server.shutdown()

    /** A video club: two categories, films in one, and a series with seasons and episodes. */
    private fun vod(u: okhttp3.HttpUrl): String {
        val action = u.queryParameter("action")
        if (action == "get_categories") return """{"js":[{"id":"*","title":"All"},{"id":"7","title":"Drama"},{"id":"8","title":"Comedy"}]}"""
        if (action == "create_link") return """{"js":{"cmd":"ffmpeg ${server.url("/vod/film.mp4")}"}}"""
        val page = u.queryParameter("p")?.toIntOrNull() ?: 1
        val movie = u.queryParameter("movie_id")?.takeIf { it != "0" }
        val season = u.queryParameter("season_id")?.takeIf { it != "0" }
        val data = when {
            page > 1 -> ""
            season != null -> (1..4).joinToString(",") { """{"id":"$season-e$it","name":"Episode $it","is_episode":1,"cmd":"ep$it"}""" }
            movie != null -> (1..2).joinToString(",") { """{"id":"$movie:$it","name":"Season $it","is_season":1}""" }
            else -> FILMS.joinToString(",") { (id, name, year) ->
                """{"id":"$id","name":"$name","year":"$year","time":"${90 + id.length * 7}","rating_imdb":"7.${id.length}","genres_str":"Drama","description":"$name: a story told on the coast.","cmd":"film$id"}"""
            } + """,{"id":"90","name":"Harbour Lights","is_series":1,"year":"2021","genres_str":"Drama series","description":"Six lives around one harbour."}"""
        }
        return """{"js":{"total_items":${FILMS.size + 1},"max_page_items":14,"data":[$data]}}"""
    }

    private fun genres() =
        """{"js":[{"id":"*","title":"All"},{"id":"1","title":"News"},{"id":"2","title":"Sports"},{"id":"3","title":"Films"},{"id":"4","title":"Kids"},{"id":"5","title":"Music"}]}"""

    private fun channels(): String {
        val data = CHANNELS.joinToString(",") { (n, name, genre) ->
            """{"id":"$n","number":"$n","name":"$name","cmd":"ffmpeg http://localhost/ch/$n","tv_genre_id":"$genre"}"""
        }
        return """{"js":{"total_items":${CHANNELS.size},"data":[$data]}}"""
    }

    private fun epg(channelId: String): String {
        val now = System.currentTimeMillis() / 1000
        val start = now - (channelId.hashCode().mod(40) + 5) * 60
        val shows = SHOWS[channelId.toIntOrNull()?.mod(SHOWS.size) ?: 0]
        return """{"js":[
            {"name":"${shows.first}","descr":"${shows.second}","start_timestamp":$start,"stop_timestamp":${start + 3600}},
            {"name":"${shows.third}","start_timestamp":${start + 3600},"stop_timestamp":${start + 5400}}]}"""
    }

    companion object {
        const val BLOCKED_MAC = "00:1A:79:00:00:99"

        val FILMS = listOf(
            Triple("11", "The Long Harbour", "2019"),
            Triple("12", "Salt and Iron", "2017"),
            Triple("130", "A Lantern at Sea", "2022"),
            Triple("14", "Northbound", "2015"),
        )

        val CHANNELS = listOf(
            Triple(101, "Harbour News 24", "1"),
            Triple(102, "World Report", "1"),
            Triple(103, "Business Today", "1"),
            Triple(201, "Sport One", "2"),
            Triple(202, "Sport Two HD", "2"),
            Triple(203, "Motor Racing", "2"),
            Triple(301, "Classic Cinema", "3"),
            Triple(302, "Premiere Films", "3"),
            Triple(401, "Cartoon Coast", "4"),
            Triple(501, "Dune FM Live", "5"),
        )

        private val SHOWS = listOf(
            Triple("Evening Bulletin", "The day's headlines, with weather from the coast.", "Late Debate"),
            Triple("Match of the Week", "Highlights and analysis from the weekend's fixtures.", "Goals Round-up"),
            Triple("The Lighthouse Keeper", "A keeper and his daughter weather a long winter on a rock in the sea.", "Night Feature"),
            Triple("Market Close", "Prices, trades and the stories behind them.", "Global Markets"),
        )
    }
}
