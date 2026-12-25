package io.cobalt.stalker

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class MediaParseTest {

    private fun js(name: String): JsonElement = (readReply(200, fixture(name)) as Reply.Payload).js
    private val vod = MediaQuery(MediaSection.VOD, categoryId = "12")
    private val base = "http://h:8080/stalker_portal"

    @Test
    fun `categories read ids of either type and skip the broken`() {
        assertEquals(
            listOf(MediaCategory("*", "All"), MediaCategory("12", "Action"), MediaCategory("13", "Drama")),
            Parse.mediaCategories(js("vod_categories.json")),
        )
    }

    @Test
    fun `a film is read with what a details page needs`() {
        val page = Parse.mediaPage(js("vod_page.json"), vod, base)
        assertEquals(42, page.total)
        assertEquals(14, page.pageSize)
        assertEquals(listOf("501", "502", "503"), page.items.map { it.id })

        val film = page.items[0]
        assertEquals(MediaKind.PLAYABLE, film.kind)
        assertTrue(film.playable)
        assertNull(film.children())
        assertEquals("The Long Harbour", film.title)
        assertEquals("2019", film.year)
        assertEquals("7.1", film.rating)
        assertEquals("112 min", film.duration)
        assertEquals("Drama, Thriller", film.genres)
        assertEquals("Director: A. Smith\nCast: B. Jones, C. Wu", film.people)
        assertEquals("http://h:8080/stalker_portal/screenshots/501.jpg", film.poster, "a relative poster is made absolute")
        assertFalse(film.isLive)
        assertEquals(vod, film.parent)
    }

    @Test
    fun `a series opens into its seasons, a season into episodes, an episode without a cmd into files`() {
        val series = Parse.mediaPage(js("vod_page.json"), vod, base).items[1]
        assertEquals(MediaKind.SERIES, series.kind)
        assertFalse(series.playable)
        assertNull(series.year, "N/A is no year")
        assertNull(series.rating)
        assertNull(series.duration)
        val seasonsQuery = series.children()!!
        assertEquals(vod.copy(movieId = "502"), seasonsQuery)

        val season = Parse.mediaPage(js("series_seasons.json"), seasonsQuery, base).items[0]
        assertEquals(MediaKind.SEASON, season.kind)
        val episodesQuery = season.children()!!
        assertEquals(vod.copy(movieId = "502", seasonId = "502:1"), episodesQuery)

        val episodes = Parse.mediaPage(js("series_episodes.json"), episodesQuery, base).items
        assertTrue(episodes[0].playable)
        assertNull(episodes[0].children())
        assertFalse(episodes[1].playable)
        assertEquals(episodesQuery.copy(episodeId = "9002"), episodes[1].children())
    }

    @Test
    fun `an older portal's numbered episodes play by number`() {
        val show = Parse.mediaPage(js("vod_page.json"), vod, base).items[2]
        assertEquals(MediaKind.SERIES, show.kind)
        assertEquals(listOf(1, 2, 3), show.episodes)
        assertNull(show.children())
        assertNull(show.year, "0 is no year")
        val eps = show.episodeItems()
        assertEquals(listOf("Episode 1", "Episode 2", "Episode 3"), eps.map { it.title })
        assertEquals(2, eps[1].episode)
        assertEquals("/media/503.mpg", eps[1].cmd)
        assertTrue(eps.all { it.playable })
    }

    @Test
    fun `a radio station is live`() {
        val station = Parse.mediaPage(js("radio_list.json"), MediaQuery(MediaSection.RADIO), base).items.single()
        assertTrue(station.playable)
        assertTrue(station.isLive)
    }

    @Test
    fun `a bare list is a page`() {
        val q = MediaQuery(MediaSection.KARAOKE)
        val page = Parse.mediaPage(kotlinx.serialization.json.Json.parseToJsonElement("""[{"id":"1","name":"Song","cmd":"http://k/1.mp4"}]"""), q, base)
        assertEquals(listOf("Song"), page.items.map { it.title })
    }

    @Test
    fun `a title that lists episode numbers and gives no cmd opens as what it is`() {
        val found = MediaQuery(MediaSection.VOD, movieId = "40")
        val items = Parse.mediaPage(
            parse(
                """{"js":{"data":[
                {"id":"41","name":"Season 1","is_season":1,"cmd":"","series":[3,2,1]},
                {"id":"42","name":"Season 2","is_season":1,"cmd":"c2Vhc29u","series":[2,1]},
                {"id":"43","name":"Loose Show","series":[1,2]},
                {"id":"44","name":"Episode 9","is_episode":1,"series":[1]}]}}""",
            ),
            found, base,
        ).items

        // Nothing to ask for its episodes through: the portal lists them, as for any season.
        val bare = items[0]
        assertEquals(MediaKind.SEASON, bare.kind)
        assertEquals(emptyList<Int>(), bare.episodes)
        assertEquals(emptyList<MediaItem>(), bare.episodeItems())
        assertEquals(found.copy(seasonId = "41"), bare.children())

        // With a cmd, its numbers are episodes that play through it, as before.
        val numbered = items[1]
        assertEquals(listOf(2, 1), numbered.episodes)
        assertNull(numbered.children())
        assertTrue(numbered.episodeItems().all { it.playable })

        // Unflagged, it can only be a series; an episode opens into its files.
        assertEquals(MediaKind.SERIES, items[2].kind)
        assertEquals(found.copy(movieId = "43"), items[2].children())
        assertEquals(MediaKind.EPISODE, items[3].kind)
        assertEquals(found.copy(episodeId = "44"), items[3].children())
    }

    @Test
    fun `a numbered episode with nothing to play it through neither plays nor opens`() {
        // Not something the parser makes: a title put together by hand, or kept from before.
        val show = MediaItem(MediaSection.VOD, "41", "Season 1", "", MediaKind.SERIES, vod, episodes = listOf(1, 2))
        val episode = show.episodeItems().first()
        assertEquals("41:1", episode.id)
        assertFalse(episode.playable)
        assertNull(episode.children(), "41:1 is an id made up here: the portal has no such episode to look up")
    }

    @Test
    fun `what a found title holds is asked for by the title, not by the search`() {
        val found = MediaQuery(MediaSection.VOD, search = "night")
        val series = Parse.mediaPage(js("vod_page.json"), found, base).items[1]
        assertEquals(found, series.parent)

        val seasons = series.children()!!
        assertEquals(MediaQuery(MediaSection.VOD, movieId = "502"), seasons)
        val season = Parse.mediaPage(js("series_seasons.json"), seasons, base).items[0]
        assertEquals(MediaQuery(MediaSection.VOD, movieId = "502", seasonId = "502:1"), season.children())

        // Reached through a category, the same lists are asked for, category and all.
        val listed = Parse.mediaPage(js("vod_page.json"), vod, base).items[1]
        assertEquals(vod.copy(movieId = "502"), listed.children())
    }

    private val season = MediaQuery(MediaSection.SERIES, movieId = "77", seasonId = "77:1")

    private fun parse(json: String): JsonElement = (readReply(200, json) as Reply.Payload).js

    @Test
    fun `episodes listed with one cmd between them are told apart by number`() {
        val js = parse(
            """{"js":{"total_items":3,"max_page_items":14,"data":[
            {"id":"a","name":"Pilot","is_episode":1,"cmd":"c2Vhc29u"},
            {"id":"b","name":"Second","is_episode":1,"cmd":"c2Vhc29u","series_number":"7"},
            {"id":"c","name":"Third","is_episode":1,"cmd":"c2Vhc29u"}]}}""",
        )
        val items = Parse.mediaPage(js, season, base).items
        // The portal's own number where it gives one; otherwise the place in the list.
        assertEquals(listOf(1, 7, 3), items.map { it.episode })
        assertEquals(listOf("a", "b", "c"), items.map { it.id })
        assertTrue(items.all { it.playable })
    }

    @Test
    fun `an episode's files are asked for by the number the portal gave the episode`() {
        val within = MediaQuery(MediaSection.VOD, categoryId = "10", movieId = "247", seasonId = "675")
        val episodes = Parse.mediaPage(
            parse(
                """{"js":{"total_items":2,"max_page_items":14,"data":[
                {"id":"1387","name":"Episode 10. One Last Con","is_episode":true,"series_number":"10","series":["10","9"]},
                {"id":"1388","name":"Episode 9. Thunder Away","is_episode":true,"series_number":"9","series":["10","9"]}]}}""",
            ),
            within, base,
        ).items
        // The episodes open, and are not themselves asked for by number.
        assertEquals(listOf(null, null), episodes.map { it.episode })
        val files = episodes[1].children()!!
        assertEquals(within.copy(episodeId = "1388", episodeNumber = 9), files)
        val file = Parse.mediaPage(
            parse("""{"js":{"total_items":1,"max_page_items":14,"data":[{"id":"1700","video_id":"247","series_id":"1388","name":"English / 1080","is_file":true,"cmd":"/media/file_1700.mpg"}]}}"""),
            files, base,
        ).items.single()
        assertTrue(file.playable)
        assertEquals(9, file.episode)
    }

    @Test
    fun `an episode the portal gave no number opens into files asked for as they are`() {
        // series_episodes.json: the second episode opens into files, and has no number.
        val files = Parse.mediaPage(js("series_episodes.json"), season, base).items[1].children()!!
        assertNull(files.episodeNumber)
        val file = Parse.mediaPage(parse("""{"js":{"data":[{"id":"7001","name":"HD","cmd":"/media/file_7001.mpg"}]}}"""), files, base).items.single()
        assertNull(file.episode)
        // A season is not asked for by the number of an episode left behind.
        val left = MediaItem(
            MediaSection.VOD, "675", "Season 2", cmd = null, kind = MediaKind.SEASON,
            parent = MediaQuery(MediaSection.VOD, movieId = "247", seasonId = "1", episodeId = "2", episodeNumber = 3),
        )
        assertEquals(MediaQuery(MediaSection.VOD, movieId = "247", seasonId = "675"), left.children())
    }

    @Test
    fun `a later page of such episodes counts on from the pages before it`() {
        val js = parse(
            """{"js":{"total_items":16,"max_page_items":14,"data":[
            {"id":"o","name":"Fifteen","is_episode":1,"cmd":"c2Vhc29u"},
            {"id":"p","name":"Sixteen","is_episode":1,"cmd":"c2Vhc29u"}]}}""",
        )
        assertEquals(listOf(15, 16), Parse.mediaPage(js, season, base, page = 2).items.map { it.episode })
    }

    @Test
    fun `episodes with a cmd each, films and numbered episodes are left as they are`() {
        // series_episodes.json: one episode with a cmd of its own, one that opens into files.
        assertEquals(listOf(null, null), Parse.mediaPage(js("series_episodes.json"), season, base).items.map { it.episode })
        // Two films that happen to share a cmd are not episodes.
        val films = parse("""{"js":{"data":[{"id":"1","name":"A","cmd":"same"},{"id":"2","name":"B","cmd":"same"}]}}""")
        assertEquals(listOf(null, null), Parse.mediaPage(films, vod, base).items.map { it.episode })
        // An older portal's numbered episodes keep the numbers the portal listed.
        val show = Parse.mediaPage(js("vod_page.json"), vod, base).items[2]
        assertEquals(show.episodeItems(), Parse.numberSharedEpisodes(show.episodeItems().map { it to null }, firstPlace = 40))
    }

    @Test
    fun `account info keeps the fields that say something`() {
        assertEquals(
            listOf("Mac" to "00:1A:79:00:00:01", "Phone" to "Basic", "End date" to "2027-03-01 00:00:00", "Tariff plan" to "Gold"),
            Parse.accountInfo(js("account_info.json")),
        )
    }
}

