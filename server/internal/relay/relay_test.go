package relay

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// streamServer is a portal's stream server: it wants the box's User-Agent, and
// counts how often each address is opened.
type streamServer struct {
	*httptest.Server
	mu     sync.Mutex
	opened map[string]int
	ranges []string
	film   []byte
}

func newStreamServer(t *testing.T) *streamServer {
	s := &streamServer{opened: map[string]int{}}
	s.film = append([]byte{0, 0, 0, 0x20}, []byte("ftypisom")...)
	for i := 0; len(s.film) < 300_000; i++ {
		s.film = append(s.film, byte(i*31))
	}
	mux := http.NewServeMux()
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		s.mu.Lock()
		s.opened[r.URL.Path]++
		n := s.opened[r.URL.Path]
		if rng := r.Header.Get("Range"); rng != "" {
			s.ranges = append(s.ranges, rng)
		}
		s.mu.Unlock()
		if r.Header.Get("User-Agent") != "MAG" {
			http.Error(w, "who are you?", http.StatusForbidden)
			return
		}
		switch r.URL.Path {
		case "/once.ts":
			// A link that may be opened once, as many portals' are.
			if n > 1 {
				http.Error(w, "token used", http.StatusForbidden)
				return
			}
			w.Header().Set("Content-Type", "application/octet-stream")
			w.Write(ts(0, 40))
		case "/film":
			w.Header().Set("Content-Type", "application/octet-stream")
			http.ServeContent(w, r, "", time.Time{}, bytes.NewReader(s.film))
		case "/moved":
			http.Redirect(w, r, "/hls/index.m3u8", http.StatusFound)
		case "/hls/index.m3u8":
			w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
			fmt.Fprintf(w, "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:%d\n#EXTINF:4,\nseg1.ts\n#EXTINF:4,\n%s/hls/seg2.ts\n", n, s.URL)
		case "/hls/seg1.ts", "/hls/seg2.ts":
			w.Header().Set("Content-Type", "video/mp2t")
			w.Write(ts(0, 10))
		default:
			http.NotFound(w, r)
		}
	})
	s.Server = httptest.NewServer(mux)
	t.Cleanup(s.Close)
	return s
}

func (s *streamServer) count(path string) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.opened[path]
}

func (s *streamServer) source(path string) Source {
	return Source{URL: s.URL + path, Headers: map[string]string{"User-Agent": "MAG"}}
}

// front is the relay as a browser reaches it.
func front(t *testing.T, r *Relay) *httptest.Server {
	srv := httptest.NewServer(r)
	t.Cleanup(srv.Close)
	return srv
}

func get(t *testing.T, url string, headers ...string) (*http.Response, []byte) {
	t.Helper()
	req, _ := http.NewRequest(http.MethodGet, url, nil)
	for i := 0; i+1 < len(headers); i += 2 {
		req.Header.Set(headers[i], headers[i+1])
	}
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("GET %s: %v", url, err)
	}
	defer res.Body.Close()
	body, err := io.ReadAll(res.Body)
	if err != nil {
		t.Fatalf("reading %s: %v", url, err)
	}
	return res, body
}

func TestATransportStreamIsOpenedOnceAndPassedOnWhole(t *testing.T) {
	up := newStreamServer(t)
	r := &Relay{}
	ticket, err := r.Open(context.Background(), up.source("/once.ts"))
	if err != nil {
		t.Fatal(err)
	}
	if ticket.Kind != MPEGTS || ticket.Seekable || !strings.HasSuffix(ticket.URL, "/live.ts") {
		t.Fatalf("ticket = %+v, want an unseekable transport stream at …/live.ts", ticket)
	}
	res, body := get(t, front(t, r).URL+ticket.URL)
	if res.StatusCode != 200 || res.Header.Get("Content-Type") != "video/mp2t" {
		t.Errorf("status %d, type %q", res.StatusCode, res.Header.Get("Content-Type"))
	}
	if !bytes.Equal(body, ts(0, 40)) {
		t.Errorf("the player got %d bytes, not the stream's %d as they were sent", len(body), len(ts(0, 40)))
	}
	if n := up.count("/once.ts"); n != 1 {
		t.Errorf("the link was opened %d times; it may be opened once", n)
	}
}

