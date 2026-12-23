package stalker

import (
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
)

// The whole path over net/http: discovery, login, a channel, its link.
func TestFromAPastedURLToAPlayableLink(t *testing.T) {
	answers := map[string][]byte{
		"handshake":        fixture(t, "handshake.json"),
		"get_profile":      fixture(t, "profile_ok.json"),
		"get_all_channels": fixture(t, "all_channels.json"),
		"create_link":      fixture(t, "create_link.json"),
	}
	var (
		mu       sync.Mutex
		received []http.Header
	)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		received = append(received, r.Header.Clone())
		mu.Unlock()
		if r.URL.Path != "/stalker_portal/server/load.php" {
			w.WriteHeader(http.StatusNotFound)
			return
		}
		body, known := answers[r.URL.Query().Get("action")]
		if !known {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		w.Write(body)
	}))
	defer server.Close()

	p := New(Config{URL: server.URL + "/stalker_portal/c/", Identity: testIdentity}, NewTransport(nil))
	account, err := p.Open(ctx)
	noError(t, err)
	equal(t, account.Endpoint, server.URL+"/stalker_portal/server/load.php")

	channels, err := p.Channels(ctx)
	noError(t, err)
	first := channels[0]
	equal(t, first.Name, "Example News")
	stream, err := p.StreamURL(ctx, first)
	noError(t, err)
	equal(t, stream.URL, "http://stream.example.invalid/live/play/abc.ts?token=SECRET")

	// The cookie and the MAG identity reached the wire.
	mu.Lock()
	defer mu.Unlock()
	last := received[len(received)-1]
	equal(t, last.Get("Cookie"), "mac=00%3A1A%3A79%3A00%3A00%3A01; stb_lang=en; timezone=Europe%2FLondon")
	equal(t, last.Get("X-User-Agent"), "Model: MAG250; Link: WiFi")
}
