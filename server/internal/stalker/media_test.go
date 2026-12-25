package stalker

import (
	"strings"
	"testing"
)

// Reading media lists.

var vod = Query{Section: VOD, CategoryID: "12"}

const mediaBase = "http://h:8080/stalker_portal"

// A season of a series, reached through the series section.
var seasonQuery = Query{Section: Series, MovieID: "77", SeasonID: "77:1"}

// mediaPage is a payload read as page of q.
func mediaPage(t testing.TB, js any, q Query, page int) Page {
	t.Helper()
	p, err := parseMediaPage(js, q, mediaBase, page)
	noError(t, err)
	return p
}

// children is the list item opens into; it ends the test if it opens into none.
func children(t testing.TB, item Item) Query {
	t.Helper()
	q, opens := item.Children()
	if !opens {
		t.Fatalf("%s %s opens into nothing", item.Kind, item.ID)
	}
	return q
}

// noChildren checks item opens into no list.
func noChildren(t testing.TB, item Item, what ...string) {
	t.Helper()
	if q, opens := item.Children(); opens {
		t.Errorf("%s%s %s opens into %+v, want nothing", label(what), item.Kind, item.ID, q)
	}
}

// episodeNumbers is the number each item asks create_link for; 0 for none.
func episodeNumbers(items []Item) []int {
	out := make([]int, len(items))
	for i, it := range items {
		out[i] = it.Episode
	}
	return out
}

func allPlayable(items []Item) bool {
	for _, it := range items {
		if !it.Playable() {
			return false
		}
	}
	return len(items) > 0
}

func TestParseCategoriesReadIDsOfEitherTypeAndSkipTheBroken(t *testing.T) {
	categories, err := parseCategories(js(t, "vod_categories.json"))
	noError(t, err)
	equal(t, categories, []Category{{ID: "*", Title: "All"}, {ID: "12", Title: "Action"}, {ID: "13", Title: "Drama"}})
}

func TestParseAFilmIsReadWithWhatADetailsPageNeeds(t *testing.T) {
	page := mediaPage(t, js(t, "vod_page.json"), vod, 1)
	isTrue(t, page.TotalKnown, "a total")
	equal(t, page.Total, 42)
	equal(t, page.PageSize, 14)
	equal(t, ids(page.Items), []string{"501", "502", "503"})

	film := page.Items[0]
	equal(t, film.Kind, KindPlayable)
	isTrue(t, film.Playable())
	noChildren(t, film)
	equal(t, film.Name, "The Long Harbour")
	equal(t, film.Year, "2019")
	equal(t, film.Rating, "7.1")
	equal(t, film.Duration, "112 min")
	equal(t, film.Genres, "Drama, Thriller")
	equal(t, film.People, "Director: A. Smith\nCast: B. Jones, C. Wu")
	equal(t, film.Poster, "http://h:8080/stalker_portal/screenshots/501.jpg", "a relative poster is made absolute")
	isFalse(t, film.Section.Live())
	equal(t, film.Parent, vod)
}

func TestParseASeriesOpensIntoItsSeasonsASeasonIntoEpisodesAnEpisodeWithoutACmdIntoFiles(t *testing.T) {
	series := mediaPage(t, js(t, "vod_page.json"), vod, 1).Items[1]
	equal(t, series.Kind, KindSeries)
	isFalse(t, series.Playable())
	equal(t, series.Year, "", "N/A is no year")
	equal(t, series.Rating, "")
	equal(t, series.Duration, "")
	seasonsQuery := children(t, series)
	equal(t, seasonsQuery, Query{Section: VOD, CategoryID: "12", MovieID: "502"})

	season := mediaPage(t, js(t, "series_seasons.json"), seasonsQuery, 1).Items[0]
	equal(t, season.Kind, KindSeason)
	episodesQuery := children(t, season)
	equal(t, episodesQuery, Query{Section: VOD, CategoryID: "12", MovieID: "502", SeasonID: "502:1"})

	episodes := mediaPage(t, js(t, "series_episodes.json"), episodesQuery, 1).Items
	isTrue(t, episodes[0].Playable())
	noChildren(t, episodes[0])
	isFalse(t, episodes[1].Playable())
	equal(t, children(t, episodes[1]),
		Query{Section: VOD, CategoryID: "12", MovieID: "502", SeasonID: "502:1", EpisodeID: "9002"})
}

