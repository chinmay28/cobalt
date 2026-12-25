package save

import (
	"context"
	"errors"
	"fmt"
	"net/url"
	"reflect"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/chinmay28/cobalt/server/internal/stalker"
	"github.com/chinmay28/cobalt/server/internal/transfers"
)

// fakeLibrary is a video club: films of them, three a page, then a series
// (id 9) of two seasons of three episodes; and an episode that holds two
// files of itself.
type fakeLibrary struct {
	films    int
	failPage int
	// hold, if set, is waited on by every list: a portal that takes its time.
	hold chan struct{}

	mu     sync.Mutex
	linked []string
	asked  int
}

func (l *fakeLibrary) Items(ctx context.Context, q stalker.Query, page int) (stalker.Page, error) {
	l.mu.Lock()
	l.asked++
	l.mu.Unlock()
	if l.hold != nil {
		select {
		case <-l.hold:
		case <-ctx.Done():
			return stalker.Page{}, ctx.Err()
		}
	}
	if page == l.failPage {
		return stalker.Page{}, &stalker.Error{Kind: stalker.HTTP, Code: 500}
	}
	var items []stalker.Item
	switch {
	case q.EpisodeID != "":
		if page == 1 {
			for _, way := range []string{"HD", "SD"} {
				items = append(items, stalker.Item{Section: q.Section, ID: q.EpisodeID + "-" + way, Name: way, Cmd: "cmd-" + way, Kind: stalker.KindPlayable, Parent: q, Episode: q.EpisodeNumber})
			}
		}
	case q.SeasonID != "":
		if page == 1 {
			for n := 1; n <= 3; n++ {
				items = append(items, stalker.Item{Section: q.Section, ID: fmt.Sprintf("%s-e%d", q.SeasonID, n), Name: fmt.Sprintf("Episode %d", n), Cmd: fmt.Sprintf("ep%d", n), Kind: stalker.KindEpisode, Parent: q})
			}
		}
	case q.MovieID != "":
		if page == 1 {
			for n := 1; n <= 2; n++ {
				items = append(items, stalker.Item{Section: q.Section, ID: fmt.Sprintf("%s:%d", q.MovieID, n), Name: fmt.Sprintf("Season %d", n), Kind: stalker.KindSeason, Parent: q})
			}
		}
	default:
		films := l.films
		var all []stalker.Item
		for n := 1; n <= films; n++ {
			all = append(all, stalker.Item{Section: q.Section, ID: fmt.Sprintf("f%d", n), Name: fmt.Sprintf("Film %d", n), Cmd: fmt.Sprintf("film%d", n), Kind: stalker.KindPlayable, Parent: q, Year: fmt.Sprintf("20%02d", n%100)})
		}
		all = append(all, stalker.Item{Section: q.Section, ID: "9", Name: "Harbour Lights", Kind: stalker.KindSeries, Parent: q})
		from := min((page-1)*3, len(all))
		items = all[from:min(from+3, len(all))]
	}
	return stalker.Page{Items: items, PageSize: 3}, nil
}

func (l *fakeLibrary) MediaStream(_ context.Context, item stalker.Item) (stalker.Stream, error) {
	if !item.Playable() {
		panic("asked for a link to what does not play: " + item.ID)
	}
	l.mu.Lock()
	l.linked = append(l.linked, item.ID)
	l.mu.Unlock()
	if item.ID == "f2" {
		return stalker.Stream{}, &stalker.Error{Kind: stalker.NoStream, Detail: "nothing_to_play"}
	}
	return stalker.Stream{URL: "http://stream/" + item.ID}, nil
}

func (l *fakeLibrary) links() []string {
	l.mu.Lock()
	defer l.mu.Unlock()
	return append([]string(nil), l.linked...)
}

func library(films int) *fakeLibrary { return &fakeLibrary{films: films} }

// probe: films are 1000 bytes times their number; episodes say nothing of
// their length.
func probe(_ context.Context, stream stalker.Stream) (transfers.Probed, error) {
	id := stream.URL[strings.LastIndex(stream.URL, "/")+1:]
	if strings.HasPrefix(id, "f") {
		var n int64
		fmt.Sscanf(id[1:], "%d", &n)
		return transfers.Probed{Bytes: n * 1000, Extension: "mkv"}, nil
	}
	return transfers.Probed{Bytes: transfers.Unknown, HLS: true}, nil
}

