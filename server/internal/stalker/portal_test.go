package stalker

import (
	"context"
	"errors"
	"fmt"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func TestOpenLogsInWithHandshakeThenProfile(t *testing.T) {
	fake := newFakePortal(t, nil)
	p := New(testConfig, fake)
	account, err := p.Open(ctx)
	noError(t, err)

	equal(t, fake.actions(), []string{"handshake", "get_profile"})
	equal(t, account.Endpoint, testEndpoint)
	equal(t, account.WatchdogSeconds, 120)
	current, open := p.Account()
	isTrue(t, open, "open")
	equal(t, current, account)

	calls := fake.seen()
	profile := calls[1]
	equal(t, profile.Headers["Authorization"], "Bearer TOKEN-ONE")
	equal(t, profile.Headers["Referer"], "http://h/stalker_portal/c/")
	equal(t, profile.Query["sn"], "SN123")
	equal(t, profile.Query["stb_type"], "MAG250")
	equal(t, profile.Query["random"], "5f1c0e9a")
	_, sent := profile.Query["device_id"]
	isFalse(t, sent, "optional identity is sent only when set")
	_, authorized := calls[0].Headers["Authorization"]
	isFalse(t, authorized, "Authorization on the handshake")
}

// The Kotlin session publishes its state (Idle, Authenticating, Ready) as a
// flow. A Portal has no such flow: what is left of it is whether it is open,
// and the account it is open as.
func TestAccountIsKnownOnceOpen(t *testing.T) {
	p := New(testConfig, newFakePortal(t, nil))
	_, open := p.Account()
	isFalse(t, open, "open before Open")
	equal(t, p.Base(), "")

	account, err := p.Open(ctx)
	noError(t, err)
	current, open := p.Account()
	isTrue(t, open, "open after Open")
	equal(t, current, account)
	equal(t, p.Base(), "http://h/stalker_portal")
}

func TestABlockedMACIsMACNotRegistered(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "get_profile" {
			return withFixture("profile_blocked.json")
		}
		return nil
	})
	p := New(testConfig, fake)
	_, err := p.Open(ctx)
	wantKind(t, err, MacNotRegistered)
	_, open := p.Account()
	isFalse(t, open, "open after a failed login")
}

func TestNoNetworkIsANetworkError(t *testing.T) {
	p := New(testConfig, newFakePortal(t, func(seen) *fakeAnswer { return networkDown("down") }))
	_, err := p.Open(ctx)
	wantKind(t, err, Network)
}

func TestLiveTVBeforeOpenIsNotOpen(t *testing.T) {
	fake := newFakePortal(t, nil)
	_, err := New(testConfig, fake).Genres(ctx)
	isTrue(t, errors.Is(err, ErrNotOpen), fmt.Sprint(err))
	equal(t, len(fake.seen()), 0)
}

func TestChannelsComeSortedByNumber(t *testing.T) {
	p := openPortal(t, newFakePortal(t, nil))
	channels, err := p.Channels(ctx)
	noError(t, err)
	var numbers []int
	for _, c := range channels {
		numbers = append(numbers, c.Number)
	}
	equal(t, numbers, []int{1, 2, 3})
}

func TestChannelsFallBackToPagesWhenGetAllChannelsFails(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		switch c.action() {
		case "get_all_channels":
			return withStatus(404, "")
		case "get_ordered_list":
			if c.Query["p"] == "1" {
				return withFixture("ordered_list_p1.json")
			}
			return withFixture("ordered_list_p2.json")
		}
		return nil
	})
	p := openPortal(t, fake)
	channels, err := p.Channels(ctx)
	noError(t, err)
	var channelIDs []string
	for _, c := range channels {
		channelIDs = append(channelIDs, c.ID)
	}
	equal(t, channelIDs, []string{"1", "2", "3"})
	equal(t, param(fake.asked("get_ordered_list"), "p"), []string{"1", "2"})
	equal(t, fake.last().Query["genre"], "*")
}

