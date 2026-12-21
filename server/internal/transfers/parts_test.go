package transfers

import (
	"context"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"
)

// The small parts, each by itself: the Kotlin module's PartsTest.kt, ported.

const (
	mibs = int64(1) << 20
	gibs = int64(1) << 30
)

// --- how much to send at a time ----------------------------------------------

func TestBeforeAnyMeasureAPartIsFourMegabytes(t *testing.T) {
	if got := PartSize(Unknown, 0, 64*mibs); int64(got) != 4*mibs {
		t.Errorf("%d", got)
	}
	if got := PartSize(10*gibs/4, 0, 64*mibs); int64(got) != 4*mibs {
		t.Errorf("%d", got)
	}
}

func TestAPartIsAboutEightSecondsOfTheLink(t *testing.T) {
	if got := PartSize(Unknown, 500_000, 64*mibs); got != 4_000_000 {
		t.Errorf("%d", got)
	}
	if got := PartSize(gibs, 1_500_000, 64*mibs); got != 12_000_000 {
		t.Errorf("%d", got)
	}
}

func TestAPartIsNeverUnderAMegabyteOrOverSixteen(t *testing.T) {
	if got := PartSize(Unknown, 10_000, 64*mibs); int64(got) != mibs {
		t.Errorf("%d", got)
	}
	if got := PartSize(Unknown, 100*mibs, 64*mibs); int64(got) != 16*mibs {
		t.Errorf("%d", got)
	}
}

func TestALargeFileIsNotCutIntoMoreThanTwoThousandPartsWhileTheLimitAllows(t *testing.T) {
	// 20 GiB over a slow link: 8 s would be 800 kB and 26 000 parts.
	size := int64(PartSize(20*gibs, 100_000, 64*mibs))
	if size != (20*gibs+1999)/2000 || 20*gibs/size > 2000 {
		t.Errorf("%d", size)
	}
	if got := PartSize(100*gibs, 100_000, 64*mibs); int64(got) != 16*mibs {
		t.Errorf("%d", got)
	}
}

func TestAPartIsNeverMoreThanTheShareTakesOrTheFileHolds(t *testing.T) {
	for _, c := range []struct{ total, rate, max, want int64 }{
		{Unknown, 100 * mibs, 2 * mibs, 2 * mibs},
		{Unknown, 0, 4096, 4096},
		{300_000, 0, 64 * mibs, 300_000},
		{1, 5_000_000, 64 * mibs, 1},
		// A share that says nothing of use still gets a part with a byte in it.
		{Unknown, 0, 0, 1},
	} {
		if got := PartSize(c.total, c.rate, c.max); int64(got) != c.want {
			t.Errorf("PartSize(%d, %d, %d) = %d, want %d", c.total, c.rate, c.max, got, c.want)
		}
	}
}

// --- how fast ------------------------------------------------------------------

// flowing is a meter on a clock the test moves.
type flowing struct {
	at int64
	*meter
}

func newFlowing() *flowing {
	f := &flowing{}
	f.meter = newMeter(func() int64 { return f.at })
	return f
}

// flow is millis of bytes arriving at bytesPerSecond, a tenth of a second at
// a time.
func (f *flowing) flow(millis, bytesPerSecond int64, count func(int)) {
	for i := int64(0); i < millis/100; i++ {
		f.at += 100
		count(int(bytesPerSecond / 10))
	}
}

func near(t *testing.T, want, got int64, within float64) {
	t.Helper()
	if float64(got) < float64(want)*(1-within) || float64(got) > float64(want)*(1+within) {
		t.Errorf("%d is not near %d", got, want)
	}
}

func TestBeforeAnythingMovesThereIsNoSpeed(t *testing.T) {
	m := newFlowing()
	if m.rate() != 0 {
		t.Errorf("%d", m.rate())
	}
	m.reading()
	m.at += 5000
	if m.rate() != 0 {
		t.Errorf("%d", m.rate())
	}
}

func TestWhileOnlyReadingHasBeenSeenTheSpeedIsTheReadingSpeed(t *testing.T) {
	m := newFlowing()
	m.reading()
	m.flow(200, 1_000_000, m.read)
	// Early, and already about right.
	near(t, 1_000_000, m.rate(), 0.05)
	m.flow(3000, 1_000_000, m.read)
	near(t, 1_000_000, m.rate(), 0.05)
}

