package hub

import (
	"context"
	"errors"
	"net/http/httptest"
	"path/filepath"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/chinmay28/cobalt/server/internal/fakeportal"
	"github.com/chinmay28/cobalt/server/internal/profiles"
	"github.com/chinmay28/cobalt/server/internal/stalker"
)

type rig struct {
	hub    *Hub
	store  *profiles.Store
	portal *fakeportal.Portal
	url    string
	clock  *atomic.Int64
}

func newRig(t *testing.T) *rig {
	t.Helper()
	portal := fakeportal.New()
	srv := httptest.NewServer(portal)
	t.Cleanup(srv.Close)
	store, err := profiles.Open(filepath.Join(t.TempDir(), "profiles.json"))
	if err != nil {
		t.Fatal(err)
	}
	clock := &atomic.Int64{}
	clock.Store(1_000_000)
	h := &Hub{
		Store: store, HTTP: stalker.NewTransport(nil), Timezone: "Europe/London",
		Now: func() time.Time { return time.Unix(clock.Load(), 0) },
	}
	t.Cleanup(func() {
		for _, p := range store.List() {
			h.Forget(p.ID)
		}
	})
	return &rig{hub: h, store: store, portal: portal, url: srv.URL + "/stalker_portal/c/", clock: clock}
}

func (r *rig) profile(t *testing.T, mac string) profiles.Profile {
	t.Helper()
	p, err := r.store.Create(profiles.Draft{Name: "Home", PortalURL: r.url, MAC: mac})
	if err != nil {
		t.Fatal(err)
	}
	return p
}

// asked counts the portal's calls of one action.
func (r *rig) asked(action string) int {
	n := 0
	for _, q := range r.portal.Asked() {
		if q.Get("action") == action {
			n++
		}
	}
	return n
}

func TestCallersAtOnceShareOneLogin(t *testing.T) {
	r := newRig(t)
	p := r.profile(t, "00:1A:79:00:00:01")
	var wg sync.WaitGroup
	portals := make([]*stalker.Portal, 12)
	for i := range portals {
		wg.Add(1)
		go func() {
			defer wg.Done()
			portal, err := r.hub.Portal(context.Background(), p.ID)
			if err != nil {
				t.Error(err)
			}
			portals[i] = portal
		}()
	}
	wg.Wait()
	for _, portal := range portals {
		if portal != portals[0] {
			t.Fatal("callers were given different sessions for one profile")
		}
	}
	if n := r.asked("get_profile"); n != 1 {
		t.Errorf("the portal was logged in to %d times, want once", n)
	}
}

func TestTheEndpointFoundIsRemembered(t *testing.T) {
	r := newRig(t)
	p := r.profile(t, "00:1A:79:00:00:01")
	if _, err := r.hub.Portal(context.Background(), p.ID); err != nil {
		t.Fatal(err)
	}
	kept, _ := r.store.Get(p.ID)
	if want := r.url[:len(r.url)-len("c/")] + "server/load.php"; kept.Endpoint != want {
		t.Errorf("endpoint kept %q, want %q", kept.Endpoint, want)
	}
	// Writing the endpoint back is not an edit: the session stands.
	if _, err := r.hub.Portal(context.Background(), p.ID); err != nil {
		t.Fatal(err)
	}
	if n := r.asked("get_profile"); n != 1 {
		t.Errorf("logged in %d times, want once", n)
	}
}

func TestAFailedLoginIsTriedAgain(t *testing.T) {
	r := newRig(t)
	p := r.profile(t, fakeportal.BlockedMAC)
	for range 2 {
		_, err := r.hub.Portal(context.Background(), p.ID)
		if !stalker.IsKind(err, stalker.MacNotRegistered) {
			t.Fatalf("err = %v, want the portal's refusal of the MAC", err)
		}
	}
	if n := r.asked("get_profile"); n != 2 {
		t.Errorf("the portal was asked %d times, want each time", n)
	}
	if r.hub.Sweep() != 0 {
		t.Error("a session that never opened is still held")
	}
}

func TestAProfileThatIsNotKept(t *testing.T) {
	r := newRig(t)
	if _, err := r.hub.Portal(context.Background(), "nobody"); !errors.Is(err, profiles.ErrNotFound) {
		t.Errorf("err = %v, want not found", err)
	}
}

func TestAnUnusedSessionIsLetGo(t *testing.T) {
	r := newRig(t)
	p := r.profile(t, "00:1A:79:00:00:01")
	if _, err := r.hub.Portal(context.Background(), p.ID); err != nil {
		t.Fatal(err)
	}
	r.clock.Add(4 * 60)
	if r.hub.Sweep() != 1 {
		t.Fatal("a session used four minutes ago was let go")
	}
	r.hub.Touch(p.ID) // a page that is playing says so
	r.clock.Add(4 * 60)
	if r.hub.Sweep() != 1 {
		t.Fatal("a session touched four minutes ago was let go")
	}
	r.clock.Add(6 * 60)
	if r.hub.Sweep() != 0 {
		t.Fatal("a session unused for six minutes is still held")
	}
	// Asked for again, it logs in again.
	if _, err := r.hub.Portal(context.Background(), p.ID); err != nil {
		t.Fatal(err)
	}
	if n := r.asked("get_profile"); n != 2 {
		t.Errorf("logged in %d times, want twice", n)
	}
}

func TestAnEditedProfileGetsANewSession(t *testing.T) {
	r := newRig(t)
	p := r.profile(t, "00:1A:79:00:00:01")
	first, err := r.hub.Portal(context.Background(), p.ID)
	if err != nil {
		t.Fatal(err)
	}
	// A new name is the same box.
	r.store.Update(p.ID, profiles.Draft{Name: "Living room", PortalURL: r.url, MAC: "00:1A:79:00:00:01"})
	same, _ := r.hub.Portal(context.Background(), p.ID)
	if same != first {
		t.Error("renaming a profile threw its session away")
	}
	// A new MAC is another.
	r.store.Update(p.ID, profiles.Draft{Name: "Living room", PortalURL: r.url, MAC: "00:1A:79:00:00:02"})
	second, err := r.hub.Portal(context.Background(), p.ID)
	if err != nil {
		t.Fatal(err)
	}
	if second == first {
		t.Error("a profile with a new MAC kept the old box's session")
	}
}

func TestChannelsAreAskedForOnceUntilStale(t *testing.T) {
	r := newRig(t)
	p := r.profile(t, "00:1A:79:00:00:01")
	ctx := context.Background()
	live, err := r.hub.Live(ctx, p.ID, false)
	if err != nil {
		t.Fatal(err)
	}
	if len(live.Channels) != 10 || len(live.Genres) != 6 || live.Channels[0].Number != 101 {
		t.Fatalf("%d channels in %d genres, first %+v", len(live.Channels), len(live.Genres), live.Channels[0])
	}
	r.hub.Live(ctx, p.ID, false)
	if n := r.asked("get_all_channels"); n != 1 {
		t.Errorf("channels asked for %d times, want once", n)
	}
	r.hub.Live(ctx, p.ID, true)
	if n := r.asked("get_all_channels"); n != 2 {
		t.Errorf("a refresh: channels asked for %d times, want twice", n)
	}
	r.hub.Touch(p.ID)
	r.clock.Add(13 * 3600)
	r.hub.Live(ctx, p.ID, false)
	if n := r.asked("get_all_channels"); n != 3 {
		t.Errorf("after thirteen hours: channels asked for %d times, want three", n)
	}
}