func TestStreamURLStripsThePrefixAndIsNeverCached(t *testing.T) {
	fake := newFakePortal(t, nil)
	p := openPortal(t, fake)
	channels, err := p.Channels(ctx)
	noError(t, err)
	channel := channels[0]
	one, err := p.StreamURL(ctx, channel)
	noError(t, err)
	two, err := p.StreamURL(ctx, channel)
	noError(t, err)

	equal(t, one.URL, "http://stream.example.invalid/live/play/abc.ts?token=SECRET")
	equal(t, one, two)
	links := fake.asked("create_link")
	equal(t, len(links), 2)
	equal(t, links[0].Query["cmd"], channel.Cmd)
	equal(t, one.Headers["User-Agent"], UserAgent)
	_, authorized := one.Headers["Authorization"]
	isFalse(t, authorized, "Authorization on a stream")
}

func TestStreamLimitIsTooManyConnections(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "create_link" {
			return withFixture("create_link_limit.json")
		}
		return nil
	})
	p := openPortal(t, fake)
	channel := Channel{ID: "1", Number: 1, Name: "One", Cmd: "ffmpeg http://x"}
	_, err := p.StreamURL(ctx, channel)
	wantKind(t, err, TooManyConnections)
}

// numberedTokens answers each handshake with the next token: T1, T2, ...
func numberedTokens() func() *fakeAnswer {
	var tokens atomic.Int32
	return func() *fakeAnswer {
		return withStatus(200, fmt.Sprintf(`{"js":{"token":"T%d"}}`, tokens.Add(1)))
	}
}

func TestAnExpiredTokenIsRefreshedAndTheCallRetriedExactlyOnce(t *testing.T) {
	handshake := numberedTokens()
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		switch c.action() {
		case "handshake":
			return handshake()
		case "get_genres":
			// The portal forgets T1 after the login.
			if c.Headers["Authorization"] == "Bearer T1" {
				return withStatus(401, "")
			}
			return withFixture("genres.json")
		}
		return nil
	})
	p := openPortal(t, fake)
	genres, err := p.Genres(ctx)
	noError(t, err)
	equal(t, len(genres), 3)
	equal(t, fake.actions(), []string{
		"handshake", "get_profile", "get_genres", "handshake", "get_profile", "get_genres",
	})
}

func TestAnEmptyPayloadAlsoMeansLogInAgain(t *testing.T) {
	var genresAsked atomic.Int32
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "get_genres" && genresAsked.Add(1) == 1 {
			return withStatus(200, `{"js":""}`)
		}
		return nil
	})
	p := openPortal(t, fake)
	_, err := p.Genres(ctx)
	noError(t, err)
	equal(t, fake.count("handshake"), 2)
}

func TestNothingTwiceAfterAGoodLoginIsNotOfferedRatherThanABadMAC(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "get_genres" {
			return withStatus(200, `{"js":null}`)
		}
		return nil
	})
	p := openPortal(t, fake)
	_, err := p.Genres(ctx)
	wantKind(t, err, NotOffered)
	equal(t, fake.count("get_genres"), 2)
}

func TestATokenRefusedTwiceIsAFailureNotALoop(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.action() == "get_genres" {
			return withStatus(403, "")
		}
		return nil
	})
	p := openPortal(t, fake)
	_, err := p.Genres(ctx)
	wantKind(t, err, MacNotRegistered)
	equal(t, fake.count("get_genres"), 2)
}

