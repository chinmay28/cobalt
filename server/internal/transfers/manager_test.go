package transfers

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"math/rand"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"reflect"
	"regexp"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/chinmay28/cobalt/server/internal/davfake"
	"github.com/chinmay28/cobalt/server/internal/relay"
	"github.com/chinmay28/cobalt/server/internal/webdav"
)

// The manager's tests are the Kotlin module's (TransferManagerTest.kt), ported
// test for test and run against the same two fakes: a share that keeps SAND
// Harbor's contract, and a stream server that hangs up, dawdles and hands out
// a new link every time. Those the Go side needed of its own are at the end.

const kib = 1024

// quick is a day's patience in a second.
func quick() timing {
	t := defaultTiming()
	t.backoff = func(int) time.Duration { return 10 * time.Millisecond }
	t.sinkPatience = 3 * time.Second
	t.livePartPatience = 400 * time.Millisecond
	t.storingPoll = 20 * time.Millisecond
	t.storeTries = 3
	t.liveFlushAfter = 150 * time.Millisecond
	t.checkpointEvery = 0
	t.sourceFailures = 5
	t.restarts = 3
	t.reloadShare = 0.05
	t.reloadSoonest = 40 * time.Millisecond
	return t
}

// rig is a share, a stream server, and the managers a test starts over them.
type rig struct {
	t      *testing.T
	share  *davfake.Share
	dav    *httptest.Server
	portal *portal
	http   *http.Client
	// sharing is how many requests the share is in the middle of.
	sharing atomic.Int32

	mu    sync.Mutex
	logs  []string
	stops map[*Manager]func()
}

func newRig(t *testing.T) *rig {
	t.Helper()
	r := &rig{
		t:     t,
		share: davfake.New(davfake.Options{MaxPartSize: 64 * kib}),
		http:  relay.NewClient(nil),
		stops: map[*Manager]func(){},
	}
	r.dav = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, req *http.Request) {
		r.sharing.Add(1)
		defer r.sharing.Add(-1)
		r.share.ServeHTTP(w, req)
	}))
	r.portal = newPortal(t)
	t.Cleanup(func() {
		r.http.CloseIdleConnections()
		r.dav.Close()
		if t.Failed() {
			t.Log("what the managers logged:\n" + strings.Join(r.logged(), "\n"))
		}
	})
	return r
}

func (r *rig) log(line string) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.logs = append(r.logs, line)
}

func (r *rig) logged() []string {
	r.mu.Lock()
	defer r.mu.Unlock()
	return append([]string(nil), r.logs...)
}

// here is the share as Settings would have it.
func (r *rig) here() (webdav.Share, bool) {
	return webdav.Share{URL: davfake.URL(r.dav.URL, "Cobalt"), Password: r.share.Password()}, true
}

// manager starts a manager over the rig, changed as change says.
func (r *rig) manager(change ...func(*Options)) *Manager {
	r.t.Helper()
	timing := quick()
	o := Options{Links: r.portal.links(), Shares: ShareFunc(r.here), HTTP: r.http, Log: r.log, timing: &timing}
	for _, c := range change {
		c(&o)
	}
	m := NewManager(o)
	ctx, cancel := context.WithCancel(context.Background())
	stop := func() {
		cancel()
		m.Wait()
	}
	r.mu.Lock()
	r.stops[m] = stop
	r.mu.Unlock()
	r.t.Cleanup(stop)
	m.Start(ctx)
	return m
}

// kill stops a manager as the server stopping would, and waits until the
// share has dealt with whatever was on its way to it.
func (r *rig) kill(m *Manager) {
	r.t.Helper()
	r.mu.Lock()
	stop := r.stops[m]
	r.mu.Unlock()
	stop()
	r.eventually(func() bool { return r.sharing.Load() == 0 })
}

func withStore(s Store) func(*Options)   { return func(o *Options) { o.Store = s } }
func withTiming(t timing) func(*Options) { return func(o *Options) { o.timing = &t } }
func withLinks(l LinkFunc) func(*Options) {
	return func(o *Options) { o.Links = l }
}

func randomBytes(n int, seed ...int) []byte {
	s := n
	if len(seed) > 0 {
		s = seed[0]
	}
	out := make([]byte, n)
	rand.New(rand.NewSource(int64(s))).Read(out)
	return out
}

// film is a file to save, served from the path named after it. total is its
// length if known; at is when it was asked for, in milliseconds.
func film(id string, total int64, at ...int64) Job {
	created := int64(1)
	if len(at) > 0 {
		created = at[0]
	}
	return Job{
		ID: id, Kind: File, Title: id, Folder: "Video club", Profile: "p",
		Origin: Origin{Media: &Media{Section: "vod", ID: id, Name: id, Cmd: "cmd", Kind: "playable"}},
		Path:   "Video club/" + id + ".mkv", Total: total, CreatedAt: time.UnixMilli(created),
	}
}

// recording is a channel to record for d from now.
func recording(id string, d time.Duration) Job {
	return Job{
		ID: id, Kind: Live, Title: id, Folder: "Recordings", Profile: "p",
		Origin: Origin{Live: &Channel{ID: "7", Number: 7, Name: "News", Cmd: "cmd"}},
		Path:   "Recordings/" + id + ".ts", Total: Unknown, CreatedAt: time.UnixMilli(1), EndsAt: time.Now().Add(d),
	}
}

func onShare(job Job) string { return "/Cobalt/" + job.Path }

// stored is the file a job left on the share; nil if there is none.
func (r *rig) stored(job Job) []byte {
	data, ok := r.share.File(onShare(job))
	if !ok {
		return nil
	}
	return data
}

func (r *rig) eventually(what func() bool) {
	r.t.Helper()
	for until := time.Now().Add(10 * time.Second); !what(); time.Sleep(2 * time.Millisecond) {
		if time.Now().After(until) {
			r.t.Fatal("still not so")
		}
	}
}

func find(m *Manager, id string) (Job, bool) {
	for _, job := range m.Jobs() {
		if job.ID == id {
			return job, true
		}
	}
	return Job{}, false
}

// await waits until the job with id is as until says, and gives it.
func (r *rig) await(m *Manager, id string, until func(Job) bool) Job {
	r.t.Helper()
	deadline := time.Now().Add(15 * time.Second)
	for {
		job, ok := find(m, id)
		if ok && until(job) {
			return job
		}
		if time.Now().After(deadline) {
			r.t.Fatalf("job %s is %+v", id, job)
		}
		time.Sleep(time.Millisecond)
	}
}

func (r *rig) done(m *Manager, id string) Job {
	r.t.Helper()
	job := r.await(m, id, func(j Job) bool { return !j.Active() })
	if job.State != Done {
		r.t.Fatalf("job %s ended %s: %s", id, job.State, job.Error)
	}
	return job
}

func (r *rig) failed(m *Manager, id string) Job {
	r.t.Helper()
	job := r.await(m, id, func(j Job) bool { return !j.Active() })
	if job.State != Failed {
		r.t.Fatalf("job %s ended %s, want failed", id, job.State)
	}
	return job
}

// same fails the test unless got is want, byte for byte.
func same(t *testing.T, want, got []byte) {
	t.Helper()
	if !bytes.Equal(want, got) {
		t.Fatalf("%d bytes arrived, and are not the %d that were sent", len(got), len(want))
	}
}

// watch collects the list of jobs each time it changes, until stop.
func watch(m *Manager) (seen func() [][]Job, stop func()) {
	ticks, cancel := m.Subscribe()
	var mu sync.Mutex
	var all [][]Job
	done := make(chan struct{})
	quit := make(chan struct{})
	go func() {
		defer close(done)
		for {
			select {
			case <-ticks:
				jobs := m.Jobs()
				mu.Lock()
				all = append(all, jobs)
				mu.Unlock()
			case <-quit:
				return
			}
		}
	}()
	return func() [][]Job {
			mu.Lock()
			defer mu.Unlock()
			return append([][]Job(nil), all...)
		}, func() {
			cancel()
			close(quit)
			<-done
		}
}

// lastTo is the Content-Range of the last request the share saw for path.
func (r *rig) lastTo(path string) string {
	last := ""
	for _, req := range r.share.Requests() {
		if req.Path == path {
			last = req.ContentRange
		}
	}
	return last
}

func (r *rig) sawRange(contentRange string) bool {
	for _, req := range r.share.Requests() {
		if req.ContentRange == contentRange {
			return true
		}
	}
	return false
}

func (r *rig) sawDelete(path string) bool {
	for _, req := range r.share.Requests() {
		if req.Method == http.MethodDelete && (path == "" || req.Path == path) {
			return true
		}
	}
	return false
}

// --- a file, in parts --------------------------------------------------------