func TestTheHeadersOfTheBoxAreSent(t *testing.T) {
	up := newStreamServer(t)
	r := &Relay{}
	_, err := r.Open(context.Background(), Source{URL: up.URL + "/once.ts"})
	var refused *UpstreamError
	if !errors.As(err, &refused) || refused.Status != 403 {
		t.Fatalf("without the box's headers: err = %v, want the server's 403", err)
	}
}

func TestAStreamServerThatDoesNotAnswer(t *testing.T) {
	r := &Relay{}
	_, err := r.Open(context.Background(), Source{URL: "http://127.0.0.1:1/x"})
	var refused *UpstreamError
	if err == nil || errors.As(err, &refused) {
		t.Fatalf("err = %v, want the network's own error", err)
	}
}

func TestAFilmIsReadFromAnyByte(t *testing.T) {
	up := newStreamServer(t)
	r := &Relay{}
	ticket, err := r.Open(context.Background(), up.source("/film"))
	if err != nil {
		t.Fatal(err)
	}
	if ticket.Kind != File || !ticket.Seekable || ticket.Type != "video/mp4" {
		t.Fatalf("ticket = %+v, want a seekable MP4", ticket)
	}
	url := front(t, r).URL + ticket.URL

	// A player's first request: from the first byte, to wherever it ends.
	res, body := get(t, url, "Range", "bytes=0-")
	if res.StatusCode != http.StatusPartialContent {
		t.Errorf("status %d, want 206: the player must learn it may seek", res.StatusCode)
	}
	if want := fmt.Sprintf("bytes 0-%d/%d", len(up.film)-1, len(up.film)); res.Header.Get("Content-Range") != want {
		t.Errorf("Content-Range %q, want %q", res.Header.Get("Content-Range"), want)
	}
	if res.Header.Get("Content-Type") != "video/mp4" {
		t.Errorf("type %q: what the bytes are, not what the server called them", res.Header.Get("Content-Type"))
	}
	if !bytes.Equal(body, up.film) {
		t.Errorf("got %d bytes, want the film's %d", len(body), len(up.film))
	}
	if n := up.count("/film"); n != 1 {
		t.Errorf("the link was opened %d times for the first read, want once", n)
	}

	// A seek.
	res, body = get(t, url, "Range", "bytes=250000-250099")
	if res.StatusCode != http.StatusPartialContent || !bytes.Equal(body, up.film[250000:250100]) {
		t.Errorf("a seek: status %d, %d bytes", res.StatusCode, len(body))
	}
	if got := res.Header.Get("Content-Range"); got != fmt.Sprintf("bytes 250000-250099/%d", len(up.film)) {
		t.Errorf("a seek: Content-Range %q", got)
	}
}

func TestAPlaylistLeadsBackToTheRelay(t *testing.T) {
	up := newStreamServer(t)
	r := &Relay{}
	// The link redirects; what it leads to is the playlist.
	ticket, err := r.Open(context.Background(), up.source("/moved"))
	if err != nil {
		t.Fatal(err)
	}
	if ticket.Kind != HLS || !strings.HasSuffix(ticket.URL, "/index.m3u8") {
		t.Fatalf("ticket = %+v, want a playlist", ticket)
	}
	srv := front(t, r)
	res, body := get(t, srv.URL+ticket.URL)
	if ct := res.Header.Get("Content-Type"); ct != "application/vnd.apple.mpegurl" {
		t.Errorf("type %q", ct)
	}
	var segments []string
	for _, line := range strings.Split(string(body), "\n") {
		if line != "" && !strings.HasPrefix(line, "#") {
			segments = append(segments, line)
		}
	}
	if len(segments) != 2 {
		t.Fatalf("playlist:\n%s\nwant two segments", body)
	}
	for _, seg := range segments {
		if !strings.HasPrefix(seg, "/stream/"+ticket.ID+"/x/") {
			t.Errorf("segment %q does not lead back to the relay", seg)
		}
		if strings.Contains(seg, "127.0.0.1") {
			t.Errorf("segment %q gives the stream server's address away in the clear", seg)
		}
		res, got := get(t, srv.URL+seg)
		if res.StatusCode != 200 || !bytes.Equal(got, ts(0, 10)) {
			t.Errorf("segment %q: status %d, %d bytes", seg, res.StatusCode, len(got))
		}
	}
	if n := up.count("/hls/index.m3u8"); n != 1 {
		t.Errorf("the playlist was fetched %d times for its first reading, want once", n)
	}
	// A live playlist is asked for again and again, and fetched afresh each time.
	_, again := get(t, srv.URL+ticket.URL)
	if !strings.Contains(string(again), "#EXT-X-MEDIA-SEQUENCE:2") {
		t.Errorf("the second reading was not fetched afresh:\n%s", again)
	}
}

