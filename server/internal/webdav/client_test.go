package webdav_test

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"reflect"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/chinmay28/cobalt/server/internal/davfake"
	"github.com/chinmay28/cobalt/server/internal/webdav"
)

// These are WebDavClientTest.kt's tests, against the Go fake of the share.

type fixture struct {
	t      *testing.T
	share  *davfake.Share
	server *httptest.Server
	ctx    context.Context
}

func newFixture(t *testing.T) *fixture {
	t.Helper()
	share := davfake.New(davfake.Options{})
	server := httptest.NewServer(share)
	t.Cleanup(server.Close)
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	t.Cleanup(cancel)
	return &fixture{t: t, share: share, server: server, ctx: ctx}
}

func (f *fixture) client() *webdav.Client { return f.clientFor("Cobalt", f.share.Password()) }

func (f *fixture) clientFor(folder, password string) *webdav.Client {
	return webdav.New(webdav.Share{URL: davfake.URL(f.server.URL, folder), Password: password}, f.server.Client())
}

func (f *fixture) mkdirs(folders ...string) {
	f.t.Helper()
	if err := f.client().Mkdirs(f.ctx, folders); err != nil {
		f.t.Fatalf("mkdirs %v: %v", folders, err)
	}
}

func content(n int) []byte {
	b := make([]byte, n)
	for i := range b {
		b[i] = byte(i*7 + i/13)
	}
	return b
}

// kindOf is the kind of the share's failure in err; "" if it is none.
func kindOf(t *testing.T, err error) webdav.Kind {
	t.Helper()
	e := webdav.AsError(err)
	if e == nil {
		t.Fatalf("got %v, want a share's failure", err)
	}
	return e.Kind
}

func wantProgress(t *testing.T, want webdav.Progress) func(webdav.Progress, error) {
	t.Helper()
	return func(got webdav.Progress, err error) {
		t.Helper()
		if err != nil {
			t.Fatalf("got %v, want %v", err, want)
		}
		if got != want {
			t.Fatalf("got %v, want %v", got, want)
		}
	}
}

func TestTheSharesAddressEndsInOneSlashHoweverItWasTyped(t *testing.T) {
	for _, typed := range []string{"http://sand.lan:8123/dav/Cobalt", " http://sand.lan:8123/dav/Cobalt// "} {
		if got := (webdav.Share{URL: typed, Password: "p"}).Folder(); got != "http://sand.lan:8123/dav/Cobalt/" {
			t.Errorf("Folder of %q = %q", typed, got)
		}
	}
}

func TestASharesAddressIsTakenHoweverItWasTyped(t *testing.T) {
	for typed, want := range map[string]string{
		" 192.168.1.20:8123/dav ":      "http://192.168.1.20:8123/dav/",
		"https://sand.lan/sub/Films/":  "https://sand.lan/sub/Films/",
		"http://sand.lan/dav//?x=1#y":  "http://sand.lan/dav/",
		"HTTP://sand.lan":              "http://sand.lan/",
		"http://me:secret@sand.lan/d/": "http://sand.lan/d/",
	} {
		got, ok := webdav.NormalizeURL(typed)
		if !ok || got != want {
			t.Errorf("NormalizeURL(%q) = %q, %v; want %q", typed, got, ok, want)
		}
	}
	for _, typed := range []string{"", "   ", "ftp://sand.lan/dav/", "not an address", "http://", "http:///dav/"} {
		if got, ok := webdav.NormalizeURL(typed); ok {
			t.Errorf("NormalizeURL(%q) = %q, want none", typed, got)
		}
	}
	if _, ok := (webdav.Share{URL: "", Password: "pw"}).Normalized(); ok {
		t.Error("a share with no address is one to save to")
	}
	share, ok := (webdav.Share{URL: "sand.lan/dav", Password: "pw"}).Normalized()
	if !ok || share.Folder() != "http://sand.lan/dav/" || share.Password != "pw" {
		t.Errorf("Normalized = %#v, %v", share, ok)
	}
}

