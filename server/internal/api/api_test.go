package api

import (
	"bytes"
	"encoding/json"
	"io"
	"net/http"
	"net/http/cookiejar"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"testing/fstest"

	"github.com/chinmay28/cobalt/server/internal/diag"
	"github.com/chinmay28/cobalt/server/internal/fakeportal"
	"github.com/chinmay28/cobalt/server/internal/hub"
	"github.com/chinmay28/cobalt/server/internal/keep"
	"github.com/chinmay28/cobalt/server/internal/profiles"
	"github.com/chinmay28/cobalt/server/internal/relay"
	"github.com/chinmay28/cobalt/server/internal/stalker"
)

// rig is the whole server, in front of a pretend portal, as a browser sees it.
type rig struct {
	t      *testing.T
	url    string
	portal *fakeportal.Portal
	demo   string
	client *http.Client
}

func newRig(t *testing.T, change ...func(*Server)) *rig {
	t.Helper()
	portal := fakeportal.New()
	portal.Pace = 50
	upstream := httptest.NewServer(portal)
	t.Cleanup(upstream.Close)
	store, err := profiles.Open(filepath.Join(t.TempDir(), "profiles.json"))
	if err != nil {
		t.Fatal(err)
	}
	h := &hub.Hub{Store: store, HTTP: stalker.NewTransport(nil), Timezone: "Europe/London"}
	s := &Server{
		Store: store, Hub: h, Relay: &relay.Relay{Prefix: "/stream"}, Version: "v-test",
		UI: fstest.MapFS{
			"index.html": {Data: []byte("<!doctype html><title>Cobalt TV</title>")},
			"js/main.js": {Data: []byte("// the page")},
		},
	}
	for _, c := range change {
		c(s)
	}
	srv := httptest.NewServer(s.Handler())
	t.Cleanup(func() {
		srv.Close()
		for _, p := range store.List() {
			h.Forget(p.ID)
		}
	})
	jar, _ := cookiejar.New(nil)
	return &rig{t: t, url: srv.URL, portal: portal, demo: upstream.URL + "/stalker_portal/c/", client: &http.Client{Jar: jar}}
}

// do makes a request and decodes a JSON answer into out, if given.
func (r *rig) do(method, path string, body any, out any, headers ...string) *http.Response {
	r.t.Helper()
	var reader io.Reader
	if body != nil {
		data, _ := json.Marshal(body)
		reader = bytes.NewReader(data)
	}
	req, err := http.NewRequest(method, r.url+path, reader)
	if err != nil {
		r.t.Fatal(err)
	}
	for i := 0; i+1 < len(headers); i += 2 {
		req.Header.Set(headers[i], headers[i+1])
	}
	res, err := r.client.Do(req)
	if err != nil {
		r.t.Fatalf("%s %s: %v", method, path, err)
	}
	defer res.Body.Close()
	data, _ := io.ReadAll(res.Body)
	if out != nil {
		if err := json.Unmarshal(data, out); err != nil {
			r.t.Fatalf("%s %s answered %d with what is not JSON: %s", method, path, res.StatusCode, data)
		}
	}
	res.Body = io.NopCloser(bytes.NewReader(data))
	return res
}

func (r *rig) body(res *http.Response) []byte {
	data, _ := io.ReadAll(res.Body)
	return data
}

// profile adds a profile for the pretend portal, and gives its id.
func (r *rig) profile(mac string) string {
	r.t.Helper()
	var p profiles.Profile
	res := r.do("POST", "/api/profiles", profiles.Draft{Name: "Home", PortalURL: r.demo, MAC: mac}, &p)
	if res.StatusCode != http.StatusCreated || p.ID == "" {
		r.t.Fatalf("creating a profile: status %d", res.StatusCode)
	}
	return p.ID
}

func (r *rig) wantFailure(res *http.Response, status int, code string) failure {
	r.t.Helper()
	var f failure
	json.Unmarshal(r.body(res), &f)
	if res.StatusCode != status || f.Code != code {
		r.t.Errorf("status %d code %q (%s), want %d %s", res.StatusCode, f.Code, f.Error, status, code)
	}
	return f
}