func TestEndToEndIsWhatReadingAndSendingAllowBetweenThemAndHoldsFromTurnToTurn(t *testing.T) {
	// Parts read at 1 MB/s and sent at 4 MB/s go at 0.8 MB/s.
	m := newFlowing()
	for round := 0; round < 4; round++ {
		m.reading()
		m.flow(2000, 1_000_000, m.read)
		if round > 0 {
			near(t, 800_000, m.rate(), 0.05)
		}
		m.sending()
		m.flow(500, 4_000_000, m.sent)
		near(t, 800_000, m.rate(), 0.05)
		m.idle()
	}
}

func TestAChangeOfSpeedShowsWithinAFewSeconds(t *testing.T) {
	m := newFlowing()
	m.reading()
	m.flow(3000, 1_000_000, m.read)
	m.flow(4000, 250_000, m.read)
	near(t, 250_000, m.rate(), 0.1)
}

func TestAStallShowsAsOneAndTimeSpentOnNeitherTurnDoesNot(t *testing.T) {
	m := newFlowing()
	m.reading()
	m.flow(3000, 1_000_000, m.read)
	m.idle()
	m.at += 60_000
	near(t, 1_000_000, m.rate(), 0.05)

	m.reading()
	m.at += 5000
	if got := m.rate(); got >= 50_000 {
		t.Errorf("stalled, it still says %d", got)
	}
}

// --- the list, kept ------------------------------------------------------------

func someJobs() []Job {
	return []Job{
		{
			ID: "a", Kind: File, Title: "A film", Folder: "Video club", Profile: "p", State: Running,
			Origin: Origin{Media: &Media{Section: "vod", ID: "12", Name: "A film", Cmd: "cmd", Kind: "playable", Episode: 3,
				Within: &Within{Movie: "9", Season: "9:1"}}},
			Path: "Video club/A film.mkv", Bytes: 1234, Total: 99999, Cursor: "4:12", Rate: 77, Retryable: true,
			CreatedAt: time.UnixMilli(1).UTC(),
		},
		{
			ID: "b", Kind: Live, Title: "News", Folder: "Recordings", Profile: "p", State: Failed,
			Origin: Origin{Live: &Channel{ID: "7", Number: 7, Name: "News", Cmd: "ffmpeg http://x/7"}},
			Path:   "Recordings/News.ts", Total: Unknown, Error: "The recording time has passed",
			CreatedAt: time.UnixMilli(2).UTC(), EndsAt: time.UnixMilli(5000).UTC(), FinishedAt: time.UnixMilli(6000).UTC(),
		},
	}
}

func TestWhatIsSavedIsWhatIsLoaded(t *testing.T) {
	jobs := someJobs()
	path := filepath.Join(t.TempDir(), "deep", "transfers.json")
	if err := FileStore(path).Save(jobs); err != nil {
		t.Fatal(err)
	}
	got, err := FileStore(path).Load()
	if err != nil || !reflect.DeepEqual(got, jobs) {
		t.Fatalf("loaded %+v, %v\nsaved  %+v", got, err, jobs)
	}
	if err := FileStore(path).Save(jobs[:1]); err != nil {
		t.Fatal(err)
	}
	if got, _ := FileStore(path).Load(); !reflect.DeepEqual(got, jobs[:1]) {
		t.Fatalf("loaded %+v", got)
	}
	// Nothing is left beside it, and it is the owner's alone to read: it
	// says what was saved, and from where.
	entries, _ := os.ReadDir(filepath.Dir(path))
	if len(entries) != 1 || entries[0].Name() != "transfers.json" {
		t.Errorf("the folder holds %v", entries)
	}
	if info, _ := os.Stat(path); info.Mode().Perm() != 0o600 {
		t.Errorf("the file's mode is %v", info.Mode().Perm())
	}
}