func TestProbingSaysHowLargeAPartMayBeAndMakesTheFolder(t *testing.T) {
	f := newFixture(t)
	f.share.SetMaxPartSize(1234567)
	for round := 0; round < 2; round++ {
		// And again, with the folder there.
		info, err := f.clientFor("Films/Cobalt", f.share.Password()).Probe(f.ctx)
		if err != nil || info != (webdav.Info{MaxPartSize: 1234567}) {
			t.Fatalf("probe %d = %+v, %v", round, info, err)
		}
		if !f.share.HasFolder("/Films/Cobalt") {
			t.Fatal("the folder was not made")
		}
	}
}

func TestAWrongPasswordIsToldApart(t *testing.T) {
	f := newFixture(t)
	_, err := f.clientFor("Cobalt", "nope").Probe(f.ctx)
	if got := kindOf(t, err); got != webdav.WrongPassword {
		t.Errorf("probe: %v", got)
	}
	_, err = f.clientFor("Cobalt", "nope").Ask(f.ctx, "a.bin", 10)
	if got := kindOf(t, err); got != webdav.WrongPassword {
		t.Errorf("ask: %v", got)
	}
}

func TestAServerThatIsNotWebDAVOrTakesNoPartsIsToldApart(t *testing.T) {
	f := newFixture(t)
	f.share.SetTakesParts(false)
	_, err := f.client().Probe(f.ctx)
	if got := kindOf(t, err); got != webdav.NoParts {
		t.Errorf("no parts: %v", got)
	}
	f.share.SetDAV(false)
	_, err = f.client().Probe(f.ctx)
	if got := kindOf(t, err); got != webdav.NotWebDAV {
		t.Errorf("no DAV: %v", got)
	}
	// An address off the share altogether.
	elsewhere := webdav.New(webdav.Share{URL: f.server.URL + "/files/", Password: f.share.Password()}, nil)
	_, err = elsewhere.Probe(f.ctx)
	if got := kindOf(t, err); got != webdav.NotWebDAV {
		t.Errorf("elsewhere: %v", got)
	}
}

func TestNothingAnsweringIsUnreachable(t *testing.T) {
	gone := httptest.NewServer(http.NotFoundHandler())
	address := gone.URL + "/dav/"
	gone.Close()
	ctx := context.Background()
	_, err := webdav.New(webdav.Share{URL: address, Password: "p"}, nil).Probe(ctx)
	if got := kindOf(t, err); got != webdav.Unreachable {
		t.Errorf("a closed port: %v", got)
	}
	var network net.Error
	if !errors.As(err, &network) && errors.Unwrap(err) == nil {
		t.Errorf("the network's error is not kept: %v", err)
	}
	for _, typed := range []string{"not an address", "ftp://sand.lan/dav/", ""} {
		c := webdav.New(webdav.Share{URL: typed, Password: "p"}, nil)
		_, err = c.Probe(ctx)
		if got := kindOf(t, err); got != webdav.Unreachable {
			t.Errorf("probe %q: %v", typed, got)
		}
		if _, err = c.Ask(ctx, "a", 1); kindOf(t, err) != webdav.Unreachable {
			t.Errorf("ask %q: %v", typed, err)
		}
		if err = c.Mkdirs(ctx, nil); kindOf(t, err) != webdav.Unreachable {
			t.Errorf("mkdirs %q: %v", typed, err)
		}
	}
}

func TestFoldersAreMadeOneInsideTheNextAndThoseThereAreLeft(t *testing.T) {
	f := newFixture(t)
	f.mkdirs("Series", "Night Shift", "Season 1")
	if !f.share.HasFolder("/Cobalt/Series/Night Shift/Season 1") {
		t.Fatal("season 1 was not made")
	}
	f.mkdirs("Series", "Night Shift", "Season 2")
	if !f.share.HasFolder("/Cobalt/Series/Night Shift/Season 2") {
		t.Fatal("season 2 was not made")
	}
	f.mkdirs()
}