func TestInfo(t *testing.T) {
	r := newRig(t)
	var info struct {
		Name, Version string
		Password      bool
		SignedIn      bool
		Sections      []section
	}
	r.do("GET", "/api/info", nil, &info)
	if info.Name != "Cobalt TV" || info.Version != "v-test" || info.Password || !info.SignedIn {
		t.Errorf("info %+v", info)
	}
	if len(info.Sections) != 5 || info.Sections[0] != (section{"vod", "Video club", true, false}) || !info.Sections[2].Live {
		t.Errorf("sections %+v", info.Sections)
	}
}

func TestProfilesAreAddedChangedAndForgotten(t *testing.T) {
	r := newRig(t)
	var list []profiles.Profile
	r.do("GET", "/api/profiles", nil, &list)
	if list == nil || len(list) != 0 {
		t.Fatalf("no profiles yet should be an empty list, got %v", list)
	}

	res := r.do("POST", "/api/profiles", profiles.Draft{Name: "", PortalURL: "ftp://x", MAC: "00:1A:79:"}, nil)
	f := r.wantFailure(res, http.StatusUnprocessableEntity, "INVALID_PROFILE")
	if f.Fields["name"] != "required" || f.Fields["portalUrl"] != "invalid_url" || f.Fields["mac"] != "invalid_mac" {
		t.Errorf("fields at fault: %v", f.Fields)
	}

	id := r.profile("00-1a-79-00-00-01")
	var changed profiles.Profile
	r.do("PUT", "/api/profiles/"+id, profiles.Draft{Name: "Den", PortalURL: r.demo, MAC: "00:1A:79:00:00:01", Serial: "SN9"}, &changed)
	if changed.Name != "Den" || changed.Serial != "SN9" || changed.MAC != "00:1A:79:00:00:01" || changed.Model != "MAG250" {
		t.Errorf("changed profile %+v", changed)
	}
	r.wantFailure(r.do("PUT", "/api/profiles/nobody", profiles.Draft{Name: "x", PortalURL: r.demo, MAC: "00:1A:79:00:00:01"}, nil),
		http.StatusNotFound, "NO_SUCH_PROFILE")

	if res := r.do("DELETE", "/api/profiles/"+id, nil, nil); res.StatusCode != http.StatusNoContent {
		t.Errorf("delete: status %d", res.StatusCode)
	}
	r.wantFailure(r.do("DELETE", "/api/profiles/"+id, nil, nil), http.StatusNotFound, "NO_SUCH_PROFILE")
	r.wantFailure(r.do("POST", "/api/profiles/"+id+"/open", nil, nil), http.StatusNotFound, "NO_SUCH_PROFILE")
}

func TestOpeningAProfile(t *testing.T) {
	r := newRig(t)
	var opened struct {
		Account   []stalker.Field
		Cleartext bool
	}
	r.do("POST", "/api/profiles/"+r.profile("00:1A:79:00:00:01")+"/open", nil, &opened)
	if !opened.Cleartext {
		t.Error("a portal spoken to over http was not said to be in the clear")
	}
	if len(opened.Account) != 2 || opened.Account[0] != (stalker.Field{Name: "Phone", Value: "Gold, 2 screens"}) {
		t.Errorf("account %+v", opened.Account)
	}

	blocked := r.profile(fakeportal.BlockedMAC)
	r.wantFailure(r.do("POST", "/api/profiles/"+blocked+"/open", nil, nil), http.StatusBadGateway, "PORTAL_MAC_NOT_REGISTERED")

	var p profiles.Profile
	r.do("POST", "/api/profiles", profiles.Draft{Name: "Nowhere", PortalURL: "http://127.0.0.1:1/c/", MAC: "00:1A:79:00:00:01"}, &p)
	r.wantFailure(r.do("POST", "/api/profiles/"+p.ID+"/open", nil, nil), http.StatusBadGateway, "PORTAL_NETWORK")
}

func TestLiveTV(t *testing.T) {
	r := newRig(t)
	id := r.profile("00:1A:79:00:00:01")
	res := r.do("GET", "/api/profiles/"+id+"/live", nil, nil)
	raw := r.body(res)
	var live struct {
		Genres     []stalker.Genre
		Channels   []map[string]any
		Favourites []string
	}
	json.Unmarshal(raw, &live)
	if len(live.Genres) != 6 || len(live.Channels) != 10 {
		t.Fatalf("%d genres, %d channels", len(live.Genres), len(live.Channels))
	}
	first := live.Channels[0]
	if first["id"] != "101" || first["name"] != "Harbour News 24" || first["number"] != float64(101) || first["genreId"] != "1" || first["catchupDays"] != float64(3) {
		t.Errorf("first channel %v", first)
	}
	if strings.Contains(string(raw), "cmd") || strings.Contains(string(raw), "localhost/ch") {
		t.Error("the channels' cmds, which are the portal's business, were sent to the page")
	}
	if len(live.Favourites) != 1 || live.Favourites[0] != "201" {
		t.Errorf("favourites %v", live.Favourites)
	}

	if res := r.do("PUT", "/api/profiles/"+id+"/favourites", map[string]any{"ids": []string{"101", "302"}}, nil); res.StatusCode != http.StatusNoContent {
		t.Fatalf("setting favourites: status %d", res.StatusCode)
	}
	if got := r.portal.Favourites(); len(got) != 2 || got[0] != "101" || got[1] != "302" {
		t.Errorf("the portal holds %v", got)
	}
}

