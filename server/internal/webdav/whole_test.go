package webdav_test

import (
	"bytes"
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"

	"github.com/chinmay28/cobalt/server/internal/davfake"
	"github.com/chinmay28/cobalt/server/internal/webdav"
)

// plain is a fixture whose share takes no file in parts, as a NAS's does.
func plain(t *testing.T) *fixture {
	f := newFixture(t)
	f.share.SetTakesParts(false)
	return f
}

func (f *fixture) whole() *webdav.Whole {
	w := webdav.NewWhole(webdav.Share{URL: davfake.URL(f.server.URL, "Cobalt"), Password: f.share.Password()}, f.server.Client())
	f.t.Cleanup(w.Close)
	return w
}

func TestAFileGoesToAPlainShareInOneRequestHoweverManyParts(t *testing.T) {
	f := plain(t)
	w := f.whole()
	info, err := w.Probe(f.ctx)
	if err != nil || !info.Whole || info.MaxPartSize <= 0 {
		t.Fatalf("probe: %+v, %v", info, err)
	}
	if err := w.Mkdirs(f.ctx, []string{"Films"}); err != nil {
		t.Fatal(err)
	}
	data := content(300_000)
	var counted atomic.Int64
	count := func(n int) { counted.Add(int64(n)) }
	wantProgress(t, webdav.At(100_000))(w.PutPartCounted(f.ctx, "Films/a.mkv", 0, data[:100_000], int64(len(data)), count))
	wantProgress(t, webdav.At(100_000))(w.Ask(f.ctx, "Films/a.mkv", int64(len(data))))
	wantProgress(t, webdav.At(200_000))(w.PutPartCounted(f.ctx, "Films/a.mkv", 100_000, data[100_000:200_000], int64(len(data)), count))
	wantProgress(t, webdav.Stored())(w.PutPartCounted(f.ctx, "Films/a.mkv", 200_000, data[200_000:], int64(len(data)), count))

	got, ok := f.share.File("/Cobalt/Films/a.mkv")
	if !ok || !bytes.Equal(got, data) {
		t.Fatalf("%d bytes stored, want the %d sent", len(got), len(data))
	}
	if counted.Load() != int64(len(data)) {
		t.Errorf("%d bytes counted, want %d", counted.Load(), len(data))
	}
	puts := 0
	for _, seen := range f.share.Requests() {
		if seen.Method == http.MethodPut {
			puts++
			if seen.ContentRange != "" {
				t.Errorf("a part was sent to a share that takes none: %+v", seen)
			}
		}
	}
	if puts != 1 {
		t.Errorf("%d PUTs, want the one", puts)
	}
	// It is there now, and says so to whoever asks with its length.
	wantProgress(t, webdav.Stored())(f.whole().Ask(f.ctx, "Films/a.mkv", int64(len(data))))
	wantProgress(t, webdav.At(0))(f.whole().Ask(f.ctx, "Films/a.mkv", 5))
	wantProgress(t, webdav.At(0))(f.whole().Ask(f.ctx, "Films/b.mkv", 5))
}

func TestAPartOutOfPlaceIsNotTakenByAPlainShare(t *testing.T) {
	f := plain(t)
	w := f.whole()
	f.mkdirs()
	data := content(1000)
	// Nothing is under way: a part in the middle has nowhere to go.
	wantProgress(t, webdav.At(0))(w.PutPartCounted(f.ctx, "a.bin", 500, data[500:], 1000, nil))
	wantProgress(t, webdav.At(400))(w.PutPartCounted(f.ctx, "a.bin", 0, data[:400], 1000, nil))
	wantProgress(t, webdav.At(400))(w.PutPartCounted(f.ctx, "a.bin", 500, data[500:], 1000, nil))
	// A part at 0 begins it again.
	wantProgress(t, webdav.At(600))(w.PutPartCounted(f.ctx, "a.bin", 0, data[:600], 1000, nil))
	wantProgress(t, webdav.Stored())(w.PutPartCounted(f.ctx, "a.bin", 600, data[600:], 1000, nil))
	if got, _ := f.share.File("/Cobalt/a.bin"); !bytes.Equal(got, data) {
		t.Errorf("%d bytes stored, want the 1000", len(got))
	}
}