var vod = stalker.Query{Section: stalker.VOD}

// planned is the plan of target once nothing more will change.
func planned(t *testing.T, lib Library, target Target, section stalker.Section) Plan {
	t.Helper()
	p := Start(context.Background(), lib, probe, target, section)
	finish(t, p)
	return p.Plan()
}

func finish(t *testing.T, p *Planner) {
	t.Helper()
	select {
	case <-p.Done():
	case <-time.After(10 * time.Second):
		t.Fatal("the plan never finished")
	}
}

func paths(jobs []transfers.Job) []string {
	out := make([]string, len(jobs))
	for i, j := range jobs {
		out[i] = j.Path
	}
	return out
}

func ids() func() string {
	n := 0
	return func() string { n++; return fmt.Sprintf("id%d", n) }
}

func TestOneFilmIsOneFileSized(t *testing.T) {
	lib := library(4)
	lib.hold = make(chan struct{})
	film := stalker.Item{Section: stalker.VOD, ID: "f3", Name: "Film 3", Cmd: "film3", Kind: stalker.KindPlayable, Parent: vod, Year: "2003"}
	p := Start(context.Background(), lib, probe, OneItem(film), stalker.VOD)
	close(lib.hold)
	finish(t, p)

	plan := p.Plan()
	if plan.Title != "Film 3" || !plan.Ready() || plan.Measuring() || plan.Listing || !plan.Over {
		t.Errorf("plan %+v", plan)
	}
	if len(plan.Files) != 1 || plan.Bytes() != 3000 || plan.Unknown() != 0 || plan.Sized() != 1 {
		t.Errorf("%d files, %d bytes, %d unknown, %d sized", len(plan.Files), plan.Bytes(), plan.Unknown(), plan.Sized())
	}

	now := time.UnixMilli(77)
	jobs := plan.Jobs("p1", now, ids())
	if len(jobs) != 1 {
		t.Fatalf("%d jobs, want 1", len(jobs))
	}
	job := jobs[0]
	if job.Kind != transfers.File || job.Path != "Video club/Film 3 (2003).mkv" || job.Total != 3000 ||
		job.Profile != "p1" || !job.CreatedAt.Equal(now) || job.ID != "id1" || job.Title != "Film 3" || job.Folder != "Video club" {
		t.Errorf("job %+v", job)
	}
	want := transfers.Media{Section: "vod", ID: "f3", Name: "Film 3", Cmd: "film3", Kind: "playable"}
	if job.Origin.Media == nil || !reflect.DeepEqual(*job.Origin.Media, want) || job.Origin.Live != nil {
		t.Errorf("origin %+v, want %+v", job.Origin.Media, want)
	}
	if job.State != "" && job.State != transfers.Queued {
		t.Errorf("state %q", job.State)
	}
}

func TestAPlanSaysItIsListingUntilItIsNot(t *testing.T) {
	lib := library(4)
	lib.hold = make(chan struct{})
	p := Start(context.Background(), lib, probe, WholeList("Drama", vod), stalker.VOD)
	plan := p.Plan()
	if !plan.Listing || plan.Ready() || plan.Measuring() || plan.Over || len(plan.Files) != 0 || plan.Title != "Drama" || plan.Section != stalker.VOD {
		t.Errorf("at the start: %+v", plan)
	}
	select {
	case <-p.Listed():
		t.Fatal("listed before the portal answered")
	default:
	}
	close(lib.hold)
	select {
	case <-p.Listed():
	case <-time.After(10 * time.Second):
		t.Fatal("never listed")
	}
	if plan := p.Plan(); plan.Listing || !plan.Ready() || len(plan.Files) != 10 {
		t.Errorf("once listed: listing %v, %d files", plan.Listing, len(plan.Files))
	}
	finish(t, p)
}