func TestConcurrentFailuresShareOneRefresh(t *testing.T) {
	const callers = 3
	handshake := numberedTokens()
	gate := make(chan struct{})
	var held sync.WaitGroup
	held.Add(callers)
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		switch c.action() {
		case "handshake":
			return handshake()
		case "get_short_epg":
			if c.Headers["Authorization"] == "Bearer T1" {
				held.Done()
				<-gate // all three fail together
				return withStatus(401, "")
			}
			return withFixture("short_epg.json")
		}
		return nil
	})
	p := openPortal(t, fake)

	errs := make([]error, callers)
	var finished sync.WaitGroup
	for i := range errs {
		finished.Add(1)
		go func() {
			defer finished.Done()
			_, errs[i] = p.ShortEPG(ctx, "101")
		}()
	}
	// Every call is under way with the first login's token before any is refused.
	wait(t, &held, "the calls to be made")
	close(gate)
	wait(t, &finished, "the calls to return")

	for _, err := range errs {
		noError(t, err)
	}
	equal(t, fake.count("handshake"), 2, "one login, one refresh")
	equal(t, fake.count("get_short_epg"), 2*callers)
}

func TestARememberedEndpointThatMovedIsFoundAgain(t *testing.T) {
	fake := newFakePortal(t, func(c seen) *fakeAnswer {
		if c.path() == "/portal.php" {
			return nil
		}
		return withStatus(404, "")
	})
	moved := Config{URL: "http://h/c/", Identity: testIdentity, Endpoint: testEndpoint}
	account, err := New(moved, fake).Open(ctx)
	noError(t, err)
	equal(t, account.Endpoint, "http://h/portal.php")
}

// stopAfter is a clock for KeepAlive that does not wait: each sleep returns at
// once, as if its time had passed, and the one after the nth cancels instead,
// which is what ends KeepAlive. It remembers how long each sleep was to be,
// and what before() said as each began.
type stopAfter struct {
	n      int
	cancel context.CancelFunc
	before func() int
	slept  []time.Duration
	seen   []int
}

func (s *stopAfter) sleep(ctx context.Context, d time.Duration) error {
	s.slept = append(s.slept, d)
	s.seen = append(s.seen, s.before())
	if len(s.slept) > s.n {
		s.cancel()
		return ctx.Err()
	}
	return nil
}

func TestTheWatchdogTicksAtThePortalsIntervalUntilCancelled(t *testing.T) {
	fake := newFakePortal(t, nil)
	running, cancel := context.WithCancel(ctx)
	defer cancel()
	clock := &stopAfter{n: 3, cancel: cancel, before: func() int { return fake.count("get_events") }}
	p := openPortal(t, fake, WithSleep(clock.sleep))

	err := p.KeepAlive(running)
	isTrue(t, errors.Is(err, context.Canceled), fmt.Sprint(err))

	// Nothing is sent until the portal's interval has passed, then one for each.
	interval := 120 * time.Second
	equal(t, clock.slept, []time.Duration{interval, interval, interval, interval})
	equal(t, clock.seen, []int{0, 1, 2, 3})
	// Cancelled while waiting, it sends no more.
	events := fake.asked("get_events")
	equal(t, len(events), 3)

	watchdog := events[len(events)-1]
	equal(t, watchdog.Query["type"], "watchdog")
	equal(t, watchdog.Query["cur_play_type"], "1")
}

func TestAFailingWatchdogKeepsGoing(t *testing.T) {
	fake := newFakePortal(t, nil)
	running, cancel := context.WithCancel(ctx)
	defer cancel()
	clock := &stopAfter{n: 3, cancel: cancel, before: func() int { return fake.count("get_events") }}
	p := openPortal(t, fake, WithSleep(clock.sleep))
	fake.setRoute(func(c seen) *fakeAnswer {
		if c.action() == "get_events" {
			return networkDown("blip")
		}
		return nil
	})

	err := p.KeepAlive(running)
	isTrue(t, errors.Is(err, context.Canceled), fmt.Sprint(err))
	equal(t, clock.seen, []int{0, 1, 2, 3})
	equal(t, fake.count("get_events"), 3)
}

func TestCloseForgetsTheLogin(t *testing.T) {
	p := openPortal(t, newFakePortal(t, nil))
	p.Close()
	_, open := p.Account()
	isFalse(t, open, "open after Close")
	_, err := p.Genres(ctx)
	isTrue(t, errors.Is(err, ErrNotOpen), fmt.Sprint(err))
}