func TestTheGuide(t *testing.T) {
	r := newRig(t)
	base := "/api/profiles/" + r.profile("00:1A:79:00:00:01") + "/epg/"

	var now []stalker.Programme
	r.do("GET", base+"now?ch=101", nil, &now)
	if len(now) != 2 || now[0].Title != "Match of the Week" || now[0].EndMillis != now[1].StartMillis {
		t.Errorf("now and next: %+v", now)
	}

	var day []stalker.Programme
	r.do("GET", base+"day?ch=101&date=2020-03-04", nil, &day)
	if len(day) != 24 || !day[0].Archived || day[0].ID != "101-2020-03-04-0" {
		t.Errorf("a day long past on a channel that is kept: %d programmes, first %+v", len(day), day[0])
	}

	var grid map[string][]stalker.Programme
	r.do("GET", base+"grid?hours=3", nil, &grid)
	if len(grid) != 10 || len(grid["101"]) < 3 {
		t.Errorf("the grid has %d channels, %d programmes on 101", len(grid), len(grid["101"]))
	}

	for _, bad := range []string{"now", "day?ch=101", "day?ch=101&date=tomorrow", "grid", "grid?hours=25", "grid?hours=0"} {
		r.wantFailure(r.do("GET", base+bad, nil, nil), http.StatusBadRequest, "BAD_REQUEST")
	}
}

type page struct {
	Items      []item
	Total      int
	TotalKnown bool
}

func TestTheLibrary(t *testing.T) {
	r := newRig(t)
	base := "/api/profiles/" + r.profile("00:1A:79:00:00:01") + "/library/"

	var categories []stalker.Category
	r.do("GET", base+"vod/categories", nil, &categories)
	if len(categories) != 3 || categories[1] != (stalker.Category{ID: "7", Title: "Drama"}) {
		t.Errorf("categories %+v", categories)
	}
	r.do("GET", base+"radio/categories", nil, &categories)
	if categories == nil || len(categories) != 0 {
		t.Errorf("a section without categories should give an empty list, got %v", categories)
	}
	r.wantFailure(r.do("GET", base+"nonsense/categories", nil, nil), http.StatusNotFound, "NO_SUCH_SECTION")

	var films page
	r.do("POST", base+"items", map[string]any{"query": stalker.Query{Section: stalker.VOD}, "page": 1}, &films)
	if len(films.Items) != 5 || films.Total != 5 || !films.TotalKnown {
		t.Fatalf("%d items of %d", len(films.Items), films.Total)
	}
	film, series := films.Items[0], films.Items[4]
	if film.Name != "The Long Harbour" || !film.Plays || film.Opens != nil || film.Duration != "104 min" {
		t.Errorf("a film: %+v", film)
	}
	if !strings.HasPrefix(film.Poster, "/api/image/") {
		t.Errorf("a film's poster is %q, want one this server fetches", film.Poster)
	}
	if series.Name != "Harbour Lights" || series.Plays || series.Opens == nil || series.Opens.MovieID != "90" {
		t.Errorf("a series: %+v", series)
	}

	// A series opens into seasons, a season into episodes.
	var seasons, episodes page
	r.do("POST", base+"items", map[string]any{"query": series.Opens}, &seasons)
	if len(seasons.Items) != 2 || seasons.Items[0].Opens == nil || seasons.Items[0].Opens.SeasonID != "90:1" {
		t.Fatalf("seasons %+v", seasons.Items)
	}
	r.do("POST", base+"items", map[string]any{"query": seasons.Items[0].Opens}, &episodes)
	if len(episodes.Items) != 4 || !episodes.Items[2].Plays || episodes.Items[2].Name != "Episode 3" {
		t.Fatalf("episodes %+v", episodes.Items)
	}

	var found page
	r.do("POST", base+"items", map[string]any{"query": stalker.Query{Section: stalker.VOD, Search: "salt"}}, &found)
	if len(found.Items) != 1 || found.Items[0].Name != "Salt and Iron" {
		t.Errorf("a search for salt found %+v", found.Items)
	}
	r.wantFailure(r.do("POST", base+"items", map[string]any{"query": map[string]string{"section": "nonsense"}}, nil), http.StatusBadRequest, "NO_SUCH_SECTION")
}