func TestAWholeCategoryIsEveryPageOfItAndWhatItsSeriesHold(t *testing.T) {
	plan := planned(t, library(4), WholeList("Drama", vod), stalker.VOD)
	// Four films over two pages, and two seasons of three episodes.
	if len(plan.Files) != 10 || plan.Sized() != 10 {
		t.Fatalf("%d files, %d sized, want 10 of 10", len(plan.Files), plan.Sized())
	}
	// Film 2 has no link, so no size; nor have the episodes, which are streams.
	if plan.Bytes() != 1000+3000+4000 || plan.Unknown() != 7 || plan.Truncated || plan.Err != nil {
		t.Errorf("%d bytes, %d unknown, truncated %v, err %v", plan.Bytes(), plan.Unknown(), plan.Truncated, plan.Err)
	}

	jobs := plan.Jobs("p", time.Time{}, ids())
	got := paths(jobs)
	if got[0] != "Video club/Film 1 (2001).mkv" {
		t.Errorf("first %q", got[0])
	}
	// No link said what Film 2 is: it is taken to be what the section holds.
	if got[1] != "Video club/Film 2 (2002).mp4" || jobs[1].Total != transfers.Unknown {
		t.Errorf("second %q, total %d", got[1], jobs[1].Total)
	}
	distinct := map[string]bool{}
	for _, path := range got {
		distinct[path] = true
	}
	for _, want := range []string{"Video club/Harbour Lights/Season 1/Episode 1.mp4", "Video club/Harbour Lights/Season 2/Episode 3.mp4"} {
		if !distinct[want] {
			t.Errorf("no %q among %q", want, got)
		}
	}
	if len(distinct) != len(got) {
		t.Errorf("paths repeat: %q", got)
	}
	if last := jobs[len(jobs)-1]; last.Folder != "Video club › Harbour Lights › Season 2" {
		t.Errorf("last folder %q", last.Folder)
	}
	seen := map[string]bool{}
	for _, job := range jobs {
		if job.ID == "" || seen[job.ID] {
			t.Errorf("job id %q is empty or repeats", job.ID)
		}
		seen[job.ID] = true
	}
}

func TestASeriesOpenedFromItsListGoesUnderWhatWasOpenedToReachIt(t *testing.T) {
	season := stalker.Item{Section: stalker.Series, ID: "9:2", Name: "Season 2", Kind: stalker.KindSeason, Parent: stalker.Query{Section: stalker.Series, MovieID: "9"}}
	// On show: Drama › Harbour Lights. The category is not a folder.
	plan := planned(t, library(4), OneItem(season, "Harbour Lights"), stalker.Series)
	jobs := plan.Jobs("p", time.Time{}, nil)
	if len(jobs) != 3 || jobs[0].Path != "Series/Harbour Lights/Season 2/Episode 1.mp4" {
		t.Errorf("paths %q", paths(jobs))
	}
	// With nothing to name them, the manager will.
	if jobs[0].ID != "" {
		t.Errorf("id %q", jobs[0].ID)
	}
	// What an episode was listed within is kept: the portal is asked about
	// it as an episode again, not as a film.
	want := transfers.Within{Movie: "9", Season: "9:2"}
	if w := jobs[0].Origin.Media.Within; w == nil || *w != want {
		t.Errorf("within %+v, want %+v", w, want)
	}
}