func TestOnlyAddressesTheRelayWroteAreFetched(t *testing.T) {
	up := newStreamServer(t)
	r := &Relay{}
	a, _ := r.Open(context.Background(), up.source("/hls/index.m3u8"))
	b, _ := r.Open(context.Background(), up.source("/hls/index.m3u8"))
	srv := front(t, r)

	token := r.signer.Token(a.ID, up.URL+"/hls/seg1.ts")
	if res, _ := get(t, srv.URL+"/stream/"+a.ID+"/x/"+token); res.StatusCode != 200 {
		t.Fatalf("a token the relay signed: status %d", res.StatusCode)
	}
	forged := r.signer.Token(a.ID, up.URL+"/film")
	forged = forged[:strings.IndexByte(forged, '.')] + token[strings.IndexByte(token, '.'):]
	for name, path := range map[string]string{
		"another address under a real signature": "/stream/" + a.ID + "/x/" + forged,
		"one stream's token on another stream":   "/stream/" + b.ID + "/x/" + token,
		"no signature":                           "/stream/" + a.ID + "/x/aHR0cDovL2V4YW1wbGUuY29tLw",
	} {
		if res, _ := get(t, srv.URL+path); res.StatusCode != http.StatusForbidden {
			t.Errorf("%s: status %d, want 403", name, res.StatusCode)
		}
	}
}

func TestAClosedStreamIsGone(t *testing.T) {
	up := newStreamServer(t)
	r := &Relay{}
	ticket, _ := r.Open(context.Background(), up.source("/film"))
	srv := front(t, r)
	r.Close(ticket.ID)
	r.Close(ticket.ID) // twice is fine
	if res, _ := get(t, srv.URL+ticket.URL); res.StatusCode != http.StatusGone {
		t.Errorf("status %d, want 410", res.StatusCode)
	}
	if res, _ := get(t, srv.URL+"/stream/nobody/file"); res.StatusCode != http.StatusGone {
		t.Errorf("an id never given: status %d, want 410", res.StatusCode)
	}
	if r.Len() != 0 {
		t.Errorf("%d streams held, want none", r.Len())
	}
}

func TestUnusedStreamsAreForgotten(t *testing.T) {
	up := newStreamServer(t)
	var clock atomic.Int64
	r := &Relay{TTL: time.Hour, Max: 2, Now: func() time.Time { return time.Unix(clock.Load(), 0) }}
	open := func() Ticket {
		t.Helper()
		ticket, err := r.Open(context.Background(), up.source("/film"))
		if err != nil {
			t.Fatal(err)
		}
		return ticket
	}
	srv := front(t, r)
	status := func(ticket Ticket) int {
		res, _ := get(t, srv.URL+ticket.URL, "Range", "bytes=0-9")
		return res.StatusCode
	}

	first := open()
	clock.Add(10)
	second := open()
	clock.Add(10)
	third := open() // one more than Max: the oldest goes
	if got := status(first); got != http.StatusGone {
		t.Errorf("the oldest of three, with room for two: status %d, want 410", got)
	}
	if status(second) != http.StatusPartialContent || status(third) != http.StatusPartialContent {
		t.Error("the two newest should still play")
	}

	clock.Add(3000) // within the hour of being used
	if status(second) != http.StatusPartialContent {
		t.Error("a stream used within the hour was forgotten")
	}
	clock.Add(3000) // third was last used 6000 s ago; second 3000 s ago
	if got := status(third); got != http.StatusGone {
		t.Errorf("a stream unused for over an hour: status %d, want 410", got)
	}
	if status(second) != http.StatusPartialContent {
		t.Error("using a stream should keep it")
	}
}

func TestOnlyReadsAreServed(t *testing.T) {
	up := newStreamServer(t)
	r := &Relay{}
	ticket, _ := r.Open(context.Background(), up.source("/film"))
	srv := front(t, r)
	res, err := http.Post(srv.URL+ticket.URL, "text/plain", strings.NewReader("x"))
	if err != nil {
		t.Fatal(err)
	}
	res.Body.Close()
	if res.StatusCode != http.StatusMethodNotAllowed {
		t.Errorf("POST: status %d, want 405", res.StatusCode)
	}
	head, err := http.Head(srv.URL + ticket.URL)
	if err != nil {
		t.Fatal(err)
	}
	head.Body.Close()
	if head.StatusCode != 200 || head.Header.Get("Accept-Ranges") != "bytes" {
		t.Errorf("HEAD: status %d, Accept-Ranges %q", head.StatusCode, head.Header.Get("Accept-Ranges"))
	}
}