func TestParseAnOlderPortalsNumberedEpisodesPlayByNumber(t *testing.T) {
	show := mediaPage(t, js(t, "vod_page.json"), vod, 1).Items[2]
	equal(t, show.Kind, KindSeries)
	equal(t, show.Episodes, []int{1, 2, 3})
	noChildren(t, show)
	equal(t, show.Year, "", "0 is no year")
	eps := show.EpisodeItems()
	equal(t, names(eps), []string{"Episode 1", "Episode 2", "Episode 3"})
	equal(t, eps[1].Episode, 2)
	equal(t, eps[1].Cmd, "/media/503.mpg")
	isTrue(t, allPlayable(eps))
}

func TestParseARadioStationIsLive(t *testing.T) {
	stations := mediaPage(t, js(t, "radio_list.json"), Query{Section: Radio}, 1).Items
	equal(t, len(stations), 1)
	isTrue(t, stations[0].Playable())
	isTrue(t, stations[0].Section.Live())
}

func TestParseABareListIsAPage(t *testing.T) {
	page := mediaPage(t, value(t, `[{"id":"1","name":"Song","cmd":"http://k/1.mp4"}]`), Query{Section: Karaoke}, 1)
	equal(t, names(page.Items), []string{"Song"})
}

func TestParseATitleThatListsEpisodeNumbersAndGivesNoCmdOpensAsWhatItIs(t *testing.T) {
	found := Query{Section: VOD, MovieID: "40"}
	items := mediaPage(t, payload(t, `{"js":{"data":[
		{"id":"41","name":"Season 1","is_season":1,"cmd":"","series":[3,2,1]},
		{"id":"42","name":"Season 2","is_season":1,"cmd":"c2Vhc29u","series":[2,1]},
		{"id":"43","name":"Loose Show","series":[1,2]},
		{"id":"44","name":"Episode 9","is_episode":1,"series":[1]}]}}`), found, 1).Items

	// Nothing to ask for its episodes through: the portal lists them, as for any season.
	bare := items[0]
	equal(t, bare.Kind, KindSeason)
	equal(t, len(bare.Episodes), 0)
	equal(t, len(bare.EpisodeItems()), 0)
	equal(t, children(t, bare), Query{Section: VOD, MovieID: "40", SeasonID: "41"})

	// With a cmd, its numbers are episodes that play through it, as before.
	numbered := items[1]
	equal(t, numbered.Episodes, []int{2, 1})
	noChildren(t, numbered)
	isTrue(t, allPlayable(numbered.EpisodeItems()))

	// Unflagged, it can only be a series; an episode opens into its files.
	equal(t, items[2].Kind, KindSeries)
	equal(t, children(t, items[2]), Query{Section: VOD, MovieID: "43"})
	equal(t, items[3].Kind, KindEpisode)
	equal(t, children(t, items[3]), Query{Section: VOD, MovieID: "40", EpisodeID: "44"})
}

func TestANumberedEpisodeWithNothingToPlayItThroughNeitherPlaysNorOpens(t *testing.T) {
	// Not something the parser makes: a title put together by hand, or kept from before.
	show := Item{Section: VOD, ID: "41", Name: "Season 1", Cmd: "", Kind: KindSeries, Parent: vod, Episodes: []int{1, 2}}
	episode := show.EpisodeItems()[0]
	equal(t, episode.ID, "41:1")
	isFalse(t, episode.Playable())
	noChildren(t, episode, "41:1 is an id made up here: the portal has no such episode to look up")
}

func TestParseWhatAFoundTitleHoldsIsAskedForByTheTitleNotByTheSearch(t *testing.T) {
	found := Query{Section: VOD, Search: "night"}
	series := mediaPage(t, js(t, "vod_page.json"), found, 1).Items[1]
	equal(t, series.Parent, found)

	seasons := children(t, series)
	equal(t, seasons, Query{Section: VOD, MovieID: "502"})
	season := mediaPage(t, js(t, "series_seasons.json"), seasons, 1).Items[0]
	equal(t, children(t, season), Query{Section: VOD, MovieID: "502", SeasonID: "502:1"})

	// Reached through a category, the same lists are asked for, category and all.
	listed := mediaPage(t, js(t, "vod_page.json"), vod, 1).Items[1]
	equal(t, children(t, listed), Query{Section: VOD, CategoryID: "12", MovieID: "502"})
}