func TestAFileGoesInPartsAndArrivesAsItWas(t *testing.T) {
	r := newRig(t)
	data := randomBytes(300 * kib)
	r.portal.file("/night", data)
	m := r.manager()
	job := film("night", int64(len(data)))
	added := m.Add(job)
	if len(added) != 1 || added[0].State != Queued && added[0].State != Running {
		t.Fatalf("added %+v", added)
	}
	if !m.Active() {
		t.Error("a manager with a job waiting says it has nothing to do")
	}

	done := r.done(m, "night")
	same(t, data, r.stored(job))
	if done.Bytes != int64(len(data)) || done.Total != int64(len(data)) || done.Error != "" || done.Rate != 0 {
		t.Errorf("done as %+v", done)
	}
	if done.FinishedAt.IsZero() {
		t.Error("a finished job does not say when it finished")
	}
	r.eventually(func() bool { return !m.Active() })
	// 300 KiB through a share that takes 64 KiB at a time.
	want := []int64{64 * kib, 64 * kib, 64 * kib, 64 * kib, 44 * kib}
	if got := r.share.PartSizes(onShare(job)); fmt.Sprint(got) != fmt.Sprint(want) {
		t.Errorf("parts of %v, want %v", got, want)
	}
	if !r.sawRange("bytes 0-65535/307200") {
		t.Error("the first part did not say how long the file is")
	}
	if n := len(r.portal.hitsAt("/night")); n != 1 {
		t.Errorf("the portal was asked %d times, want once", n)
	}
	if !r.share.HasFolder("/Cobalt/Video club") {
		t.Error("the folder was not made")
	}
}

func TestAFileWhoseLengthNobodySaysEndsWithTheQuestion(t *testing.T) {
	r := newRig(t)
	data := randomBytes(150 * kib)
	r.portal.file("/night", data, served{noLength: true})
	m := r.manager()
	job := film("night", Unknown)
	m.Add(job)
	done := r.done(m, "night")
	same(t, data, r.stored(job))
	if done.Total != int64(len(data)) {
		t.Errorf("total %d, want %d", done.Total, len(data))
	}
	if got, want := r.lastTo(onShare(job)), fmt.Sprintf("bytes */%d", len(data)); got != want {
		t.Errorf("the file was closed with %q, want %q", got, want)
	}
	if !r.sawRange("bytes 0-65535/*") {
		t.Error("the parts did not go as of unknown length")
	}
}

func TestWhenThePortalHangsUpMidFileItIsAskedForTheRestThroughANewLink(t *testing.T) {
	r := newRig(t)
	data := randomBytes(400 * kib)
	r.portal.file("/night", data, served{cuts: 2})
	m := r.manager()
	job := film("night", int64(len(data)))
	m.Add(job)
	r.done(m, "night")
	same(t, data, r.stored(job))

	hits := r.portal.hitsAt("/night")
	if len(hits) != 3 {
		t.Fatalf("%d requests, want 3: %+v", len(hits), hits)
	}
	if hits[0].rng != "" {
		t.Errorf("the first request asked for %q", hits[0].rng)
	}
	rest := regexp.MustCompile(`^bytes=[1-9][0-9]*-$`)
	tokens := map[string]bool{hits[0].token: true}
	for _, h := range hits[1:] {
		if !rest.MatchString(h.rng) {
			t.Errorf("a later request asked for %q, want the rest", h.rng)
		}
		tokens[h.token] = true
	}
	if len(tokens) != 3 {
		t.Errorf("%d links used, want a new one each time", len(tokens))
	}
}

func TestAPortalThatDoesNotDoRangesHasTheFrontOfTheFileReadPast(t *testing.T) {
	r := newRig(t)
	data := randomBytes(200 * kib)
	r.portal.file("/night", data, served{noRanges: true, cuts: 1})
	m := r.manager()
	job := film("night", int64(len(data)))
	m.Add(job)
	r.done(m, "night")
	same(t, data, r.stored(job))
}

func TestAPartTheShareDidNotKeepIsSentAgainAndThePortalIsNotAskedTwice(t *testing.T) {
	r := newRig(t)
	data := randomBytes(300 * kib)
	r.portal.file("/night", data)
	// One discarded, one that never arrived, one that arrived but whose
	// answer was lost.
	r.share.Fail(davfake.Discard, davfake.Drop, davfake.LoseAnswer)
	m := r.manager()
	job := film("night", int64(len(data)))
	m.Add(job)
	r.done(m, "night")
	same(t, data, r.stored(job))
	if n := len(r.portal.hitsAt("/night")); n != 1 {
		t.Errorf("the portal was asked %d times, want once", n)
	}
	// Five parts, two of them sent twice.
	if n := len(r.share.PartSizes(onShare(job))); n != 7 {
		t.Errorf("%d parts sent, want 7", n)
	}
}

func TestANewManagerCarriesOnFromWhatTheShareHolds(t *testing.T) {
	r := newRig(t)
	data := randomBytes(640 * kib)
	r.portal.file("/night", data, served{chunk: 32 * kib, every: 25 * time.Millisecond})
	store := MemoryStore()
	job := film("night", int64(len(data)))

	first := r.manager(withStore(store))
	first.Add(job)
	r.await(first, "night", func(j Job) bool { return j.Bytes >= 128*kib })
	// The process dies.
	r.kill(first)
	held, ok := r.share.Arrived(onShare(job))
	if !ok || held < 128*kib || held >= int64(len(data)) {
		t.Fatalf("the share holds %d bytes (%v) of %d", held, ok, len(data))
	}
	kept, _ := store.Load()
	if len(kept) != 1 || !kept[0].Active() {
		t.Fatalf("the store holds %+v", kept)
	}
	before := len(r.portal.hits())

	second := r.manager(withStore(store))
	if jobs := second.Jobs(); len(jobs) != 1 || jobs[0].State != Running {
		t.Fatalf("the new manager starts with %+v", jobs)
	}
	r.done(second, "night")
	same(t, data, r.stored(job))
	// It asked the portal only for what the share did not have.
	if got, want := r.portal.hits()[before].rng, fmt.Sprintf("bytes=%d-", held); got != want {
		t.Errorf("the portal was asked for %q, want %q", got, want)
	}
}

func TestAShareThatForgotTheFileIsSentItFromTheStart(t *testing.T) {
	r := newRig(t)
	data := randomBytes(300 * kib)
	r.portal.file("/night", data)
	job := film("night", int64(len(data)))
	job.State, job.Bytes = Running, 128*kib
	m := r.manager(withStore(MemoryStore(job)))
	r.done(m, "night")
	same(t, data, r.stored(job))
	if rng := r.portal.hitsAt("/night")[0].rng; rng != "" {
		t.Errorf("the portal was asked for %q, want the whole file", rng)
	}
}

func TestAShareThatForgetsHalfWayIsSentTheFileFromTheStart(t *testing.T) {
	r := newRig(t)
	data := randomBytes(640 * kib)
	r.portal.file("/night", data, served{chunk: 32 * kib, every: 20 * time.Millisecond})
	m := r.manager()
	job := film("night", int64(len(data)))
	m.Add(job)
	r.await(m, "night", func(j Job) bool { return j.Bytes >= 128*kib })
	r.share.Forget()
	r.done(m, "night")
	same(t, data, r.stored(job))
}

func TestAFileTheShareAlreadyHasIsDoneWithoutAByteSent(t *testing.T) {
	r := newRig(t)
	data := randomBytes(100 * kib)
	job := film("night", int64(len(data)))
	r.share.Put(onShare(job), data)
	m := r.manager()
	m.Add(job)
	done := r.done(m, "night")
	if done.Bytes != int64(len(data)) {
		t.Errorf("done with %d bytes, want %d", done.Bytes, len(data))
	}
	if n := r.portal.linksGiven(); n != 0 {
		t.Errorf("%d links asked for, want none", n)
	}
	if parts := r.share.PartSizes(onShare(job)); len(parts) != 0 {
		t.Errorf("parts %v were sent", parts)
	}
}

func TestAFileAlreadyThereIsMarkedSkipped(t *testing.T) {
	r := newRig(t)
	data := randomBytes(100 * kib)
	job := film("night", int64(len(data)))
	r.share.Put(onShare(job), data)
	m := r.manager()
	m.Add(job)
	if done := r.done(m, "night"); !done.Skipped {
		t.Error("a file that was there already is not marked as skipped")
	}
}

func TestAFileThatIsSentIsNotMarkedSkipped(t *testing.T) {
	r := newRig(t)
	data := randomBytes(100 * kib)
	r.portal.file("/night", data, served{})
	m := r.manager()
	m.Add(film("night", int64(len(data))))
	if done := r.done(m, "night"); done.Skipped {
		t.Error("a file that was sent is marked as skipped")
	}
}

func TestAFileAlreadyThereWhoseLengthIsLearntLateIsNotSent(t *testing.T) {
	r := newRig(t)
	data := randomBytes(100 * kib)
	r.portal.file("/night", data, served{})
	job := film("night", Unknown)
	r.share.Put(onShare(job), data)
	m := r.manager()
	m.Add(job)
	done := r.done(m, "night")
	if !done.Skipped || done.Bytes != int64(len(data)) || done.Total != int64(len(data)) {
		t.Errorf("done as %+v, want skipped at %d bytes", done, len(data))
	}
	if parts := r.share.PartSizes(onShare(job)); len(parts) != 0 {
		t.Errorf("parts %v were sent", parts)
	}
}

func TestAFileOfTheSameNameAndAnotherLengthIsSentAndReplacesIt(t *testing.T) {
	for _, total := range []int64{100 * kib, Unknown} {
		r := newRig(t)
		data := randomBytes(100 * kib)
		r.portal.file("/night", data, served{})
		job := film("night", total)
		r.share.Put(onShare(job), randomBytes(60*kib))
		m := r.manager()
		m.Add(job)
		if done := r.done(m, "night"); done.Skipped {
			t.Errorf("total %d: skipped, with a file of another length there", total)
		}
		same(t, data, r.stored(job))
	}
}