class MediaLibraryTest {

    private val endpoint = "http://h/stalker_portal/server/load.php"
    private val config = PortalConfig("http://h/stalker_portal/c/", Fixtures.identity, resolvedEndpoint = endpoint)

    private fun portal(extra: suspend (Seen) -> HttpResponse?): FakePortal =
        FakePortal { call -> extra(call) ?: FakePortal.defaultRoute(call) }

    @Test
    fun `categories and a page are asked for with the section's type`() = runTest {
        val fake = portal {
            when (it.action) {
                "get_categories" -> FakePortal.ok("vod_categories.json")
                "get_ordered_list" -> FakePortal.ok("vod_page.json")
                else -> null
            }
        }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }

        assertEquals(4 - 1, s.categories(MediaSection.VOD).getOrThrow().size)
        val page = s.items(MediaQuery(MediaSection.VOD, categoryId = "12"), page = 2).getOrThrow()
        assertEquals(3, page.items.size)

        val list = fake.seen.last { it.action == "get_ordered_list" }.query
        assertEquals("vod", list["type"])
        assertEquals("12", list["category"])
        assertEquals("*", list["genre"])
        assertEquals("*", list["abc"])
        assertEquals("2", list["p"])
        assertEquals("0", list["movie_id"])
        assertEquals("Bearer TOKEN-ONE", fake.seen.last().headers["Authorization"])
    }

    @Test
    fun `a section the portal does not run fails as not offered`() = runTest {
        val fake = portal { if (it.action == "get_categories") HttpResponse(200, """{"js":""}""") else null }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        assertEquals(PortalError.NotOffered, s.categories(MediaSection.SERIES).portalError())
    }

    @Test
    fun `a category the portal sends nothing for is empty`() = runTest {
        val fake = portal { if (it.action == "get_ordered_list") HttpResponse(200, """{"js":null}""") else null }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        val page = s.items(MediaQuery(MediaSection.VOD, categoryId = "12"), 1).getOrThrow()
        assertEquals(0, page.items.size)
        assertEquals(0, page.total)
    }

    @Test
    fun `a section without categories asks for none`() = runTest {
        val fake = portal { if (it.action == "get_ordered_list") FakePortal.ok("radio_list.json") else null }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        assertEquals(emptyList<MediaCategory>(), s.categories(MediaSection.RADIO).getOrThrow())
        s.items(MediaQuery(MediaSection.RADIO), 1).getOrThrow()
        assertFalse(fake.actions().contains("get_categories"))
        assertNull(fake.seen.last().query["category"])
    }

    @Test
    fun `a series' seasons are asked for by movie id`() = runTest {
        val fake = portal { if (it.action == "get_ordered_list") FakePortal.ok("series_seasons.json") else null }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        s.items(MediaQuery(MediaSection.SERIES, categoryId = "3", movieId = "502"), 1).getOrThrow()
        val q = fake.seen.last().query
        assertEquals("series", q["type"])
        assertEquals("502", q["movie_id"])
        assertEquals("0", q["season_id"])
    }

    @Test
    fun `a series found by searching is opened without the search`() = runTest {
        val fake = portal { if (it.action == "get_ordered_list") FakePortal.ok(if (it.query["movie_id"] == "0") "vod_page.json" else "series_seasons.json") else null }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        val series = s.items(MediaQuery(MediaSection.VOD, search = "night"), 1).getOrThrow().items[1]
        assertEquals("night", fake.seen.last().query["search"])

        s.items(series.children()!!, 1).getOrThrow()
        val q = fake.seen.last().query
        assertEquals("502", q["movie_id"])
        assertNull(q["search"], "sent both, a portal may answer the search again and not the series")
    }

    @Test
    fun `an album's tracks come from get_track_list`() = runTest {
        val fake = portal { if (it.action == "get_track_list") FakePortal.ok("radio_list.json") else null }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        s.items(MediaQuery(MediaSection.AUDIO_CLUB, albumId = "77"), 1).getOrThrow()
        assertEquals("77", fake.seen.last().query["album_id"])
        assertEquals("audioclub", fake.seen.last().query["type"])
    }

    @Test
    fun `nothing to play for a film's cmd asks again by its id`() = runTest {
        val fake = portal {
            if (it.action != "create_link") return@portal null
            if (it.query["cmd"] == "/media/42.mpg") FakePortal.ok("create_link.json")
            else HttpResponse(200, """{"js":{"cmd":"","error":"nothing_to_play"}}""")
        }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        val film = MediaItem(MediaSection.VOD, "42", "Film", cmd = "eyJ0eXBlIjoibW92aWUifQ==", kind = MediaKind.PLAYABLE, parent = MediaQuery(MediaSection.VOD))
        val stream = s.mediaStream(film).getOrThrow()
        assertTrue(stream.url.startsWith("http://stream.example.invalid/"))
        assertEquals(listOf("eyJ0eXBlIjoibW92aWUifQ==", "/media/42.mpg"), fake.seen.filter { it.action == "create_link" }.map { it.query["cmd"] })
    }

    @Test
    fun `a film kept as files plays its first video file`() = runTest {
        val fake = portal {
            when {
                it.action == "get_ordered_list" && it.query["movie_id"] == "958835" -> HttpResponse(
                    200,
                    """{"js":{"total_items":3,"data":[{"id":"7000","name":"English","type":"subtitle","cmd":"/media/file_7000.mpg"},{"id":"7001","name":"HD","type":"video","cmd":"/media/file_7001.mpg"},{"id":"7002","name":"SD","cmd":"/media/file_7002.mpg"}]}}""",
                )
                it.action == "create_link" && it.query["cmd"] == "/media/file_7001.mpg" -> FakePortal.ok("create_link.json")
                it.action == "create_link" -> HttpResponse(200, """{"js":{"cmd":"","error":"nothing_to_play"}}""")
                else -> null
            }
        }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        val film = MediaItem(MediaSection.VOD, "958835", "Film", cmd = "/media/958835.mpg", kind = MediaKind.PLAYABLE, parent = MediaQuery(MediaSection.VOD))
        assertTrue(s.mediaStream(film).getOrThrow().url.startsWith("http://stream.example.invalid/"))
        assertEquals(listOf("/media/958835.mpg", "/media/file_7001.mpg"), fake.seen.filter { it.action == "create_link" }.map { it.query["cmd"] })
    }

    @Test
    fun `a list that is not the film's files is not played`() = runTest {
        val fake = portal {
            when (it.action) {
                // A portal that ignores movie_id: some other titles.
                "get_ordered_list" -> FakePortal.ok("vod_page.json")
                "create_link" -> HttpResponse(200, """{"js":{"cmd":"","error":"nothing_to_play"}}""")
                else -> null
            }
        }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        val film = MediaItem(MediaSection.VOD, "958835", "Film", cmd = "/media/958835.mpg", kind = MediaKind.PLAYABLE, parent = MediaQuery(MediaSection.VOD))
        assertEquals(PortalError.NoStream("nothing_to_play"), s.mediaStream(film).portalError())
        assertEquals(1, fake.seen.count { it.action == "create_link" })
    }

    @Test
    fun `nothing to play either way says so`() = runTest {
        val fake = portal {
            if (it.action == "create_link") HttpResponse(200, """{"js":{"cmd":"","error":"nothing_to_play"}}""") else null
        }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        val film = MediaItem(MediaSection.VOD, "42", "Film", cmd = "/media/42.mpg", kind = MediaKind.PLAYABLE, parent = MediaQuery(MediaSection.VOD))
        assertEquals(PortalError.NoStream("nothing_to_play"), s.mediaStream(film).portalError())
        assertEquals(1, fake.seen.count { it.action == "create_link" })
    }

    @Test
    fun `a film's link comes from create_link`() = runTest {
        val fake = portal { if (it.action == "create_link") FakePortal.ok("vod_link.json") else null }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        val film = MediaItem(MediaSection.VOD, "501", "Film", "eyJ0eXBlIjoibW92aWUifQ==", MediaKind.PLAYABLE, MediaQuery(MediaSection.VOD))
        val stream = s.mediaStream(film).getOrThrow()
        assertEquals("http://vod.example.invalid/movie/501.mp4?token=abc", stream.url)
        val q = fake.seen.last().query
        assertEquals("vod", q["type"])
        assertEquals("eyJ0eXBlIjoibW92aWUifQ==", q["cmd"])
        assertEquals("", q["series"])
    }

    @Test
    fun `a numbered episode asks create_link for its number, through the VOD module`() = runTest {
        val fake = portal { if (it.action == "create_link") FakePortal.ok("vod_link.json") else null }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        val show = MediaItem(MediaSection.SERIES, "503", "Show", "/media/503.mpg", MediaKind.SERIES, MediaQuery(MediaSection.SERIES), episodes = listOf(1, 2))
        s.mediaStream(show.episodeItems()[1]).getOrThrow()
        val q = fake.seen.last().query
        assertEquals("vod", q["type"])
        assertEquals("2", q["series"])
    }

    @Test
    fun `an episode that shares its season's cmd asks create_link for its number`() = runTest {
        val fake = portal {
            when (it.action) {
                "get_ordered_list" -> HttpResponse(
                    200,
                    """{"js":{"total_items":3,"max_page_items":14,"data":[
                    {"id":"a","name":"Episode 1","is_episode":1,"cmd":"c2Vhc29u"},
                    {"id":"b","name":"Episode 2","is_episode":1,"cmd":"c2Vhc29u"},
                    {"id":"c","name":"Episode 3","is_episode":1,"cmd":"c2Vhc29u"}]}}""",
                )
                "create_link" -> FakePortal.ok("vod_link.json")
                else -> null
            }
        }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        val episodes = s.items(MediaQuery(MediaSection.SERIES, movieId = "77", seasonId = "77:1"), page = 1).getOrThrow().items
        s.mediaStream(episodes[2]).getOrThrow()
        val q = fake.seen.last().query
        assertEquals("c2Vhc29u", q["cmd"])
        assertEquals("3", q["series"], "without the number the portal plays the first episode, whichever was chosen")
    }

    @Test
    fun `an episode's file asks create_link for the episode's number`() = runTest {
        val fake = portal {
            when (it.action) {
                "get_ordered_list" -> HttpResponse(
                    200,
                    if (it.query["episode_id"] == "0") {
                        """{"js":{"total_items":1,"max_page_items":14,"data":[{"id":"1388","name":"Episode 9","is_episode":true,"series_number":"9"}]}}"""
                    } else {
                        """{"js":{"total_items":1,"max_page_items":14,"data":[{"id":"1700","name":"English / 1080","is_file":true,"cmd":"/media/file_1700.mpg"}]}}"""
                    },
                )
                "create_link" -> FakePortal.ok("vod_link.json")
                else -> null
            }
        }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        val episode = s.items(MediaQuery(MediaSection.VOD, movieId = "247", seasonId = "675"), page = 1).getOrThrow().items.single()
        val file = s.items(episode.children()!!, page = 1).getOrThrow().items.single()
        s.mediaStream(file).getOrThrow()
        val q = fake.seen.last().query
        assertEquals("/media/file_1700.mpg", q["cmd"])
        assertEquals("9", q["series"], "without the number the portal plays the same episode, whichever was chosen")
    }

    @Test
    fun `an episode's file that will not play is not asked about as a film`() = runTest {
        val fake = portal {
            when (it.action) {
                // Asked for film 7001 or its files, a portal would hand over some other title.
                "get_ordered_list" -> FakePortal.ok("vod_page.json")
                "create_link" -> if (it.query["cmd"] == "/media/file_7001.mpg") HttpResponse(200, """{"js":{"cmd":"","error":"nothing_to_play"}}""") else FakePortal.ok("create_link.json")
                else -> null
            }
        }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        val file = MediaItem(
            MediaSection.VOD, "7001", "HD", cmd = "/media/file_7001.mpg", kind = MediaKind.PLAYABLE,
            parent = MediaQuery(MediaSection.VOD, movieId = "502", seasonId = "502:1", episodeId = "9002"),
        )
        assertEquals(PortalError.NoStream("nothing_to_play"), s.mediaStream(file).portalError())
        assertEquals(listOf("/media/file_7001.mpg"), fake.seen.filter { it.action == "create_link" }.map { it.query["cmd"] })
        assertTrue(fake.seen.none { it.action == "get_ordered_list" })
    }

    @Test
    fun `a station plays its own cmd`() = runTest {
        val fake = portal { null }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        val station = MediaItem(MediaSection.RADIO, "7", "FM", "ffmpeg http://r/fm.mp3", MediaKind.PLAYABLE, MediaQuery(MediaSection.RADIO))
        assertEquals("http://r/fm.mp3", s.mediaStream(station).getOrThrow().url)
        assertFalse(fake.actions().contains("create_link"))
    }

    @Test
    fun `a film whose create_link fails plays its cmd if that is a link`() = runTest {
        val fake = portal { if (it.action == "create_link") HttpResponse(200, """{"js":{"cmd":""}}""") else null }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        val film = MediaItem(MediaSection.VOD, "1", "F", "ffmpeg http://v/1.mp4", MediaKind.PLAYABLE, MediaQuery(MediaSection.VOD))
        assertEquals("http://v/1.mp4", s.mediaStream(film).getOrThrow().url)
    }

    @Test
    fun `asking a series for a link is a programmer error`() = runTest {
        val s = StalkerPortal(config, portal { null }).also { it.open().getOrThrow() }
        val series = MediaItem(MediaSection.VOD, "1", "S", "", MediaKind.SERIES, MediaQuery(MediaSection.VOD))
        assertThrows<IllegalArgumentException> { s.mediaStream(series) }
    }

    @Test
    fun `account info`() = runTest {
        val fake = portal { if (it.action == "get_main_info") FakePortal.ok("account_info.json") else null }
        val s = StalkerPortal(config, fake).also { it.open().getOrThrow() }
        assertEquals("Gold", s.accountInfo().getOrThrow().toMap()["Tariff plan"])
        assertEquals("account_info", fake.seen.last().query["type"])
    }
}
