// Package api is the server as a browser sees it: the JSON API the page
// calls, the streams it plays, and the page itself.
package api

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"io/fs"
	"net/http"
	"regexp"
	"runtime"
	"strconv"
	"strings"
	"time"

	"github.com/chinmay28/cobalt/server/internal/audit"
	"github.com/chinmay28/cobalt/server/internal/control"
	"github.com/chinmay28/cobalt/server/internal/diag"
	"github.com/chinmay28/cobalt/server/internal/hub"
	"github.com/chinmay28/cobalt/server/internal/keep"
	"github.com/chinmay28/cobalt/server/internal/profiles"
	"github.com/chinmay28/cobalt/server/internal/relay"
	"github.com/chinmay28/cobalt/server/internal/route"
	"github.com/chinmay28/cobalt/server/internal/signed"
	"github.com/chinmay28/cobalt/server/internal/stalker"
	"github.com/chinmay28/cobalt/server/internal/vps"
)

// Server is everything the handler needs. Store, Hub and Relay must be set;
// the rest is optional.
type Server struct {
	Store *profiles.Store
	Hub   *hub.Hub
	Relay *relay.Relay
	// UI is the page: index.html and what it loads. Nil serves the API alone.
	UI fs.FS
	// Version is what the server calls itself, e.g. "v2026.12.34".
	Version string
	// Demo is the address of the built-in portal to try the app with, if the
	// server was started with one.
	Demo string
	// Password, when set, is asked for before anything but the page itself
	// is served.
	Password string
	// Images fetches logos and posters; a client with a timeout when nil.
	Images *http.Client
	// Keep holds what the page remembers for each profile, so that every
	// screen shares it. Nil keeps nothing: the page falls back on what the
	// browser itself holds.
	Keep *keep.Store
	// Diag is what was said between the server and the portals, to show on
	// the diagnostics screen; nil shows none.
	Diag *diag.Log
	// Saving saves films and recordings to a WebDAV share; nil for a server
	// that does not.
	Saving *Saving
	// Router is the way out to the portals, for the diagnostics to say which
	// way things went; nil says nothing of it.
	Router *route.Router
	// VPS sends everything for the portals by another machine; nil for a
	// server that cannot.
	VPS *vps.Proxy
	// Ruled is the policy this server lists and searches by, and where what
	// it plays is told; VPS, when that is set and this is not.
	Ruled Ruled
	// Control and Audit are the clients that go by this machine when it is
	// somebody's VPS, their policies and what they watched; nil, both, for a
	// server that keeps none. See control.go.
	Control *control.Store
	Audit   *audit.Log
	// DemoShare is a pretend share to try saving with, if the server was
	// started with one; the page offers to fill it in.
	DemoShare *DemoShare
	// Log takes what there is to say; nothing when nil.
	Log func(string)

	signer   *signed.Signer
	sessions *logins
	lengths  narrowed
	// replayed is what each profile played last, for report.
	replayed replays
}

