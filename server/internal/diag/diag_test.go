package diag

import (
	"context"
	"errors"
	"strings"
	"sync"
	"testing"
	"time"
)

type answer struct {
	status int
	body   string
	err    error
}

func (a answer) Get(context.Context, string, map[string]string) (int, []byte, error) {
	return a.status, []byte(a.body), a.err
}

func clock(times ...time.Time) func() time.Time {
	i := 0
	return func() time.Time {
		t := times[min(i, len(times)-1)]
		i++
		return t
	}
}

var t0 = time.Date(2026, 12, 21, 20, 0, 0, 0, time.UTC)

func TestARequestIsKeptWithItsAnswerAndHandedOnUnchanged(t *testing.T) {
	log := &Log{Now: clock(t0, t0.Add(120*time.Millisecond))}
	rec := Recorder{Next: answer{200, `{"js":{"token":"abc"}}`, nil}, Log: log}
	status, body, err := rec.Get(context.Background(),
		"http://portal.example/portal.php?type=stb&action=handshake&prehash=a%20b&JsHttpRequest=1-xml",
		map[string]string{"User-Agent": "MAG", "authorization": "Bearer 0123456789ABCDEF"})
	if status != 200 || string(body) != `{"js":{"token":"abc"}}` || err != nil {
		t.Fatalf("handed on %d %q %v", status, body, err)
	}
	got := log.Entries()
	if len(got) != 1 {
		t.Fatalf("%d entries", len(got))
	}
	e := got[0]
	if e.Action != "handshake" || e.Status != 200 || e.Millis != 120 || !e.At.Equal(t0) || e.BodyLength != 22 || e.Body != `{"js":{"token":"abc"}}` || e.Failure != "" {
		t.Fatalf("got %+v", e)
	}
	if len(e.Query) != 4 || e.Query[2] != (Pair{"prehash", "a b"}) {
		t.Fatalf("query %v", e.Query)
	}
	if e.Headers["authorization"] != "Bearer 012345…(16 chars)" || e.Headers["User-Agent"] != "MAG" {
		t.Fatalf("headers %v", e.Headers)
	}
}

func TestAFailureIsKeptInItsOwnWords(t *testing.T) {
	log := &Log{}
	rec := Recorder{Next: answer{err: errors.New("dial tcp: connection refused")}, Log: log}
	if _, _, err := rec.Get(context.Background(), "http://portal.example/c/", nil); err == nil {
		t.Fatal("the failure was swallowed")
	}
	e := log.Entries()[0]
	if e.Status != 0 || e.Failure != "dial tcp: connection refused" || e.Body != "" || e.Query != nil {
		t.Fatalf("got %+v", e)
	}
}

func TestALongAnswerIsCutAndItsLengthKept(t *testing.T) {
	log := &Log{}
	long := strings.Repeat("é", 2000) // two bytes each: the cut falls inside one or between two
	Recorder{Next: answer{200, long, nil}, Log: log}.Get(context.Background(), "http://p/", nil)
	e := log.Entries()[0]
	if e.BodyLength != 4000 || !strings.HasSuffix(e.Body, "…") || len(e.Body) > MaxBody+len("…") || strings.ContainsRune(e.Body, '\uFFFD') {
		t.Fatalf("kept %d bytes of %d", len(e.Body), e.BodyLength)
	}
}

func TestAShortTokenIsLeftAlone(t *testing.T) {
	for in, want := range map[string]string{
		"Bearer abc":                "Bearer abc",
		"Bearer 12345678":           "Bearer 12345678",
		"Bearer 123456789":          "Bearer 123456…(9 chars)",
		"nothing-to-shorten-at-all": "nothing-to-shorten-at-all",
	} {
		if got := shortenToken(in); got != want {
			t.Errorf("%q: got %q, want %q", in, got, want)
		}
	}
}

func TestOnlyTheLatestAreHeldOldestFirst(t *testing.T) {
	log := &Log{Capacity: 3}
	for _, n := range []string{"one", "two", "three", "four", "five"} {
		log.Note(n)
	}
	var got []string
	for _, e := range log.Entries() {
		got = append(got, e.Note)
	}
	if strings.Join(got, " ") != "three four five" {
		t.Fatalf("got %v", got)
	}
	log.Clear()
	if len(log.Entries()) != 0 {
		t.Fatal("clear left something")
	}
}

func TestEntriesIsACopy(t *testing.T) {
	log := &Log{}
	log.Note("one")
	got := log.Entries()
	got[0].Note = "changed"
	if log.Entries()[0].Note != "one" {
		t.Fatal("the caller's copy is the log's own")
	}
}

func TestManyWritersAtOnce(t *testing.T) {
	log := &Log{Capacity: 50}
	var wg sync.WaitGroup
	for i := 0; i < 100; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			log.Note("x")
			log.Entries()
		}()
	}
	wg.Wait()
	if n := len(log.Entries()); n != 50 {
		t.Fatalf("%d held", n)
	}
}