func TestParseEpisodesListedWithOneCmdBetweenThemAreToldApartByNumber(t *testing.T) {
	items := mediaPage(t, payload(t, `{"js":{"total_items":3,"max_page_items":14,"data":[
		{"id":"a","name":"Pilot","is_episode":1,"cmd":"c2Vhc29u"},
		{"id":"b","name":"Second","is_episode":1,"cmd":"c2Vhc29u","series_number":"7"},
		{"id":"c","name":"Third","is_episode":1,"cmd":"c2Vhc29u"}]}}`), seasonQuery, 1).Items
	// The portal's own number where it gives one; otherwise the place in the list.
	equal(t, episodeNumbers(items), []int{1, 7, 3})
	equal(t, ids(items), []string{"a", "b", "c"})
	isTrue(t, allPlayable(items))
}

func TestParseALaterPageOfSuchEpisodesCountsOnFromThePagesBeforeIt(t *testing.T) {
	items := mediaPage(t, payload(t, `{"js":{"total_items":16,"max_page_items":14,"data":[
		{"id":"o","name":"Fifteen","is_episode":1,"cmd":"c2Vhc29u"},
		{"id":"p","name":"Sixteen","is_episode":1,"cmd":"c2Vhc29u"}]}}`), seasonQuery, 2).Items
	equal(t, episodeNumbers(items), []int{15, 16})
}

func TestParseEpisodesWithACmdEachFilmsAndNumberedEpisodesAreLeftAsTheyAre(t *testing.T) {
	// series_episodes.json: one episode with a cmd of its own, one that opens into files.
	equal(t, episodeNumbers(mediaPage(t, js(t, "series_episodes.json"), seasonQuery, 1).Items), []int{0, 0})
	// Two films that happen to share a cmd are not episodes.
	films := payload(t, `{"js":{"data":[{"id":"1","name":"A","cmd":"same"},{"id":"2","name":"B","cmd":"same"}]}}`)
	equal(t, episodeNumbers(mediaPage(t, films, vod, 1).Items), []int{0, 0})
	// An older portal's numbered episodes keep the numbers the portal listed.
	show := mediaPage(t, js(t, "vod_page.json"), vod, 1).Items[2]
	var listed []numbered
	for _, episode := range show.EpisodeItems() {
		listed = append(listed, numbered{item: episode})
	}
	equal(t, len(listed), 3)
	equal(t, numberSharedEpisodes(listed, 40), show.EpisodeItems())
}

func TestParseAccountInfoKeepsTheFieldsThatSaySomething(t *testing.T) {
	equal(t, parseAccountInfo(replyOf(t, fixture(t, "account_info.json")).raw), []Field{
		{Name: "Mac", Value: "00:1A:79:00:00:01"},
		{Name: "Phone", Value: "Basic"},
		{Name: "End date", Value: "2027-03-01 00:00:00"},
		{Name: "Tariff plan", Value: "Gold"},
	})
}

// Asking a portal for media.

const nothingToPlay = `{"js":{"cmd":"","error":"nothing_to_play"}}`

// filmOf is a film of the video club's own list.
func filmOf(id, cmd string) Item {
	return Item{Section: VOD, ID: id, Name: "Film", Cmd: cmd, Kind: KindPlayable, Parent: Query{Section: VOD}}
}

func TestCategoriesAndAPageAreAskedForWithTheSectionsType(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		switch c.action() {
		case "get_categories":
			return withFixture("vod_categories.json")
		case "get_ordered_list":
			return withFixture("vod_page.json")
		}
		return nil
	})
	p := openPortal(t, fake)

	categories, err := p.Categories(ctx, VOD)
	noError(t, err)
	equal(t, len(categories), 4-1)
	page, err := p.Items(ctx, Query{Section: VOD, CategoryID: "12"}, 2)
	noError(t, err)
	equal(t, len(page.Items), 3)

	lists := fake.asked("get_ordered_list")
	list := lists[len(lists)-1].Query
	equal(t, list["type"], "vod")
	equal(t, list["category"], "12")
	equal(t, list["genre"], "*")
	equal(t, list["abc"], "*")
	equal(t, list["p"], "2")
	equal(t, list["movie_id"], "0")
	equal(t, fake.last().Headers["Authorization"], "Bearer TOKEN-ONE")
}

func TestASectionThePortalDoesNotRunFailsAsNotOffered(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "get_categories" {
			return withStatus(200, `{"js":""}`)
		}
		return nil
	})
	_, err := openPortal(t, fake).Categories(ctx, Series)
	wantKind(t, err, NotOffered)
}