func TestAJobThatReplacesSendsAFileThatIsAlreadyThere(t *testing.T) {
	for _, total := range []int64{100 * kib, Unknown} {
		r := newRig(t)
		data := randomBytes(100 * kib)
		r.portal.file("/night", data, served{})
		job := film("night", total)
		job.Replace = true
		// The same length, and other bytes: only sending it makes it match.
		r.share.Put(onShare(job), randomBytes(100*kib))
		m := r.manager()
		m.Add(job)
		done := r.done(m, "night")
		if done.Skipped || done.Bytes != int64(len(data)) {
			t.Errorf("total %d: done as %+v, want sent", total, done)
		}
		same(t, data, r.stored(job))
	}
}

func TestAJobThatReplacesIsNotSentTwiceOnceItIsStored(t *testing.T) {
	r := newRig(t)
	data := randomBytes(100 * kib)
	job := film("night", int64(len(data)))
	job.Replace = true
	// As the server finds it after a restart: every byte confirmed, and the
	// share has since stored the file.
	job.State, job.Bytes = Running, int64(len(data))
	r.share.Put(onShare(job), data)
	m := r.manager()
	m.Add(job)
	if done := r.done(m, "night"); done.Skipped {
		t.Error("marked as skipped, though this job sent it")
	}
	if parts := r.share.PartSizes(onShare(job)); len(parts) != 0 {
		t.Errorf("parts %v were sent again", parts)
	}
}

func TestAFileAllThereButNotYetStoredWaitsAsStoring(t *testing.T) {
	r := newRig(t)
	data := randomBytes(100 * kib)
	r.portal.file("/night", data)
	r.share.SetStoringAsks(4)
	timing := quick()
	timing.storingPoll = 100 * time.Millisecond
	m := r.manager(withTiming(timing))
	job := film("night", int64(len(data)))
	m.Add(job)
	storing := r.await(m, "night", func(j Job) bool { return j.State == Storing })
	if storing.Bytes != int64(len(data)) {
		t.Errorf("storing with %d bytes, want all %d", storing.Bytes, len(data))
	}
	if !m.Active() {
		t.Error("a job being stored is not one the manager is busy with")
	}
	r.done(m, "night")
	same(t, data, r.stored(job))
}

func TestAShareThatFailsToStoreIsAskedAgainAndNotForEver(t *testing.T) {
	r := newRig(t)
	data := randomBytes(100 * kib)
	r.portal.file("/night", data)
	r.portal.file("/day", data)
	m := r.manager()

	r.share.SetStoreFailures(2)
	night := film("night", int64(len(data)))
	m.Add(night)
	r.done(m, "night")
	same(t, data, r.stored(night))

	r.share.SetStoreFailures(99)
	m.Add(film("day", int64(len(data))))
	failed := r.failed(m, "day")
	if !strings.HasPrefix(failed.Error, "SAND could not store the file") {
		t.Errorf("failed with %q", failed.Error)
	}
	if !failed.Retryable {
		t.Error("a file the share could not store this time cannot be tried again")
	}
	if n := len(r.portal.hitsAt("/day")); n != 1 {
		t.Errorf("the portal was asked %d times, want once", n)
	}
}

// --- playlists ---------------------------------------------------------------

// playlistFilm puts a film in segments at /night, and gives what it comes to
// joined end to end.
func playlistFilm(r *rig) []byte {
	header := randomBytes(20*kib, 1)
	var segments [][]byte
	for i := 0; i < 3; i++ {
		segments = append(segments, randomBytes((50+20*i)*kib, 10+i))
	}
	r.portal.text("/night", "#EXTM3U\n"+
		"#EXT-X-STREAM-INF:BANDWIDTH=800000\nlow/index.m3u8\n"+
		"#EXT-X-STREAM-INF:BANDWIDTH=2800000,CODECS=\"avc1.4d401f,mp4a.40.2\"\nhigh/index.m3u8\n")
	list := "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MAP:URI=\"init.mp4\"\n"
	whole := append([]byte(nil), header...)
	r.portal.file("/high/init.mp4", header)
	for i, segment := range segments {
		list += fmt.Sprintf("#EXTINF:4.0,\nseg%d.m4s\n", i)
		r.portal.file(fmt.Sprintf("/high/seg%d.m4s", i), segment)
		whole = append(whole, segment...)
	}
	r.portal.text("/high/index.m3u8", list+"#EXT-X-ENDLIST\n")
	return whole
}

func TestAFilmInSegmentsIsTheBestVariantsJoinedEndToEnd(t *testing.T) {
	r := newRig(t)
	data := playlistFilm(r)
	m := r.manager()
	job := film("night", Unknown)
	m.Add(job)
	done := r.done(m, "night")
	same(t, data, r.stored(job))
	if done.Total != int64(len(data)) {
		t.Errorf("total %d, want %d", done.Total, len(data))
	}
	for _, h := range r.portal.hits() {
		if strings.HasPrefix(h.path, "/low") {
			t.Errorf("the lesser variant was fetched: %s", h.path)
		}
	}
	if got, want := r.lastTo(onShare(job)), fmt.Sprintf("bytes */%d", len(data)); got != want {
		t.Errorf("the file was closed with %q, want %q", got, want)
	}
	if n := len(r.portal.hitsAt("/high/seg1.m4s")); n != 1 {
		t.Errorf("a segment was fetched %d times", n)
	}
}

// upload puts the first bytes of a file on the share as an upload under way,
// in the parts given.
func (r *rig) upload(job Job, data []byte, parts ...int) {
	r.t.Helper()
	share, _ := r.here()
	client := webdav.New(share, r.http)
	ctx := context.Background()
	if err := client.Mkdirs(ctx, job.Folders()); err != nil {
		r.t.Fatal(err)
	}
	at := 0
	for _, n := range parts {
		answer, err := client.PutPart(ctx, job.Path, int64(at), data[at:at+n], webdav.Unknown)
		if err != nil || answer != webdav.At(int64(at+n)) {
			r.t.Fatalf("putting a part: %v, %v", answer, err)
		}
		at += n
	}
}

func TestAFilmInSegmentsCarriesOnFromItsNoteOfWhereItWas(t *testing.T) {
	r := newRig(t)
	data := playlistFilm(r)
	// init (20 KiB) and segment 0 (50 KiB) are there, and 1000 bytes of
	// segment 1.
	held := 70*kib + 1000
	job := film("night", Unknown)
	job.State, job.Bytes, job.Cursor = Running, int64(held), "2:1000"
	r.upload(job, data, 40*kib, held-40*kib)

	m := r.manager(withStore(MemoryStore(job)))
	r.done(m, "night")
	same(t, data, r.stored(job))
	if n := len(r.portal.hitsAt("/high/init.mp4")) + len(r.portal.hitsAt("/high/seg0.m4s")); n != 0 {
		t.Errorf("%d requests for what the share already held", n)
	}
	if hits := r.portal.hitsAt("/high/seg1.m4s"); len(hits) != 1 || hits[0].rng != "bytes=1000-" {
		t.Errorf("segment 1 was asked for as %+v, want once from byte 1000", hits)
	}
}

func TestAFilmInSegmentsWhosePlaceIsNotKnownStartsAgain(t *testing.T) {
	r := newRig(t)
	data := playlistFilm(r)
	job := film("night", Unknown)
	job.State, job.Bytes, job.Cursor = Running, 5000, "0:5000"
	// The share holds more than the job remembers sending.
	r.upload(job, data, 9000)
	m := r.manager(withStore(MemoryStore(job)))
	r.done(m, "night")
	same(t, data, r.stored(job))
}

func TestAnEncryptedStreamIsNotSaved(t *testing.T) {
	r := newRig(t)
	r.portal.text("/night", "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST\n")
	m := r.manager()
	m.Add(film("night", Unknown))
	if got := r.failed(m, "night").Error; got != "This stream is encrypted, and cannot be saved" {
		t.Errorf("failed with %q", got)
	}
}

// --- recordings --------------------------------------------------------------

// channel is how a channel is sent: a transport stream with no end in sight,
// 16 KiB every 20 ms.
var channel = served{typ: "video/mp2t", chunk: 16 * kib, every: 20 * time.Millisecond, noLength: true}

// prefix fails the test unless kept is the front of sent.
func prefix(t *testing.T, sent, kept []byte) {
	t.Helper()
	if len(kept) > len(sent) || !bytes.Equal(sent[:len(kept)], kept) {
		t.Fatalf("the %d bytes kept are not the first of what the channel sent", len(kept))
	}
}