// Handler is the server's whole HTTP surface.
//
//	GET    /api/info                                 what this server is, and whether it wants a password
//	POST   /api/login, /api/logout                   the password, for a session cookie
//	GET    /api/profiles                             the portals set up
//	POST   /api/profiles                             add one (a Draft); 422 with the fields at fault
//	PUT    /api/profiles/{id}                        change one
//	DELETE /api/profiles/{id}                        forget one
//	POST   /api/profiles/{id}/open                   log in; the account as the portal describes it
//	POST   /api/profiles/{id}/ping                   "this profile is on screen": keeps its session
//	PUT    /api/profiles/{id}/kept/{key}             remember a JSON value for the profile
//	DELETE /api/profiles/{id}/kept/{key}             forget one
//	GET    /api/profiles/{id}/live[?refresh=1]       genres, channels, favourite ids
//	PUT    /api/profiles/{id}/favourites             replace the favourite ids
//	GET    /api/profiles/{id}/epg/now?ch=            now and next for a channel
//	GET    /api/profiles/{id}/epg/day?ch=&date=      a channel's day
//	GET    /api/profiles/{id}/epg/grid?hours=        every channel's next hours
//	GET    /api/profiles/{id}/library/{section}/categories
//	POST   /api/profiles/{id}/library/items          one page of a list ({query, page})
//	POST   /api/profiles/{id}/play                   a fresh link, as a stream to play
//	DELETE /api/streams/{id}                         done with a stream
//	GET    /api/image/{token}                        a logo or poster the server signed
//	GET    /api/diagnostics                          what was said to the portals, and what this server is
//	DELETE /api/diagnostics                          clear it
//	…      /api/sand, /api/transfers, /api/plans     saving to a share (Saving.Routes), when Saving is set
//	…      /api/vps                                  going by a VPS (see vps.go), when VPS is set
//	…      /api/control                              being a VPS that others go by (see control.go), when Control is set
//	GET    /stream/{id}/…                            the streams themselves (package relay)
//	GET    /…                                        the page
//
// Every failure is JSON: {"error": words, "code": CODE, …}.
func (s *Server) Handler() http.Handler {
	s.signer = signed.New()
	s.sessions = newLogins()
	if s.Images == nil {
		s.Images = &http.Client{Timeout: 20 * time.Second}
	}
	if s.Ruled == nil && s.VPS != nil {
		s.Ruled = s.VPS
	}
	mux := http.NewServeMux()
	open := func(pattern string, h http.HandlerFunc) { mux.HandleFunc(pattern, h) }
	guarded := func(pattern string, h http.HandlerFunc) { mux.Handle(pattern, s.requireLogin(h)) }

	open("GET /api/info", s.info)
	open("POST /api/login", s.login)
	open("POST /api/logout", s.logout)

	guarded("GET /api/profiles", s.listProfiles)
	guarded("POST /api/profiles", s.createProfile)
	guarded("PUT /api/profiles/{id}", s.updateProfile)
	guarded("DELETE /api/profiles/{id}", s.deleteProfile)
	guarded("POST /api/profiles/{id}/open", s.openProfile)
	guarded("POST /api/profiles/{id}/ping", s.ping)
	guarded("PUT /api/profiles/{id}/kept/{key}", s.putKept)
	guarded("DELETE /api/profiles/{id}/kept/{key}", s.removeKept)
	guarded("GET /api/profiles/{id}/live", s.live)
	guarded("PUT /api/profiles/{id}/favourites", s.setFavourites)
	guarded("GET /api/profiles/{id}/epg/now", s.epgNow)
	guarded("GET /api/profiles/{id}/epg/day", s.epgDay)
	guarded("GET /api/profiles/{id}/epg/grid", s.epgGrid)
	guarded("GET /api/profiles/{id}/library/{section}/categories", s.categories)
	guarded("POST /api/profiles/{id}/library/items", s.items)
	guarded("POST /api/profiles/{id}/play", s.play)
	guarded("DELETE /api/streams/{id}", s.closeStream)
	guarded("GET /api/image/{token}", s.image)
	guarded("GET /api/diagnostics", s.diagnostics)
	guarded("DELETE /api/diagnostics", s.clearDiagnostics)
	if s.VPS != nil {
		s.vpsRoutes(guarded)
	}
	if s.Control != nil && s.Audit != nil {
		s.controlRoutes(guarded)
	}
	if s.Saving != nil {
		s.Saving.Routes(mux, func(h http.HandlerFunc) http.HandlerFunc { return s.requireLogin(h).ServeHTTP })
	}
	// A stream's address is its own key: nobody can guess it, and it is good
	// only while the stream is. So it is served without the login, which a
	// television sent the address by AirPlay or Cast does not have.
	mux.Handle(s.Relay.Prefix+"/", s.Relay)
	open("/api/", func(w http.ResponseWriter, r *http.Request) {
		fail(w, http.StatusNotFound, "NOT_FOUND", "no such endpoint")
	})
	if s.UI != nil {
		mux.Handle("/", newPage(s.UI))
	}
	return sameOrigin(mux)
}

func (s *Server) log(m string) {
	if s.Log != nil {
		s.Log(m)
	}
}

