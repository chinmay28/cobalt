package relay

import (
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"regexp"
	"strings"
	"testing"
	"time"
)

// channelServer sends a real transport stream and then holds the line, as a
// channel does, until it is hung up on. hungUp is closed when it is.
func channelServer(t *testing.T) (address string, hungUp chan struct{}) {
	t.Helper()
	clip, err := os.ReadFile("../tshls/testdata/bframes.ts")
	if err != nil {
		t.Fatal(err)
	}
	hungUp = make(chan struct{})
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "video/mp2t")
		w.Write(clip)
		w.(http.Flusher).Flush()
		<-r.Context().Done()
		close(hungUp)
	}))
	t.Cleanup(srv.Close)
	return srv.URL + "/channel", hungUp
}

func ask(t *testing.T, h http.Handler, path string) (int, http.Header, []byte) {
	t.Helper()
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, path, nil))
	body, _ := io.ReadAll(rec.Body)
	return rec.Code, rec.Header(), body
}

func TestATransportStreamIsHandedOutAsHLSWhenAskedFor(t *testing.T) {
	address, _ := channelServer(t)
	r := &Relay{Prefix: "/stream", Client: NewClient(nil)}
	ticket, err := r.Open(context.Background(), Source{URL: address, CutToHLS: true})
	if err != nil {
		t.Fatal(err)
	}
	defer r.Close(ticket.ID)
	if ticket.Kind != HLS || !strings.HasSuffix(ticket.URL, "/index.m3u8") || ticket.Seekable {
		t.Fatalf("ticket = %+v, want an HLS stream that cannot be sought in", ticket)
	}

	status, header, playlist := ask(t, r, ticket.URL)
	if status != http.StatusOK || header.Get("Content-Type") != "application/vnd.apple.mpegurl" {
		t.Fatalf("the playlist: %d %s\n%s", status, header.Get("Content-Type"), playlist)
	}
	text := string(playlist)
	if !strings.HasPrefix(text, "#EXTM3U") || strings.Contains(text, "#EXT-X-ENDLIST") {
		t.Fatalf("not the playlist of a stream that goes on:\n%s", text)
	}
	pieces := regexp.MustCompile(`(?m)^s/\d+\.ts$`).FindAllString(text, -1)
	if len(pieces) < 3 {
		t.Fatalf("the first playlist lists %d pieces, want the three a player starts on:\n%s", len(pieces), text)
	}

	base := strings.TrimSuffix(ticket.URL, "index.m3u8")
	status, header, piece := ask(t, r, base+pieces[0])
	if status != http.StatusOK || header.Get("Content-Type") != "video/mp2t" {
		t.Fatalf("a piece: %d %s", status, header.Get("Content-Type"))
	}
	if len(piece) == 0 || len(piece)%188 != 0 || piece[0] != 0x47 {
		t.Fatalf("a piece of %d bytes is not whole transport stream packets", len(piece))
	}

	for _, missing := range []string{"s/99999.ts", "s/x.ts", "live.ts", "x/abc"} {
		if status, _, _ := ask(t, r, base+missing); status != http.StatusNotFound {
			t.Errorf("%s: %d, want 404", missing, status)
		}
	}
}

func TestATransportStreamIsLeftAloneUnlessAskedFor(t *testing.T) {
	address, _ := channelServer(t)
	r := &Relay{Prefix: "/stream", Client: NewClient(nil)}
	ticket, err := r.Open(context.Background(), Source{URL: address})
	if err != nil {
		t.Fatal(err)
	}
	defer r.Close(ticket.ID)
	if ticket.Kind != MPEGTS || !strings.HasSuffix(ticket.URL, "/live.ts") {
		t.Fatalf("ticket = %+v, want the transport stream as it is", ticket)
	}
}

func TestACutStreamNobodyAsksForIsHungUpOnAndForgotten(t *testing.T) {
	address, hungUp := channelServer(t)
	r := &Relay{Prefix: "/stream", Client: NewClient(nil), CutIdle: 80 * time.Millisecond}
	ticket, err := r.Open(context.Background(), Source{URL: address, CutToHLS: true})
	if err != nil {
		t.Fatal(err)
	}
	// While it is asked for, it stays.
	for i := 0; i < 6; i++ {
		if status, _, _ := ask(t, r, ticket.URL); status != http.StatusOK {
			t.Fatalf("asked for in time, and yet: %d", status)
		}
		time.Sleep(25 * time.Millisecond)
	}
	select {
	case <-hungUp:
		t.Fatal("hung up on while it was being asked for")
	default:
	}
	select {
	case <-hungUp:
	case <-time.After(5 * time.Second):
		t.Fatal("still reading a stream nobody asks for")
	}
	deadline := time.Now().Add(5 * time.Second)
	for r.Len() != 0 && time.Now().Before(deadline) {
		time.Sleep(5 * time.Millisecond)
	}
	if status, _, _ := ask(t, r, ticket.URL); status != http.StatusGone {
		t.Fatalf("after it was dropped: %d, want 410 so that the page asks for a fresh link", status)
	}
}

func TestClosingACutStreamHangsUp(t *testing.T) {
	address, hungUp := channelServer(t)
	r := &Relay{Prefix: "/stream", Client: NewClient(nil)}
	ticket, err := r.Open(context.Background(), Source{URL: address, CutToHLS: true})
	if err != nil {
		t.Fatal(err)
	}
	r.Close(ticket.ID)
	select {
	case <-hungUp:
	case <-time.After(5 * time.Second):
		t.Fatal("the stream server was not hung up on")
	}
}