func TestARecordingStopsWhenItsTimeIsUpAndEndsWithTheQuestion(t *testing.T) {
	r := newRig(t)
	sent := randomBytes(4096 * kib)
	r.portal.file("/news", sent, channel)
	m := r.manager()
	job := recording("news", 700*time.Millisecond)
	m.Add(job)
	done := r.done(m, "news")

	kept := r.stored(job)
	if len(kept) < 64*kib || len(kept) >= len(sent) {
		t.Fatalf("%d bytes were kept", len(kept))
	}
	prefix(t, sent, kept)
	if done.Bytes != int64(len(kept)) || done.Total != int64(len(kept)) {
		t.Errorf("done with %d of %d, and %d on the share", done.Bytes, done.Total, len(kept))
	}
	if got, want := r.lastTo(onShare(job)), fmt.Sprintf("bytes */%d", len(kept)); got != want {
		t.Errorf("the recording was closed with %q, want %q", got, want)
	}
	for _, req := range r.share.Requests() {
		if req.Path == onShare(job) && req.BodySize > 0 && !strings.HasSuffix(req.ContentRange, "/*") {
			t.Errorf("a part of a recording said how long it is: %q", req.ContentRange)
		}
	}
	// It ran for about as long as was asked.
	if over := done.FinishedAt.Sub(job.EndsAt); over < 0 || over > 3*time.Second {
		t.Errorf("it finished %v after its time was up", over)
	}
}

func TestARecordingWhoseStreamEndsIsPickedUpAgainAndBothHalvesKept(t *testing.T) {
	r := newRig(t)
	before := randomBytes(100*kib, 1)
	after := randomBytes(4096*kib, 2)
	var calls atomic.Int32
	r.portal.route("/news", func(w http.ResponseWriter, req *http.Request) {
		if calls.Add(1) == 1 {
			serve(w, req, before, served{typ: "video/mp2t"}, false)
			return
		}
		serve(w, req, after, served{typ: "video/mp2t", chunk: 16 * kib, every: 20 * time.Millisecond}, false)
	})
	m := r.manager()
	job := recording("news", 700*time.Millisecond)
	m.Add(job)
	r.done(m, "news")

	kept := r.stored(job)
	if len(kept) <= len(before) {
		t.Fatalf("%d bytes were kept, want more than the first stream's %d", len(kept), len(before))
	}
	same(t, before, kept[:len(before)])
	prefix(t, after, kept[len(before):])
	tokens := map[string]bool{}
	for _, h := range r.portal.hitsAt("/news") {
		tokens[h.token] = true
	}
	if len(tokens) != 2 {
		t.Errorf("%d links used, want 2", len(tokens))
	}
}

func TestARecordingKeepsGoingWhileTheShareDropsParts(t *testing.T) {
	r := newRig(t)
	sent := randomBytes(4096 * kib)
	r.portal.file("/news", sent, channel)
	r.share.Fail(davfake.Discard, davfake.Drop)
	m := r.manager()
	job := recording("news", 700*time.Millisecond)
	m.Add(job)
	r.done(m, "news")
	kept := r.stored(job)
	if len(kept) == 0 {
		t.Fatal("nothing was kept")
	}
	prefix(t, sent, kept)
}

func TestALivePlaylistsSegmentsAreEachTakenOnce(t *testing.T) {
	r := newRig(t)
	var whole []byte
	for n := 10; n <= 13; n++ {
		segment := randomBytes(40*kib, n)
		r.portal.file(fmt.Sprintf("/live/s%d.ts", n), segment, served{typ: "video/mp2t"})
		whole = append(whole, segment...)
	}
	var reads atomic.Int32
	r.portal.route("/news", func(w http.ResponseWriter, req *http.Request) {
		// The window slides: 10 11, then 11 12, then 12 13 for good.
		first := 10 + min(int(reads.Add(1))-1, 2)
		w.Header().Set("Content-Type", "application/x-mpegURL")
		fmt.Fprintf(w, "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:%d\n"+
			"#EXTINF:1.0,\nlive/s%d.ts\n#EXTINF:1.0,\nlive/s%d.ts\n", first, first, first+1)
	})
	m := r.manager()
	job := recording("news", 800*time.Millisecond)
	m.Add(job)
	r.done(m, "news")

	same(t, whole, r.stored(job))
	for n := 10; n <= 13; n++ {
		if hits := len(r.portal.hitsAt(fmt.Sprintf("/live/s%d.ts", n))); hits != 1 {
			t.Errorf("segment %d was fetched %d times", n, hits)
		}
	}
	if reads.Load() <= 3 {
		t.Errorf("the playlist was read %d times", reads.Load())
	}
	// One link did for the whole recording.
	if n := r.portal.linksGiven(); n != 1 {
		t.Errorf("%d links asked for, want 1", n)
	}
}

func TestARecordingStoppedEarlyIsStoredWithWhatItHad(t *testing.T) {
	r := newRig(t)
	sent := randomBytes(4096 * kib)
	r.portal.file("/news", sent, channel)
	m := r.manager()
	job := recording("news", time.Minute)
	m.Add(job)
	running := r.await(m, "news", func(j Job) bool { return j.Bytes >= 128*kib })
	asked := time.Now()

	m.Stop("news")
	done := r.done(m, "news")
	kept := r.stored(job)
	if int64(len(kept)) < running.Bytes {
		t.Fatalf("%d bytes kept, fewer than the %d it had", len(kept), running.Bytes)
	}
	prefix(t, sent, kept)
	if done.Bytes != int64(len(kept)) || done.Total != int64(len(kept)) {
		t.Errorf("done with %d of %d, and %d on the share", done.Bytes, done.Total, len(kept))
	}
	// It ended when asked, not a minute later, and the job says so.
	if done.EndsAt.Before(asked) || done.EndsAt.After(asked.Add(time.Second)) {
		t.Errorf("it says it ended %v after it was asked to", done.EndsAt.Sub(asked))
	}
	if done.FinishedAt.Before(asked) || done.FinishedAt.After(asked.Add(5*time.Second)) {
		t.Errorf("it finished %v after it was asked to", done.FinishedAt.Sub(asked))
	}
	if r.sawDelete("") {
		t.Error("something was deleted from the share")
	}
	if got, want := r.lastTo(onShare(job)), fmt.Sprintf("bytes */%d", len(kept)); got != want {
		t.Errorf("the recording was closed with %q, want %q", got, want)
	}
	// Stopping what has ended changes nothing.
	m.Stop("news")
	if again, _ := find(m, "news"); !reflect.DeepEqual(again, done) {
		t.Errorf("stopped again it is %+v, was %+v", again, done)
	}
}

func TestARecordingIsStoppedAtOnceEvenWhileItsChannelIsSendingNothing(t *testing.T) {
	r := newRig(t)
	// About 40 KiB, and then nothing for two seconds at a time.
	sent := randomBytes(400 * kib)
	r.portal.file("/news", sent, served{typ: "video/mp2t", chunk: 40 * kib, every: 2 * time.Second, noLength: true})
	m := r.manager()
	job := recording("news", time.Minute)
	m.Add(job)
	r.eventually(func() bool { return len(r.portal.hitsAt("/news")) > 0 })
	// The first of it has been read and the channel has gone quiet: the
	// recording is waiting on it.
	time.Sleep(500 * time.Millisecond)
	if now, _ := find(m, "news"); now.Bytes != 0 {
		t.Fatalf("%d bytes were sent on while the part was still filling", now.Bytes)
	}

	asked := time.Now()
	m.Stop("news")
	done := r.done(m, "news")
	// It did not wait for the channel to speak again, and what it had in
	// hand was kept.
	if took := done.FinishedAt.Sub(asked); took > time.Second {
		t.Errorf("it took %v to stop", took)
	}
	kept := r.stored(job)
	if len(kept) < 39*kib || len(kept) > 40*kib {
		t.Fatalf("%d bytes were kept, want what the channel had sent", len(kept))
	}
	prefix(t, sent, kept)
	if r.sawDelete("") {
		t.Error("something was deleted from the share")
	}
}

func TestStoppingAFileIsCancellingIt(t *testing.T) {
	r := newRig(t)
	data := randomBytes(640 * kib)
	r.portal.file("/night", data, served{chunk: 32 * kib, every: 25 * time.Millisecond})
	m := r.manager()
	job := film("night", int64(len(data)))
	m.Add(job)
	r.await(m, "night", func(j Job) bool { return j.Bytes >= 128*kib })
	m.Stop("night")
	if now, _ := find(m, "night"); now.State != Cancelled {
		t.Fatalf("stopped, the file is %s", now.State)
	}
	r.eventually(func() bool { _, there := r.share.Arrived(onShare(job)); return !there })
	if r.stored(job) != nil {
		t.Error("a cancelled file was stored")
	}
	if !r.sawDelete(onShare(job)) {
		t.Error("the share was not told to drop it")
	}
}

func TestARecordingSaysHowFastItIsGoing(t *testing.T) {
	r := newRig(t)
	r.portal.file("/news", randomBytes(4096*kib), served{typ: "video/mp2t", chunk: 16 * kib, every: 50 * time.Millisecond, noLength: true})
	m := r.manager()
	m.Add(recording("news", time.Minute))
	going := r.await(m, "news", func(j Job) bool { return j.State == Running && j.Rate > 0 })
	// 16 KiB every 50 ms is 320 KiB a second, less what the server takes to
	// send it.
	// An early reading counts the first chunk, which was waiting, against
	// little time: it can run high.
	if going.Rate < 80*kib || going.Rate > 700*kib {
		t.Errorf("%d bytes a second, want about %d", going.Rate, 320*kib)
	}
	m.Stop("news")
	if rate := r.done(m, "news").Rate; rate != 0 {
		t.Errorf("done, it still says %d bytes a second", rate)
	}
}

// --- speed -------------------------------------------------------------------

