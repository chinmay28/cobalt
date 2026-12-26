package api

import (
	"fmt"
	"net/http"
	"path/filepath"
	"sync"
	"testing"
	"time"

	"github.com/chinmay28/cobalt/server/internal/audit"
	"github.com/chinmay28/cobalt/server/internal/control"
	"github.com/chinmay28/cobalt/server/internal/stalker"
)

// asVPS is a server that others go by, and who it knows.
func asVPS(t *testing.T) (*rig, *control.Store) {
	clients, err := control.Open(filepath.Join(t.TempDir(), "control.json"))
	if err != nil {
		t.Fatal(err)
	}
	return newRig(t, func(s *Server) {
		s.Control, s.Audit = clients, &audit.Log{Dir: t.TempDir()}
	}), clients
}

// join makes a client, and gives what it says who it is with.
func (r *rig) join(name string) (id, header string) {
	r.t.Helper()
	var made struct{ ID, Token string }
	if res := r.do("POST", "/api/control/clients", map[string]string{"name": name}, &made); res.StatusCode != http.StatusCreated || made.Token == "" {
		r.t.Fatalf("joining: %d", res.StatusCode)
	}
	return made.ID, made.ID + " " + made.Token
}

func TestClientsOfAVPS(t *testing.T) {
	r, known := asVPS(t)
	a, asA := r.join("Living room")
	b, asB := r.join("Kids' tablet")

	r.wantFailure(r.do("GET", "/api/control/standing", nil, nil), http.StatusUnauthorized, "NO_SUCH_CLIENT")
	r.wantFailure(r.do("GET", "/api/control/standing", nil, nil, ClientHeader, a+" wrong"), http.StatusUnauthorized, "NO_SUCH_CLIENT")

	var at control.Standing
	r.do("GET", "/api/control/standing", nil, &at, ClientHeader, asA)
	if at.Client.Name != "Living room" || at.Primary != nil || !at.CanClaim || at.IsPrimary || !at.InCharge || !at.Direct {
		t.Fatalf("before anyone is the primary: %+v", at)
	}
	// Nobody is the primary: every client has the primary's rights.
	for _, as := range []string{asA, asB} {
		for _, path := range []string{"policies", "audit", "clients"} {
			if res := r.do("GET", "/api/control/"+path, nil, nil, ClientHeader, as); res.StatusCode != http.StatusOK {
				t.Errorf("%s, while nobody is the primary: %d", path, res.StatusCode)
			}
		}
	}

	r.do("POST", "/api/control/primary", nil, &at, ClientHeader, asA)
	if !at.IsPrimary || !at.InCharge || !at.Direct || at.Primary == nil || at.Primary.ID != a {
		t.Fatalf("after claiming: %+v", at)
	}
	// It holds the part by watching: until it has, B is told the part is there to take.
	var forB control.Standing
	r.do("GET", "/api/control/standing", nil, &forB, ClientHeader, asB)
	if !forB.CanClaim || forB.Primary == nil || !forB.Primary.HeldUntil.IsZero() {
		t.Errorf("A has watched nothing: B's standing is %+v", forB)
	}
	if err := known.Accessed(a, time.Now()); err != nil {
		t.Fatal(err)
	}
	r.wantFailure(r.do("POST", "/api/control/primary", nil, nil, ClientHeader, asB), http.StatusConflict, "PRIMARY_HELD")
	r.wantFailure(r.do("GET", "/api/control/clients", nil, nil, ClientHeader, asB), http.StatusForbidden, "NOT_PRIMARY")

	r.wantFailure(r.do("POST", "/api/control/policies", control.Policy{}, nil, ClientHeader, asA), http.StatusUnprocessableEntity, "INVALID_POLICY")
	var kids control.Policy
	r.do("POST", "/api/control/policies", control.Policy{ID: "mine", Name: "Kids", Rules: []control.Rule{
		{Portal: "tv.example", Section: "live", Categories: []control.Category{{ID: "4", Title: "Kids"}}},
	}}, &kids, ClientHeader, asA)
	if kids.ID == "" || kids.ID == "mine" || len(kids.Rules) != 1 {
		t.Fatalf("the policy as kept: %+v", kids)
	}
	kids.Name = "Children"
	r.do("PUT", "/api/control/policies/"+kids.ID, kids, &kids, ClientHeader, asA)
	var policies []control.Policy
	r.do("GET", "/api/control/policies", nil, &policies, ClientHeader, asA)
	if len(policies) != 1 || policies[0].Name != "Children" {
		t.Errorf("policies: %+v", policies)
	}

	r.wantFailure(r.do("PUT", "/api/control/clients/"+b, map[string]any{"policy": kids.ID}, nil, ClientHeader, asB), http.StatusForbidden, "NOT_PRIMARY")
	if res := r.do("PUT", "/api/control/clients/"+b, map[string]any{"policy": kids.ID}, nil, ClientHeader, asA); res.StatusCode != http.StatusNoContent {
		t.Fatalf("giving B a policy: %d", res.StatusCode)
	}
	r.do("GET", "/api/control/standing", nil, &at, ClientHeader, asB)
	if at.Policy == nil || at.Policy.Name != "Children" || at.Direct || at.IsPrimary || at.InCharge {
		t.Fatalf("B's standing: %+v", at)
	}
	// Letting B go straight leaves its policy as it was.
	r.do("PUT", "/api/control/clients/"+b, map[string]any{"direct": true}, nil, ClientHeader, asA)
	r.do("GET", "/api/control/standing", nil, &at, ClientHeader, asB)
	if at.Policy == nil || !at.Direct {
		t.Errorf("B, let go straight: %+v", at)
	}
	var clients []control.ClientView
	r.do("GET", "/api/control/clients", nil, &clients, ClientHeader, asA)
	if len(clients) != 2 {
		t.Errorf("clients: %+v", clients)
	}

	// What was played, told by each, read by the primary a page at a time.
	for i := 1; i <= 7; i++ {
		res := r.do("POST", "/api/control/audit", map[string]any{"entries": []audit.Entry{{Kind: "film", Title: fmt.Sprintf("Film %d", i), Portal: "Ours"}}}, nil, ClientHeader, asB)
		if res.StatusCode != http.StatusNoContent {
			t.Fatalf("telling of a film: %d", res.StatusCode)
		}
	}
	r.do("POST", "/api/control/audit", map[string]any{"entries": []audit.Entry{{Kind: "channel", Title: "News"}}}, nil, ClientHeader, asA)
	r.wantFailure(r.do("GET", "/api/control/audit", nil, nil, ClientHeader, asB), http.StatusForbidden, "NOT_PRIMARY")
	var got struct {
		Entries []audit.Entry
		Next    int64
	}
	r.do("GET", "/api/control/audit?limit=5", nil, &got, ClientHeader, asA)
	if len(got.Entries) != 5 || got.Entries[0].Title != "News" || got.Entries[0].ClientName != "Living room" || got.Entries[1].ClientName != "Kids' tablet" || got.Next == 0 {
		t.Fatalf("the first page: %+v next %d", got.Entries, got.Next)
	}
	r.do("GET", fmt.Sprintf("/api/control/audit?limit=5&before=%d", got.Next), nil, &got, ClientHeader, asA)
	if len(got.Entries) != 3 || got.Entries[2].Title != "Film 1" || got.Next != 0 {
		t.Errorf("the second page: %+v next %d", got.Entries, got.Next)
	}
	r.do("GET", "/api/control/audit?client="+a, nil, &got, ClientHeader, asA)
	if len(got.Entries) != 1 {
		t.Errorf("the primary's own: %+v", got.Entries)
	}
	// Having played something, B is seen to have.
	r.do("GET", "/api/control/clients", nil, &clients, ClientHeader, asA)
	for _, c := range clients {
		if c.Accessed.IsZero() {
			t.Errorf("%s played something and is not seen to have", c.Name)
		}
	}

	if res := r.do("DELETE", "/api/control/policies/"+kids.ID, nil, nil, ClientHeader, asA); res.StatusCode != http.StatusNoContent {
		t.Fatalf("deleting the policy: %d", res.StatusCode)
	}
	if res := r.do("DELETE", "/api/control/clients/"+b, nil, nil, ClientHeader, asA); res.StatusCode != http.StatusNoContent {
		t.Fatalf("removing B: %d", res.StatusCode)
	}
	r.wantFailure(r.do("GET", "/api/control/standing", nil, nil, ClientHeader, asB), http.StatusUnauthorized, "NO_SUCH_CLIENT")
	r.do("DELETE", "/api/control/primary", nil, &at, ClientHeader, asA)
	if at.IsPrimary || at.Primary != nil || !at.InCharge || !at.Direct {
		t.Errorf("after giving the part up: %+v", at)
	}
}

