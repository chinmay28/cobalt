package stalker

import (
	"sort"
	"testing"
)

// Reading the guide, catch-up and favourites.
//
// Two of the Kotlin client's tests have nothing here to be held to:
// Programme.replayable is not ported, and neither is the Catchup that pairs a
// channel with a programme (CatchupStream takes the programme's id).

func TestParseAChannelSaysHowManyDaysItIsKeptForCatchup(t *testing.T) {
	page, err := parseChannelPage(js(t, "catchup_channels.json"))
	noError(t, err)
	var days []int
	for _, c := range page.channels {
		days = append(days, c.CatchupDays)
	}
	equal(t, days, []int{3, defaultCatchupDays, 0})
}

func TestParseAChannelWithoutArchiveFieldsHasNoCatchup(t *testing.T) {
	page, err := parseChannelPage(js(t, "all_channels.json"))
	noError(t, err)
	equal(t, len(page.channels), 3)
	for _, c := range page.channels {
		equal(t, c.CatchupDays, 0, c.Name)
	}
}

func TestParseTheFullGuideIsReadPerChannelSkippingTheEmptyAndTheUntitled(t *testing.T) {
	guide, err := parseEPGInfo(js(t, "epg_info.json"))
	noError(t, err)
	var channels []string
	for id := range guide {
		channels = append(channels, id)
	}
	sort.Strings(channels)
	equal(t, channels, []string{"101", "103"})

	news := guide["101"]
	equal(t, titles(news), []string{"Morning News", "Weather"})
	equal(t, news[0], Programme{
		Title:       "Morning News",
		StartMillis: 1_700_000_000_000,
		EndMillis:   1_700_003_600_000,
		Description: "Headlines",
		ID:          "9001",
		Archived:    true,
	})
	equal(t, news[1].Description, "", "a blank description is none")
	isFalse(t, news[1].Archived)
	equal(t, titles(guide["103"]), []string{"Cartoons"})
}

func TestParseAPortalWithNoGuideAnswersAnEmptyList(t *testing.T) {
	guide, err := parseEPGInfo(js(t, "epg_info_empty.json"))
	noError(t, err)
	equal(t, len(guide), 0)
}

func TestParseADayPageIsOrderedByStartWithItsPaging(t *testing.T) {
	page, err := parseProgrammePage(js(t, "epg_day_p1.json"))
	noError(t, err)
	equal(t, programmeIDs(page.programmes), []string{"7001", "7002"})
	isTrue(t, page.hasTotal, "a total")
	equal(t, page.total, 3)
	isTrue(t, page.hasSize, "a page size")
	equal(t, page.pageSize, 2)
}

func TestParseFavouriteIDsAreReadAsTextOnceEachWhateverTheirType(t *testing.T) {
	equal(t, parseFavouriteIDs(js(t, "fav_ids.json")), []string{"101", "103"})
}

// In Kotlin a Catchup cannot be made of a programme without an id; here the
// id is what CatchupStream is given, and an empty one is a programmer error.
func TestCatchupNeedsTheProgrammesID(t *testing.T) {
	fake := newFakePortal(t, nil)
	p := openPortal(t, fake)
	mustPanic(t, "a programme without an id", func() { p.CatchupStream(ctx, "") })
	equal(t, fake.count("create_link"), 0)
}

func TestTheFullGuideAsksForThePeriod(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "get_epg_info" {
			return withFixture("epg_info.json")
		}
		return nil
	})
	p := openPortal(t, fake)
	guide, err := p.Guide(ctx, 6)
	noError(t, err)
	equal(t, len(guide), 2)
	q := fake.last().Query
	equal(t, q["type"], "itv")
	equal(t, q["period"], "6")
}

func TestADayIsEveryPageForTheChannelAndDate(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() != "get_simple_data_table" {
			return nil
		}
		if c.Query["p"] == "1" {
			return withFixture("epg_day_p1.json")
		}
		return withFixture("epg_day_p2.json")
	})
	p := openPortal(t, fake)
	day, err := p.Day(ctx, "101", "2023-11-14")
	noError(t, err)
	equal(t, programmeIDs(day), []string{"7001", "7002", "7003"})
	asked := fake.asked("get_simple_data_table")
	equal(t, param(asked, "p"), []string{"1", "2"}, "stops once it has every item")
	equal(t, asked[0].Query["type"], "epg")
	equal(t, asked[0].Query["ch_id"], "101")
	equal(t, asked[0].Query["date"], "2023-11-14")
}

func TestADayStopsAtAShortPageOrOneThatBringsNothingNew(t *testing.T) {
	always := func(name string) func(seen) *fakeAnswer {
		return func(c seen) *fakeAnswer {
			if c.action() == "get_simple_data_table" {
				return withFixture(name)
			}
			return nil
		}
	}

	short := newFakePortal(t, always("epg_day_p2.json"))
	day, err := openPortal(t, short).Day(ctx, "101", "2023-11-14")
	noError(t, err)
	equal(t, len(day), 1)
	equal(t, short.count("get_simple_data_table"), 1)

	// A portal that ignores p and sends page one for ever.
	stuck := newFakePortal(t, always("epg_day_p1.json"))
	day, err = openPortal(t, stuck).Day(ctx, "101", "2023-11-14")
	noError(t, err)
	equal(t, len(day), 2)
	equal(t, stuck.count("get_simple_data_table"), 2)
}

func TestCatchupLinksTheProgrammeThroughTheArchive(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "create_link" && c.Query["type"] == "tv_archive" {
			return withFixture("archive_link.json")
		}
		return nil
	})
	p := openPortal(t, fake)
	stream, err := p.CatchupStream(ctx, "7001")
	noError(t, err)
	equal(t, stream.URL, "http://archive.example/7001.mpg?token=abc")
	equal(t, fake.last().Query["cmd"], "auto /media/7001.mpg")
}

func TestFavouritesAreReadAndReplacedWhole(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		switch c.action() {
		case "get_fav_ids":
			return withFixture("fav_ids.json")
		case "set_fav":
			return withFixture("set_fav.json")
		}
		return nil
	})
	p := openPortal(t, fake)
	favourites, err := p.FavouriteIDs(ctx)
	noError(t, err)
	equal(t, favourites, []string{"101", "103"})

	noError(t, p.SetFavourites(ctx, []string{"103", "101", "7"}))
	equal(t, fake.last().Query["fav_ch"], "103,101,7")

	noError(t, p.SetFavourites(ctx, nil))
	fav, sent := fake.last().Query["fav_ch"]
	isTrue(t, sent, "fav_ch is sent even when empty")
	equal(t, fav, "")
}