func TestNumberedEpisodesAndAnEpisodesFiles(t *testing.T) {
	series := stalker.Query{Section: stalker.Series}
	numbered := stalker.Item{Section: stalker.Series, ID: "8", Name: "Old Show", Cmd: "show8", Kind: stalker.KindSeries, Parent: series, Episodes: []int{1, 2, 3}}
	jobs := planned(t, library(4), OneItem(numbered), stalker.Series).Jobs("p", time.Time{}, nil)
	want := []string{"Series/Old Show/Episode 1.mp4", "Series/Old Show/Episode 2.mp4", "Series/Old Show/Episode 3.mp4"}
	if !reflect.DeepEqual(paths(jobs), want) {
		t.Fatalf("paths %q, want %q", paths(jobs), want)
	}
	for i, job := range jobs {
		if job.Origin.Media.Episode != i+1 || job.Origin.Media.Cmd != "show8" {
			t.Errorf("job %d asks for episode %d of %q", i, job.Origin.Media.Episode, job.Origin.Media.Cmd)
		}
	}

	// An episode with no cmd holds the same episode several ways: one is
	// saved, under the episode's name.
	holder := stalker.Item{Section: stalker.Series, ID: "7", Name: "Episode 7", Kind: stalker.KindEpisode, Parent: stalker.Query{Section: stalker.Series, MovieID: "9", SeasonID: "9:1"}}
	jobs = planned(t, library(4), OneItem(holder, "Harbour Lights", "Season 1"), stalker.Series).Jobs("p", time.Time{}, nil)
	if len(jobs) != 1 || jobs[0].Path != "Series/Harbour Lights/Season 1/Episode 7.mp4" || jobs[0].Origin.Media.ID != "7-HD" || jobs[0].Title != "Episode 7" {
		t.Errorf("an episode's files: %q, %+v", paths(jobs), jobs)
	}
	if jobs[0].Origin.Media.Episode != 0 {
		t.Errorf("an episode with no number of its own is asked for by %d", jobs[0].Origin.Media.Episode)
	}
	// Where the portal numbered the episode, its file is asked for by that
	// number each time the job needs a link: the file's cmd alone would save
	// the same episode whichever was chosen.
	holder.Number = 7
	jobs = planned(t, library(4), OneItem(holder, "Harbour Lights", "Season 1"), stalker.Series).Jobs("p", time.Time{}, nil)
	if len(jobs) != 1 || jobs[0].Origin.Media.Episode != 7 || MediaItem(*jobs[0].Origin.Media).Episode != 7 {
		t.Errorf("a numbered episode's file: %+v", jobs)
	}

	// A list already in hand, as the numbered episodes on show are.
	plan := planned(t, library(4), TheseItems("Old Show", numbered.EpisodeItems()[:2], "Old Show"), stalker.Series)
	if len(plan.Files) != 2 || plan.Title != "Old Show" {
		t.Errorf("%d files of %q", len(plan.Files), plan.Title)
	}
	if got := paths(plan.Jobs("p", time.Time{}, nil)); !reflect.DeepEqual(got, want[:2]) {
		t.Errorf("paths %q, want %q", got, want[:2])
	}
}

func TestNumberedEpisodesWithNothingToAskForThemThroughAreNotQueued(t *testing.T) {
	// No cmd: create_link has nothing to be asked about, whatever the number.
	bare := stalker.Item{Section: stalker.VOD, ID: "8", Name: "Season 1", Kind: stalker.KindSeries, Parent: vod, Episodes: []int{2, 1}}
	lib := library(4)
	plan := planned(t, lib, OneItem(bare), stalker.VOD)
	if len(plan.Files) != 0 || plan.Ready() || plan.Listing || plan.Measuring() {
		t.Errorf("plan %+v", plan)
	}
	if got := lib.links(); len(got) != 0 {
		t.Errorf("links asked for: %q", got)
	}

	// Nor from the list of them on show, where each is a dead end.
	plan = planned(t, lib, TheseItems("Season 1", bare.EpisodeItems(), "Season 1"), stalker.VOD)
	if len(plan.Files) != 0 {
		t.Errorf("%d files", len(plan.Files))
	}
	if lib.asked != 0 {
		t.Errorf("the portal was asked for %d lists", lib.asked)
	}
}

func TestEverythingQueuedCanBeAskedForAgain(t *testing.T) {
	jobs := planned(t, library(4), WholeList("Drama", vod), stalker.VOD).Jobs("p", time.Time{}, ids())
	if len(jobs) == 0 {
		t.Fatal("nothing queued")
	}
	for _, job := range jobs {
		if job.Origin.Media == nil || !MediaItem(*job.Origin.Media).Playable() {
			t.Errorf("%s cannot be asked for again: %+v", job.Path, job.Origin.Media)
		}
	}
}

func TestAFolderTooLargeIsCutOffAndSaysSo(t *testing.T) {
	plan := planned(t, library(MaxFiles+40), WholeList("All", vod), stalker.VOD)
	if len(plan.Files) != MaxFiles || !plan.Truncated || !plan.Ready() {
		t.Errorf("%d files, truncated %v, ready %v", len(plan.Files), plan.Truncated, plan.Ready())
	}
	if plan.Sized() != MaxFiles {
		t.Errorf("%d sized", plan.Sized())
	}
}