func TestACategoryThePortalSendsNothingForIsEmpty(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "get_ordered_list" {
			return withStatus(200, `{"js":null}`)
		}
		return nil
	})
	page, err := openPortal(t, fake).Items(ctx, Query{Section: VOD, CategoryID: "12"}, 1)
	noError(t, err)
	equal(t, len(page.Items), 0)
	isTrue(t, page.TotalKnown, "a total of nothing, not a total not given")
	equal(t, page.Total, 0)
}

func TestASectionWithoutCategoriesAsksForNone(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "get_ordered_list" {
			return withFixture("radio_list.json")
		}
		return nil
	})
	p := openPortal(t, fake)
	categories, err := p.Categories(ctx, Radio)
	noError(t, err)
	equal(t, len(categories), 0)
	_, err = p.Items(ctx, Query{Section: Radio}, 1)
	noError(t, err)
	equal(t, fake.count("get_categories"), 0)
	_, sent := fake.last().Query["category"]
	isFalse(t, sent, "category")
}

func TestASeriesSeasonsAreAskedForByMovieID(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "get_ordered_list" {
			return withFixture("series_seasons.json")
		}
		return nil
	})
	_, err := openPortal(t, fake).Items(ctx, Query{Section: Series, CategoryID: "3", MovieID: "502"}, 1)
	noError(t, err)
	q := fake.last().Query
	equal(t, q["type"], "series")
	equal(t, q["movie_id"], "502")
	equal(t, q["season_id"], "0")
}

func TestASeriesFoundBySearchingIsOpenedWithoutTheSearch(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() != "get_ordered_list" {
			return nil
		}
		if c.Query["movie_id"] == "0" {
			return withFixture("vod_page.json")
		}
		return withFixture("series_seasons.json")
	})
	p := openPortal(t, fake)
	page, err := p.Items(ctx, Query{Section: VOD, Search: "night"}, 1)
	noError(t, err)
	series := page.Items[1]
	equal(t, fake.last().Query["search"], "night")

	_, err = p.Items(ctx, children(t, series), 1)
	noError(t, err)
	q := fake.last().Query
	equal(t, q["movie_id"], "502")
	_, sent := q["search"]
	isFalse(t, sent, "sent both, a portal may answer the search again and not the series")
}

func TestAnAlbumsTracksComeFromGetTrackList(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "get_track_list" {
			return withFixture("radio_list.json")
		}
		return nil
	})
	_, err := openPortal(t, fake).Items(ctx, Query{Section: AudioClub, AlbumID: "77"}, 1)
	noError(t, err)
	equal(t, fake.last().Query["album_id"], "77")
	equal(t, fake.last().Query["type"], "audioclub")
}

func TestNothingToPlayForAFilmsCmdAsksAgainByItsID(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() != "create_link" {
			return nil
		}
		if c.Query["cmd"] == "/media/42.mpg" {
			return withFixture("create_link.json")
		}
		return withStatus(200, nothingToPlay)
	})
	stream, err := openPortal(t, fake).MediaStream(ctx, filmOf("42", "eyJ0eXBlIjoibW92aWUifQ=="))
	noError(t, err)
	isTrue(t, strings.HasPrefix(stream.URL, "http://stream.example.invalid/"), stream.URL)
	equal(t, param(fake.asked("create_link"), "cmd"), []string{"eyJ0eXBlIjoibW92aWUifQ==", "/media/42.mpg"})
}

func TestAFilmKeptAsFilesPlaysItsFirstVideoFile(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		switch {
		case c.action() == "get_ordered_list" && c.Query["movie_id"] == "958835":
			return withStatus(200, `{"js":{"total_items":3,"data":[`+
				`{"id":"7000","name":"English","type":"subtitle","cmd":"/media/file_7000.mpg"},`+
				`{"id":"7001","name":"HD","type":"video","cmd":"/media/file_7001.mpg"},`+
				`{"id":"7002","name":"SD","cmd":"/media/file_7002.mpg"}]}}`)
		case c.action() == "create_link" && c.Query["cmd"] == "/media/file_7001.mpg":
			return withFixture("create_link.json")
		case c.action() == "create_link":
			return withStatus(200, nothingToPlay)
		}
		return nil
	})
	stream, err := openPortal(t, fake).MediaStream(ctx, filmOf("958835", "/media/958835.mpg"))
	noError(t, err)
	isTrue(t, strings.HasPrefix(stream.URL, "http://stream.example.invalid/"), stream.URL)
	equal(t, param(fake.asked("create_link"), "cmd"), []string{"/media/958835.mpg", "/media/file_7001.mpg"})
}

