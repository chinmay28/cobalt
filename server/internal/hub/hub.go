// Package hub keeps one login per profile, for every page that is open to
// share.
//
// A portal gives a MAC one token: two logins as one box throw each other out.
// So however many browsers are looking at a profile, the server logs in once,
// and they all go through that session.
package hub

import (
	"context"
	"sync"
	"time"

	"github.com/chinmay28/cobalt/server/internal/profiles"
	"github.com/chinmay28/cobalt/server/internal/stalker"
)

// Hub lends out the session of each profile.
//
// The contract:
//
//   - Portal logs in the first time a profile is asked for, and after that
//     hands out the same session. Callers asking at once share one login.
//   - A failed login is not remembered: the next call tries again.
//   - The endpoint a login finds is written back to the profile.
//   - While a session is held, the portal is told every so often that the box
//     is on (the watchdog). A session nobody has used for Idle is let go, and
//     the watchdog with it: a box that is off does not say it is on.
//   - A profile that has changed since its session was opened gets a new one.
//   - It is safe for use by many goroutines at once.
type Hub struct {
	Store *profiles.Store
	// HTTP is the network the portals are reached through.
	HTTP stalker.Doer
	// Timezone is the IANA zone the boxes say they are in.
	Timezone string
	// Idle is how long an unused session is kept; five minutes when zero.
	Idle time.Duration
	// ChannelsFor is how long a profile's channel list is good for; twelve
	// hours when zero.
	ChannelsFor time.Duration
	// Log takes what there is to say, already redacted; nothing when nil.
	Log func(string)
	// Now is the clock; time.Now when nil.
	Now func() time.Time

	mu       sync.Mutex
	sessions map[string]*session
}

type session struct {
	// open is held while logging in, so callers asking at once share one login.
	open     sync.Mutex
	profile  profiles.Profile
	portal   *stalker.Portal
	stop     context.CancelFunc
	lastUsed time.Time

	live   *Live
	liveAt time.Time
}

// Live is a profile's channels and the categories they are in.
type Live struct {
	Genres   []stalker.Genre
	Channels []stalker.Channel
}

const (
	defaultIdle        = 5 * time.Minute
	defaultChannelsFor = 12 * time.Hour
)

func (h *Hub) now() time.Time {
	if h.Now != nil {
		return h.Now()
	}
	return time.Now()
}

func (h *Hub) log(s string) {
	if h.Log != nil {
		h.Log(s)
	}
}

// Portal is the open session of the profile id. It fails with
// profiles.ErrNotFound for a profile that is not kept, and with the portal's
// *stalker.Error when the login does.
func (h *Hub) Portal(ctx context.Context, id string) (*stalker.Portal, error) {
	s, err := h.session(ctx, id)
	if err != nil {
		return nil, err
	}
	return s.portal, nil
}

func (h *Hub) session(ctx context.Context, id string) (*session, error) {
	profile, err := h.Store.Get(id)
	if err != nil {
		h.Forget(id)
		return nil, err
	}
	h.mu.Lock()
	if h.sessions == nil {
		h.sessions = map[string]*session{}
	}
	s := h.sessions[id]
	if s != nil && !sameBox(s.profile, profile) {
		// The profile was edited: its session is another box's.
		h.release(id, s)
		s = nil
	}
	if s == nil {
		s = &session{profile: profile}
		h.sessions[id] = s
	}
	s.lastUsed = h.now()
	h.mu.Unlock()

	s.open.Lock()
	defer s.open.Unlock()
	if s.portal != nil {
		return s, nil
	}
	cfg, err := profile.Config(h.Timezone)
	if err != nil {
		h.drop(id, s)
		return nil, err
	}
	portal := stalker.New(cfg, h.HTTP, stalker.WithLog(func(m string) { h.log(profile.Name + ": " + m) }))
	account, err := portal.Open(ctx)
	if err != nil {
		h.drop(id, s)
		return nil, err
	}
	if err := h.Store.SetEndpoint(id, account.Endpoint); err != nil {
		h.log(profile.Name + ": the endpoint could not be remembered: " + err.Error())
	}
	keep, stop := context.WithCancel(context.Background())
	go portal.KeepAlive(keep)
	h.mu.Lock()
	s.portal, s.stop = portal, stop
	// Forgotten while it was logging in: nobody will let it go later.
	orphan := h.sessions[id] != s
	h.mu.Unlock()
	if orphan {
		stop()
	}
	return s, nil
}

// sameBox reports whether two versions of a profile log in alike. The endpoint
// is left out: the hub itself fills it in.
func sameBox(a, b profiles.Profile) bool {
	a.Endpoint, b.Endpoint = "", ""
	a.Name, b.Name = "", ""
	return a == b
}

// drop takes a session that never opened out of the hub, if it is still the
// one held.
func (h *Hub) drop(id string, s *session) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.sessions[id] == s {
		delete(h.sessions, id)
	}
}

// release lets a session go. Call with mu held.
func (h *Hub) release(id string, s *session) {
	delete(h.sessions, id)
	if s.stop != nil {
		s.stop()
	}
}

// Live is the profile's channels, ordered by number, and their categories:
// asked of the portal the first time, when refresh is set, and once what is
// held is older than ChannelsFor.
func (h *Hub) Live(ctx context.Context, id string, refresh bool) (*Live, error) {
	s, err := h.session(ctx, id)
	if err != nil {
		return nil, err
	}
	keep := h.ChannelsFor
	if keep <= 0 {
		keep = defaultChannelsFor
	}
	h.mu.Lock()
	live, at := s.live, s.liveAt
	h.mu.Unlock()
	if live != nil && !refresh && h.now().Sub(at) < keep {
		return live, nil
	}
	genres, err := s.portal.Genres(ctx)
	if err != nil {
		return nil, err
	}
	channels, err := s.portal.Channels(ctx)
	if err != nil {
		return nil, err
	}
	live = &Live{Genres: genres, Channels: channels}
	h.mu.Lock()
	s.live, s.liveAt = live, h.now()
	h.mu.Unlock()
	return live, nil
}

// Touch says the profile is in use, without asking it anything: a page that
// is playing asks the server for nothing for hours.
func (h *Hub) Touch(id string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if s := h.sessions[id]; s != nil {
		s.lastUsed = h.now()
	}
}

// Forget lets a profile's session go, if it has one.
func (h *Hub) Forget(id string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if s := h.sessions[id]; s != nil {
		h.release(id, s)
	}
}

// ForgetAll lets every session go: the next to ask for one logs in afresh.
func (h *Hub) ForgetAll() {
	h.mu.Lock()
	defer h.mu.Unlock()
	for id, s := range h.sessions {
		h.release(id, s)
	}
}

// Sweep lets go of every session nobody has used for Idle, and reports how
// many are still held.
func (h *Hub) Sweep() int {
	idle := h.Idle
	if idle <= 0 {
		idle = defaultIdle
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	now := h.now()
	for id, s := range h.sessions {
		if now.Sub(s.lastUsed) > idle {
			h.release(id, s)
		}
	}
	return len(h.sessions)
}

// Run sweeps every half minute until ctx is done, then lets every session go.
func (h *Hub) Run(ctx context.Context) {
	tick := time.NewTicker(30 * time.Second)
	defer tick.Stop()
	for {
		select {
		case <-tick.C:
			h.Sweep()
		case <-ctx.Done():
			h.ForgetAll()
			return
		}
	}
}