func (r *rig) play(id string, what map[string]any) relay.Ticket {
	r.t.Helper()
	var ticket relay.Ticket
	res := r.do("POST", "/api/profiles/"+id+"/play", what, &ticket)
	if res.StatusCode != http.StatusOK {
		r.t.Fatalf("play %v: status %d: %s", what, res.StatusCode, r.body(res))
	}
	return ticket
}

func TestAChannelPlaysAsATransportStream(t *testing.T) {
	r := newRig(t)
	id := r.profile("00:1A:79:00:00:01")
	ticket := r.play(id, map[string]any{"channel": "201"})
	if ticket.Kind != relay.MPEGTS || ticket.Seekable {
		t.Fatalf("ticket %+v, want a transport stream", ticket)
	}
	res, err := r.client.Get(r.url + ticket.URL)
	if err != nil {
		t.Fatal(err)
	}
	// More than one round of the clip: the stream goes on.
	got := make([]byte, 300_000)
	if _, err := io.ReadFull(res.Body, got); err != nil {
		t.Fatalf("the stream ended early: %v", err)
	}
	res.Body.Close()
	for at := 0; at < len(got); at += 188 {
		if got[at] != 0x47 {
			t.Fatalf("byte %d is not the start of a packet: the stream was not passed on as it was sent", at)
		}
	}
	// Done with it: gone.
	r.do("DELETE", "/api/streams/"+ticket.ID, nil, nil)
	if res := r.do("GET", ticket.URL, nil, nil); res.StatusCode != http.StatusGone {
		t.Errorf("a closed stream: status %d, want 410", res.StatusCode)
	}
	r.wantFailure(r.do("POST", "/api/profiles/"+id+"/play", map[string]any{"channel": "999"}, nil), http.StatusBadGateway, "PORTAL_NO_STREAM")
	r.wantFailure(r.do("POST", "/api/profiles/"+id+"/play", map[string]any{}, nil), http.StatusBadRequest, "BAD_REQUEST")
}

func TestARadioStationPlaysFromItsOwnAddress(t *testing.T) {
	r := newRig(t)
	id := r.profile("00:1A:79:00:00:01")
	items := "/api/profiles/" + id + "/library/items"

	var radio page
	r.do("POST", items, map[string]any{"query": stalker.Query{Section: stalker.Radio}, "page": 1}, &radio)
	if len(radio.Items) != 3 || radio.Items[0].Name != "Dune FM" || !radio.Items[0].Plays {
		t.Fatalf("stations %+v", radio.Items)
	}
	// Twice over: a station's address is not a link that opens once.
	for range 2 {
		ticket := r.play(id, map[string]any{"item": radio.Items[0].Item})
		if ticket.Kind != relay.MPEGTS || ticket.Seekable {
			t.Fatalf("ticket %+v, want a stream with no end", ticket)
		}
		r.do("DELETE", "/api/streams/"+ticket.ID, nil, nil)
	}

	// A module the portal does not run is an empty shelf, not a failure.
	var karaoke page
	r.do("POST", items, map[string]any{"query": stalker.Query{Section: stalker.Karaoke}, "page": 1}, &karaoke)
	if karaoke.Items == nil || len(karaoke.Items) != 0 {
		t.Errorf("karaoke %+v, want an empty list", karaoke.Items)
	}
}

func TestANewsChannelPlaysAsHLS(t *testing.T) {
	r := newRig(t)
	ticket := r.play(r.profile("00:1A:79:00:00:01"), map[string]any{"channel": "101"})
	if ticket.Kind != relay.HLS {
		t.Fatalf("ticket %+v, want HLS", ticket)
	}
	playlist := string(r.body(r.do("GET", ticket.URL, nil, nil)))
	var segment string
	for _, line := range strings.Split(playlist, "\n") {
		if strings.HasPrefix(line, "/stream/") {
			segment = line
		}
	}
	if segment == "" {
		t.Fatalf("no segment leads back to this server:\n%s", playlist)
	}
	res := r.do("GET", segment, nil, nil)
	if data := r.body(res); res.StatusCode != 200 || len(data) < 20_000 || data[0] != 0x47 {
		t.Errorf("a segment: status %d, %d bytes", res.StatusCode, len(data))
	}
}