func TestNoFileIsNoJobsAndOneThatWillNotReadIsMovedAside(t *testing.T) {
	path := filepath.Join(t.TempDir(), "transfers.json")
	if got, err := FileStore(path).Load(); err != nil || len(got) != 0 {
		t.Fatalf("with no file: %+v, %v", got, err)
	}
	for _, broken := range []string{`{"jobs":[{"id":"a","kind":"file","ti`, "not json at all"} {
		os.WriteFile(path, []byte(broken), 0o600)
		got, err := FileStore(path).Load()
		if err == nil || len(got) != 0 {
			t.Fatalf("%q loaded as %+v, %v", broken, got, err)
		}
		// It is kept for whoever wants to look, out of the way of the next save.
		if aside, _ := os.ReadFile(path + ".unreadable"); string(aside) != broken {
			t.Errorf("%q was not kept aside: %q", broken, aside)
		}
		if got, err := FileStore(path).Load(); err != nil || len(got) != 0 {
			t.Fatalf("asked again: %+v, %v", got, err)
		}
	}
	// And it can be written over.
	jobs := someJobs()
	if err := FileStore(path).Save(jobs); err != nil {
		t.Fatal(err)
	}
	if got, _ := FileStore(path).Load(); !reflect.DeepEqual(got, jobs) {
		t.Fatalf("loaded %+v", got)
	}
}

func TestAManagerStartsWithNoJobsWhenTheStoreWillNotRead(t *testing.T) {
	path := filepath.Join(t.TempDir(), "transfers.json")
	os.WriteFile(path, []byte("not json at all"), 0o600)
	var logged []string
	m := NewManager(Options{Store: FileStore(path), Log: func(line string) { logged = append(logged, line) }})
	ctx, cancel := context.WithCancel(context.Background())
	m.Start(ctx)
	if jobs := m.Jobs(); len(jobs) != 0 {
		t.Errorf("started with %+v", jobs)
	}
	if len(logged) != 1 || !strings.Contains(logged[0], "cannot be read") {
		t.Errorf("logged %q", logged)
	}
	cancel()
	m.Wait()
}

func TestAFieldALaterVersionAddsDoesNotLoseTheList(t *testing.T) {
	jobs := someJobs()[:1]
	path := filepath.Join(t.TempDir(), "transfers.json")
	FileStore(path).Save(jobs)
	data, _ := os.ReadFile(path)
	os.WriteFile(path, []byte(strings.Replace(string(data), `"id"`, `"someday":true,"id"`, 1)), 0o600)
	if got, err := FileStore(path).Load(); err != nil || !reflect.DeepEqual(got, jobs) {
		t.Fatalf("loaded %+v, %v", got, err)
	}
}

func TestAJobIsActiveUntilItEnds(t *testing.T) {
	for state, want := range map[State]bool{Queued: true, Running: true, Storing: true, Done: false, Failed: false, Cancelled: false} {
		if got := (Job{State: state}).Active(); got != want {
			t.Errorf("%s active: %v", state, got)
		}
	}
	jobs := someJobs()
	store := MemoryStore(jobs...)
	// The store's copy is its own.
	jobs[0].Origin.Media.Cmd = "changed"
	got, _ := store.Load()
	if got[0].Origin.Media.Cmd != "cmd" || !reflect.DeepEqual(got[1], jobs[1]) {
		t.Errorf("loaded %+v", got)
	}
}

func TestAJobAsAPageIsSentIt(t *testing.T) {
	jobs := someJobs()
	var film, live map[string]any
	data, _ := json.Marshal(jobs[0])
	json.Unmarshal(data, &film)
	data, _ = json.Marshal(jobs[1])
	json.Unmarshal(data, &live)

	for name, want := range map[string]any{
		"id": "a", "profile": "p", "kind": "file", "state": "running", "title": "A film",
		"path": "Video club/A film.mkv", "bytes": 1234.0, "total": 99999.0, "rate": 77.0, "retryable": true,
		"createdAt": "1970-01-01T00:00:00.001Z",
	} {
		if film[name] != want {
			t.Errorf("%s is %v, want %v", name, film[name], want)
		}
	}
	// Times that are not set are left out, not sent as year 1.
	for _, name := range []string{"endsAt", "finishedAt", "error"} {
		if _, there := film[name]; there {
			t.Errorf("a film under way says %s: %v", name, film[name])
		}
	}
	if live["endsAt"] != "1970-01-01T00:00:05Z" || live["finishedAt"] != "1970-01-01T00:00:06Z" || live["total"] != -1.0 {
		t.Errorf("a recording says %v", live)
	}
	// What create_link is asked about for a channel is the portal's
	// business: kept by the store, and not sent to a page.
	if strings.Contains(string(data), "ffmpeg") {
		t.Errorf("a recording's JSON holds its cmd: %s", data)
	}
	if got := jobs[0].Folders(); !reflect.DeepEqual(got, []string{"Video club"}) {
		t.Errorf("folders %v", got)
	}
	if got := (Job{Path: "film.mkv"}).Folders(); len(got) != 0 {
		t.Errorf("folders %v", got)
	}
}

