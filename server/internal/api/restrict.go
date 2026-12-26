package api

import (
	"context"
	"net/http"
	"sync"
	"time"

	"github.com/chinmay28/cobalt/server/internal/audit"
	"github.com/chinmay28/cobalt/server/internal/control"
	"github.com/chinmay28/cobalt/server/internal/stalker"
)

// What the policy this server is under, as a client of a VPS, does to what
// it lists and finds, and what it tells the VPS of what was played. Playing
// itself is never refused: a policy is about lists and searches.

// Ruled is this server as one client of a VPS: the policy it is under, as
// last heard, and where what is played is told. *vps.Proxy is one.
type Ruled interface {
	// Policy is nil for none.
	Policy() *control.Policy
	// IsPrimary says this client writes the policies, and so may see past
	// its own.
	// InCharge reports whether this client has the primary's rights.
	InCharge() bool
	Report(audit.Entry)
}

// scope is what the policy leaves of section for the request's profile. The
// primary, writing a policy, asks for everything with ?all=1.
func (s *Server) scope(r *http.Request, section string) control.Scope {
	if s.Ruled == nil {
		return control.Scope{}
	}
	if r.URL.Query().Get("all") != "" && s.Ruled.InCharge() {
		return control.Scope{}
	}
	policy := s.Ruled.Policy()
	if policy == nil {
		return control.Scope{}
	}
	profile, err := s.Store.Get(r.PathValue("id"))
	if err != nil {
		return control.Scope{}
	}
	return policy.Scope(control.PortalKey(profile.PortalURL), section)
}

// narrowCategories is list as scope leaves it: the categories it names, and
// the one that holds everything, which then holds what they hold.
func narrowCategories(scope control.Scope, list []stalker.Category) []stalker.Category {
	out := []stalker.Category{}
	for _, c := range list {
		if c.ID == stalker.All || scope.Has(c.ID) {
			out = append(out, c)
		}
	}
	return out
}

// listed is one page of q as scope leaves it.
//
// What a title holds (seasons, episodes, files, tracks) is as the portal has
// it: only a category's own list and a search are narrowed. A category the
// scope does not name lists nothing. The whole section is the categories it
// does name, one after another (see narrowed).
func (s *Server) listed(ctx context.Context, profile string, p *stalker.Portal, scope control.Scope, q stalker.Query, page int) (stalker.Page, error) {
	inside := q.MovieID != "" || q.SeasonID != "" || q.EpisodeID != "" || q.AlbumID != ""
	category := q.CategoryID
	if category == "" {
		category = stalker.All
	}
	if !scope.Narrowed || inside || (category != stalker.All && scope.Has(category)) {
		return p.Items(ctx, q, page)
	}
	if category != stalker.All {
		return stalker.Page{Items: []stalker.Item{}, TotalKnown: true}, nil
	}
	fetch := func(category string, page int) (stalker.Page, error) {
		within := q
		within.CategoryID = category
		return p.Items(ctx, within, page)
	}
	if q.Search != "" {
		return found(ctx, scope.IDs(), fetch, page)
	}
	return s.lengths.page(profile+"\x00"+string(q.Section), scope.IDs(), fetch, page)
}

// playedKind is what a library item of section is called in what was watched.
func playedKind(section stalker.Section) string {
	switch string(section) {
	case "vod":
		return "film"
	case "series":
		return "episode"
	}
	return string(section)
}

// genreTitle is the name of a genre of the profile's channels; empty when it
// is not to be had without asking the portal.
func (s *Server) genreTitle(ctx context.Context, profile, genre string) string {
	if genre == "" {
		return ""
	}
	live, err := s.Hub.Live(ctx, profile, false)
	if err != nil {
		return ""
	}
	for _, g := range live.Genres {
		if g.ID == genre {
			return g.Title
		}
	}
	return ""
}

// replayFor is how long the same thing played again is the same watching:
// a stream that stalls is opened afresh, and is not watched twice for it.
const replayFor = 5 * time.Minute

// replays remembers what each profile played last, and when.
type replays struct {
	mu   sync.Mutex
	last map[string]replay
}

type replay struct {
	what string
	at   time.Time
}

// again reports whether what is what profile played last, within replayFor
// of now; and notes it as played at now either way.
func (r *replays) again(profile, what string, now time.Time) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	was, ok := r.last[profile]
	if r.last == nil {
		r.last = map[string]replay{}
	}
	r.last[profile] = replay{what, now}
	return ok && was.what == what && now.Sub(was.at) < replayFor
}

// report tells the VPS, if this server goes by one, what was played.
func (s *Server) report(profile string, e audit.Entry) {
	if s.Ruled == nil || e.Title == "" || e.Kind == "" {
		return
	}
	if s.replayed.again(profile, e.Kind+"\x00"+e.Title+"\x00"+e.Under, time.Now()) {
		return
	}
	if p, err := s.Store.Get(profile); err == nil {
		e.Portal, e.PortalKey = p.Name, control.PortalKey(p.PortalURL)
	}
	s.Ruled.Report(e)
}