func TestAFilmAnEpisodeAndAProgrammePlayAsFiles(t *testing.T) {
	r := newRig(t)
	id := r.profile("00:1A:79:00:00:01")
	var films page
	r.do("POST", "/api/profiles/"+id+"/library/items", map[string]any{"query": stalker.Query{Section: stalker.VOD}}, &films)

	// The item goes back as the page was given it.
	for name, what := range map[string]map[string]any{
		"a film":      {"item": films.Items[0]},
		"a programme": {"catchup": "101-2020-03-04-0"},
	} {
		ticket := r.play(id, what)
		if ticket.Kind != relay.File || !ticket.Seekable || ticket.Type != "video/mp4" {
			t.Errorf("%s: ticket %+v, want a seekable MP4", name, ticket)
		}
		res := r.do("GET", ticket.URL, nil, nil, "Range", "bytes=4-7")
		if got := string(r.body(res)); res.StatusCode != http.StatusPartialContent || got != "ftyp" {
			t.Errorf("%s: bytes 4 to 7: status %d, %q", name, res.StatusCode, got)
		}
	}
	r.wantFailure(r.do("POST", "/api/profiles/"+id+"/play", map[string]any{"item": films.Items[4]}, nil), http.StatusBadRequest, "BAD_REQUEST")
}

func TestPicturesAreFetchedOnlyIfSigned(t *testing.T) {
	r := newRig(t)
	id := r.profile("00:1A:79:00:00:01")
	var films page
	r.do("POST", "/api/profiles/"+id+"/library/items", map[string]any{"query": stalker.Query{Section: stalker.VOD}}, &films)
	res := r.do("GET", films.Items[0].Poster, nil, nil)
	if data := r.body(res); res.StatusCode != 200 || res.Header.Get("Content-Type") != "image/png" || !bytes.HasPrefix(data, []byte("\x89PNG")) {
		t.Errorf("a poster: status %d, type %q", res.StatusCode, res.Header.Get("Content-Type"))
	}
	r.wantFailure(r.do("GET", "/api/image/aHR0cDovL2V4YW1wbGUuY29tLw.AAAA", nil, nil), http.StatusForbidden, "NOT_SIGNED")
}

func TestOnlyPicturesComeThroughTheImageProxy(t *testing.T) {
	var s *Server
	r := newRig(t, func(srv *Server) { s = srv })
	// Signed by the server itself, but what is there is no picture.
	token := s.imageURL(r.demo[:len(r.demo)-len("c/")] + "server/load.php?type=stb&action=handshake")
	r.wantFailure(r.do("GET", token, nil, nil), http.StatusBadGateway, "IMAGE_UNREACHABLE")
}

func TestThePassword(t *testing.T) {
	r := newRig(t, func(s *Server) { s.Password = "open sesame" })
	var info struct{ Password, SignedIn bool }
	r.do("GET", "/api/info", nil, &info)
	if !info.Password || info.SignedIn {
		t.Errorf("before signing in: %+v", info)
	}
	for _, path := range []string{"/api/profiles", "/api/diagnostics", "/api/image/x.y"} {
		r.wantFailure(r.do("GET", path, nil, nil), http.StatusUnauthorized, "PASSWORD_REQUIRED")
	}
	// A stream is not behind the password: its address is its own key, which
	// only someone signed in is ever given, and a television it is sent to by
	// AirPlay has no way to sign in. A guess at one finds nothing.
	if res := r.do("GET", "/stream/anything/file", nil, nil); res.StatusCode != http.StatusGone {
		t.Errorf("a stream nobody opened: %d, want 410", res.StatusCode)
	}
	// The page itself is not a secret: it is what asks for the password.
	if res := r.do("GET", "/", nil, nil); res.StatusCode != 200 {
		t.Errorf("the page: status %d", res.StatusCode)
	}

	r.wantFailure(r.do("POST", "/api/login", map[string]string{"password": "open says me"}, nil), http.StatusUnauthorized, "WRONG_PASSWORD")
	if res := r.do("POST", "/api/login", map[string]string{"password": "open sesame"}, nil); res.StatusCode != http.StatusNoContent {
		t.Fatalf("the right password: status %d", res.StatusCode)
	}
	r.do("GET", "/api/info", nil, &info)
	if !info.SignedIn {
		t.Error("signed in, and not said to be")
	}
	if res := r.do("GET", "/api/profiles", nil, nil); res.StatusCode != 200 {
		t.Errorf("signed in: status %d", res.StatusCode)
	}

	r.do("POST", "/api/logout", nil, nil)
	r.wantFailure(r.do("GET", "/api/profiles", nil, nil), http.StatusUnauthorized, "PASSWORD_REQUIRED")
}