// --- playlists -----------------------------------------------------------------

func TestAMasterPlaylistListsVariantsAndTheBestHasTheMostBits(t *testing.T) {
	list, ok := parsePlaylist(`#EXTM3U
#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
low/index.m3u8
#EXT-X-STREAM-INF:CODECS="avc1.4d401f,mp4a.40.2",BANDWIDTH=2800000
http://cdn.example/high/index.m3u8?k=1
#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=9900000,BANDWIDTH=1400000
mid/index.m3u8
`, "http://portal.example/play/film.m3u8?token=1")
	want := []variant{
		{"http://portal.example/play/low/index.m3u8", 800000},
		{"http://cdn.example/high/index.m3u8?k=1", 2800000},
		{"http://portal.example/play/mid/index.m3u8", 1400000},
	}
	if !ok || !list.master || !reflect.DeepEqual(list.variants, want) {
		t.Fatalf("read as %+v", list)
	}
	if best, ok := list.best(); !ok || best.bandwidth != 2800000 {
		t.Errorf("the best is %+v", best)
	}
	if _, ok := (playlist{master: true}).best(); ok {
		t.Error("a playlist that lists nothing has a best variant")
	}
}

func TestAMediaPlaylistListsSegmentsBySequence(t *testing.T) {
	list, ok := parsePlaylist("\uFEFF#EXTM3U\r\n#EXT-X-VERSION:6\r\n#EXT-X-TARGETDURATION:4\r\n#EXT-X-MEDIA-SEQUENCE:120\r\n"+
		"#EXT-X-KEY:METHOD=NONE\r\n#EXT-X-MAP:URI=\"init.mp4\"\r\n#EXTINF:4.0,\r\nseg120.m4s\r\n#EXTINF:3.5,\r\n/abs/seg121.m4s\r\n",
		"http://portal.example/live/7/index.m3u8")
	want := []segment{
		{"http://portal.example/live/7/seg120.m4s", 120},
		{"http://portal.example/abs/seg121.m4s", 121},
	}
	if !ok || list.master || !reflect.DeepEqual(list.segments, want) {
		t.Fatalf("read as %+v", list)
	}
	if list.init != "http://portal.example/live/7/init.mp4" || list.targetSeconds != 4 || list.ended || list.encrypted || list.ranged {
		t.Errorf("read as %+v", list)
	}
}

func TestTheEndAKeyAndByteRangesAreNoticed(t *testing.T) {
	list, ok := parsePlaylist("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:4,\n#EXT-X-BYTERANGE:100@0\na.ts\n#EXT-X-ENDLIST\n",
		"http://x/y.m3u8")
	if !ok || !list.ended || !list.encrypted || !list.ranged || len(list.segments) != 1 || list.segments[0].sequence != 0 {
		t.Errorf("read as %+v", list)
	}
}

func TestWhatDoesNotBeginAsAPlaylistIsNotOne(t *testing.T) {
	for _, text := range []string{"<html>Not found</html>", "", "\n\n"} {
		if _, ok := parsePlaylist(text, "http://x/y.m3u8"); ok {
			t.Errorf("%q read as a playlist", text)
		}
	}
}

// --- looking at a link ---------------------------------------------------------