func TestAFolderOfExactlyTheMostIsNotCutOff(t *testing.T) {
	// MaxFiles-6 films and the six episodes.
	plan := planned(t, library(MaxFiles-6), WholeList("All", vod), stalker.VOD)
	if len(plan.Files) != MaxFiles || plan.Truncated {
		t.Errorf("%d files, truncated %v", len(plan.Files), plan.Truncated)
	}
}

func TestAListThePortalWillNotGiveEndsThePlanWithWhatWasFound(t *testing.T) {
	lib := library(4)
	lib.failPage = 2
	plan := planned(t, lib, WholeList("All", vod), stalker.VOD)
	if e := stalker.AsError(plan.Err); e == nil || e.Kind != stalker.HTTP || e.Code != 500 {
		t.Errorf("err %v, want the portal's 500", plan.Err)
	}
	if plan.Listing || plan.Measuring() || !plan.Over || len(plan.Files) != 3 {
		t.Errorf("listing %v, measuring %v, over %v, %d files", plan.Listing, plan.Measuring(), plan.Over, len(plan.Files))
	}
	// Nothing was sized: the plan stopped at the error.
	if got := lib.links(); len(got) != 0 || plan.Sized() != 0 {
		t.Errorf("links asked for: %q; %d sized", got, plan.Sized())
	}
	// What was found can still be saved.
	if !plan.Ready() || len(plan.Jobs("p", time.Time{}, nil)) != 3 {
		t.Errorf("ready %v", plan.Ready())
	}
}

func TestCancellingStopsThePlan(t *testing.T) {
	lib := library(4)
	lib.hold = make(chan struct{})
	p := Start(context.Background(), lib, probe, WholeList("All", vod), stalker.VOD)
	p.Cancel()
	finish(t, p)
	plan := p.Plan()
	if plan.Listing || len(plan.Files) != 0 || plan.Err != nil {
		t.Errorf("a cancelled plan: %+v", plan)
	}
	select {
	case <-p.Listed():
	default:
		t.Error("a cancelled plan still says it may list more")
	}
	if got := lib.links(); len(got) != 0 {
		t.Errorf("links asked for after cancel: %q", got)
	}
	p.Cancel() // twice is once

	// So does the end of what it was started within.
	ctx, cancel := context.WithCancel(context.Background())
	p = Start(ctx, lib, probe, WholeList("All", vod), stalker.VOD)
	cancel()
	finish(t, p)

	// And one plan is no other's: a new one is not held up by the last.
	few := planned(t, library(1), WholeList("Few", vod), stalker.VOD)
	if few.Title != "Few" || len(few.Files) != 7 {
		t.Errorf("%q with %d files", few.Title, len(few.Files))
	}
}

func TestCancellingWhileSizingLeavesWhatWasFound(t *testing.T) {
	asked := make(chan struct{}, 100)
	release := make(chan struct{})
	slow := func(ctx context.Context, _ stalker.Stream) (transfers.Probed, error) {
		asked <- struct{}{}
		select {
		case <-release:
			return transfers.Probed{Bytes: 5}, nil
		case <-ctx.Done():
			return transfers.Probed{}, ctx.Err()
		}
	}
	p := Start(context.Background(), library(4), slow, WholeList("All", vod), stalker.VOD)
	<-asked
	if plan := p.Plan(); !plan.Measuring() || !plan.Ready() {
		t.Errorf("while sizing: measuring %v, ready %v", plan.Measuring(), plan.Ready())
	}
	p.Cancel()
	finish(t, p)
	plan := p.Plan()
	// Film 2 has no link to wait for, and may have been sized as unknown
	// already; no link that was being asked is written down after.
	if len(plan.Files) != 10 || plan.Sized() > 1 || plan.Bytes() != 0 {
		t.Errorf("%d files, %d sized, %d bytes", len(plan.Files), plan.Sized(), plan.Bytes())
	}
	// Nothing is being asked any more, and the plan does not say it is.
	if plan.Measuring() || !plan.Over || !plan.Ready() {
		t.Errorf("stopped: measuring %v, over %v, ready %v", plan.Measuring(), plan.Over, plan.Ready())
	}
}