func TestWrongPasswordsRunOut(t *testing.T) {
	r := newRig(t, func(s *Server) { s.Password = "open sesame" })
	for range maxFailures {
		r.wantFailure(r.do("POST", "/api/login", map[string]string{"password": "guess"}, nil), http.StatusUnauthorized, "WRONG_PASSWORD")
	}
	// Even the right one waits now.
	r.wantFailure(r.do("POST", "/api/login", map[string]string{"password": "open sesame"}, nil), http.StatusTooManyRequests, "TOO_MANY_TRIES")
}

func TestAnotherSitesPageCannotChangeAnything(t *testing.T) {
	r := newRig(t)
	draft := profiles.Draft{Name: "Planted", PortalURL: "http://evil.example/c/", MAC: "00:1A:79:00:00:01"}
	r.wantFailure(r.do("POST", "/api/profiles", draft, nil, "Origin", "http://evil.example"), http.StatusForbidden, "CROSS_ORIGIN")
	if res := r.do("POST", "/api/profiles", draft, nil, "Origin", r.url); res.StatusCode != http.StatusCreated {
		t.Errorf("the page's own origin: status %d", res.StatusCode)
	}
	// Reading is not changing.
	if res := r.do("GET", "/api/profiles", nil, nil, "Origin", "http://evil.example"); res.StatusCode != 200 {
		t.Errorf("a read from elsewhere: status %d", res.StatusCode)
	}
}

func TestThePage(t *testing.T) {
	r := newRig(t)
	res := r.do("GET", "/", nil, nil)
	if !strings.Contains(string(r.body(res)), "Cobalt TV") {
		t.Error("the page was not served at /")
	}
	if csp := res.Header.Get("Content-Security-Policy"); !strings.Contains(csp, "default-src 'self'") || !strings.Contains(csp, "frame-ancestors 'none'") {
		t.Errorf("the page's rules: %q", csp)
	}
	if res.Header.Get("Cache-Control") != "no-cache" {
		t.Errorf("Cache-Control %q: the page must be checked every time", res.Header.Get("Cache-Control"))
	}
	tag := res.Header.Get("ETag")
	if tag == "" {
		t.Fatal("the page has no ETag")
	}
	if res := r.do("GET", "/", nil, nil, "If-None-Match", tag); res.StatusCode != http.StatusNotModified {
		t.Errorf("unchanged: status %d, want 304", res.StatusCode)
	}
	// An address inside the app is the app.
	if res := r.do("GET", "/library/vod", nil, nil); !strings.Contains(string(r.body(res)), "Cobalt TV") {
		t.Error("an address inside the app did not give the page")
	}
	if res := r.do("GET", "/js/main.js", nil, nil); !strings.Contains(res.Header.Get("Content-Type"), "javascript") {
		t.Errorf("a script's type: %q", res.Header.Get("Content-Type"))
	}
	if res := r.do("GET", "/js/missing.js", nil, nil); res.StatusCode != http.StatusNotFound {
		t.Errorf("a file that is not there: status %d", res.StatusCode)
	}
	r.wantFailure(r.do("GET", "/api/nonsense", nil, nil), http.StatusNotFound, "NOT_FOUND")
	r.wantFailure(r.do("POST", "/", nil, nil), http.StatusMethodNotAllowed, "METHOD_NOT_ALLOWED")
}

