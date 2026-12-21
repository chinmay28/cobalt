package save

import (
	"reflect"
	"strings"
	"testing"
	"time"
	"unicode/utf16"

	"github.com/chinmay28/cobalt/server/internal/stalker"
	"github.com/chinmay28/cobalt/server/internal/transfers"
)

func film(name, year string) stalker.Item {
	return stalker.Item{
		Section: stalker.VOD, ID: "1", Name: name, Cmd: "cmd", Kind: stalker.KindPlayable,
		Parent: stalker.Query{Section: stalker.VOD}, Year: year,
	}
}

func TestATitleBecomesANameEveryFileSystemTakes(t *testing.T) {
	for _, c := range []struct{ title, want string }{
		{"AC/DC: Live", "AC DC Live"},
		{"  What?  Now. ", "What Now"},
		{"a\\b|c\td", "a b c d"},
		{"...", "Untitled"},
		{" / ", "Untitled"},
		{"", "Untitled"},
		{"*<>\"|", "Untitled"},
		{"line\r\none\x00two\x7fthree", "line one two three"},
		{". hidden .", "hidden"},
		// As the app names them: dots are trimmed from the ends once.
		{"..\\..\\etc", ".. etc"},
		{"../../etc/passwd", ".. etc passwd"},
		{"..", "Untitled"},
		// Never a name that means the folder above, however it is dressed.
		{". .. .", "Untitled"},
		{". . .", "Untitled"},
		{"Ünïcödé — 映画", "Ünïcödé — 映画"},
		{"not \xff text", "not text"},
	} {
		if got := Safe(c.title); got != c.want {
			t.Errorf("Safe(%q) = %q, want %q", c.title, got, c.want)
		}
	}
	if got := len(Safe(strings.Repeat("x", 500))); got != 120 {
		t.Errorf("a long title is kept to %d characters, want 120", got)
	}
}

func TestALongNameIsCutWhereTheAppCutsIt(t *testing.T) {
	// 119 letters, a space, then more: the cut leaves no space at the end.
	if got := Safe(strings.Repeat("x", 119) + " and more"); got != strings.Repeat("x", 119) {
		t.Errorf("got %d characters ending %q", len(got), got[len(got)-3:])
	}
	// A character of two UTF-16 units is counted as two, as the app counts
	// it, and is never cut in half.
	got := Safe(strings.Repeat("x", 119) + "😀😀")
	if got != strings.Repeat("x", 119) {
		t.Errorf("a character that would be cut in half is left out: got %q", got[100:])
	}
	got = Safe(strings.Repeat("😀", 100))
	if units := len(utf16.Encode([]rune(got))); units != 120 {
		t.Errorf("kept %d UTF-16 units, want 120", units)
	}
	if got != strings.Repeat("😀", 60) {
		t.Errorf("kept %d characters, want 60 whole ones", len([]rune(got)))
	}
}

func TestAFilmIsNamedWithItsYearWhenTheYearIsOne(t *testing.T) {
	if got := FileName(film("The Long Harbour", "2019")); got != "The Long Harbour (2019)" {
		t.Errorf("with a year: %q", got)
	}
	if got := FileName(film("The Long Harbour", " 2019 ")); got != "The Long Harbour (2019)" {
		t.Errorf("with a year with spaces about it: %q", got)
	}
	for _, year := range []string{"n/a", "", "19", "20199", "2019-05-01", "0000-00-00"} {
		if got := FileName(film("The Long Harbour", year)); got != "The Long Harbour" {
			t.Errorf("with year %q: %q", year, got)
		}
	}
	// An episode's year is its series'.
	episode := film("Episode 1", "2021")
	episode.Kind = stalker.KindEpisode
	if got := FileName(episode); got != "Episode 1" {
		t.Errorf("an episode: %q", got)
	}
	if got := FileName(film("What/If?", "2019")); got != "What If (2019)" {
		t.Errorf("a title a file cannot have: %q", got)
	}
}

func TestWhatAFileIsTakenToBe(t *testing.T) {
	for section, want := range map[stalker.Section]string{
		stalker.VOD: "mp4", stalker.Series: "mp4", stalker.Karaoke: "mp4", stalker.AudioClub: "mp3",
	} {
		if got := DefaultExtension(section); got != want {
			t.Errorf("%s: %q, want %q", section, got, want)
		}
	}
}

func TestNamesThatRepeatInAFolderAreNumbered(t *testing.T) {
	got := Distinct([]string{"Pilot", "Pilot", "Finale", "pilot"})
	want := []string{"Pilot", "Pilot (2)", "Finale", "pilot (3)"}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("got %q, want %q", got, want)
	}
	if got := Distinct(nil); len(got) != 0 {
		t.Errorf("of nothing: %q", got)
	}
}