func TestAListThatIsNotTheFilmsFilesIsNotPlayed(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		switch c.action() {
		case "get_ordered_list":
			// A portal that ignores movie_id: some other titles.
			return withFixture("vod_page.json")
		case "create_link":
			return withStatus(200, nothingToPlay)
		}
		return nil
	})
	_, err := openPortal(t, fake).MediaStream(ctx, filmOf("958835", "/media/958835.mpg"))
	wantDetail(t, err, NoStream, "nothing_to_play")
	equal(t, fake.count("create_link"), 1)
}

func TestNothingToPlayEitherWaySaysSo(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "create_link" {
			return withStatus(200, nothingToPlay)
		}
		return nil
	})
	_, err := openPortal(t, fake).MediaStream(ctx, filmOf("42", "/media/42.mpg"))
	wantDetail(t, err, NoStream, "nothing_to_play")
	equal(t, fake.count("create_link"), 1)
}

func TestAFilmsLinkComesFromCreateLink(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "create_link" {
			return withFixture("vod_link.json")
		}
		return nil
	})
	stream, err := openPortal(t, fake).MediaStream(ctx, filmOf("501", "eyJ0eXBlIjoibW92aWUifQ=="))
	noError(t, err)
	equal(t, stream.URL, "http://vod.example.invalid/movie/501.mp4?token=abc")
	q := fake.last().Query
	equal(t, q["type"], "vod")
	equal(t, q["cmd"], "eyJ0eXBlIjoibW92aWUifQ==")
	series, sent := q["series"]
	isTrue(t, sent, "series is sent even when empty")
	equal(t, series, "")
}

func TestANumberedEpisodeAsksCreateLinkForItsNumberThroughTheVODModule(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "create_link" {
			return withFixture("vod_link.json")
		}
		return nil
	})
	show := Item{
		Section: Series, ID: "503", Name: "Show", Cmd: "/media/503.mpg", Kind: KindSeries,
		Parent: Query{Section: Series}, Episodes: []int{1, 2},
	}
	_, err := openPortal(t, fake).MediaStream(ctx, show.EpisodeItems()[1])
	noError(t, err)
	q := fake.last().Query
	equal(t, q["type"], "vod")
	equal(t, q["series"], "2")
}

func TestAnEpisodeThatSharesItsSeasonsCmdAsksCreateLinkForItsNumber(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		switch c.action() {
		case "get_ordered_list":
			return withStatus(200, `{"js":{"total_items":3,"max_page_items":14,"data":[
				{"id":"a","name":"Episode 1","is_episode":1,"cmd":"c2Vhc29u"},
				{"id":"b","name":"Episode 2","is_episode":1,"cmd":"c2Vhc29u"},
				{"id":"c","name":"Episode 3","is_episode":1,"cmd":"c2Vhc29u"}]}}`)
		case "create_link":
			return withFixture("vod_link.json")
		}
		return nil
	})
	p := openPortal(t, fake)
	page, err := p.Items(ctx, seasonQuery, 1)
	noError(t, err)
	_, err = p.MediaStream(ctx, page.Items[2])
	noError(t, err)
	q := fake.last().Query
	equal(t, q["cmd"], "c2Vhc29u")
	equal(t, q["series"], "3", "without the number the portal plays the first episode, whichever was chosen")
}

func TestAnEpisodesFileThatWillNotPlayIsNotAskedAboutAsAFilm(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		switch c.action() {
		case "get_ordered_list":
			// Asked for film 7001 or its files, a portal would hand over some other title.
			return withFixture("vod_page.json")
		case "create_link":
			if c.Query["cmd"] == "/media/file_7001.mpg" {
				return withStatus(200, nothingToPlay)
			}
			return withFixture("create_link.json")
		}
		return nil
	})
	file := Item{
		Section: VOD, ID: "7001", Name: "HD", Cmd: "/media/file_7001.mpg", Kind: KindPlayable,
		Parent: Query{Section: VOD, MovieID: "502", SeasonID: "502:1", EpisodeID: "9002"},
	}
	_, err := openPortal(t, fake).MediaStream(ctx, file)
	wantDetail(t, err, NoStream, "nothing_to_play")
	equal(t, param(fake.asked("create_link"), "cmd"), []string{"/media/file_7001.mpg"})
	equal(t, fake.count("get_ordered_list"), 0)
}

func TestAStationPlaysItsOwnCmd(t *testing.T) {
	fake := newFakePortal(t, nil)
	station := Item{
		Section: Radio, ID: "7", Name: "FM", Cmd: "ffmpeg http://r/fm.mp3", Kind: KindPlayable,
		Parent: Query{Section: Radio},
	}
	stream, err := openPortal(t, fake).MediaStream(ctx, station)
	noError(t, err)
	equal(t, stream.URL, "http://r/fm.mp3")
	equal(t, fake.count("create_link"), 0)
}