// --- answers ---

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	json.NewEncoder(w).Encode(v)
}

// failure is how every error is put to the page: words for a log, and a code,
// with what goes with it, for the page to find its own words by.
type failure struct {
	Error string `json:"error"`
	Code  string `json:"code"`
	// Detail is the portal's own word, where it gave one.
	Detail string `json:"detail,omitempty"`
	// Status is the HTTP status a portal or stream server answered with.
	Status int `json:"status,omitempty"`
	// Fields is what is wrong with each field of a refused draft.
	Fields map[string]string `json:"fields,omitempty"`
}

func fail(w http.ResponseWriter, status int, code, words string) {
	writeJSON(w, status, failure{Error: words, Code: code})
}

// failWith answers for an error from the store, the hub, a portal or the relay.
func (s *Server) failWith(w http.ResponseWriter, r *http.Request, err error) {
	var invalid *profiles.Invalid
	var refused *relay.UpstreamError
	portal := stalker.AsError(err)
	switch {
	case r.Context().Err() != nil:
		// The page went away; nobody is listening.
	case errors.Is(err, profiles.ErrNotFound):
		fail(w, http.StatusNotFound, "NO_SUCH_PROFILE", "no such profile")
	case errors.As(err, &invalid):
		writeJSON(w, http.StatusUnprocessableEntity, failure{Error: "the profile is not valid", Code: "INVALID_PROFILE", Fields: invalid.Fields})
	case portal != nil:
		// The portal's failure, not this server's: 502, with the kind as the code.
		writeJSON(w, http.StatusBadGateway, failure{
			Error:  stalker.RedactText(portal.Error()),
			Code:   "PORTAL_" + strings.ToUpper(portal.Kind.String()),
			Detail: portal.Detail,
			Status: portal.Code,
		})
	case errors.As(err, &refused):
		writeJSON(w, http.StatusBadGateway, failure{Error: err.Error(), Code: "STREAM_REFUSED", Status: refused.Status})
	case errors.Is(err, errStream):
		fail(w, http.StatusBadGateway, "STREAM_UNREACHABLE", "the stream server did not answer")
	default:
		s.log("internal error: " + stalker.RedactText(err.Error()))
		fail(w, http.StatusInternalServerError, "INTERNAL", "something went wrong on the server")
	}
}

// read decodes a request's JSON body into v; false, having answered, if it
// will not.
func read(w http.ResponseWriter, r *http.Request, v any) bool {
	body := http.MaxBytesReader(w, r.Body, 1<<20)
	if err := json.NewDecoder(body).Decode(v); err != nil {
		fail(w, http.StatusBadRequest, "BAD_REQUEST", "the request could not be read")
		return false
	}
	return true
}

// --- what this server is ---

func (s *Server) info(w http.ResponseWriter, r *http.Request) {
	signedIn := s.Password == "" || s.sessions.valid(r)
	out := map[string]any{
		"name":     "Cobalt TV",
		"version":  s.Version,
		"demo":     s.Demo,
		"password": s.Password != "",
		"signedIn": signedIn,
		"sections": sections(),
		"saves":    s.Saving.Available(),
		"vps":      s.VPS != nil,
	}
	if signedIn && s.DemoShare != nil {
		// The pretend share's password is no secret: it opens nothing real.
		out["demoShare"] = s.DemoShare
	}
	writeJSON(w, http.StatusOK, out)
}

// DemoShare is where the pretend share is and what opens it.
type DemoShare struct {
	URL      string `json:"url"`
	User     string `json:"user"`
	Password string `json:"password"`
}

type section struct {
	ID            string `json:"id"`
	Title         string `json:"title"`
	HasCategories bool   `json:"hasCategories"`
	Live          bool   `json:"live"`
}

func sections() []section {
	out := make([]section, 0, len(stalker.Sections))
	for _, sec := range stalker.Sections {
		out = append(out, section{string(sec), sec.Title(), sec.HasCategories(), sec.Live()})
	}
	return out
}

// --- profiles ---

func (s *Server) listProfiles(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.Store.List())
}