func TestARecordingIsNamedForItsChannelAndWhenItBegan(t *testing.T) {
	channel := stalker.Channel{ID: "101", Number: 101, Name: "Harbour News 24/7", Cmd: "ffmpeg http://x/ch/101"}
	// 2026-12-20 21:30 UTC.
	start := time.UnixMilli(1_797_802_200_000).UTC()
	if got := RecordingName(channel, start); got != "Harbour News 24 7 2026-12-20 21.30.ts" {
		t.Errorf("named %q", got)
	}
	// By the clock where the server is, if that is not UTC.
	east := start.In(time.FixedZone("east", 2*60*60))
	if got := RecordingName(channel, east); got != "Harbour News 24 7 2026-12-20 23.30.ts" {
		t.Errorf("two hours east, named %q", got)
	}

	job := RecordingJob(channel, "p1", 90, start, "j1")
	if job.Kind != transfers.Live || job.ID != "j1" || job.Profile != "p1" {
		t.Errorf("job %+v", job)
	}
	if job.Path != "Recordings/Harbour News 24 7 2026-12-20 21.30.ts" {
		t.Errorf("path %q", job.Path)
	}
	if job.Title != "Harbour News 24/7" || job.Folder != "Live TV" {
		t.Errorf("title %q, folder %q", job.Title, job.Folder)
	}
	if !job.EndsAt.Equal(start.Add(90*time.Minute)) || !job.CreatedAt.Equal(start) {
		t.Errorf("from %v to %v", job.CreatedAt, job.EndsAt)
	}
	if job.Total != transfers.Unknown {
		t.Errorf("total %d, want unknown", job.Total)
	}
	want := transfers.Channel{ID: "101", Number: 101, Name: "Harbour News 24/7", Cmd: "ffmpeg http://x/ch/101"}
	if job.Origin.Live == nil || *job.Origin.Live != want || job.Origin.Media != nil {
		t.Errorf("origin %+v", job.Origin)
	}
	if back := LiveChannel(*job.Origin.Live); !reflect.DeepEqual(back, channel) {
		t.Errorf("the channel came back as %+v", back)
	}
}

func TestWhatAJobKeepsOfATitleAsksThePortalForTheSameThingAgain(t *testing.T) {
	episode := film("Episode 3", "")
	episode.ID, episode.Kind, episode.Episode, episode.Section = "9:3", stalker.KindEpisode, 3, stalker.Series
	episode.Parent = stalker.Query{Section: stalker.Series}
	origin := MediaOrigin(episode)
	if origin.Within != nil {
		t.Errorf("an item of a section's own list is within nothing: %+v", origin.Within)
	}
	back := MediaItem(*origin)
	if back.ID != episode.ID || back.Cmd != episode.Cmd || back.Episode != episode.Episode ||
		back.Kind != episode.Kind || back.Section != episode.Section || back.Name != episode.Name {
		t.Errorf("came back as %+v", back)
	}
	if !back.Playable() {
		t.Error("what came back does not play")
	}
	if !reflect.DeepEqual(back.Parent, episode.Parent) {
		t.Errorf("parent %+v, want %+v", back.Parent, episode.Parent)
	}
}

// The portal is asked about a film by its id, and about an episode's file
// some other way: which one an item is shows in what it was listed within,
// so a job keeps that too.
func TestAJobKeepsWhatATitleWasListedWithin(t *testing.T) {
	file := stalker.Item{
		Section: stalker.VOD, ID: "4411", Name: "Episode 2", Cmd: "/media/file_4411.mpg", Kind: stalker.KindPlayable,
		Parent: stalker.Query{Section: stalker.VOD, CategoryID: "5", Search: "harbour", MovieID: "90", SeasonID: "90:1", EpisodeID: "902"},
	}
	origin := MediaOrigin(file)
	want := transfers.Within{Movie: "90", Season: "90:1", Episode: "902"}
	if origin.Within == nil || *origin.Within != want {
		t.Fatalf("within %+v, want %+v", origin.Within, want)
	}
	back := MediaItem(*origin)
	// Where it was found (a category, a search) is not what it is.
	if back.Parent != (stalker.Query{Section: stalker.VOD, MovieID: "90", SeasonID: "90:1", EpisodeID: "902"}) {
		t.Errorf("parent came back as %+v", back.Parent)
	}

	track := stalker.Item{
		Section: stalker.AudioClub, ID: "t1", Name: "Track 1", Cmd: "track1", Kind: stalker.KindPlayable,
		Parent: stalker.Query{Section: stalker.AudioClub, AlbumID: "a7"},
	}
	if back := MediaItem(*MediaOrigin(track)); back.Parent.AlbumID != "a7" {
		t.Errorf("a track's album came back as %+v", back.Parent)
	}
}