func TestRadioIsLiveAndIsNeverAFile(t *testing.T) {
	station := stalker.Item{Section: stalker.Radio, ID: "r1", Name: "Coast FM", Cmd: "http://radio/1", Kind: stalker.KindPlayable, Parent: stalker.Query{Section: stalker.Radio}}
	plan := planned(t, library(4), OneItem(station), stalker.Radio)
	if len(plan.Files) != 0 || plan.Ready() {
		t.Errorf("plan %+v", plan)
	}
}

func TestSizesAreAskedAFewAtATime(t *testing.T) {
	var now, most atomic.Int32
	counting := func(ctx context.Context, stream stalker.Stream) (transfers.Probed, error) {
		n := now.Add(1)
		for {
			m := most.Load()
			if n <= m || most.CompareAndSwap(m, n) {
				break
			}
		}
		time.Sleep(2 * time.Millisecond)
		now.Add(-1)
		return probe(ctx, stream)
	}
	p := Start(context.Background(), library(20), counting, WholeList("All", vod), stalker.VOD)
	finish(t, p)
	if plan := p.Plan(); plan.Sized() != 26 {
		t.Errorf("%d sized, want 26", plan.Sized())
	}
	if got := most.Load(); got != sizingAtOnce {
		t.Errorf("%d links were being asked at once, want %d", got, sizingAtOnce)
	}
}

func TestALinkThatCannotBeAskedIsAFileOfUnknownSize(t *testing.T) {
	failing := func(ctx context.Context, stream stalker.Stream) (transfers.Probed, error) {
		switch {
		case strings.HasSuffix(stream.URL, "/f1"):
			return transfers.Probed{}, errors.New("the link said no")
		case strings.HasSuffix(stream.URL, "/f3"):
			panic("a link nobody expected")
		case strings.HasSuffix(stream.URL, "/f4"):
			// A length of nothing is no length.
			return transfers.Probed{Bytes: 0, Extension: "avi"}, nil
		}
		return probe(ctx, stream)
	}
	p := Start(context.Background(), library(4), failing, WholeList("All", vod), stalker.VOD)
	finish(t, p)
	plan := p.Plan()
	if plan.Sized() != 10 || plan.Bytes() != 0 || plan.Unknown() != 10 {
		t.Errorf("%d sized, %d bytes, %d unknown", plan.Sized(), plan.Bytes(), plan.Unknown())
	}
	jobs := plan.Jobs("p", time.Time{}, nil)
	if jobs[0].Path != "Video club/Film 1 (2001).mp4" || jobs[3].Path != "Video club/Film 4 (2004).avi" || jobs[3].Total != transfers.Unknown {
		t.Errorf("paths %q", paths(jobs))
	}
}

// listOf is a library of one list.
type listOf []stalker.Item

func (l listOf) Items(_ context.Context, _ stalker.Query, page int) (stalker.Page, error) {
	if page > 1 {
		return stalker.Page{}, nil
	}
	return stalker.Page{Items: l, Total: len(l), TotalKnown: true}, nil
}

func (l listOf) MediaStream(context.Context, stalker.Item) (stalker.Stream, error) {
	return stalker.Stream{}, errors.New("no link")
}

func TestFilesThatWouldShareANameAreToldApart(t *testing.T) {
	item := func(id, name string) stalker.Item {
		return stalker.Item{Section: stalker.VOD, ID: id, Name: name, Cmd: "c" + id, Kind: stalker.KindPlayable, Parent: vod}
	}
	lib := listOf{item("1", "Pilot"), item("2", "Pilot?"), item("3", "PILOT"), item("4", "Finale"), item("1", "Pilot")}
	plan := planned(t, lib, WholeList("All", vod), stalker.VOD)
	got := paths(plan.Jobs("p", time.Time{}, nil))
	// The same id twice is the same film once.
	want := []string{"Video club/Pilot.mp4", "Video club/Pilot (2).mp4", "Video club/PILOT (3).mp4", "Video club/Finale.mp4"}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("paths %q, want %q", got, want)
	}
}

