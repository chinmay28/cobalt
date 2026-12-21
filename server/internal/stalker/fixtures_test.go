package stalker

import (
	"context"
	"encoding/json"
	"errors"
	"net/url"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"sync"
	"testing"
	"time"
)

// fixturesDir is where the recorded portal answers live: in the Kotlin
// client's test resources, read in place and never copied. One set of
// recorded answers, two clients held to it: a fixture changed for one is
// changed for both.
const fixturesDir = "../../../stalker-client/src/test/resources/fixtures"

func readFixture(name string) ([]byte, error) {
	return os.ReadFile(filepath.Join(fixturesDir, name))
}

// fixture is a recorded portal answer, shared with the Kotlin client's tests
// (see fixturesDir). Call it from the test's own goroutine: it ends the test
// if there is no such fixture.
func fixture(t testing.TB, name string) []byte {
	t.Helper()
	body, err := readFixture(name)
	if err != nil {
		t.Fatalf("no fixture %s: %v", name, err)
	}
	return body
}

// ctx is the context of a call nothing is going to cancel.
var ctx = context.Background()

var (
	testMAC      = mustMAC("00:1A:79:00:00:01")
	testIdentity = Identity{MAC: testMAC, Timezone: "Europe/London", Serial: "SN123"}
)

// A portal whose endpoint is remembered, so opening it costs no discovery.
const testEndpoint = "http://h/stalker_portal/server/load.php"

var testConfig = Config{URL: "http://h/stalker_portal/c/", Identity: testIdentity, Endpoint: testEndpoint}

func mustMAC(raw string) MAC {
	mac, ok := ParseMAC(raw)
	if !ok {
		panic("not a MAC: " + raw)
	}
	return mac
}

// queryOf is the query of rawURL as a map, decoded.
func queryOf(rawURL string) map[string]string {
	out := map[string]string{}
	_, query, _ := strings.Cut(rawURL, "?")
	query, _, _ = strings.Cut(query, "#")
	for _, pair := range strings.Split(query, "&") {
		if pair == "" {
			continue
		}
		k, v, _ := strings.Cut(pair, "=")
		key, err := url.QueryUnescape(k)
		if err != nil {
			key = k
		}
		value, err := url.QueryUnescape(v)
		if err != nil {
			value = v
		}
		out[key] = value
	}
	return out
}

// seen is one call a fakePortal was sent.
type seen struct {
	URL     string
	Headers map[string]string
	Query   map[string]string
}

func (s seen) action() string { return s.Query["action"] }

func (s seen) path() string {
	u, err := url.Parse(s.URL)
	if err != nil {
		return ""
	}
	return u.Path
}

// fakeAnswer is what a fakePortal says to one call: a status and a body, a
// fixture, or no answer at all.
type fakeAnswer struct {
	code    int
	body    string
	fixture string
	err     error
}

// withFixture answers 200 with a fixture.
func withFixture(name string) *fakeAnswer { return &fakeAnswer{code: 200, fixture: name} }

// withStatus answers with a status and a body.
func withStatus(code int, body string) *fakeAnswer { return &fakeAnswer{code: code, body: body} }

// networkDown is the network failing: no answer arrives.
func networkDown(why string) *fakeAnswer { return &fakeAnswer{err: errors.New(why)} }

// fakePortal is a portal in a test: it answers each call by its action,
// through route, and remembers every call it was sent. It is a Doer, safe for
// calls from many goroutines.
type fakePortal struct {
	t     testing.TB
	mu    sync.Mutex
	route func(seen) *fakeAnswer
	calls []seen
}

// newFakePortal answers with route, and with defaultRoute wherever route is
// nil or returns nil.
func newFakePortal(t testing.TB, route func(seen) *fakeAnswer) *fakePortal {
	return &fakePortal{t: t, route: route}
}

// defaultRoute is a portal that works: it logs a box in and has live TV.
func defaultRoute(call seen) *fakeAnswer {
	switch call.action() {
	case "handshake":
		return withFixture("handshake.json")
	case "get_profile":
		return withFixture("profile_ok.json")
	case "get_genres":
		return withFixture("genres.json")
	case "get_all_channels":
		return withFixture("all_channels.json")
	case "create_link":
		return withFixture("create_link.json")
	case "get_short_epg":
		return withFixture("short_epg.json")
	case "get_events":
		return withFixture("watchdog.json")
	}
	return networkDown("unexpected " + call.action())
}

func (f *fakePortal) setRoute(route func(seen) *fakeAnswer) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.route = route
}

func (f *fakePortal) Get(_ context.Context, rawURL string, headers map[string]string) (int, []byte, error) {
	call := seen{URL: rawURL, Headers: make(map[string]string, len(headers)), Query: queryOf(rawURL)}
	for k, v := range headers {
		call.Headers[k] = v
	}
	f.mu.Lock()
	f.calls = append(f.calls, call)
	route := f.route
	f.mu.Unlock()

	var a *fakeAnswer
	if route != nil {
		a = route(call)
	}
	if a == nil {
		a = defaultRoute(call)
	}
	switch {
	case a.err != nil:
		return 0, nil, a.err
	case a.fixture != "":
		body, err := readFixture(a.fixture)
		if err != nil {
			f.t.Errorf("no fixture %s: %v", a.fixture, err)
			return 0, nil, err
		}
		return a.code, body, nil
	}
	return a.code, []byte(a.body), nil
}

