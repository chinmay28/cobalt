package io.cobalt.tv.ui

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest

/**
 * A Stalker portal on MockWebServer, at `/stalker_portal/server/load.php`:
 * a handful of channels in three genres, with a guide around the time now,
 * a full day's guide for any day and every channel's next few hours at once,
 * catch-up on the news channels, favourites kept as a real portal keeps
 * them, and a video club whose films have posters.
 * The MAC [BLOCKED_MAC] is turned away, as an unregistered box would be.
 */
class FakePortalServer : AutoCloseable {
    val server = MockWebServer()

    /** The favourite channel ids, as the portal holds them. */
    @Volatile
    var favourites: List<String> = listOf("201")

    val url: String get() = server.url("/stalker_portal/c/").toString()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val u = request.requestUrl!!
                if (u.encodedPath.startsWith("/posters/")) return poster(u.encodedPath)
                if (serveStreams && u.encodedPath.startsWith("/vod/")) return file(request, u.encodedPath)
                // The player asks for a stream's titles as it opens one (Icy-MetaData), and
                // in a test it has no decoders to play it with: it is left tuning, as ever.
                if (serveStreams && u.encodedPath == "/live/stream.ts" && request.getHeader("Icy-MetaData") == null) return broadcast()
                if (u.encodedPath != "/stalker_portal/server/load.php") return MockResponse().setResponseCode(404)
                val blocked = request.getHeader("Cookie")?.contains(BLOCKED_MAC.replace(":", "%3A")) == true
                val type = u.queryParameter("type")
                if (type == "vod" || type == "series") return MockResponse().setBody(vod(u))
                if (type == "tv_archive") return MockResponse().setBody("""{"js":{"cmd":"ffmpeg ${server.url("/archive/programme.ts")}"}}""")
                if (type == "epg") return MockResponse().setBody(day(u))
                val body = when (u.queryParameter("action")) {
                    "handshake" -> """{"js":{"token":"T1"}}"""
                    "get_profile" -> if (blocked) """{"js":{"id":null,"status":1,"block_msg":"blocked"}}""" else """{"js":{"id":"1","status":0,"watchdog_timeout":120}}"""
                    "get_genres" -> genres()
                    "get_all_channels" -> channels()
                    "get_short_epg" -> epg(u.queryParameter("ch_id") ?: "")
                    "get_epg_info" -> if (wholeGuide) epgInfo(u.queryParameter("period")?.toIntOrNull() ?: 3) else return MockResponse().setResponseCode(400)
                    "create_link" -> """{"js":{"cmd":"ffmpeg ${server.url("/live/stream.ts")}"}}"""
                    "get_events" -> """{"js":{"data":{}}}"""
                    "get_fav_ids" -> """{"js":[${favourites.joinToString(",")}]}"""
                    "set_fav" -> {
                        favourites = u.queryParameter("fav_ch").orEmpty().split(",").filter { it.isNotBlank() }
                        """{"js":true}"""
                    }
                    "get_main_info" -> """{"js":{"phone":"Gold, 2 screens","end_date":"2027-06-30 23:59:59"}}"""
                    else -> return MockResponse().setResponseCode(400)
                }
                return MockResponse().setBody(body)
            }
        }
        server.start()
    }

    override fun close() = server.shutdown()

    /**
     * Whether the stream server behind the portal answers too: films as files
     * that can be read from any byte, a channel as a transport stream that
     * goes on. Off, links lead nowhere, which is all playing in a test needs.
     */
    @Volatile
    var serveStreams: Boolean = false

    /** Whether the portal sends every channel's guide at once; off, as on a portal that has only now and next. */
    @Volatile
    var wholeGuide: Boolean = true

    /** How many posters have been sent: a picture of the wall waits for them. */
    val postersSent = java.util.concurrent.atomic.AtomicInteger()

    /** How fast a film is served, in bytes a second; null for as fast as it will go. */
    @Volatile
    var filmBytesPerSecond: Long? = null

    /** What create_link was asked about, as a file name: "film11", "ep3-90-1". */
    private fun fileName(u: okhttp3.HttpUrl): String {
        val cmd = u.queryParameter("cmd").orEmpty().substringAfterLast('/').filter { it.isLetterOrDigit() }
        val series = u.queryParameter("series")?.takeIf { it.isNotBlank() && it != "0" }
        return (cmd.ifEmpty { "film" } + (series?.let { "-$it" } ?: ""))
    }

    /** A film: its length from its name, any range of it on request. */
    private fun file(request: RecordedRequest, path: String): MockResponse {
        val size = fileSize(path)
        val range = Regex("""bytes=(\d+)-(\d*)""").find(request.getHeader("Range").orEmpty())
        val from = range?.groupValues?.get(1)?.toLong() ?: 0
        val to = range?.groupValues?.get(2)?.toLongOrNull()?.coerceAtMost(size - 1) ?: (size - 1)
        if (from >= size) return MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */$size")
        val response = MockResponse()
            .setHeader("Content-Type", "video/mp4")
            .setHeader("Accept-Ranges", "bytes")
        if (range != null) response.setResponseCode(206).setHeader("Content-Range", "bytes $from-$to/$size")
        if (request.method == "HEAD") return response.setHeader("Content-Length", to - from + 1)
        response.setBody(okio.Buffer().write(fileBytes(path, from, to)))
        filmBytesPerSecond?.let { response.throttleBody(it / 10, 100, java.util.concurrent.TimeUnit.MILLISECONDS) }
        return response
    }

    /** A channel on the air: a transport stream that trickles out for a while. */
    private fun broadcast(): MockResponse = MockResponse()
        .setHeader("Content-Type", "video/mp2t")
        .setBody(okio.Buffer().write(ByteArray(188 * 4000) { if (it % 188 == 0) 0x47 else (it % 251).toByte() }))
        .throttleBody(188L * 400, 100, java.util.concurrent.TimeUnit.MILLISECONDS)

    /** A video club: two categories, films in one, and a series with seasons and episodes. */
    private fun vod(u: okhttp3.HttpUrl): String {
        val action = u.queryParameter("action")
        if (action == "get_categories") return """{"js":[{"id":"*","title":"All"},{"id":"7","title":"Drama"},{"id":"8","title":"Comedy"}]}"""
        if (action == "create_link") {
            // With streams served, each title is a file of its own, of its own length.
            val name = if (serveStreams) fileName(u) else "film"
            return """{"js":{"cmd":"ffmpeg ${server.url("/vod/$name.mp4")}"}}"""
        }
        val page = u.queryParameter("p")?.toIntOrNull() ?: 1
        val movie = u.queryParameter("movie_id")?.takeIf { it != "0" }
        val search = u.queryParameter("search")?.lowercase()
        if (search != null && movie == null) {
            val series = """{"id":"90","name":"Harbour Lights","is_series":1,"year":"2021","genres_str":"Drama series"}"""
            // Every category lists every film, but a search of one looks only through its own, as a real portal's does.
            val category = u.queryParameter("category")?.takeIf { it != "*" }
            val found = if (u.queryParameter("type") == "series") {
                listOf(series).filter { "harbour lights".contains(search) && (category == null || category == "7") }
            } else {
                FILMS.filter { it.second.lowercase().contains(search) && (category == null || category == FILM_CATEGORY[it.first]) }
                    .map { (id, name, year) -> """{"id":"$id","name":"$name","year":"$year","cmd":"film$id","screenshot_uri":"${posterUrl(id)}"}""" }
            }
            return """{"js":{"total_items":${found.size},"max_page_items":14,"data":[${found.joinToString(",")}]}}"""
        }
        val season = u.queryParameter("season_id")?.takeIf { it != "0" }
        val data = when {
            page > 1 -> ""
            season != null -> (1..4).joinToString(",") { """{"id":"$season-e$it","name":"Episode $it","is_episode":1,"cmd":"ep$it"}""" }
            movie != null -> (1..2).joinToString(",") { """{"id":"$movie:$it","name":"Season $it","is_season":1}""" }
            else -> FILMS.joinToString(",") { (id, name, year) ->
                """{"id":"$id","name":"$name","year":"$year","time":"${90 + id.length * 7}","rating_imdb":"7.${id.length}","genres_str":"Drama","description":"$name: a story told on the coast.","cmd":"film$id","screenshot_uri":"${posterUrl(id)}"}"""
            } + """,{"id":"90","name":"Harbour Lights","is_series":1,"year":"2021","genres_str":"Drama series","description":"Six lives around one harbour.","screenshot_uri":"${posterUrl("90")}"}"""
        }
        return """{"js":{"total_items":${FILMS.size + 1},"max_page_items":14,"data":[$data]}}"""
    }

    private fun posterUrl(id: String) = server.url("/posters/$id.png").toString()

    /**
     * A poster for whatever [path] names, drawn here: a sky, a sun and a sea,
     * in colours that are the title's own. No words: the title is under it.
     */
    private fun poster(path: String): MockResponse {
        postersSent.incrementAndGet()
        val seed = path.substringAfterLast('/').substringBefore('.').sumOf { it.code * 7 }
        return MockResponse().setHeader("Content-Type", "image/png").setBody(okio.Buffer().write(posterPng(seed)))
    }

    /**
     * Every channel's programmes from the one on now to [hours] ahead: the
     * same two that now-and-next gives, then the day's, of mixed lengths.
     */
    private fun epgInfo(hours: Int): String {
        val now = System.currentTimeMillis() / 1000
        val until = now + hours * 3600
        val byChannel = CHANNELS.joinToString(",") { (number, _, _) ->
            val id = number.toString()
            val shows = SHOWS[number.mod(SHOWS.size)]
            var at = now - (id.hashCode().mod(40) + 5) * 60
            val list = ArrayList<String>()
            fun add(title: String, descr: String, seconds: Int) {
                list += """{"id":"$id-$at","name":"$title","descr":"$descr","start_timestamp":$at,"stop_timestamp":${at + seconds}}"""
                at += seconds
            }
            add(shows.first, shows.second, 3600)
            add(shows.third, "", 1800)
            var n = number
            while (at < until) {
                val (title, descr) = DAY[n++ % DAY.size]
                add(title, descr, listOf(1800, 3600, 2700, 5400)[n % 4])
            }
            """"$id":[${list.joinToString(",")}]"""
        }
        return """{"js":{"data":{$byChannel}}}"""
    }

    private fun genres() =
        """{"js":[{"id":"*","title":"All"},{"id":"1","title":"News"},{"id":"2","title":"Sports"},{"id":"3","title":"Films"},{"id":"4","title":"Kids"},{"id":"5","title":"Music"}]}"""

    private fun channels(): String {
        val data = CHANNELS.joinToString(",") { (n, name, genre) ->
            val archive = if (genre == "1") ""","tv_archive":"1","tv_archive_duration":"72"""" else ""
            """{"id":"$n","number":"$n","name":"$name","cmd":"ffmpeg http://localhost/ch/$n","tv_genre_id":"$genre"$archive}"""
        }
        return """{"js":{"total_items":${CHANNELS.size},"data":[$data]}}"""
    }

    /**
     * A day of the guide, a page at a time: hour-long programmes from
     * midnight, the past ones kept for catch-up on the news channels.
     */
    private fun day(u: okhttp3.HttpUrl): String {
        val channel = u.queryParameter("ch_id").orEmpty()
        val date = java.time.LocalDate.parse(u.queryParameter("date"))
        val page = u.queryParameter("p")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val midnight = date.atStartOfDay(java.time.ZoneId.systemDefault()).toEpochSecond()
        val now = System.currentTimeMillis() / 1000
        val kept = CHANNELS.firstOrNull { it.first.toString() == channel }?.third == "1"
        val all = (0 until 24).map { h ->
            val start = midnight + h * 3600
            val (title, descr) = DAY[(h + channel.length) % DAY.size]
            val archived = if (kept && start + 3600 <= now) 1 else 0
            """{"id":"$channel-${date}-$h","name":"$title","descr":"$descr","start_timestamp":$start,"stop_timestamp":${start + 3600},"mark_archive":$archived}"""
        }
        val size = 10
        val data = all.drop((page - 1) * size).take(size)
        return """{"js":{"total_items":${all.size},"max_page_items":$size,"cur_page":$page,"data":[${data.joinToString(",")}]}}"""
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

        /** How long the file at [path] is: a film tens of megabytes, an episode a few. */
        fun fileSize(path: String): Long {
            val name = path.substringAfterLast('/')
            val seed = name.sumOf { it.code }
            return if (name.startsWith("ep")) (3L shl 20) + seed % 7 * 300_000L else (18L shl 20) + seed % 11 * 2_300_000L
        }

        /** Bytes [from] to [to] of the file at [path]: each byte is a function of where it is. */
        fun fileBytes(path: String, from: Long, to: Long): ByteArray {
            val salt = path.hashCode()
            return ByteArray((to - from + 1).toInt()) { i -> ((from + i) * 31 + salt).toByte() }
        }

        /** A 240×360 picture for [seed], as a PNG. */
        fun posterPng(seed: Int): ByteArray {
            val (w, h) = 240 to 360
            val hue = (seed % 100) / 100f
            val skyTop = hsv(hue, 0.55f, 0.32f)
            val skyLow = hsv((hue + 0.08f) % 1f, 0.6f, 0.78f)
            val sunColour = hsv((hue + 0.5f) % 1f, 0.35f, 1f)
            val seaTop = hsv((hue + 0.58f) % 1f, 0.7f, 0.36f)
            val seaLow = hsv((hue + 0.62f) % 1f, 0.8f, 0.12f)
            val horizon = (h * 0.6f).toInt()
            val sun = 54 + seed % 40
            val sunX = w / 2 + (seed % 60 - 30)
            val sunY = (h * 0.34f).toInt()
            val glints = (0 until 6).map { i -> Triple(horizon + 22 + i * 20, 20 + (seed * (i + 3)) % 90, 70 + (seed * (i + 1)) % 80) }
            // Each row starts with a filter byte of none, then three bytes a pixel.
            val raw = ByteArray(h * (1 + w * 3))
            var at = 0
            for (y in 0 until h) {
                raw[at++] = 0
                val glint = glints.firstOrNull { y in it.first until it.first + 3 }
                for (x in 0 until w) {
                    var c = if (y < horizon) {
                        val dx = x - sunX
                        val dy = y - sunY
                        if (dx * dx + dy * dy <= sun * sun) sunColour else mix(skyTop, skyLow, y / horizon.toFloat())
                    } else {
                        mix(seaTop, seaLow, (y - horizon) / (h - horizon).toFloat())
                    }
                    if (glint != null && x in glint.second until glint.second + glint.third) c = mix(c, 0xFFFFFF, 0.18f)
                    raw[at++] = (c shr 16).toByte()
                    raw[at++] = (c shr 8).toByte()
                    raw[at++] = c.toByte()
                }
            }
            val packed = java.io.ByteArrayOutputStream()
            java.util.zip.DeflaterOutputStream(packed).use { it.write(raw) }
            val out = java.io.ByteArrayOutputStream()
            out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
            fun chunk(type: String, data: ByteArray) {
                val body = type.toByteArray(Charsets.US_ASCII) + data
                val crc = java.util.zip.CRC32().apply { update(body) }.value.toInt()
                out.write(java.nio.ByteBuffer.allocate(4).putInt(data.size).array())
                out.write(body)
                out.write(java.nio.ByteBuffer.allocate(4).putInt(crc).array())
            }
            // Eight bits a channel, colour type 2: red, green, blue.
            chunk("IHDR", java.nio.ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(2).put(0).put(0).put(0).array())
            chunk("IDAT", packed.toByteArray())
            chunk("IEND", ByteArray(0))
            return out.toByteArray()
        }

        private fun hsv(h: Float, s: Float, v: Float): Int {
            val i = (h * 6).toInt()
            val f = h * 6 - i
            val p = v * (1 - s)
            val q = v * (1 - f * s)
            val t = v * (1 - (1 - f) * s)
            val (r, g, b) = when (i % 6) {
                0 -> Triple(v, t, p)
                1 -> Triple(q, v, p)
                2 -> Triple(p, v, t)
                3 -> Triple(p, q, v)
                4 -> Triple(t, p, v)
                else -> Triple(v, p, q)
            }
            return ((r * 255).toInt() shl 16) or ((g * 255).toInt() shl 8) or (b * 255).toInt()
        }

        private fun mix(a: Int, b: Int, t: Float): Int {
            fun part(shift: Int): Int {
                val x = (a shr shift) and 0xFF
                val y = (b shr shift) and 0xFF
                return (x + (y - x) * t.coerceIn(0f, 1f)).toInt()
            }
            return (part(16) shl 16) or (part(8) shl 8) or part(0)
        }

        val DAY = listOf(
            "Morning Bulletin" to "The night's news, and the weather on the coast.",
            "The Harbour Report" to "Ships in, ships out, and the people who work the quays.",
            "Market Watch" to "Prices at the fish market and beyond.",
            "World at One" to "The day's news from around the world.",
            "Coast Weather" to "Wind, tide and swell for the week ahead.",
            "Evening Edition" to "The day's stories, told at length.",
        )

        /** The category a search finds each film in. */
        val FILM_CATEGORY = mapOf("11" to "7", "12" to "7", "130" to "8", "14" to "8")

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