// countingStore counts how often the list is saved.
type countingStore struct{ saves atomic.Int32 }

func (*countingStore) Load() ([]Job, error) { return nil, nil }
func (s *countingStore) Save([]Job) error   { s.saves.Add(1); return nil }

func TestAFileThatFitsInOnePartSaysHowFastItIsGoingWhileItGoes(t *testing.T) {
	r := newRig(t)
	// 64 KiB every 100 ms: 640 KiB a second, less what the server takes to
	// send it.
	const nominal = 640 * kib
	data := randomBytes(2048 * kib)
	r.portal.file("/night", data, served{chunk: 64 * kib, every: 100 * time.Millisecond})
	r.share.SetMaxPartSize(64 << 20)
	store := &countingStore{}
	timing := quick()
	timing.checkpointEvery = time.Second
	m := r.manager(withStore(store), withTiming(timing))
	seen, stop := watch(m)
	defer stop()
	job := film("night", int64(len(data)))
	m.Add(job)

	// Well before the one part is confirmed, there is a number to show.
	going := r.await(m, "night", func(j Job) bool { return j.State == Running && j.Rate > 0 })
	if going.Bytes != 0 {
		t.Errorf("%d bytes are counted as sent before the share has said so", going.Bytes)
	}
	done := r.done(m, "night")
	same(t, data, r.stored(job))
	if parts := r.share.PartSizes(onShare(job)); len(parts) != 1 || parts[0] != int64(len(data)) {
		t.Errorf("parts %v, want the file in one", parts)
	}

	readings := map[int64]bool{}
	for _, jobs := range seen() {
		if len(jobs) == 0 || jobs[0].State != Running {
			continue
		}
		// It is a reading, not progress: nothing is counted as sent by it.
		if jobs[0].Bytes != 0 {
			t.Errorf("%d bytes counted as sent while the one part was on its way", jobs[0].Bytes)
		}
		if rate := jobs[0].Rate; rate > 0 {
			readings[rate] = true
			if rate < nominal*3/10 || rate > nominal*15/10 {
				t.Errorf("a reading of %d bytes a second against %d", rate, nominal)
			}
		}
	}
	if len(readings) < 2 {
		t.Errorf("readings %v, want it said more than once", readings)
	}
	if done.Rate != 0 {
		t.Errorf("done, it still says %d bytes a second", done.Rate)
	}
	// Nor is a reading written down.
	if n := store.saves.Load(); n > 5 {
		t.Errorf("%d saves for one file in one part", n)
	}
}

func TestAJobThatIsBeingStoredSaysNoSpeed(t *testing.T) {
	r := newRig(t)
	data := randomBytes(100 * kib)
	r.portal.file("/night", data)
	r.share.SetStoringAsks(6)
	timing := quick()
	timing.storingPoll = 100 * time.Millisecond
	timing.speedEvery = 20 * time.Millisecond
	m := r.manager(withTiming(timing))
	m.Add(film("night", int64(len(data))))
	r.await(m, "night", func(j Job) bool { return j.State == Storing })
	seen, stop := watch(m)
	defer stop()
	r.done(m, "night")
	for _, jobs := range seen() {
		if jobs[0].Rate != 0 {
			t.Errorf("%s at %d bytes a second", jobs[0].State, jobs[0].Rate)
		}
	}
}

func TestARecordingWhoseTimePassedWhileTheServerWasAwayKeepsWhatReachedTheShare(t *testing.T) {
	r := newRig(t)
	part := randomBytes(5000)
	late := recording("late", -time.Second)
	late.State, late.Bytes = Running, 5000
	never := recording("never", -time.Second)
	never.State = Queued
	r.upload(late, part, len(part))

	m := r.manager(withStore(MemoryStore(late, never)))
	done := r.done(m, "late")
	same(t, part, r.stored(late))
	if done.Total != 5000 {
		t.Errorf("total %d, want 5000", done.Total)
	}
	if got := r.failed(m, "never").Error; got != "The recording time has passed" {
		t.Errorf("failed with %q", got)
	}
	if n := r.portal.linksGiven(); n != 0 {
		t.Errorf("%d links asked for, want none", n)
	}
}

func TestAChannelThatSendsNothingLeavesAFailureNotAnEmptyFile(t *testing.T) {
	r := newRig(t)
	m := r.manager()
	job := recording("news", 300*time.Millisecond)
	m.Add(job)
	if got := r.failed(m, "news").Error; got != "The channel sent nothing to record" {
		t.Errorf("failed with %q", got)
	}
	if r.stored(job) != nil {
		t.Error("an empty recording was stored")
	}
}

// --- the queue ---------------------------------------------------------------

func TestFilesGoOneAtATimeAndARecordingAlongside(t *testing.T) {
	r := newRig(t)
	data := randomBytes(256 * kib)
	r.portal.file("/one", data, served{chunk: 32 * kib, every: 25 * time.Millisecond})
	r.portal.file("/two", data)
	r.portal.file("/three", data)
	r.portal.file("/news", randomBytes(4096*kib), channel)
	m := r.manager()
	seen, stop := watch(m)
	defer stop()

	// Asked for in this order; the oldest film goes first whatever the order.
	three := film("three", int64(len(data)), 30)
	two := film("two", int64(len(data)), 20)
	one := film("one", int64(len(data)), 10)
	m.Add(three, two, one, recording("news", 500*time.Millisecond))
	r.await(m, "one", func(j Job) bool { return j.State == Running && j.Bytes > 0 })
	for id, want := range map[string]State{"two": Queued, "three": Queued, "news": Running} {
		if job, _ := find(m, id); job.State != want {
			t.Errorf("while the first film goes, %s is %s, want %s", id, job.State, want)
		}
	}

	for _, id := range []string{"one", "two", "three", "news"} {
		r.done(m, id)
	}
	for _, jobs := range seen() {
		busy := 0
		for _, job := range jobs {
			if job.Kind == File && (job.State == Running || job.State == Storing) {
				busy++
			}
		}
		if busy > 1 {
			t.Fatalf("%d files under way at once: %+v", busy, jobs)
		}
	}
	// On the share, each film was finished with before the next was begun.
	first, last := map[string]int{}, map[string]int{}
	for i, req := range r.share.Requests() {
		if req.Method != http.MethodPut {
			continue
		}
		if _, ok := first[req.Path]; !ok {
			first[req.Path] = i
		}
		last[req.Path] = i
	}
	if last[onShare(one)] > first[onShare(two)] || last[onShare(two)] > first[onShare(three)] {
		t.Errorf("the films overlapped on the share: first %v, last %v", first, last)
	}
	r.eventually(func() bool { return !m.Active() })
}

func TestACancelledJobStopsIsDroppedFromTheShareAndCanBeTriedAgain(t *testing.T) {
	r := newRig(t)
	data := randomBytes(640 * kib)
	r.portal.file("/night", data, served{chunk: 32 * kib, every: 25 * time.Millisecond})
	r.portal.file("/next", randomBytes(10*kib))
	m := r.manager()
	job := film("night", int64(len(data)), 1)
	m.Add(job, film("next", Unknown, 2))
	r.await(m, "night", func(j Job) bool { return j.Bytes >= 128*kib })

	m.Cancel("night")
	if now, _ := find(m, "night"); now.State != Cancelled || now.Rate != 0 || now.FinishedAt.IsZero() {
		t.Fatalf("cancelled, it is %+v", now)
	}
	r.eventually(func() bool { _, there := r.share.Arrived(onShare(job)); return !there })
	if r.stored(job) != nil {
		t.Error("a cancelled file was stored")
	}
	// The queue moves on.
	r.done(m, "next")
	if now, _ := find(m, "night"); now.State != Cancelled {
		t.Errorf("it is %s, want still cancelled", now.State)
	}
	r.eventually(func() bool { return !m.Active() })
	parts := len(r.share.PartSizes(onShare(job)))
	time.Sleep(150 * time.Millisecond)
	if now := len(r.share.PartSizes(onShare(job))); now != parts {
		t.Errorf("%d more parts were sent after it was cancelled", now-parts)
	}

	m.Retry("night")
	r.done(m, "night")
	same(t, data, r.stored(job))
}

func TestCancellingAllStopsEveryFileStartsNoneAndLeavesARecordingBe(t *testing.T) {
	r := newRig(t)
	data := randomBytes(640 * kib)
	r.portal.file("/one", data, served{chunk: 32 * kib, every: 25 * time.Millisecond})
	r.portal.file("/two", data)
	r.portal.file("/three", data)
	r.portal.file("/news", randomBytes(4096*kib), channel)
	m := r.manager()
	seen, stop := watch(m)
	defer stop()
	one := film("one", int64(len(data)), 1)
	m.Add(one, film("two", int64(len(data)), 2), film("three", int64(len(data)), 3), recording("news", 500*time.Millisecond))
	r.await(m, "one", func(j Job) bool { return j.Bytes >= 128*kib })

	m.CancelAll()
	for _, id := range []string{"one", "two", "three"} {
		if now, _ := find(m, id); now.State != Cancelled || now.Rate != 0 || now.FinishedAt.IsZero() {
			t.Errorf("cancelled with the rest, %s is %+v", id, now)
		}
	}
	// What the share held of the one under way is dropped.
	r.eventually(func() bool { _, there := r.share.Arrived(onShare(one)); return !there })
	// The recording is not a download, and goes on to its end.
	r.done(m, "news")
	r.eventually(func() bool { return !m.Active() })
	for _, jobs := range seen() {
		for _, job := range jobs {
			if job.ID != "one" && job.Kind == File && job.State == Running {
				t.Fatalf("%s was started on the way to cancelling them all", job.ID)
			}
		}
	}
	// With nothing left to cancel it does nothing.
	m.CancelAll()
	if now, _ := find(m, "news"); now.State != Done {
		t.Errorf("the recording is %s", now.State)
	}

	// Each can be tried again, as one cancelled by itself can.
	m.Retry("one")
	r.done(m, "one")
	same(t, data, r.stored(one))
}

