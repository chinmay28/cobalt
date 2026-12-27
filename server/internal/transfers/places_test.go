package transfers

import (
	"bytes"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/chinmay28/cobalt/server/internal/sink"
)

// The queue saves to whatever sort of place it is given. These are the
// places that are not SAND's share: a folder on this machine, and a WebDAV
// share that takes no file in parts.

// intoFolder has a manager save into dir.
func intoFolder(dir string) func(*Options) {
	return func(o *Options) {
		o.Places = PlaceFunc(func() (sink.Place, bool) { return sink.Place{Dir: dir}, true })
	}
}

// inFolder is where a job's file is under dir, and where it is kept on its
// way.
func inFolder(dir string, job Job) (final, partial string) {
	at := filepath.Join(dir, filepath.FromSlash(job.Path))
	return at, filepath.Join(filepath.Dir(at), "."+filepath.Base(at)+".part")
}

func TestAFilmAndARecordingAreSavedIntoAFolder(t *testing.T) {
	r := newRig(t)
	dir := filepath.Join(t.TempDir(), "Cobalt")
	data := randomBytes(300 * kib)
	r.portal.file("/night", data)
	sent := randomBytes(4096 * kib)
	r.portal.file("/news", sent, channel)
	m := r.manager(intoFolder(dir))

	night, news := film("night", int64(len(data))), recording("news", 500*time.Millisecond)
	m.Add(night, news)
	if done := r.done(m, "night"); done.Bytes != int64(len(data)) || done.Total != int64(len(data)) {
		t.Errorf("done as %+v", done)
	}
	final, partial := inFolder(dir, night)
	got, err := os.ReadFile(final)
	if err != nil {
		t.Fatal(err)
	}
	same(t, data, got)
	if _, err := os.Stat(partial); err == nil {
		t.Error("the file on its way was left beside the film")
	}

	done := r.done(m, "news")
	final, _ = inFolder(dir, news)
	kept, err := os.ReadFile(final)
	if err != nil || len(kept) < 64*kib || int64(len(kept)) != done.Bytes {
		t.Fatalf("%d bytes of the recording kept, the job says %d: %v", len(kept), done.Bytes, err)
	}
	prefix(t, sent, kept)
	if n := len(r.share.Requests()); n != 0 {
		t.Errorf("the share was asked %d things", n)
	}
}

func TestAFileInAFolderCarriesOnWhereItWasAfterTheServerStops(t *testing.T) {
	r := newRig(t)
	dir := t.TempDir()
	// A part here is a mebibyte at least, so the file is several.
	data := randomBytes(6 * 1024 * kib)
	r.portal.file("/one", data, served{chunk: 256 * kib, every: 25 * time.Millisecond})
	store := MemoryStore()
	m := r.manager(withStore(store), intoFolder(dir))
	one := film("one", int64(len(data)))
	m.Add(one)
	r.await(m, "one", func(j Job) bool { return j.Bytes >= 2*1024*kib })
	r.kill(m)

	final, partial := inFolder(dir, one)
	held, err := os.ReadFile(partial)
	if err != nil || len(held) < 2*1024*kib || !bytes.Equal(held, data[:len(held)]) {
		t.Fatalf("stopped, %d bytes are held: %v", len(held), err)
	}
	if _, err := os.Stat(final); err == nil {
		t.Fatal("half a film has the film's name")
	}

	again := r.manager(withStore(store), intoFolder(dir))
	r.done(again, "one")
	got, _ := os.ReadFile(final)
	same(t, data, got)
	// From where it was: the portal was not asked for the front again.
	hits := r.portal.hitsAt("/one")
	if last := hits[len(hits)-1]; last.rng == "" || last.rng == "bytes=0-" {
		t.Errorf("carrying on asked the portal for %q", last.rng)
	}
}