func TestAFileGoesInPartsAndIsStoredWhenTheLastLands(t *testing.T) {
	f := newFixture(t)
	c := f.client()
	f.mkdirs("Video club")
	body := content(2500)
	path := "Video club/A film & its sequel?.mkv"

	wantProgress(t, webdav.At(0))(c.Ask(f.ctx, path, 2500))
	wantProgress(t, webdav.At(1000))(c.PutPart(f.ctx, path, 0, body[:1000], 2500))
	wantProgress(t, webdav.At(1000))(c.Ask(f.ctx, path, 2500))
	wantProgress(t, webdav.At(2000))(c.PutPart(f.ctx, path, 1000, body[1000:2000], 2500))
	wantProgress(t, webdav.Stored())(c.PutPart(f.ctx, path, 2000, body[2000:], 2500))

	if got, _ := f.share.File("/Cobalt/Video club/A film & its sequel?.mkv"); !bytes.Equal(got, body) {
		t.Fatalf("the file stored is %d bytes, not the %d sent", len(got), len(body))
	}
	wantProgress(t, webdav.Stored())(c.Ask(f.ctx, path, 2500))

	var ranges []string
	for _, r := range f.share.Requests() {
		if r.BodySize > 0 {
			ranges = append(ranges, r.ContentRange)
		}
	}
	want := []string{"bytes 0-999/2500", "bytes 1000-1999/2500", "bytes 2000-2499/2500"}
	if !reflect.DeepEqual(ranges, want) {
		t.Errorf("ranges sent: %v, want %v", ranges, want)
	}
}

func TestAPartsBytesAreCountedAsTheyGoOut(t *testing.T) {
	f := newFixture(t)
	f.mkdirs()
	body := content(100_000)
	var mu sync.Mutex
	var counted []int
	sent := func(n int) {
		mu.Lock()
		counted = append(counted, n)
		mu.Unlock()
	}
	wantProgress(t, webdav.Stored())(f.client().PutPartCounted(f.ctx, "a.bin", 0, body[:90_000], 90_000, sent))
	mu.Lock()
	defer mu.Unlock()
	sum := 0
	for _, n := range counted {
		sum += n
	}
	if sum != 90_000 || len(counted) < 2 {
		t.Errorf("counted %v: %d bytes", counted, sum)
	}
	if got, _ := f.share.File("/Cobalt/a.bin"); !bytes.Equal(got, body[:90_000]) {
		t.Error("the file stored is not what was sent")
	}
}

func TestAFileOfUnknownLengthEndsWithTheQuestion(t *testing.T) {
	f := newFixture(t)
	c := f.client()
	f.mkdirs()
	body := content(900)
	path := "live.ts"
	wantProgress(t, webdav.At(400))(c.PutPart(f.ctx, path, 0, body[:400], webdav.Unknown))
	wantProgress(t, webdav.At(900))(c.PutPart(f.ctx, path, 400, body[400:], webdav.Unknown))
	wantProgress(t, webdav.At(900))(c.Ask(f.ctx, path, webdav.Unknown))
	wantProgress(t, webdav.Stored())(c.Ask(f.ctx, path, 900))
	if got, _ := f.share.File("/Cobalt/live.ts"); !bytes.Equal(got, body) {
		t.Error("the file stored is not what was sent")
	}
	requests := f.share.Requests()
	for _, r := range requests {
		if r.BodySize > 0 {
			if r.ContentRange != "bytes 0-399/*" {
				t.Errorf("the first part went as %q", r.ContentRange)
			}
			break
		}
	}
	if last := requests[len(requests)-1]; last.ContentRange != "bytes */900" || last.BodySize != 0 {
		t.Errorf("the question went as %+v", last)
	}
}

func TestTheAnswerSaysWhereTheShareIsWhateverBecameOfThePart(t *testing.T) {
	f := newFixture(t)
	c := f.client()
	f.mkdirs()
	path := "a.bin"
	body := content(300)
	wantProgress(t, webdav.At(100))(c.PutPart(f.ctx, path, 0, body[:100], 300))

	// Out of place: refused, and told where.
	wantProgress(t, webdav.At(100))(c.PutPart(f.ctx, path, 200, body[:100], 300))
	// Discarded: still where it was.
	f.share.Fail(davfake.Discard)
	wantProgress(t, webdav.At(100))(c.PutPart(f.ctx, path, 100, body[:100], 300))
	// The share forgot: back at nothing.
	f.share.Forget()
	wantProgress(t, webdav.At(0))(c.PutPart(f.ctx, path, 100, body[:100], 300))
	wantProgress(t, webdav.At(0))(c.Ask(f.ctx, path, 300))
}