func TestPausedFilesWaitWhereTheyAreAndCarryOnFromThereWhenResumed(t *testing.T) {
	r := newRig(t)
	data := randomBytes(640 * kib)
	r.portal.file("/one", data, served{chunk: 32 * kib, every: 25 * time.Millisecond})
	r.portal.file("/two", randomBytes(10*kib))
	r.portal.file("/later", randomBytes(10*kib))
	r.portal.file("/news", randomBytes(4096*kib), channel)
	store := MemoryStore()
	m := r.manager(withStore(store))
	one, two := film("one", int64(len(data)), 1), film("two", Unknown, 2)
	m.Add(one, two, recording("news", 300*time.Millisecond))
	r.await(m, "one", func(j Job) bool { return j.Bytes >= 128*kib })

	m.PauseAll()
	for _, id := range []string{"one", "two"} {
		if now, _ := find(m, id); now.State != Paused || now.Rate != 0 {
			t.Errorf("paused, %s is %+v", id, now)
		}
	}
	// A channel does not wait: the recording goes on, and once it is over
	// nothing is under way.
	r.done(m, "news")
	r.eventually(func() bool { return !m.Active() })
	// The share keeps what it had, and is sent no more.
	held, there := r.share.Arrived(onShare(one))
	if !there || held < 128*kib {
		t.Fatalf("paused, the share holds %d (%v)", held, there)
	}
	parts := len(r.share.PartSizes(onShare(one)))
	time.Sleep(150 * time.Millisecond)
	if now := len(r.share.PartSizes(onShare(one))); now != parts {
		t.Errorf("%d more parts were sent after it was paused", now-parts)
	}
	// A paused job is neither removed nor queued a second time, and is written down as paused.
	m.Remove("one")
	twin := film("one-again", Unknown, 9)
	twin.Path = one.Path
	if again := m.Add(twin); len(again) != 0 {
		t.Errorf("a file that is paused was queued again: %+v", again)
	}
	r.eventually(func() bool {
		jobs, _ := store.Load()
		return len(jobs) == 3 && jobs[0].State == Paused && jobs[1].State == Paused
	})
	// One asked for since is not paused.
	m.Add(film("later", Unknown, 5))
	r.done(m, "later")
	if now, _ := find(m, "two"); now.State != Paused {
		t.Errorf("with another file done, the paused one is %s", now.State)
	}

	m.ResumeAll()
	r.done(m, "one")
	r.done(m, "two")
	same(t, data, r.stored(one))
	// From where it was: the front of the file was sent the once.
	fronts := 0
	for _, req := range r.share.Requests() {
		if req.Method == http.MethodPut && req.Path == onShare(one) && strings.HasPrefix(req.ContentRange, "bytes 0-") {
			fronts++
		}
	}
	if fronts != 1 {
		t.Errorf("the front of the file was sent %d times", fronts)
	}
}

func TestAPausedFileIsCancelledAndDroppedFromTheShare(t *testing.T) {
	r := newRig(t)
	data := randomBytes(640 * kib)
	r.portal.file("/one", data, served{chunk: 32 * kib, every: 25 * time.Millisecond})
	m := r.manager()
	one := film("one", int64(len(data)), 1)
	m.Add(one, film("two", Unknown, 2))
	r.await(m, "one", func(j Job) bool { return j.Bytes >= 128*kib })
	m.PauseAll()

	m.CancelAll()
	for _, id := range []string{"one", "two"} {
		if now, _ := find(m, id); now.State != Cancelled {
			t.Errorf("%s is %s", id, now.State)
		}
	}
	r.eventually(func() bool { _, there := r.share.Arrived(onShare(one)); return !there })
	// Resuming finds nothing paused.
	m.ResumeAll()
	if now, _ := find(m, "one"); now.State != Cancelled {
		t.Errorf("resumed, the cancelled file is %s", now.State)
	}
}

func TestAJobThatFailedSaysWhyAndCanBeTriedAgain(t *testing.T) {
	r := newRig(t)
	m := r.manager()
	job := film("night", Unknown)
	m.Add(job)
	failed := r.failed(m, "night")
	if failed.Error != "The portal refused to send this (HTTP 404)" {
		t.Errorf("failed with %q", failed.Error)
	}
	if failed.FinishedAt.IsZero() || !failed.Retryable {
		t.Errorf("failed as %+v", failed)
	}
	if n, want := r.portal.linksGiven(), quick().sourceFailures; n != want {
		t.Errorf("%d links asked for, want %d", n, want)
	}

	data := randomBytes(50 * kib)
	r.portal.file("/night", data)
	m.Retry("night")
	done := r.done(m, "night")
	if done.Error != "" {
		t.Errorf("done, it still says %q", done.Error)
	}
	same(t, data, r.stored(job))
}

func TestAPortalThatGivesNoLinkFailsTheJobInPlainWords(t *testing.T) {
	r := newRig(t)
	m := r.manager(withLinks(func(context.Context, Job) (Stream, error) {
		return Stream{}, errors.New("portal says no: http://portal/secret?token=1")
	}))
	m.Add(film("night", Unknown))
	if got := r.failed(m, "night").Error; got != "The portal gave no link to this" {
		t.Errorf("failed with %q", got)
	}
}

func TestAJobThereIsNoAskingForFailsAtOnceInTheWordsItWasGiven(t *testing.T) {
	r := newRig(t)
	var asked atomic.Int32
	m := r.manager(withLinks(func(context.Context, Job) (Stream, error) {
		asked.Add(1)
		return Stream{}, &Unobtainable{Message: "Queued without a cmd"}
	}))
	m.Add(film("night", Unknown), film("next", Unknown, 2))
	for _, id := range []string{"night", "next"} {
		if got := r.failed(m, id).Error; got != "Queued without a cmd" {
			t.Errorf("%s failed with %q", id, got)
		}
	}
	// Asked once each: trying again would be told the same.
	if n := asked.Load(); n != 2 {
		t.Errorf("asked %d times, want 2", n)
	}

	// So there is no trying again, and they go with whatever else is
	// finished.
	if r.failed(m, "night").Retryable {
		t.Error("it can be tried again")
	}
	m.Retry("night")
	if now, _ := find(m, "night"); now.State != Failed {
		t.Errorf("tried again, it is %s", now.State)
	}
	if n := asked.Load(); n != 2 {
		t.Errorf("asked %d times after a retry that is none, want 2", n)
	}
	m.ClearFinished()
	if jobs := m.Jobs(); len(jobs) != 0 {
		t.Errorf("cleared, there is still %+v", jobs)
	}
}

func TestAJobThePortalRefusedCanBeTriedAgainAndIsKeptUntilItIsRemoved(t *testing.T) {
	r := newRig(t)
	m := r.manager(withLinks(func(context.Context, Job) (Stream, error) {
		return Stream{}, errors.New("portal says no")
	}))
	m.Add(film("night", Unknown))
	if !r.failed(m, "night").Retryable {
		t.Error("it cannot be tried again")
	}
	m.ClearFinished()
	if jobs := m.Jobs(); len(jobs) != 1 || jobs[0].ID != "night" {
		t.Errorf("cleared, there is %+v", jobs)
	}
}

func TestNoShareOrOneThatWillNotHaveUsFailsTheJobInPlainWords(t *testing.T) {
	r := newRig(t)
	r.portal.file("/night", randomBytes(10*kib))
	none := r.manager(func(o *Options) {
		o.Shares = ShareFunc(func() (webdav.Share, bool) { return webdav.Share{}, false })
	})
	none.Add(film("night", Unknown))
	if got := r.failed(none, "night").Error; got != "SAND is not set up. Add its address in Settings." {
		t.Errorf("with no share it failed with %q", got)
	}

	wrong := r.manager(func(o *Options) {
		o.Shares = ShareFunc(func() (webdav.Share, bool) {
			share, _ := r.here()
			share.Password = "guess"
			return share, true
		})
	})
	wrong.Add(film("night", Unknown))
	failed := r.failed(wrong, "night")
	if failed.Error != "The password for SAND was not accepted" {
		t.Errorf("with the wrong password it failed with %q", failed.Error)
	}
	if strings.Contains(strings.Join(r.logged(), "\n"), "guess") || strings.Contains(failed.Error, "guess") {
		t.Error("the password was written down")
	}

	r.share.SetTakesParts(false)
	old := r.manager()
	old.Add(film("night", Unknown))
	if got := r.failed(old, "night").Error; got != "This server does not take a file in parts. SAND Harbor needs updating." {
		t.Errorf("with a share that takes no parts it failed with %q", got)
	}
	if n := r.portal.linksGiven(); n != 0 {
		t.Errorf("%d links asked for, want none", n)
	}
}