func TestAServerThatIsNobodysVPSHasNoClients(t *testing.T) {
	r := newRig(t)
	r.wantFailure(r.do("POST", "/api/control/clients", map[string]string{"name": "x"}, nil), http.StatusNotFound, "NOT_FOUND")
}

// underPolicy is a server under a policy, which notes what it is told was played.
type underPolicy struct {
	mu      sync.Mutex
	policy  *control.Policy
	primary bool
	played  []audit.Entry
}

func (u *underPolicy) Policy() *control.Policy { return u.policy }
func (u *underPolicy) InCharge() bool          { return u.primary }
func (u *underPolicy) Report(e audit.Entry) {
	u.mu.Lock()
	defer u.mu.Unlock()
	u.played = append(u.played, e)
}

func TestAPolicyNarrowsWhatIsListedAndFound(t *testing.T) {
	under := &underPolicy{}
	r := newRig(t, func(s *Server) { s.Ruled = under })
	id := r.profile("00:1A:79:00:00:01")
	base := "/api/profiles/" + id
	key := control.PortalKey(r.demo)
	under.policy = &control.Policy{Name: "Kids", Rules: []control.Rule{
		{Portal: key, Section: control.SectionLive, Categories: []control.Category{{ID: "4"}, {ID: "5"}}},
		{Portal: key, Section: "vod", Categories: []control.Category{{ID: "8"}}},
		{Portal: "another.example", Section: "series", Categories: []control.Category{}},
	}}

	var live struct {
		Genres   []stalker.Genre
		Channels []stalker.Channel
	}
	r.do("GET", base+"/live", nil, &live)
	if len(live.Genres) != 3 || live.Genres[0].ID != "*" || live.Genres[1].Title != "Kids" || live.Genres[2].Title != "Music" {
		t.Errorf("genres: %+v", live.Genres)
	}
	if len(live.Channels) != 2 || live.Channels[0].Name != "Cartoon Coast" || live.Channels[1].Name != "Dune FM Live" {
		t.Errorf("channels: %+v", live.Channels)
	}

	var categories []stalker.Category
	r.do("GET", base+"/library/vod/categories", nil, &categories)
	if len(categories) != 2 || categories[0].ID != "*" || categories[1].Title != "Comedy" {
		t.Errorf("the video club's categories: %+v", categories)
	}
	// A section the policy has no rule for, here, is as the portal has it.
	r.do("GET", base+"/library/series/categories", nil, &categories)
	if len(categories) < 2 || categories[0].ID != "*" {
		t.Errorf("the series' categories: %+v", categories)
	}

	list := func(q stalker.Query, n int) page {
		t.Helper()
		var got page
		r.do("POST", base+"/library/items", map[string]any{"query": q, "page": n}, &got)
		return got
	}
	if got := list(stalker.Query{Section: stalker.VOD, CategoryID: "8"}, 1); len(got.Items) == 0 {
		t.Error("the category the policy names lists nothing")
	}
	if got := list(stalker.Query{Section: stalker.VOD, CategoryID: "7"}, 1); len(got.Items) != 0 || !got.TotalKnown || got.Total != 0 {
		t.Errorf("a category the policy does not name lists %d items", len(got.Items))
	}
	// All is what the policy names, and no more.
	comedy := list(stalker.Query{Section: stalker.VOD, CategoryID: "8"}, 1)
	for _, q := range []stalker.Query{{Section: stalker.VOD}, {Section: stalker.VOD, CategoryID: "*"}} {
		if got := list(q, 1); len(got.Items) != len(comedy.Items) || got.Total != comedy.Total || got.Items[0].Parent.CategoryID != "8" {
			t.Errorf("%+v lists %d items of %d, from %q", q, len(got.Items), got.Total, got.Items[0].Parent.CategoryID)
		}
	}
	// A search of the whole section looks through what the policy names: "n"
	// is in every film's name, and two of the films are comedies.
	found := list(stalker.Query{Section: stalker.VOD, Search: "n"}, 1)
	if len(found.Items) != 2 || found.Items[0].Name != "A Lantern at Sea" || found.Items[1].Name != "Northbound" || found.Total != 2 || !found.TotalKnown {
		t.Errorf("found: %+v", found.Items)
	}
	if more := list(stalker.Query{Section: stalker.VOD, Search: "n"}, 2); len(more.Items) != 0 {
		t.Errorf("a second page of what was found: %+v", more.Items)
	}
	if got := list(stalker.Query{Section: stalker.VOD, CategoryID: "7", Search: "salt"}, 1); len(got.Items) != 0 {
		t.Errorf("a search of a category the policy does not name found %+v", got.Items)
	}
	// What a title holds is the portal's to list, whatever category it is in.
	if got := list(stalker.Query{Section: stalker.Series, MovieID: "90"}, 1); len(got.Items) != 2 {
		t.Errorf("a series' seasons: %+v", got.Items)
	}

	// The primary, writing a policy, sees everything when it asks to.
	r.do("GET", base+"/library/vod/categories?all=1", nil, &categories)
	if len(categories) != 2 {
		t.Error("a client that is not the primary saw past its policy")
	}
	under.primary = true
	r.do("GET", base+"/library/vod/categories?all=1", nil, &categories)
	r.do("GET", base+"/live?all=1", nil, &live)
	if len(categories) != 3 || len(live.Channels) != 10 {
		t.Errorf("the primary, asking for all: %d categories, %d channels", len(categories), len(live.Channels))
	}

	// Playing is not the policy's business, and is told of.
	r.play(id, map[string]any{"channel": "101"})
	r.play(id, map[string]any{"item": list(stalker.Query{Section: stalker.VOD, CategoryID: "8"}, 1).Items[0].Item, "under": "Comedy"})
	under.mu.Lock()
	defer under.mu.Unlock()
	if len(under.played) != 2 {
		t.Fatalf("told of %d things played", len(under.played))
	}
	ch, film := under.played[0], under.played[1]
	if ch.Kind != "channel" || ch.Title != "Harbour News 24" || ch.Category != "News" || ch.Portal != "Home" || ch.PortalKey != key {
		t.Errorf("the channel: %+v", ch)
	}
	if film.Kind != "film" || film.Title == "" || film.Under != "Comedy" {
		t.Errorf("the film: %+v", film)
	}
}