func TestAFileStillBeingStoredIsAllThereAndAskedAfterAgain(t *testing.T) {
	f := newFixture(t)
	c := f.client()
	f.mkdirs()
	f.share.SetStoringAsks(2)
	wantProgress(t, webdav.At(100))(c.PutPart(f.ctx, "a.bin", 0, content(100), 100))
	wantProgress(t, webdav.At(100))(c.Ask(f.ctx, "a.bin", 100))
	wantProgress(t, webdav.Stored())(c.Ask(f.ctx, "a.bin", 100))
}

func TestEachRefusalIsItsOwnError(t *testing.T) {
	f := newFixture(t)
	c := f.client()
	f.mkdirs()
	part := content(10)
	put := func(path string) error {
		_, err := c.PutPart(f.ctx, path, 0, part, 10)
		return err
	}

	if got := kindOf(t, put("Nowhere/a.bin")); got != webdav.NoFolder {
		t.Errorf("no folder: %v", got)
	}

	f.share.SetUploadLimit(5)
	if got := kindOf(t, put("a.bin")); got != webdav.TooLarge {
		t.Errorf("over the limit: %v", got)
	}
	f.share.SetUploadLimit(0)

	f.share.SetStoreFailures(1)
	failed := webdav.AsError(put("a.bin"))
	if failed == nil || failed.Kind != webdav.StoreFailed || !strings.Contains(failed.Message, "not answering") || !failed.Passing() {
		t.Errorf("a failed store: %+v", failed)
	}

	for code, want := range map[int]webdav.Kind{423: webdav.Locked, 429: webdav.Busy, 413: webdav.TooLarge} {
		f.share.AnswerAll(code)
		if got := kindOf(t, put("a.bin")); got != want {
			t.Errorf("%d: %v, want %v", code, got, want)
		}
	}
	f.share.AnswerAll(500)
	_, err := c.Ask(f.ctx, "a.bin", 10)
	refused := webdav.AsError(err)
	if refused == nil || refused.Kind != webdav.Refused || refused.Code != 500 || refused.Message != "refused" || !refused.Passing() {
		t.Errorf("a 500: %+v", refused)
	}
	if (&webdav.Error{Kind: webdav.WrongPassword}).Passing() {
		t.Error("a wrong password is not worth trying again")
	}
	if (&webdav.Error{Kind: webdav.Refused, Code: 403}).Passing() || !(&webdav.Error{Kind: webdav.Refused, Code: 408}).Passing() {
		t.Error("403 does not pass and 408 does")
	}
}

func TestAConnectionThatDropsIsUnreachable(t *testing.T) {
	f := newFixture(t)
	f.mkdirs()
	f.share.Fail(davfake.Drop)
	_, err := f.client().PutPart(f.ctx, "a.bin", 0, content(10), 10)
	if got := kindOf(t, err); got != webdav.Unreachable {
		t.Errorf("a dropped connection: %v", got)
	}
	if n, ok := f.share.Arrived("/Cobalt/a.bin"); ok {
		t.Errorf("%d bytes arrived of a part that was dropped", n)
	}
	// It was not quietly sent again.
	if got := f.share.PartSizes("/Cobalt/a.bin"); len(got) != 1 {
		t.Errorf("parts sent: %v", got)
	}
}

func TestDeleteGivesAnUploadUpAndNothingThereIsFine(t *testing.T) {
	f := newFixture(t)
	c := f.client()
	f.mkdirs()
	wantProgress(t, webdav.At(10))(c.PutPart(f.ctx, "a.bin", 0, content(10), 100))
	if n, ok := f.share.Arrived("/Cobalt/a.bin"); !ok || n != 10 {
		t.Fatalf("arrived: %d, %v", n, ok)
	}
	if err := c.Delete(f.ctx, "a.bin"); err != nil {
		t.Fatal(err)
	}
	if _, ok := f.share.Arrived("/Cobalt/a.bin"); ok {
		t.Fatal("the upload is still there")
	}
	if err := c.Delete(f.ctx, "a.bin"); err != nil {
		t.Fatalf("deleting nothing: %v", err)
	}
}