func TestFoldersAreNamesAFileSystemTakes(t *testing.T) {
	series := stalker.Item{Section: stalker.Series, ID: "9", Name: "What/If: The Series?", Kind: stalker.KindSeries, Parent: stalker.Query{Section: stalker.Series}}
	plan := planned(t, library(0), OneItem(series, "..", "A\\B"), stalker.Series)
	jobs := plan.Jobs("p", time.Time{}, nil)
	if len(jobs) != 6 {
		t.Fatalf("%d jobs", len(jobs))
	}
	if jobs[0].Path != "Series/Untitled/A B/What If The Series/Season 1/Episode 1.mp4" {
		t.Errorf("path %q", jobs[0].Path)
	}
	// What a person reads keeps the titles as the portal has them.
	if jobs[0].Folder != "Series › .. › A\\B › What/If: The Series? › Season 1" {
		t.Errorf("folder %q", jobs[0].Folder)
	}
	for _, job := range jobs {
		for _, part := range strings.Split(job.Path, "/") {
			if part == "" || part == "." || part == ".." {
				t.Errorf("path %q has a part that is no name", job.Path)
			}
		}
	}

	// Two folders that come to one name on the share: their files are told
	// apart there too.
	a := stalker.Item{Section: stalker.VOD, ID: "a", Name: "Pilot", Cmd: "a", Kind: stalker.KindPlayable, Parent: vod}
	p := Plan{Section: stalker.VOD, Files: []File{
		{Item: a, Folders: []string{"A/B"}, Bytes: transfers.Unknown},
		{Item: a, Folders: []string{"A:B"}, Bytes: transfers.Unknown},
	}}
	if got := paths(p.Jobs("p", time.Time{}, nil)); got[0] != "Video club/A B/Pilot.mp4" || got[1] != "Video club/A B/Pilot (2).mp4" {
		t.Errorf("paths %q", got)
	}
}

func TestAnAudioClubIsSavedAsWhatItIs(t *testing.T) {
	album := stalker.Item{Section: stalker.AudioClub, ID: "al1", Name: "Tides", Kind: stalker.KindFolder, Parent: stalker.Query{Section: stalker.AudioClub}}
	tracks := listOf{
		{Section: stalker.AudioClub, ID: "t1", Name: "Ebb", Cmd: "t1", Kind: stalker.KindPlayable, Parent: stalker.Query{Section: stalker.AudioClub, AlbumID: "al1"}},
	}
	jobs := planned(t, tracks, OneItem(album), stalker.AudioClub).Jobs("p", time.Time{}, nil)
	if len(jobs) != 1 || jobs[0].Path != "Audio club/Tides/Ebb.mp3" {
		t.Errorf("paths %q", paths(jobs))
	}
}

// deep is a library whose folders hold only another folder, for ever.
type deep struct{ asked atomic.Int32 }

func (d *deep) Items(_ context.Context, q stalker.Query, page int) (stalker.Page, error) {
	n := d.asked.Add(1)
	if page > 1 {
		return stalker.Page{}, nil
	}
	return stalker.Page{Items: []stalker.Item{{Section: q.Section, ID: fmt.Sprintf("d%d", n), Name: "Deeper", Kind: stalker.KindFolder, Parent: q}}}, nil
}

func (d *deep) MediaStream(context.Context, stalker.Item) (stalker.Stream, error) {
	return stalker.Stream{}, errors.New("no link")
}

func TestAFolderIsOnlyGoneSoFarInto(t *testing.T) {
	lib := &deep{}
	plan := planned(t, lib, WholeList("All", stalker.Query{Section: stalker.AudioClub}), stalker.AudioClub)
	if len(plan.Files) != 0 || plan.Err != nil {
		t.Errorf("plan %+v", plan)
	}
	// The list, then four folders down, each asked for two pages.
	if got := lib.asked.Load(); got != 2*(maxDepth+1) {
		t.Errorf("%d lists asked for, want %d", got, 2*(maxDepth+1))
	}
}

// endless is a library whose one list never ends and never repeats.
type endless struct{ pages atomic.Int32 }

func (e *endless) Items(_ context.Context, q stalker.Query, page int) (stalker.Page, error) {
	e.pages.Add(1)
	return stalker.Page{Items: []stalker.Item{{Section: q.Section, ID: fmt.Sprintf("s%d", page), Name: "Empty", Kind: stalker.KindSeries, Parent: q, Episodes: []int{1}}}}, nil
}

func (e *endless) MediaStream(context.Context, stalker.Item) (stalker.Stream, error) {
	return stalker.Stream{}, errors.New("no link")
}