func TestAShareThatIsAwayForAMomentIsWaitedFor(t *testing.T) {
	r := newRig(t)
	data := randomBytes(100 * kib)
	r.portal.file("/night", data)
	r.share.AnswerAll(http.StatusServiceUnavailable)
	m := r.manager()
	job := film("night", Unknown)
	m.Add(job)
	time.Sleep(100 * time.Millisecond)
	if now, _ := find(m, "night"); now.State != Running {
		t.Fatalf("while the share is away the job is %s", now.State)
	}
	r.share.AnswerAll(0)
	r.done(m, "night")
	same(t, data, r.stored(job))
}

func ids(jobs []Job) string {
	var out []string
	for _, job := range jobs {
		out = append(out, job.ID)
	}
	return strings.Join(out, " ")
}

func TestTheListIsKeptAndTidiedWhenAsked(t *testing.T) {
	r := newRig(t)
	data := randomBytes(10 * kib)
	r.portal.file("/a", data)
	r.portal.file("/b", data, served{chunk: kib, every: 100 * time.Millisecond})
	store := MemoryStore()
	m := r.manager(withStore(store))
	m.Add(film("a", Unknown, 1), film("a", Unknown, 5), film("missing", Unknown, 2), film("b", Unknown, 3))
	if got := ids(m.Jobs()); got != "a missing b" {
		t.Fatalf("the list is %q", got)
	}
	if again := m.Add(film("a", Unknown, 9)); len(again) != 0 || len(m.Jobs()) != 3 {
		t.Fatalf("a job already in the list was added again: %+v", again)
	}

	r.done(m, "a")
	r.failed(m, "missing")
	r.await(m, "b", func(j Job) bool { return j.State == Running })
	// A job under way is not removed, only cancelled.
	m.Remove("b")
	if len(m.Jobs()) != 3 {
		t.Fatal("a job under way was removed")
	}
	m.Cancel("b")
	m.Cancel("b")
	m.Retry("a")
	var states []State
	for _, job := range m.Jobs() {
		states = append(states, job.State)
	}
	if fmt.Sprint(states) != fmt.Sprint([]State{Done, Failed, Cancelled}) {
		t.Fatalf("states %v", states)
	}

	m.ClearFinished()
	if got := ids(m.Jobs()); got != "missing" {
		t.Fatalf("cleared, the list is %q", got)
	}
	kept := func() string {
		jobs, _ := store.Load()
		return ids(jobs)
	}
	r.eventually(func() bool { return kept() == "missing" })
	m.Remove("missing")
	m.Remove("nobody")
	if len(m.Jobs()) != 0 {
		t.Fatalf("removed, the list is %q", ids(m.Jobs()))
	}
	r.eventually(func() bool { return kept() == "" })
}

// --- the Go side's own -------------------------------------------------------

func TestTheSameFileIsNotSavedTwiceAtOnce(t *testing.T) {
	r := newRig(t)
	data := randomBytes(64 * kib)
	r.portal.file("/night", data, served{chunk: 8 * kib, every: 50 * time.Millisecond})
	r.portal.file("/again", data)
	m := r.manager()
	first := film("night", Unknown)
	// Another job, bound for the same place on the share.
	second := film("again", Unknown, 2)
	second.Path = first.Path
	elsewhere := second
	elsewhere.ID, elsewhere.Profile = "theirs", "q"
	added := m.Add(first, second, elsewhere)
	if got := ids(added); got != "night theirs" {
		t.Fatalf("added %q, want the first and another profile's", got)
	}
	m.Cancel("theirs")
	r.done(m, "night")
	// Once the first is over, the place is free again.
	if added := m.Add(second); len(added) != 1 {
		t.Fatal("a finished job still holds its place")
	}
	r.done(m, "again")
}

func TestAJobIsGivenAnIDAndATimeIfItHasNone(t *testing.T) {
	now := time.Date(2026, 12, 21, 9, 0, 0, 0, time.UTC)
	m := NewManager(Options{Now: func() time.Time { return now }})
	bare := film("", 0)
	bare.CreatedAt = time.Time{}
	bare.State, bare.Error, bare.Rate, bare.Retryable = Failed, "old news", 9, false
	// The second is bound for where the first is, and is left out.
	added := m.Add(bare, bare)
	if len(added) != 1 {
		t.Fatalf("added %+v", added)
	}
	got := added[0]
	if got.ID == "" || !got.CreatedAt.Equal(now) || got.Total != Unknown || got.State != Queued ||
		got.Error != "" || got.Rate != 0 || !got.Retryable {
		t.Errorf("added as %+v", got)
	}
	// What Add gives back is a copy: changing it changes nothing here.
	added[0].Origin.Media.Cmd = "changed"
	if jobs := m.Jobs(); jobs[0].Origin.Media.Cmd != "cmd" {
		t.Error("the list shares its jobs with whoever asked for them")
	}
	// Nothing runs before Start, and Wait does not wait for what never began.
	time.Sleep(20 * time.Millisecond)
	if jobs := m.Jobs(); len(jobs) != 1 || jobs[0].State != Queued {
		t.Errorf("before Start the list is %+v", jobs)
	}
	m.Wait()
}

func TestAFileStoreCarriesTheQueueOverARestart(t *testing.T) {
	r := newRig(t)
	data := randomBytes(640 * kib)
	r.portal.file("/night", data, served{chunk: 32 * kib, every: 25 * time.Millisecond})
	r.portal.file("/later", randomBytes(20*kib, 3))
	r.portal.file("/news", randomBytes(4096*kib), channel)
	path := filepath.Join(t.TempDir(), "saving", "transfers.json")

	first := r.manager(withStore(FileStore(path)))
	night, later := film("night", int64(len(data)), 1), film("later", Unknown, 2)
	news := recording("news", time.Minute)
	news.Origin.Live.Cmd = "ffmpeg http://localhost/ch/7"
	first.Add(night, later, news)
	r.await(first, "night", func(j Job) bool { return j.Bytes >= 128*kib })
	r.await(first, "news", func(j Job) bool { return j.Bytes > 0 })
	r.kill(first)
	held, _ := r.share.Arrived(onShare(night))
	recorded, _ := r.share.Arrived(onShare(news))
	before := len(r.portal.hits())

	// A new process: nothing is shared with the last but the file.
	var asked sync.Map
	second := r.manager(withStore(FileStore(path)), func(o *Options) {
		links := o.Links
		o.Links = LinkFunc(func(ctx context.Context, job Job) (Stream, error) {
			if job.Origin.Live != nil {
				asked.Store(job.ID, job.Origin.Live.Cmd)
			}
			return links.Link(ctx, job)
		})
	})
	if got := ids(second.Jobs()); got != "night later news" {
		t.Fatalf("after the restart the list is %q", got)
	}
	r.done(second, "night")
	r.done(second, "later")
	same(t, data, r.stored(night))
	var resumed string
	for _, h := range r.portal.hits()[before:] {
		if h.path == "/night" {
			resumed = h.rng
			break
		}
	}
	if want := fmt.Sprintf("bytes=%d-", held); resumed != want {
		t.Errorf("the portal was asked for %q, want %q", resumed, want)
	}
	// The recording goes on where the share has it, and still knows what to
	// ask the portal for.
	r.await(second, "news", func(j Job) bool { return j.Bytes > recorded })
	if cmd, _ := asked.Load("news"); cmd != "ffmpeg http://localhost/ch/7" {
		t.Errorf("the channel was asked for by %q", cmd)
	}
	second.Stop("news")
	done := r.done(second, "news")
	if int64(len(r.stored(news))) != done.Bytes || done.Bytes <= recorded {
		t.Errorf("recorded %d bytes, %d on the share, %d before the restart", done.Bytes, len(r.stored(news)), recorded)
	}
}

func TestAShareHoldingMoreThanTheFileIsSentItFromTheStart(t *testing.T) {
	r := newRig(t)
	data := randomBytes(5000)
	r.portal.file("/night", data)
	job := film("night", Unknown)
	// Something longer was on its way to the same place.
	r.upload(job, randomBytes(9000, 9), 9000)
	m := r.manager()
	m.Add(job)
	r.done(m, "night")
	same(t, data, r.stored(job))
	if n := r.portal.linksGiven(); n > 2 {
		t.Errorf("%d links asked for: a range past the end was taken for the portal's trouble", n)
	}
}

func TestARecordingWithNoEndIsOneWhoseTimeIsUp(t *testing.T) {
	r := newRig(t)
	r.portal.file("/news", randomBytes(4096*kib), channel)
	m := r.manager()
	job := recording("news", 0)
	job.EndsAt = time.Time{}
	m.Add(job)
	if got := r.failed(m, "news").Error; got != "The recording time has passed" {
		t.Errorf("failed with %q", got)
	}
}