func TestEveryErrorHasALineAPersonCanRead(t *testing.T) {
	address := "http://sand.lan:8123/dav/"
	all := []*webdav.Error{
		{Kind: webdav.Unreachable, Err: errors.New("x")}, {Kind: webdav.WrongPassword}, {Kind: webdav.NotWebDAV},
		{Kind: webdav.NoParts}, {Kind: webdav.NoFolder}, {Kind: webdav.Locked}, {Kind: webdav.TooLarge},
		{Kind: webdav.Busy}, {Kind: webdav.StoreFailed, Message: "no room"},
		{Kind: webdav.Refused, Code: 500, Message: "boom"}, {Kind: webdav.Refused, Code: 500},
		{Kind: webdav.Full}, {Kind: webdav.Denied}, {Kind: webdav.Refused, Message: "input/output error"},
	}
	for _, e := range all {
		if len(e.Text(address)) <= 10 {
			t.Errorf("%v reads %q", e.Kind, e.Text(address))
		}
		if e.Error() == "" {
			t.Errorf("%v has no Error", e.Kind)
		}
	}
	for i, want := range map[int]string{
		0:  "The share did not answer at " + address,
		1:  "The share's password was not accepted",
		8:  "The file could not be stored: no room",
		9:  "The share refused the request: boom (500)",
		10: "The share refused the request (500)",
		11: "There is no room left at " + address,
		12: "Nothing may be written at " + address,
		13: "Saving to " + address + " failed: input/output error",
	} {
		if got := all[i].Text(address); got != want {
			t.Errorf("%v reads %q, want %q", all[i].Kind, got, want)
		}
	}
	// The kinds are the codes the page is sent.
	want := []string{"UNREACHABLE", "WRONG_PASSWORD", "NOT_WEBDAV", "NO_PARTS", "NO_FOLDER", "LOCKED", "TOO_LARGE", "BUSY", "STORE_FAILED", "REFUSED"}
	for i, e := range all[:10] {
		if string(e.Kind) != want[i] {
			t.Errorf("kind %d is %q, want %q", i, e.Kind, want[i])
		}
	}
	if !webdav.IsKind(fmt.Errorf("saving: %w", all[1]), webdav.WrongPassword) || webdav.IsKind(errors.New("x"), webdav.Busy) {
		t.Error("IsKind does not read through wrapping")
	}
}

func TestA202ThatSaysNoOffsetIsRefused(t *testing.T) {
	odd := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(http.StatusAccepted) }))
	defer odd.Close()
	_, err := webdav.New(webdav.Share{URL: odd.URL + "/dav/", Password: "p"}, nil).Ask(context.Background(), "a", 1)
	if got := kindOf(t, err); got != webdav.Refused {
		t.Errorf("got %v", got)
	}
}

// --- what the Kotlin client got from its HTTP library, said here ------------

func TestNamesAreEscapedOneSegmentAtATime(t *testing.T) {
	var mu sync.Mutex
	var seen []string
	var auth []string
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		seen = append(seen, r.Method+" "+r.RequestURI)
		user, password, _ := r.BasicAuth()
		auth = append(auth, user+":"+password)
		mu.Unlock()
		w.Header().Set("Upload-Offset", "0")
		w.WriteHeader(http.StatusAccepted)
	}))
	defer server.Close()
	ctx := context.Background()

	c := webdav.New(webdav.Share{URL: server.URL + "/dav/My Films/?x=1#y", Password: "pä:ss"}, nil)
	if _, err := c.Ask(ctx, "Video club/A film & its sequel?.mkv", 5); err != nil {
		t.Fatal(err)
	}
	if _, err := c.Ask(ctx, "/Série//It's 100% [HD] #1; a+b, \"q\".mkv", webdav.Unknown); err != nil {
		t.Fatal(err)
	}
	root := webdav.New(webdav.Share{URL: server.URL, User: "someone", Password: "p"}, nil)
	if err := root.Delete(ctx, "a b"); err != nil {
		t.Fatal(err)
	}
	want := []string{
		"PUT /dav/My%20Films/Video%20club/A%20film%20&%20its%20sequel%3F.mkv",
		"PUT /dav/My%20Films/S%C3%A9rie/It's%20100%25%20[HD]%20%231;%20a+b,%20%22q%22.mkv",
		"DELETE /a%20b",
	}
	if !reflect.DeepEqual(seen, want) {
		t.Errorf("asked for\n%s\nwant\n%s", strings.Join(seen, "\n"), strings.Join(want, "\n"))
	}
	// SAND ignores the user name; one is sent because HTTP Basic has one.
	if auth[0] != "cobalt:pä:ss" || auth[2] != "someone:p" {
		t.Errorf("credentials sent: %q", auth)
	}
}