func TestACancelledFileIsRemovedFromAFolder(t *testing.T) {
	r := newRig(t)
	dir := t.TempDir()
	// A part here is a mebibyte at least, so the file is several.
	data := randomBytes(6 * 1024 * kib)
	r.portal.file("/one", data, served{chunk: 256 * kib, every: 25 * time.Millisecond})
	m := r.manager(intoFolder(dir))
	one := film("one", int64(len(data)))
	m.Add(one)
	r.await(m, "one", func(j Job) bool { return j.Bytes >= 1024*kib })
	m.Cancel("one")
	_, partial := inFolder(dir, one)
	r.eventually(func() bool {
		_, err := os.Stat(partial)
		return err != nil
	})
}

func TestAFolderThatCannotBeUsedFailsTheJobInPlainWords(t *testing.T) {
	r := newRig(t)
	r.portal.file("/night", randomBytes(10*kib))
	blocked := filepath.Join(t.TempDir(), "a file")
	os.WriteFile(blocked, nil, 0o644)
	m := r.manager(intoFolder(filepath.Join(blocked, "Cobalt")))
	m.Add(film("night", Unknown))
	failed := r.failed(m, "night")
	if !strings.HasPrefix(failed.Error, "The folder at "+blocked) || !strings.HasSuffix(failed.Error, "could not be made") {
		t.Errorf("failed with %q", failed.Error)
	}
}

// A NAS, or any WebDAV server that is not SAND Harbor: the file goes in one
// request.
func TestAFilmAndARecordingAreSavedToAShareThatTakesNoParts(t *testing.T) {
	r := newRig(t)
	r.share.SetTakesParts(false)
	r.share.SetMaxPartSize(64 << 20)
	data := randomBytes(300 * kib)
	r.portal.file("/night", data)
	sent := randomBytes(4096 * kib)
	r.portal.file("/news", sent, channel)
	m := r.manager()

	night, news := film("night", int64(len(data))), recording("news", 500*time.Millisecond)
	m.Add(night, news)
	r.done(m, "night")
	same(t, data, r.stored(night))
	done := r.done(m, "news")
	kept := r.stored(news)
	if len(kept) < 64*kib || int64(len(kept)) != done.Bytes {
		t.Fatalf("%d bytes of the recording kept, the job says %d", len(kept), done.Bytes)
	}
	prefix(t, sent, kept)
	for _, req := range r.share.Requests() {
		if req.ContentRange != "" {
			t.Errorf("a share that takes no parts was sent %s %s with %q", req.Method, req.Path, req.ContentRange)
		}
	}
	// What it holds already is not sent again.
	puts := func() (n int) {
		for _, req := range r.share.Requests() {
			if req.Method == http.MethodPut {
				n++
			}
		}
		return n
	}
	before := puts()
	twin := film("night-again", int64(len(data)), 9)
	twin.Path = night.Path
	twin.Origin.Media.ID = "night"
	m.Add(twin)
	r.done(m, "night-again")
	if now := puts(); now != before {
		t.Errorf("a film the share holds was sent again: %d more PUTs", now-before)
	}
}

func TestAFilePausedOnAShareThatTakesNoPartsBeginsAgain(t *testing.T) {
	r := newRig(t)
	r.share.SetTakesParts(false)
	r.share.SetMaxPartSize(64 << 20)
	// A part here is a mebibyte at least, so the file is several.
	data := randomBytes(6 * 1024 * kib)
	r.portal.file("/one", data, served{chunk: 256 * kib, every: 25 * time.Millisecond})
	m := r.manager()
	one := film("one", int64(len(data)))
	m.Add(one)
	r.await(m, "one", func(j Job) bool { return j.Bytes >= 2*1024*kib })
	m.PauseAll()
	r.eventually(func() bool { return !m.Active() })
	if r.stored(one) != nil {
		t.Fatal("half a film was stored")
	}
	m.ResumeAll()
	r.done(m, "one")
	same(t, data, r.stored(one))
	// Nothing of it was kept, so the portal was asked from the front.
	hits := r.portal.hitsAt("/one")
	if last := hits[len(hits)-1]; last.rng != "" && last.rng != "bytes=0-" {
		t.Errorf("beginning again asked the portal for %q", last.rng)
	}
}