func TestAListThatNeverEndsIsGivenUpOn(t *testing.T) {
	lib := &endless{}
	plan := planned(t, lib, WholeList("All", vod), stalker.VOD)
	if got := lib.pages.Load(); got != maxPages {
		t.Errorf("%d pages asked for, want %d", got, maxPages)
	}
	if plan.Listing || len(plan.Files) != 0 {
		t.Errorf("plan %+v", plan)
	}
}

func TestAPlanReadIsACopy(t *testing.T) {
	p := Start(context.Background(), library(4), probe, WholeList("All", vod), stalker.VOD)
	finish(t, p)
	plan := p.Plan()
	plan.Files[0].Bytes = 99
	plan.Files = plan.Files[:1]
	if again := p.Plan(); len(again.Files) != 10 || again.Files[0].Bytes != 1000 {
		t.Errorf("the planner's own plan changed: %d files, first %d bytes", len(again.Files), again.Files[0].Bytes)
	}
}

// A season saved whole from a portal that lists each episode with files of its
// own, and yet chooses what to send by the series number: every file must be
// asked for by its episode's number, when it is measured and again when it is
// saved, or the same episode is saved under every name.
func TestEachEpisodeOfASeasonIsAskedForByItsNumberMeasuredAndSaved(t *testing.T) {
	var mu sync.Mutex
	links := map[string]string{} // create_link as it was asked: the file, and the number with it
	portal := stalker.New(
		stalker.Config{URL: "http://h/stalker_portal/c/", Endpoint: "http://h/stalker_portal/server/load.php", Identity: stalker.Identity{MAC: "00:1A:79:00:00:01"}},
		stalker.DoerFunc(func(_ context.Context, address string, _ map[string]string) (int, []byte, error) {
			u, _ := url.Parse(address)
			q := u.Query()
			episode := q.Get("episode_id")
			js := `{"total_items":"3","max_page_items":14,"data":[
				{"id":"13","series_number":"3","series":["3","2","1"],"name":"Episode 3","is_episode":true},
				{"id":"12","series_number":"2","series":["3","2","1"],"name":"Episode 2","is_episode":true},
				{"id":"11","series_number":"1","series":["3","2","1"],"name":"Episode 1","is_episode":true}]}`
			switch {
			case q.Get("action") == "handshake":
				js = `{"token":"T"}`
			case q.Get("action") == "get_profile":
				js = `{"id":"1","status":0}`
			case q.Get("action") == "create_link":
				mu.Lock()
				links[q.Get("cmd")] = q.Get("series")
				mu.Unlock()
				js = `{"id":851024,"cmd":"http://stream/` + q.Get("series") + `/index.m3u8"}`
			case episode != "" && episode != "0":
				js = `{"total_items":"1","max_page_items":14,"data":[{"id":"f` + episode + `","series_id":"` + episode + `","name":"Hindi / 1080","is_file":true,"cmd":"/media/file_` + episode + `.mpg"}]}`
			}
			return 200, []byte(`{"js":` + js + `}`), nil
		}),
	)
	if _, err := portal.Open(context.Background()); err != nil {
		t.Fatal(err)
	}
	season := stalker.Item{Section: stalker.VOD, ID: "444101", Name: "Season 1", Kind: stalker.KindSeason, Parent: stalker.Query{Section: stalker.VOD, MovieID: "851024"}}
	plan := planned(t, portal, OneItem(season, "Show"), stalker.VOD)
	want := map[string]string{"/media/file_13.mpg": "3", "/media/file_12.mpg": "2", "/media/file_11.mpg": "1"}
	if !reflect.DeepEqual(links, want) {
		t.Fatalf("measured: asked for %v", links)
	}

	// What a transfer asks for, once the job has been kept and read back.
	jobs := plan.Jobs("p", time.Time{}, nil)
	links = map[string]string{}
	for _, job := range jobs {
		if _, err := portal.MediaStream(context.Background(), MediaItem(*job.Origin.Media)); err != nil {
			t.Fatal(err)
		}
	}
	if len(jobs) != 3 || !reflect.DeepEqual(links, want) {
		t.Fatalf("saved: %d jobs asked for %v", len(jobs), links)
	}
}