func TestWhatThePageRemembersIsKeptForEveryScreen(t *testing.T) {
	dir := t.TempDir()
	r := newRig(t, func(s *Server) { s.Keep = &keep.Store{Dir: dir} })
	id := r.profile("00:1A:79:00:00:01")
	raw := func(method, key, body string) *http.Response {
		req, _ := http.NewRequest(method, r.url+"/api/profiles/"+id+"/kept/"+key, strings.NewReader(body))
		res, err := r.client.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { res.Body.Close() })
		return res
	}
	if res := raw("PUT", "resume", `[{"item":{"id":"7"},"positionMs":61000}]`); res.StatusCode != http.StatusNoContent {
		t.Fatalf("keeping: status %d", res.StatusCode)
	}
	if res := raw("PUT", "recent", `["3","1"]`); res.StatusCode != http.StatusNoContent {
		t.Fatalf("keeping: status %d", res.StatusCode)
	}
	if res := raw("DELETE", "recent", ""); res.StatusCode != http.StatusNoContent {
		t.Fatalf("forgetting: status %d", res.StatusCode)
	}
	var opened struct {
		Keeps bool                       `json:"keeps"`
		Kept  map[string]json.RawMessage `json:"kept"`
	}
	r.do("POST", "/api/profiles/"+id+"/open", struct{}{}, &opened)
	if !opened.Keeps || len(opened.Kept) != 1 || string(opened.Kept["resume"]) != `[{"item":{"id":"7"},"positionMs":61000}]` {
		t.Fatalf("opened with %s", opened.Kept)
	}

	r.wantFailure(raw("PUT", "resume", `{not json`), http.StatusBadRequest, "BAD_REQUEST")
	r.wantFailure(raw("PUT", "Not_A_Key", `1`), http.StatusBadRequest, "BAD_REQUEST")
	r.wantFailure(raw("PUT", "big", `"`+strings.Repeat("x", keep.MaxValue)+`"`), http.StatusRequestEntityTooLarge, "TOO_LARGE")
	req, _ := http.NewRequest("PUT", r.url+"/api/profiles/nobody/kept/resume", strings.NewReader(`1`))
	res, _ := r.client.Do(req)
	r.wantFailure(res, http.StatusNotFound, "NO_SUCH_PROFILE")

	// It goes with the profile.
	r.do("DELETE", "/api/profiles/"+id, nil, nil)
	if all, _ := (&keep.Store{Dir: dir}).All(id); len(all) != 0 {
		t.Fatalf("kept after the profile went: %s", all)
	}
}

func TestAServerThatKeepsNothingSaysSo(t *testing.T) {
	r := newRig(t)
	id := r.profile("00:1A:79:00:00:01")
	var opened struct {
		Keeps bool                       `json:"keeps"`
		Kept  map[string]json.RawMessage `json:"kept"`
	}
	r.do("POST", "/api/profiles/"+id+"/open", struct{}{}, &opened)
	if opened.Keeps || opened.Kept == nil || len(opened.Kept) != 0 {
		t.Fatalf("got %+v", opened)
	}
	req, _ := http.NewRequest("PUT", r.url+"/api/profiles/"+id+"/kept/resume", strings.NewReader(`1`))
	res, _ := r.client.Do(req)
	r.wantFailure(res, http.StatusNotFound, "NOT_KEPT")
}

func TestDiagnosticsShowWhatWasSaidToThePortal(t *testing.T) {
	said := &diag.Log{}
	r := newRig(t, func(s *Server) {
		s.Diag = said
		s.Hub.HTTP = diag.Recorder{Next: s.Hub.HTTP, Log: said}
	})
	id := r.profile("00:1A:79:00:00:01")
	r.do("POST", "/api/profiles/"+id+"/open", struct{}{}, nil)
	var got struct {
		Version string       `json:"version"`
		System  string       `json:"system"`
		Entries []diag.Entry `json:"entries"`
	}
	r.do("GET", "/api/diagnostics", nil, &got)
	if got.Version != "v-test" || got.System == "" {
		t.Fatalf("got %+v", got)
	}
	actions := map[string]bool{}
	for _, e := range got.Entries {
		actions[e.Action] = true
		if auth := e.Headers["Authorization"]; len(auth) > 40 {
			t.Errorf("a whole token is shown: %q", auth)
		}
	}
	if !actions["handshake"] || !actions["get_profile"] {
		t.Fatalf("the login is not there: %v", actions)
	}
	if res := r.do("DELETE", "/api/diagnostics", nil, nil); res.StatusCode != http.StatusNoContent {
		t.Fatalf("clearing: status %d", res.StatusCode)
	}
	r.do("GET", "/api/diagnostics", nil, &got)
	if len(got.Entries) != 0 {
		t.Fatalf("%d entries after clearing", len(got.Entries))
	}
}