func TestARecordingStoredWhileTheServerWasAwayIsDone(t *testing.T) {
	r := newRig(t)
	r.portal.file("/news", randomBytes(4096*kib), channel)
	r.portal.file("/other", randomBytes(4096*kib), channel)
	// Every byte had reached the share, which was storing the file when the
	// server stopped, and has stored it since.
	kept := randomBytes(5000)
	news := recording("news", -time.Second)
	news.State, news.Bytes = Storing, 5000
	r.share.Put(onShare(news), kept)
	// Another's file is there, and is not the one that was being sent.
	other := recording("other", -time.Second)
	other.State, other.Bytes = Running, 5000
	r.share.Put(onShare(other), randomBytes(4000))

	m := r.manager(withStore(MemoryStore(news, other)))
	done := r.done(m, "news")
	if done.Bytes != 5000 || done.Total != 5000 {
		t.Errorf("done with %d of %d, want 5000", done.Bytes, done.Total)
	}
	same(t, kept, r.stored(news))
	if got := r.failed(m, "other").Error; got != "The recording time has passed" {
		t.Errorf("the other failed with %q", got)
	}
	if n := r.portal.linksGiven(); n != 0 {
		t.Errorf("%d links asked for, want none", n)
	}
	if parts := len(r.share.PartSizes(onShare(news))) + len(r.share.PartSizes(onShare(other))); parts != 0 {
		t.Errorf("%d parts were sent", parts)
	}
}

func TestAStreamThatGoesQuietIsHungUpOnAndAskedForTheRest(t *testing.T) {
	r := newRig(t)
	data := randomBytes(300 * kib)
	r.portal.file("/night", data, served{stalls: 1})
	timing := quick()
	timing.readIdle = 150 * time.Millisecond
	m := r.manager(withTiming(timing))
	job := film("night", int64(len(data)))
	m.Add(job)
	r.done(m, "night")
	same(t, data, r.stored(job))
	hits := r.portal.hitsAt("/night")
	if len(hits) != 2 || hits[1].rng != fmt.Sprintf("bytes=%d-", len(data)/2) {
		t.Errorf("the portal was asked %+v, want once more for the second half", hits)
	}
	if logged := strings.Join(r.logged(), "\n"); !strings.Contains(logged, "the stream server stopped answering") {
		t.Errorf("the stall was not logged as one:\n%s", logged)
	}
}

func TestSegmentLinksThatHaveGoneStaleAreHadAgainFromANewLink(t *testing.T) {
	r := newRig(t)
	data := playlistFilm(r)
	// The second segment is refused until the playlist has been asked for
	// again, as one whose token has lapsed would be.
	segment := randomBytes(70*kib, 11)
	r.portal.route("/high/seg1.m4s", func(w http.ResponseWriter, req *http.Request) {
		if r.portal.linksGiven() < 2 {
			http.Error(w, "this link has lapsed", http.StatusForbidden)
			return
		}
		serve(w, req, segment, served{}, false)
	})
	m := r.manager()
	job := film("night", Unknown)
	m.Add(job)
	r.done(m, "night")
	same(t, data, r.stored(job))
	if n := r.portal.linksGiven(); n != 2 {
		t.Errorf("%d links asked for, want 2", n)
	}
	if n := len(r.portal.hitsAt("/high/seg0.m4s")); n != 1 {
		t.Errorf("a segment that had been read was fetched %d times", n)
	}
}

func TestAFileTheShareLosesWhileStoringItIsBegunAgain(t *testing.T) {
	r := newRig(t)
	data := randomBytes(100 * kib)
	r.portal.file("/night", data)
	r.share.SetStoringAsks(1000)
	timing := quick()
	timing.storingPoll = 50 * time.Millisecond
	m := r.manager(withTiming(timing))
	job := film("night", int64(len(data)))
	m.Add(job)
	r.await(m, "night", func(j Job) bool { return j.State == Storing })
	// The vault is locked: what was arriving is gone.
	r.share.Forget()
	r.share.SetStoringAsks(0)
	r.done(m, "night")
	same(t, data, r.stored(job))
	if n := len(r.portal.hitsAt("/night")); n != 2 {
		t.Errorf("the portal was asked %d times, want twice", n)
	}

	// One that keeps losing it is given up on, in so many words.
	r.portal.file("/day", data)
	r.share.SetStoringAsks(1000)
	day := film("day", int64(len(data)))
	m.Add(day)
	for i := 0; i <= quick().restarts; i++ {
		before := len(r.portal.hitsAt("/day"))
		r.eventually(func() bool {
			_, arriving := r.share.Arrived(onShare(day))
			now, _ := find(m, "day")
			return !now.Active() || arriving && now.State == Storing && len(r.portal.hitsAt("/day")) > before
		})
		r.share.Forget()
	}
	if got := r.failed(m, "day").Error; got != "SAND kept losing the file before it was stored" {
		t.Errorf("failed with %q", got)
	}
}

func TestWaitsGrowAndThenStopGrowing(t *testing.T) {
	backoff := defaultTiming().backoff
	var got []time.Duration
	for n := 0; n < 8; n++ {
		got = append(got, backoff(n)/time.Second)
	}
	if want := []time.Duration{1, 2, 4, 8, 16, 30, 30, 30}; !reflect.DeepEqual(got, want) {
		t.Errorf("waits of %v seconds, want %v", got, want)
	}
}

func TestAJobWithNowhereToGoFails(t *testing.T) {
	r := newRig(t)
	m := r.manager()
	job := film("night", Unknown)
	job.Path = "//"
	m.Add(job)
	failed := r.failed(m, "night")
	if failed.Error != "This was queued with no name to save it under" || failed.Retryable {
		t.Errorf("failed as %+v", failed)
	}
}

func TestNothingIsLeftRunningOrOpenWhenTheManagerStops(t *testing.T) {
	r := newRig(t)
	data := randomBytes(640 * kib)
	r.portal.file("/film", data)
	r.portal.file("/slow", data, served{chunk: 16 * kib, every: 20 * time.Millisecond})
	r.portal.file("/cut", data, served{cuts: 2})
	r.portal.route("/refused", func(w http.ResponseWriter, _ *http.Request) { http.Error(w, "no", http.StatusForbidden) })
	r.portal.text("/list", "#EXTM3U\n#EXTINF:4,\nfilm\n#EXT-X-ENDLIST\n")
	r.portal.file("/news", randomBytes(4096*kib), channel)
	r.portal.file("/quiet", data, served{typ: "video/mp2t", chunk: 8 * kib, every: time.Hour, noLength: true})

	// Looked at and hung up on, in every way a look can end.
	ctx := context.Background()
	for i := 0; i < 3; i++ {
		for _, path := range []string{"/film", "/slow", "/list", "/refused", "/quiet"} {
			Probe(ctx, r.http, r.portal.link(path))
		}
	}
	// Given up on at every moment from before the request to after the answer.
	for round := 0; round < 30; round++ {
		looking, cancel := context.WithCancel(ctx)
		done := make(chan struct{})
		go func() {
			defer close(done)
			Probe(looking, r.http, r.portal.link([]string{"/film", "/slow"}[round%2]))
		}()
		time.Sleep(time.Duration(round%6) * time.Millisecond)
		cancel()
		<-done
	}
	r.http.CloseIdleConnections()
	r.eventually(func() bool { return r.portal.open.Load() == 0 })
	before := runtime.NumGoroutine()

	// Saved, cut off, refused and cancelled; and two caught under way by the
	// server stopping, one of them waiting on a channel that says nothing.
	timing := quick()
	timing.sourceFailures = 3
	m := r.manager(withTiming(timing))
	r.portal.file("/last", data, served{chunk: 16 * kib, every: 20 * time.Millisecond})
	m.Add(film("film", int64(len(data)), 1), film("cut", int64(len(data)), 2), film("refused", Unknown, 3),
		film("list", Unknown, 4), film("slow", Unknown, 5), film("last", Unknown, 6),
		recording("news", time.Minute), recording("quiet", time.Minute))
	r.await(m, "slow", func(j Job) bool { return j.Bytes > 0 })
	m.Cancel("slow")
	r.await(m, "last", func(j Job) bool { return j.Bytes > 0 })
	r.await(m, "news", func(j Job) bool { return j.Bytes > 0 })
	r.eventually(func() bool { return len(r.portal.hitsAt("/quiet")) > 0 })
	var states []State
	for _, job := range m.Jobs() {
		states = append(states, job.State)
	}
	if want := []State{Done, Done, Failed, Done, Cancelled, Running, Running, Running}; fmt.Sprint(states) != fmt.Sprint(want) {
		t.Fatalf("states %v, want %v", states, want)
	}

	r.kill(m)
	// Wait has returned: no request is still being answered, and once the
	// connections kept for another use are let go, no goroutine is left.
	r.eventually(func() bool { return r.portal.open.Load() == 0 })
	deadline := time.Now().Add(5 * time.Second)
	for r.http.CloseIdleConnections(); runtime.NumGoroutine() > before; r.http.CloseIdleConnections() {
		if time.Now().After(deadline) {
			stacks := make([]byte, 1<<20)
			t.Fatalf("%d goroutines, %d before the manager started:\n%s", runtime.NumGoroutine(), before,
				stacks[:runtime.Stack(stacks, true)])
		}
		time.Sleep(10 * time.Millisecond)
	}
	// What was under way is still to do, for the next manager.
	for _, job := range m.Jobs() {
		if (job.ID == "last" || job.ID == "news" || job.ID == "quiet") && !job.Active() {
			t.Errorf("%s was ended by the server stopping: %s %s", job.ID, job.State, job.Error)
		}
	}
}