func TestAFilmWhoseCreateLinkFailsPlaysItsCmdIfThatIsALink(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "create_link" {
			return withStatus(200, `{"js":{"cmd":""}}`)
		}
		return nil
	})
	item := Item{
		Section: VOD, ID: "1", Name: "F", Cmd: "ffmpeg http://v/1.mp4", Kind: KindPlayable,
		Parent: Query{Section: VOD},
	}
	stream, err := openPortal(t, fake).MediaStream(ctx, item)
	noError(t, err)
	equal(t, stream.URL, "http://v/1.mp4")
}

func TestAskingASeriesForALinkIsAProgrammerError(t *testing.T) {
	fake := newFakePortal(t, nil)
	p := openPortal(t, fake)
	series := Item{Section: VOD, ID: "1", Name: "S", Cmd: "", Kind: KindSeries, Parent: Query{Section: VOD}}
	mustPanic(t, "a series does not play", func() { p.MediaStream(ctx, series) })
	equal(t, fake.count("create_link"), 0)
}

func TestAccountInfo(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "get_main_info" {
			return withFixture("account_info.json")
		}
		return nil
	})
	fields, err := openPortal(t, fake).AccountInfo(ctx)
	noError(t, err)
	byName := map[string]string{}
	for _, f := range fields {
		byName[f.Name] = f.Value
	}
	equal(t, byName["Tariff plan"], "Gold")
	equal(t, fake.last().Query["type"], "account_info")
}

// A portal that lists an episode's files, each with a cmd of its own, and
// still plays by number: asked with a file's cmd alone it plays the same
// episode whichever was chosen.
func TestAnEpisodesFilesAreAskedForByTheNumberThePortalGaveTheEpisode(t *testing.T) {
	season := Query{Section: VOD, CategoryID: "10", MovieID: "247", SeasonID: "675"}
	episodes := mediaPage(t, payload(t, `{"js":{"total_items":2,"max_page_items":14,"data":[
		{"id":"1387","name":"Episode 10. One Last Con","is_episode":true,"series_number":"10","series":["10","9"]},
		{"id":"1388","name":"Episode 9. Thunder Away","is_episode":true,"series_number":"9","series":["10","9"]}]}}`), season, 1).Items
	// The episodes open, and are not themselves asked for by number.
	equal(t, episodeNumbers(episodes), []int{0, 0})
	files := children(t, episodes[1])
	equal(t, files, Query{Section: VOD, CategoryID: "10", MovieID: "247", SeasonID: "675", EpisodeID: "1388", EpisodeNumber: 9})

	file := mediaPage(t, payload(t, `{"js":{"total_items":1,"max_page_items":14,"data":[
		{"id":"1700","video_id":"247","series_id":"1388","name":"English / 1080","is_file":true,"cmd":"/media/file_1700.mpg"}]}}`), files, 1).Items[0]
	isTrue(t, file.Playable())
	equal(t, file.Episode, 9)

	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "create_link" {
			return withFixture("create_link.json")
		}
		return nil
	})
	_, err := openPortal(t, fake).MediaStream(ctx, file)
	noError(t, err)
	equal(t, param(fake.asked("create_link"), "cmd"), []string{"/media/file_1700.mpg"})
	equal(t, param(fake.asked("create_link"), "series"), []string{"9"})
}

func TestAnEpisodeThePortalGaveNoNumberOpensIntoFilesAskedForAsTheyAre(t *testing.T) {
	// series_episodes.json: the second episode opens into files, and has no number.
	episode := mediaPage(t, js(t, "series_episodes.json"), seasonQuery, 1).Items[1]
	files := children(t, episode)
	equal(t, files.EpisodeNumber, 0)
	file := mediaPage(t, payload(t, `{"js":{"data":[{"id":"7001","name":"HD","cmd":"/media/file_7001.mpg"}]}}`), files, 1).Items[0]
	equal(t, file.Episode, 0)
	// A season is not asked for by the number of an episode left behind.
	season := Item{Section: VOD, ID: "675", Kind: KindSeason, Parent: Query{Section: VOD, MovieID: "247", SeasonID: "1", EpisodeID: "2", EpisodeNumber: 3}}
	equal(t, children(t, season), Query{Section: VOD, MovieID: "247", SeasonID: "675"})
}