func (s *Server) createProfile(w http.ResponseWriter, r *http.Request) {
	var d profiles.Draft
	if !read(w, r, &d) {
		return
	}
	p, err := s.Store.Create(d)
	if err != nil {
		s.failWith(w, r, err)
		return
	}
	writeJSON(w, http.StatusCreated, p)
}

func (s *Server) updateProfile(w http.ResponseWriter, r *http.Request) {
	var d profiles.Draft
	if !read(w, r, &d) {
		return
	}
	p, err := s.Store.Update(r.PathValue("id"), d)
	if err != nil {
		s.failWith(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, p)
}

func (s *Server) deleteProfile(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if err := s.Store.Delete(id); err != nil {
		s.failWith(w, r, err)
		return
	}
	s.Hub.Forget(id)
	if s.Keep != nil {
		// What was remembered for the portal goes with it.
		if err := s.Keep.Forget(id); err != nil {
			s.log("what was kept for a deleted profile could not be removed: " + err.Error())
		}
	}
	w.WriteHeader(http.StatusNoContent)
}

// portal is the open session of the request's profile; nil, having answered,
// if there is none to be had.
func (s *Server) portal(w http.ResponseWriter, r *http.Request) *stalker.Portal {
	p, err := s.Hub.Portal(r.Context(), r.PathValue("id"))
	if err != nil {
		s.failWith(w, r, err)
		return nil
	}
	return p
}

func (s *Server) openProfile(w http.ResponseWriter, r *http.Request) {
	p := s.portal(w, r)
	if p == nil {
		return
	}
	// What the portal says of the account is good to show and no reason to
	// fail: plenty of portals say nothing.
	account, err := p.AccountInfo(r.Context())
	if err != nil || account == nil {
		account = []stalker.Field{}
	}
	kept := map[string]json.RawMessage{}
	if s.Keep != nil {
		if all, err := s.Keep.All(r.PathValue("id")); err == nil {
			kept = all
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"account":   account,
		"cleartext": stalker.Cleartext(p.Base()),
		// Whether the server keeps things at all, and what it has kept.
		"keeps": s.Keep != nil,
		"kept":  kept,
	})
}

// --- what the page remembers ---

func (s *Server) putKept(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if s.Keep == nil {
		fail(w, http.StatusNotFound, "NOT_KEPT", "this server keeps nothing for the page")
		return
	}
	if _, err := s.Store.Get(id); err != nil {
		s.failWith(w, r, err)
		return
	}
	value, err := io.ReadAll(http.MaxBytesReader(w, r.Body, keep.MaxValue+1))
	if err != nil {
		fail(w, http.StatusRequestEntityTooLarge, "TOO_LARGE", "that is more than the server will keep")
		return
	}
	switch err := s.Keep.Put(id, r.PathValue("key"), value); {
	case err == nil:
		w.WriteHeader(http.StatusNoContent)
	case errors.Is(err, keep.ErrKey), errors.Is(err, keep.ErrValue):
		fail(w, http.StatusBadRequest, "BAD_REQUEST", "that is not something the server can keep")
	case errors.Is(err, keep.ErrFull):
		fail(w, http.StatusInsufficientStorage, "TOO_LARGE", "the server is keeping as much as it will for this profile")
	default:
		s.failWith(w, r, err)
	}
}

func (s *Server) removeKept(w http.ResponseWriter, r *http.Request) {
	if s.Keep == nil {
		w.WriteHeader(http.StatusNoContent)
		return
	}
	switch err := s.Keep.Remove(r.PathValue("id"), r.PathValue("key")); {
	case err == nil:
		w.WriteHeader(http.StatusNoContent)
	case errors.Is(err, keep.ErrKey):
		fail(w, http.StatusBadRequest, "BAD_REQUEST", "that is not something the server keeps")
	default:
		s.failWith(w, r, err)
	}
}

// --- diagnostics ---

func (s *Server) diagnostics(w http.ResponseWriter, r *http.Request) {
	entries := []diag.Entry{}
	if s.Diag != nil {
		entries = s.Diag.Entries()
	}
	out := map[string]any{
		"version": s.Version,
		"system":  runtime.GOOS + "/" + runtime.GOARCH,
		"go":      runtime.Version(),
		"now":     time.Now().Format(time.RFC3339),
		"entries": entries,
	}
	if s.Router != nil {
		out["route"] = s.Router.Stats()
	}
	if s.VPS != nil {
		if at := s.VPS.Status(); at.On {
			out["tunnel"] = at.Tunnel
			out["seenAs"] = at.SeenAs
		}
	}
	writeJSON(w, http.StatusOK, out)
}

func (s *Server) clearDiagnostics(w http.ResponseWriter, r *http.Request) {
	if s.Diag != nil {
		s.Diag.Clear()
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) ping(w http.ResponseWriter, r *http.Request) {
	s.Hub.Touch(r.PathValue("id"))
	w.WriteHeader(http.StatusNoContent)
}

// --- live TV ---

// channel is a channel as the page gets it: without its cmd, which is the
// portal's business, and with a logo this server will fetch.
type channel struct {
	stalker.Channel
	Logo string `json:"logo,omitempty"`
}

func (s *Server) live(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	live, err := s.Hub.Live(r.Context(), id, r.URL.Query().Get("refresh") != "")
	if err != nil {
		s.failWith(w, r, err)
		return
	}
	p := s.portal(w, r)
	if p == nil {
		return
	}
	// Favourites are a nicety: a portal that keeps none still has channels.
	favourites, err := p.FavouriteIDs(r.Context())
	if err != nil || favourites == nil {
		favourites = []string{}
	}
	// A policy lists the channels of the genres it names, and those genres.
	scope := s.scope(r, control.SectionLive)
	channels := make([]channel, 0, len(live.Channels))
	for _, c := range live.Channels {
		if scope.Has(c.GenreID) {
			channels = append(channels, channel{Channel: c, Logo: s.imageURL(c.Logo)})
		}
	}
	genres := []stalker.Genre{}
	for _, g := range live.Genres {
		if g.ID == stalker.All || scope.Has(g.ID) {
			genres = append(genres, g)
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"genres": genres, "channels": channels, "favourites": favourites})
}

func (s *Server) setFavourites(w http.ResponseWriter, r *http.Request) {
	var body struct {
		IDs []string `json:"ids"`
	}
	if !read(w, r, &body) {
		return
	}
	p := s.portal(w, r)
	if p == nil {
		return
	}
	if err := p.SetFavourites(r.Context(), body.IDs); err != nil {
		s.failWith(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func programmes(list []stalker.Programme) []stalker.Programme {
	if list == nil {
		return []stalker.Programme{}
	}
	return list
}

func (s *Server) epgNow(w http.ResponseWriter, r *http.Request) {
	ch := r.URL.Query().Get("ch")
	if ch == "" {
		fail(w, http.StatusBadRequest, "BAD_REQUEST", "which channel? (ch)")
		return
	}
	p := s.portal(w, r)
	if p == nil {
		return
	}
	list, err := p.ShortEPG(r.Context(), ch)
	if err != nil {
		s.failWith(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, programmes(list))
}

var datePattern = regexp.MustCompile(`^\d{4}-\d{2}-\d{2}$`)

func (s *Server) epgDay(w http.ResponseWriter, r *http.Request) {
	ch, date := r.URL.Query().Get("ch"), r.URL.Query().Get("date")
	if ch == "" || !datePattern.MatchString(date) {
		fail(w, http.StatusBadRequest, "BAD_REQUEST", "which channel (ch), and which day (date=2026-12-21)?")
		return
	}
	p := s.portal(w, r)
	if p == nil {
		return
	}
	list, err := p.Day(r.Context(), ch, date)
	if err != nil {
		s.failWith(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, programmes(list))
}

func (s *Server) epgGrid(w http.ResponseWriter, r *http.Request) {
	hours, err := strconv.Atoi(r.URL.Query().Get("hours"))
	if err != nil || hours < 1 || hours > 24 {
		fail(w, http.StatusBadRequest, "BAD_REQUEST", "how many hours, 1 to 24? (hours)")
		return
	}
	p := s.portal(w, r)
	if p == nil {
		return
	}
	guide, err := p.Guide(r.Context(), hours)
	if err != nil {
		s.failWith(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, guide)
}

// --- the library ---

func (s *Server) categories(w http.ResponseWriter, r *http.Request) {
	sec, ok := stalker.ParseSection(r.PathValue("section"))
	if !ok {
		fail(w, http.StatusNotFound, "NO_SUCH_SECTION", "no such section")
		return
	}
	p := s.portal(w, r)
	if p == nil {
		return
	}
	list, err := p.Categories(r.Context(), sec)
	if err != nil {
		s.failWith(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, narrowCategories(s.scope(r, string(sec)), list))
}

// item is a library item as the page gets it: itself, a poster this server
// will fetch, and what choosing it does, worked out here so the page need not
// know the rules.
type item struct {
	stalker.Item
	Poster string `json:"poster,omitempty"`
	// Plays says choosing it plays it.
	Plays bool `json:"plays"`
	// Opens is the list it opens into, if it opens.
	Opens *stalker.Query `json:"opens,omitempty"`
	// Numbered are an older portal's numbered episodes, each ready to play.
	Numbered []item `json:"numbered,omitempty"`
}

func (s *Server) item(it stalker.Item) item {
	out := item{Item: it, Poster: s.imageURL(it.Poster), Plays: it.Playable()}
	if q, ok := it.Children(); ok {
		out.Opens = &q
	}
	for _, e := range it.EpisodeItems() {
		out.Numbered = append(out.Numbered, s.item(e))
	}
	return out
}

func (s *Server) items(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Query stalker.Query `json:"query"`
		Page  int           `json:"page"`
	}
	if !read(w, r, &body) {
		return
	}
	if _, ok := stalker.ParseSection(string(body.Query.Section)); !ok {
		fail(w, http.StatusBadRequest, "NO_SUCH_SECTION", "no such section")
		return
	}
	if body.Page < 1 {
		body.Page = 1
	}
	p := s.portal(w, r)
	if p == nil {
		return
	}
	page, err := s.listed(r.Context(), r.PathValue("id"), p, s.scope(r, string(body.Query.Section)), body.Query, body.Page)
	if err != nil {
		s.failWith(w, r, err)
		return
	}
	items := make([]item, len(page.Items))
	for i, it := range page.Items {
		items[i] = s.item(it)
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"items": items, "total": page.Total, "totalKnown": page.TotalKnown, "pageSize": page.PageSize,
	})
}

// --- playing ---

var errStream = errors.New("api: the stream server did not answer")

// play asks the portal for a fresh link to what the page chose, and opens it
// as a stream: a channel by its id, a library item as the page was given it,
// or a programme the portal has kept, by its id.
func (s *Server) play(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Channel string        `json:"channel"`
		Item    *stalker.Item `json:"item"`
		Catchup string        `json:"catchup"`
		// Title and Under say what it is, for what was watched to be read
		// by: a programme's name and its channel, a series and its season.
		Title string `json:"title"`
		Under string `json:"under"`
		// HLS asks that a transport stream be handed out as HLS: the page
		// says so in a browser that cannot be fed one.
		HLS bool `json:"hls"`
	}
	if !read(w, r, &body) {
		return
	}
	id := r.PathValue("id")
	p := s.portal(w, r)
	if p == nil {
		return
	}
	ctx := r.Context()
	var link stalker.Stream
	var err error
	played := audit.Entry{Title: body.Title, Under: body.Under}
	switch {
	case body.Channel != "":
		var ch stalker.Channel
		if ch, err = s.channel(ctx, id, body.Channel); err == nil {
			link, err = p.StreamURL(ctx, ch)
		}
		played.Kind, played.Title, played.Under, played.Category = "channel", ch.Name, "", s.genreTitle(ctx, id, ch.GenreID)
	case body.Item != nil:
		if !body.Item.Playable() {
			fail(w, http.StatusBadRequest, "BAD_REQUEST", "that opens; it does not play")
			return
		}
		link, err = p.MediaStream(ctx, *body.Item)
		played.Kind, played.Title = playedKind(body.Item.Section), body.Item.Name
	case body.Catchup != "":
		link, err = p.CatchupStream(ctx, body.Catchup)
		if played.Kind = "catchup"; played.Title == "" {
			played.Title = "A programme from the archive"
		}
	default:
		fail(w, http.StatusBadRequest, "BAD_REQUEST", "play what? (channel, item or catchup)")
		return
	}
	if err != nil {
		s.failWith(w, r, err)
		return
	}
	ticket, err := s.Relay.Open(ctx, relay.Source{URL: link.URL, Headers: link.Headers, CutToHLS: body.HLS})
	if err != nil {
		var refused *relay.UpstreamError
		if !errors.As(err, &refused) && ctx.Err() == nil {
			s.log("stream did not open: " + stalker.RedactText(err.Error()))
			err = errStream
		}
		s.failWith(w, r, err)
		return
	}
	s.Hub.Touch(id)
	s.report(id, played)
	writeJSON(w, http.StatusOK, ticket)
}

var errNoChannel = &stalker.Error{Kind: stalker.NoStream, Detail: "no such channel"}

// channel finds a channel of a profile by id: in the list held, or in a fresh
// one if it is not there.
func (s *Server) channel(ctx context.Context, profile, id string) (stalker.Channel, error) {
	for _, refresh := range []bool{false, true} {
		live, err := s.Hub.Live(ctx, profile, refresh)
		if err != nil {
			return stalker.Channel{}, err
		}
		for _, c := range live.Channels {
			if c.ID == id {
				return c, nil
			}
		}
	}
	return stalker.Channel{}, errNoChannel
}

func (s *Server) closeStream(w http.ResponseWriter, r *http.Request) {
	s.Relay.Close(r.PathValue("id"))
	w.WriteHeader(http.StatusNoContent)
}

// --- pictures ---

// imageURL is where the page gets a portal's picture from: this server, which
// fetches it. The page is not sent to the portal for it: a page served over
// https may not load one over http, and the page's own rules (its
// Content-Security-Policy) let it load pictures from here and nowhere else.
func (s *Server) imageURL(address string) string {
	if address == "" {
		return ""
	}
	return "/api/image/" + s.signer.Token("image", address)
}

// maxImage bounds a picture. A poster is a few hundred kilobytes.
const maxImage = 8 << 20

func (s *Server) image(w http.ResponseWriter, r *http.Request) {
	address, ok := s.signer.Open("image", r.PathValue("token"))
	if !ok {
		fail(w, http.StatusForbidden, "NOT_SIGNED", "not a picture this server offered")
		return
	}
	req, err := http.NewRequestWithContext(r.Context(), http.MethodGet, address, nil)
	if err != nil {
		fail(w, http.StatusBadGateway, "IMAGE_UNREACHABLE", "the picture could not be fetched")
		return
	}
	req.Header.Set("User-Agent", stalker.UserAgent)
	res, err := s.Images.Do(req)
	if err != nil {
		fail(w, http.StatusBadGateway, "IMAGE_UNREACHABLE", "the picture could not be fetched")
		return
	}
	defer res.Body.Close()
	contentType := res.Header.Get("Content-Type")
	// Only pictures: this is not a way to read whatever the portal's host serves.
	if res.StatusCode != http.StatusOK || !strings.HasPrefix(strings.ToLower(contentType), "image/") || strings.Contains(strings.ToLower(contentType), "svg") {
		fail(w, http.StatusBadGateway, "IMAGE_UNREACHABLE", "the portal sent no picture")
		return
	}
	w.Header().Set("Content-Type", contentType)
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("Content-Security-Policy", "default-src 'none'; sandbox")
	// The address is in the token, so the same picture has the same URL until
	// the server restarts: worth keeping.
	w.Header().Set("Cache-Control", "private, max-age=86400")
	io.Copy(w, io.LimitReader(res.Body, maxImage))
}