// An iPhone's player asks for a file's first two bytes, then for all of it by
// its length, then for parts as it is moved through.
func TestAnIPhoneReadsAFilmOverTheOneConnection(t *testing.T) {
	up := newStreamServer(t)
	r := &Relay{}
	ticket, err := r.Open(context.Background(), up.source("/film"))
	if err != nil {
		t.Fatal(err)
	}
	url := front(t, r).URL + ticket.URL
	size := len(up.film)

	res, body := get(t, url, "Range", "bytes=0-1")
	if res.StatusCode != http.StatusPartialContent || !bytes.Equal(body, up.film[:2]) {
		t.Fatalf("the first two bytes: %d, %d bytes", res.StatusCode, len(body))
	}
	if want := fmt.Sprintf("bytes 0-1/%d", size); res.Header.Get("Content-Range") != want {
		t.Errorf("Content-Range %q, want %q: this is where the player learns the length", res.Header.Get("Content-Range"), want)
	}
	if res.Header.Get("Accept-Ranges") != "bytes" || res.Header.Get("Content-Type") != "video/mp4" {
		t.Errorf("headers %v", res.Header)
	}

	res, body = get(t, url, "Range", fmt.Sprintf("bytes=0-%d", size-1))
	if res.StatusCode != http.StatusPartialContent || !bytes.Equal(body, up.film) {
		t.Fatalf("all of it, asked for by its length: %d, %d bytes of %d", res.StatusCode, len(body), size)
	}
	if want := fmt.Sprintf("bytes 0-%d/%d", size-1, size); res.Header.Get("Content-Range") != want {
		t.Errorf("Content-Range %q, want %q", res.Header.Get("Content-Range"), want)
	}
	if n := up.count("/film"); n != 1 {
		t.Errorf("the link was opened %d times for all that, want once", n)
	}

	// From here on each part is asked of the stream server, as before.
	res, body = get(t, url, "Range", "bytes=0-99")
	if res.StatusCode != http.StatusPartialContent || !bytes.Equal(body, up.film[:100]) {
		t.Errorf("a later part from the start: %d, %d bytes", res.StatusCode, len(body))
	}
	if n := up.count("/film"); n != 2 {
		t.Errorf("the link was opened %d times, want twice", n)
	}
}

func TestAPartOfOpensAnswerIsNoMoreThanWasAskedFor(t *testing.T) {
	up := newStreamServer(t)
	r := &Relay{}
	ticket, _ := r.Open(context.Background(), up.source("/film"))
	url := front(t, r).URL + ticket.URL
	// More than Open looked at, less than the film: Open's answer, cut short.
	res, body := get(t, url, "Range", "bytes=0-49999")
	if res.StatusCode != http.StatusPartialContent || !bytes.Equal(body, up.film[:50000]) {
		t.Fatalf("status %d, %d bytes, want the first 50000", res.StatusCode, len(body))
	}
	if want := fmt.Sprintf("bytes 0-49999/%d", len(up.film)); res.Header.Get("Content-Range") != want {
		t.Errorf("Content-Range %q, want %q", res.Header.Get("Content-Range"), want)
	}
	if n := up.count("/film"); n != 1 {
		t.Errorf("the link was opened %d times, want once", n)
	}
}

func TestFirstBytes(t *testing.T) {
	for _, c := range []struct {
		rng  string
		size int64
		last int64
		ok   bool
	}{
		{"bytes=0-1", 100, 1, true},
		{"bytes=0-99", 100, 99, true},
		{"bytes=0-5000", 100, 99, true},
		{"bytes=0-", 100, 0, false},
		{"bytes=1-2", 100, 0, false},
		{"bytes=0-1,5-6", 100, 0, false},
		{"bytes=0--1", 100, 0, false},
		{"bytes=0-1", -1, 0, false},
		{"", 100, 0, false},
	} {
		if last, ok := firstBytes(c.rng, c.size); last != c.last || ok != c.ok {
			t.Errorf("firstBytes(%q, %d) = %d, %v; want %d, %v", c.rng, c.size, last, ok, c.last, c.ok)
		}
	}
}