func TestAFileOfUnknownLengthEndsWhenItsLengthIsSaid(t *testing.T) {
	f := plain(t)
	w := f.whole()
	f.mkdirs()
	data := content(5000)
	wantProgress(t, webdav.At(3000))(w.PutPartCounted(f.ctx, "rec.ts", 0, data[:3000], webdav.Unknown, nil))
	wantProgress(t, webdav.At(5000))(w.PutPartCounted(f.ctx, "rec.ts", 3000, data[3000:], webdav.Unknown, nil))
	wantProgress(t, webdav.At(5000))(w.Ask(f.ctx, "rec.ts", webdav.Unknown))
	wantProgress(t, webdav.At(5000))(w.Ask(f.ctx, "rec.ts", 4000))
	wantProgress(t, webdav.Stored())(w.Ask(f.ctx, "rec.ts", 5000))
	if got, _ := f.share.File("/Cobalt/rec.ts"); !bytes.Equal(got, data) {
		t.Errorf("%d bytes stored, want the 5000", len(got))
	}
}

func TestAPlainShareThatSaysNoSaysWhy(t *testing.T) {
	f := plain(t)
	f.mkdirs()
	data := content(2000)

	wrong := webdav.NewWhole(webdav.Share{URL: davfake.URL(f.server.URL, "Cobalt"), Password: "guess"}, f.server.Client())
	defer wrong.Close()
	if _, err := wrong.Probe(f.ctx); kindOf(t, err) != webdav.WrongPassword {
		t.Errorf("probing with the wrong password: %v", err)
	}
	if _, err := wrong.PutPartCounted(f.ctx, "a.bin", 0, data, 2000, nil); kindOf(t, err) != webdav.WrongPassword {
		t.Errorf("sending with the wrong password: %v", err)
	}

	w := f.whole()
	f.share.AnswerAll(http.StatusInsufficientStorage)
	if _, err := w.PutPartCounted(f.ctx, "a.bin", 0, data, 2000, nil); kindOf(t, err) != webdav.Full {
		t.Errorf("a full share: %v", err)
	}
	f.share.AnswerAll(0)
	// Having failed, nothing is under way: it begins again.
	wantProgress(t, webdav.At(0))(w.Ask(f.ctx, "a.bin", 2000))
	if _, err := w.PutPartCounted(f.ctx, "No such folder/a.bin", 0, data, 2000, nil); kindOf(t, err) != webdav.NoFolder {
		t.Errorf("a folder that is not there: %v", err)
	}

	f.share.SetDAV(false)
	if _, err := w.Probe(f.ctx); kindOf(t, err) != webdav.NotWebDAV {
		t.Errorf("not a share: %v", err)
	}
}

// A server that hangs up half-way through the file: what was sent is gone,
// and the next question says so.
func TestAnInterruptedFileBeginsAgainOnAPlainShare(t *testing.T) {
	var hangUp atomic.Bool
	hangUp.Store(true)
	stored := make(chan []byte, 1)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.Method {
		case http.MethodPut:
			if hangUp.Load() {
				io.CopyN(io.Discard, r.Body, 1000)
				panic(http.ErrAbortHandler)
			}
			body, _ := io.ReadAll(r.Body)
			stored <- body
			w.WriteHeader(http.StatusCreated)
		case http.MethodHead:
			w.WriteHeader(http.StatusNotFound)
		default:
			w.WriteHeader(http.StatusNoContent)
		}
	}))
	defer server.Close()
	ctx := context.Background()
	w := webdav.NewWhole(webdav.Share{URL: server.URL + "/dav/"}, server.Client())
	defer w.Close()

	data := content(4 << 20)
	var err error
	for at := 0; at < len(data) && err == nil; at += 1 << 20 {
		_, err = w.PutPartCounted(ctx, "a.bin", int64(at), data[at:at+1<<20], int64(len(data)), nil)
	}
	if e := webdav.AsError(err); e == nil || !e.Passing() {
		t.Fatalf("a hung-up file failed with %v, want something that may pass", err)
	}
	wantProgress(t, webdav.At(0))(w.Ask(ctx, "a.bin", int64(len(data))))

	hangUp.Store(false)
	wantProgress(t, webdav.At(1<<20))(w.PutPartCounted(ctx, "a.bin", 0, data[:1<<20], int64(len(data)), nil))
	wantProgress(t, webdav.Stored())(w.PutPartCounted(ctx, "a.bin", 1<<20, data[1<<20:], int64(len(data)), nil))
	if got := <-stored; !bytes.Equal(got, data) {
		t.Errorf("%d bytes stored, want the %d sent", len(got), len(data))
	}
}