func TestAFileSaysHowLongItIsAndWhatItIs(t *testing.T) {
	origin := newPortal(t)
	var portalHeader string
	origin.route("/films/night.mkv", func(w http.ResponseWriter, r *http.Request) {
		portalHeader = r.Header.Get("X-Portal")
		serve(w, r, make([]byte, 5000), served{typ: "application/octet-stream"}, false)
	})
	got, err := Probe(context.Background(), nil, origin.link("/films/night.mkv"))
	if err != nil || got != (Probed{Bytes: 5000, Extension: "mkv"}) {
		t.Errorf("probed as %+v, %v", got, err)
	}
	// The portal's headers go with the request.
	if portalHeader != "yes" {
		t.Errorf("the link's headers were not sent: %q", portalHeader)
	}
}

func TestWithNoNameToGoByTheTypeSaysWhatItIs(t *testing.T) {
	origin := newPortal(t)
	origin.file("/play/1234", make([]byte, 700), served{typ: "video/mp4; charset=binary"})
	if got, err := Probe(context.Background(), nil, origin.link("/play/1234")); err != nil || got != (Probed{Bytes: 700, Extension: "mp4"}) {
		t.Errorf("probed as %+v, %v", got, err)
	}
	origin.file("/play/5678", make([]byte, 700), served{typ: "application/octet-stream"})
	if got, err := Probe(context.Background(), nil, origin.link("/play/5678")); err != nil || got != (Probed{Bytes: 700}) {
		t.Errorf("probed as %+v, %v", got, err)
	}
}

func TestAStreamWithNoLengthHasNone(t *testing.T) {
	origin := newPortal(t)
	origin.file("/live/7.ts", make([]byte, 100_000), served{typ: "video/mp2t", noLength: true})
	if got, err := Probe(context.Background(), nil, origin.link("/live/7.ts")); err != nil || got != (Probed{Bytes: Unknown, Extension: "ts"}) {
		t.Errorf("probed as %+v, %v", got, err)
	}
}

func TestAPlaylistIsKnownByItsTypeItsNameOrItsFirstLine(t *testing.T) {
	origin := newPortal(t)
	want := Probed{Bytes: Unknown, HLS: true, Extension: "ts"}
	origin.text("/a", "#EXTM3U\n")
	origin.text("/b/index.m3u8", "#EXTM3U\n", "text/plain")
	origin.text("/c", "#EXTM3U\n#EXT-X-ENDLIST\n", "application/octet-stream")
	origin.text("/d", "", "application/x-mpegURL")
	for _, path := range []string{"/a", "/b/index.m3u8", "/c", "/d"} {
		if got, err := Probe(context.Background(), nil, origin.link(path)); err != nil || got != want {
			t.Errorf("%s probed as %+v, %v", path, got, err)
		}
	}
}

func TestARefusalOrNoServerFails(t *testing.T) {
	origin := newPortal(t)
	origin.route("/gone", func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusForbidden) })
	for _, stream := range []Stream{origin.link("/nothing"), origin.link("/gone"), {URL: "not a link"}, {URL: "ftp://x/film.mkv"}} {
		if got, err := Probe(context.Background(), nil, stream); err == nil {
			t.Errorf("%s probed as %+v", stream.URL, got)
		} else if strings.Contains(err.Error(), "token=") {
			t.Errorf("the error holds the link: %v", err)
		}
	}
	// A look that is given up on says so, in the context's words.
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := Probe(ctx, nil, origin.link("/gone")); err != context.Canceled {
		t.Errorf("given up on, it failed with %v", err)
	}
	// And a server that is not there fails without naming the link.
	origin.server.Close()
	if _, err := Probe(context.Background(), nil, origin.link("/films/night.mkv")); err == nil || strings.Contains(err.Error(), "token=") {
		t.Errorf("with no server it failed with %v", err)
	}
}

func TestAnExtensionIsOneAFilmOrATrackHas(t *testing.T) {
	for address, want := range map[string]string{
		"http://x/films/night.MKV?token=1":   "mkv",
		"http://x/films/night.mp4#t=10":      "mp4",
		"http://x/play.php?file=night.mkv":   "",
		"http://x/films/night.exe":           "",
		"http://x/films/night":               "",
		"http://x/a.b/night":                 "",
		"http://x/live/7.ts":                 "ts",
		"http://x/audio/track.flac?x=.mp3":   "flac",
		"http://x/films/the.long.night.m4v/": "",
	} {
		if got := extensionOf(address); got != want {
			t.Errorf("extensionOf(%q) = %q, want %q", address, got, want)
		}
	}
}