// seen is every call so far, in the order they arrived.
func (f *fakePortal) seen() []seen {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]seen(nil), f.calls...)
}

// actions is the action of every call so far.
func (f *fakePortal) actions() []string {
	calls := f.seen()
	out := make([]string, len(calls))
	for i, c := range calls {
		out[i] = c.action()
	}
	return out
}

// asked is the calls so far for one action.
func (f *fakePortal) asked(action string) []seen {
	out := []seen{}
	for _, c := range f.seen() {
		if c.action() == action {
			out = append(out, c)
		}
	}
	return out
}

func (f *fakePortal) count(action string) int { return len(f.asked(action)) }

// last is the latest call; it ends the test if there has been none.
func (f *fakePortal) last() seen {
	f.t.Helper()
	calls := f.seen()
	if len(calls) == 0 {
		f.t.Fatal("the portal was sent nothing")
	}
	return calls[len(calls)-1]
}

// param is one query parameter of each call, in order.
func param(calls []seen, key string) []string {
	out := make([]string, len(calls))
	for i, c := range calls {
		out[i] = c.Query[key]
	}
	return out
}

// openPortal is a session on fake, logged in.
func openPortal(t testing.TB, fake *fakePortal, opts ...Option) *Portal {
	t.Helper()
	p := New(testConfig, fake, opts...)
	if _, err := p.Open(context.Background()); err != nil {
		t.Fatalf("open: %v", err)
	}
	return p
}

// replyOf is body read as a 200 answer's envelope.
func replyOf(t testing.TB, body []byte) reply {
	t.Helper()
	r, err := readReply(200, body)
	if err != nil {
		t.Fatalf("readReply: %v", err)
	}
	if r.unauthorized {
		t.Fatalf("readReply: unauthorized: %s", body)
	}
	return r
}

// js is the payload of a fixture.
func js(t testing.TB, name string) any {
	t.Helper()
	return replyOf(t, fixture(t, name)).js
}

// payload is the payload of an answer written out in the test.
func payload(t testing.TB, body string) any {
	t.Helper()
	return replyOf(t, []byte(body)).js
}

// value is JSON written out in the test, read as the parsers are given it.
func value(t testing.TB, text string) any {
	t.Helper()
	v, err := decode(json.RawMessage(text))
	if err != nil {
		t.Fatalf("decode %s: %v", text, err)
	}
	return v
}

// noError ends the test if err is one.
func noError(t testing.TB, err error) {
	t.Helper()
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
}

func equal[T any](t testing.TB, got, want T, what ...string) {
	t.Helper()
	if !reflect.DeepEqual(got, want) {
		t.Errorf("%sgot %#v, want %#v", label(what), got, want)
	}
}

func isTrue(t testing.TB, got bool, what ...string) {
	t.Helper()
	if !got {
		t.Errorf("%sgot false, want true", label(what))
	}
}

func isFalse(t testing.TB, got bool, what ...string) {
	t.Helper()
	if got {
		t.Errorf("%sgot true, want false", label(what))
	}
}

func label(what []string) string {
	if len(what) == 0 {
		return ""
	}
	return strings.Join(what, " ") + ": "
}

// wantKind checks err is a portal failure of kind, and gives it back for a
// closer look.
func wantKind(t testing.TB, err error, kind Kind) *Error {
	t.Helper()
	e := AsError(err)
	if e == nil {
		t.Fatalf("got error %v, want a portal failure of kind %v", err, kind)
	}
	if e.Kind != kind || !IsKind(err, kind) {
		t.Fatalf("got kind %v (%v), want %v", e.Kind, err, kind)
	}
	return e
}

// wantDetail checks err is a portal failure of kind, with the portal's own
// word for it.
func wantDetail(t testing.TB, err error, kind Kind, detail string) {
	t.Helper()
	if e := wantKind(t, err, kind); e.Detail != detail {
		t.Errorf("got detail %q, want %q", e.Detail, detail)
	}
}

// mustPanic checks f panics: how a programmer error is told.
func mustPanic(t testing.TB, what string, f func()) {
	t.Helper()
	defer func() {
		t.Helper()
		if recover() == nil {
			t.Errorf("%s: no panic", what)
		}
	}()
	f()
}

// wait is wg.Wait, ending the test rather than hanging it if wg never clears.
func wait(t testing.TB, wg *sync.WaitGroup, what string) {
	t.Helper()
	done := make(chan struct{})
	go func() {
		wg.Wait()
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(10 * time.Second):
		t.Fatalf("timed out waiting for %s", what)
	}
}

// names is each item's name.
func names(items []Item) []string {
	out := make([]string, len(items))
	for i, it := range items {
		out[i] = it.Name
	}
	return out
}

// ids is each item's id.
func ids(items []Item) []string {
	out := make([]string, len(items))
	for i, it := range items {
		out[i] = it.ID
	}
	return out
}

// titles is each programme's title.
func titles(programmes []Programme) []string {
	out := make([]string, len(programmes))
	for i, p := range programmes {
		out[i] = p.Title
	}
	return out
}

// programmeIDs is each programme's id.
func programmeIDs(programmes []Programme) []string {
	out := make([]string, len(programmes))
	for i, p := range programmes {
		out[i] = p.ID
	}
	return out
}