func TestClosingGivesUpTheFileUnderWay(t *testing.T) {
	f := plain(t)
	f.mkdirs()
	w := f.whole()
	data := content(1000)
	wantProgress(t, webdav.At(500))(w.PutPartCounted(f.ctx, "a.bin", 0, data[:500], 1000, nil))
	w.Close()
	wantProgress(t, webdav.At(0))(w.PutPartCounted(f.ctx, "a.bin", 500, data[500:], 1000, nil))
	if _, ok := f.share.File("/Cobalt/a.bin"); ok {
		t.Error("half a file was stored")
	}
	// And Delete, with something under way, gives it up too.
	wantProgress(t, webdav.At(500))(w.PutPartCounted(f.ctx, "a.bin", 0, data[:500], 1000, nil))
	if err := w.Delete(f.ctx, "a.bin"); err != nil {
		t.Fatal(err)
	}
	wantProgress(t, webdav.At(0))(w.Ask(f.ctx, "a.bin", webdav.Unknown))
}

func TestEitherSendsPartsWhereTheyAreTakenAndTheWholeFileWhereNot(t *testing.T) {
	data := content(3000)
	for _, takesParts := range []bool{true, false} {
		f := newFixture(t)
		f.share.SetTakesParts(takesParts)
		e := webdav.Open(webdav.Share{URL: davfake.URL(f.server.URL, "Cobalt"), Password: f.share.Password()}, f.server.Client())
		// Nobody has probed: it asks for itself.
		wantProgress(t, webdav.At(0))(e.Ask(f.ctx, "a.bin", 3000))
		info, err := e.Probe(f.ctx)
		if err != nil || info.Whole == takesParts {
			t.Fatalf("parts %v: probe said %+v, %v", takesParts, info, err)
		}
		wantProgress(t, webdav.At(1000))(e.PutPartCounted(f.ctx, "a.bin", 0, data[:1000], 3000, nil))
		wantProgress(t, webdav.Stored())(e.PutPartCounted(f.ctx, "a.bin", 1000, data[1000:], 3000, nil))
		if got, _ := f.share.File("/Cobalt/a.bin"); !bytes.Equal(got, data) {
			t.Errorf("parts %v: %d bytes stored", takesParts, len(got))
		}
		ranged := false
		for _, seen := range f.share.Requests() {
			ranged = ranged || seen.Method == http.MethodPut && seen.ContentRange != "" && seen.BodySize > 0
		}
		if ranged != takesParts {
			t.Errorf("parts %v: parts sent: %v", takesParts, ranged)
		}
		if err := e.Delete(f.ctx, "a.bin"); err != nil {
			t.Errorf("parts %v: delete: %v", takesParts, err)
		}
		if _, ok := f.share.File("/Cobalt/a.bin"); ok {
			t.Errorf("parts %v: the file is still there", takesParts)
		}
		e.Close()
	}
}

// A server may keep what it had of a PUT that was cut off. Whatever it keeps
// has another name than the film's, until the film is whole.
func TestAFileHasItsNameOnAPlainShareOnlyOnceItIsWhole(t *testing.T) {
	f := plain(t)
	f.mkdirs("Films")
	w := f.whole()
	data := content(1000)
	// What an earlier try left behind, and an older file under the name.
	f.share.Put("/Cobalt/Films/.a.mkv.part", []byte("half of an earlier try"))
	f.share.Put("/Cobalt/Films/a.mkv", []byte("an older file"))

	wantProgress(t, webdav.At(500))(w.PutPartCounted(f.ctx, "Films/a.mkv", 0, data[:500], 1000, nil))
	if got, _ := f.share.File("/Cobalt/Films/a.mkv"); string(got) != "an older file" {
		t.Errorf("half-way, the file under the film's name is %q", got)
	}
	wantProgress(t, webdav.Stored())(w.PutPartCounted(f.ctx, "Films/a.mkv", 500, data[500:], 1000, nil))
	if got, _ := f.share.File("/Cobalt/Films/a.mkv"); !bytes.Equal(got, data) {
		t.Errorf("%d bytes stored, want the 1000", len(got))
	}
	if stored := f.share.Stored(); len(stored) != 1 {
		t.Errorf("left on the share: %v", stored)
	}

	// Deleting takes both: what is stored, and what was on its way.
	f.share.Put("/Cobalt/Films/.a.mkv.part", []byte("half of a later try"))
	if err := w.Delete(f.ctx, "Films/a.mkv"); err != nil {
		t.Fatal(err)
	}
	if stored := f.share.Stored(); len(stored) != 0 {
		t.Errorf("deleted, the share still holds %v", stored)
	}
	if err := w.Delete(f.ctx, "Films/a.mkv"); err != nil {
		t.Errorf("deleting nothing: %v", err)
	}
}