func TestThePasswordIsNeverInAnError(t *testing.T) {
	const secret = "s3cr3t-pass"
	f := newFixture(t)
	var errs []error
	collect := func(err error) {
		if err == nil {
			t.Fatal("expected a failure")
		}
		errs = append(errs, err)
	}

	gone := httptest.NewServer(http.NotFoundHandler())
	gone.Close()
	_, err := webdav.New(webdav.Share{URL: gone.URL + "/dav/", Password: secret}, nil).Probe(f.ctx)
	collect(err)
	// Typed into the address, it is still not said back.
	withUser := strings.Replace(gone.URL, "http://", "http://me:"+secret+"@", 1)
	_, err = webdav.New(webdav.Share{URL: withUser + "/dav/", Password: secret}, nil).Probe(f.ctx)
	collect(err)
	_, err = f.clientFor("Cobalt", secret).Probe(f.ctx)
	collect(err)
	_, err = webdav.New(webdav.Share{URL: "not an address " + secret, Password: secret}, nil).Ask(f.ctx, "a", 1)
	collect(err)

	for _, err := range errs {
		e := webdav.AsError(err)
		for _, said := range []string{err.Error(), e.Text("http://sand.lan/dav/"), fmt.Sprintf("%v %+v %#v", e, e, e)} {
			if strings.Contains(said, secret) && !strings.Contains(said, "not an address") {
				t.Errorf("the password is in %q", said)
			}
		}
	}
	share := webdav.Share{URL: "http://sand.lan/dav", Password: secret}
	if said := fmt.Sprintf("%v %+v %#v %s", share, share, share, share); strings.Contains(said, secret) {
		t.Errorf("a share printed shows its password: %q", said)
	}
}

func TestACancelledContextEndsARequestAtOnce(t *testing.T) {
	arrived := make(chan struct{}, 4)
	release := make(chan struct{})
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		arrived <- struct{}{}
		select {
		case <-release:
		case <-r.Context().Done():
		}
	}))
	defer server.Close()
	defer close(release)

	c := webdav.New(webdav.Share{URL: server.URL + "/dav/", Password: "p"}, nil)
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	began := time.Now()
	go func() {
		_, err := c.Ask(ctx, "a.bin", 10)
		done <- err
	}()
	<-arrived
	cancel()
	select {
	case err := <-done:
		// The context's own error, not the share's: nobody is to try again.
		if !errors.Is(err, context.Canceled) || webdav.AsError(err) != nil {
			t.Errorf("got %v, want the context's error", err)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("the request outlived its context")
	}
	if took := time.Since(began); took > 3*time.Second {
		t.Errorf("it took %v to give up", took)
	}

	// One that was never to be sent is not sent.
	_, err := c.PutPart(ctx, "a.bin", 0, []byte("x"), 1)
	if !errors.Is(err, context.Canceled) {
		t.Errorf("got %v", err)
	}
}

func TestAPartHoldsAByteAndAFileHasAName(t *testing.T) {
	f := newFixture(t)
	c := f.client()
	for name, call := range map[string]func(){
		"an empty part":    func() { c.PutPart(f.ctx, "a.bin", 0, nil, 0) },
		"a file no name":   func() { c.Ask(f.ctx, "//", 0) },
		"a delete no name": func() { c.Delete(f.ctx, "") },
	} {
		func() {
			defer func() {
				if recover() == nil {
					t.Errorf("%s did not panic", name)
				}
			}()
			call()
		}()
	}
}
