package stalker

import (
	"context"
	"errors"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Portal is one login to one portal: the session, and everything it opens.
//
// The contract the rest of the server builds on:
//
//   - A method that fails for the portal's or the network's reasons returns an
//     *Error (read it with AsError). A cancelled context comes back as the
//     context's error. Only programmer errors panic.
//   - Every method needs Open to have succeeded first, and answers
//     ErrNotOpen until it has.
//   - StreamURL, MediaStream and CatchupStream never return a cached link.
//   - The Portal owns the token and its refresh. Callers never see a token.
//   - It is safe for use by many goroutines at once.
//
// Token refresh: when an authenticated call is answered 401/403,
// "Authorization failed", or with an empty payload, the Portal logs in again
// (handshake and profile, at the endpoint it already knows) and retries that
// call once. Calls that fail together share one refresh: each remembers which
// login it used, and only the first to reach the lock with a stale one logs in
// again.
type Portal struct {
	cfg  Config
	http Doer
	log  func(string)
	// sleep waits for d or until ctx is done; tests give their own.
	sleep func(ctx context.Context, d time.Duration) error

	loginLock  sync.Mutex // held while logging in
	mu         sync.Mutex // guards login and generation
	login      *login
	generation int
}

type login struct {
	base, endpoint, token string
	account               Account
	generation            int
}

// ErrNotOpen is what a call made before Open, or after Close, answers.
var ErrNotOpen = errors.New("stalker: the session is not open")

// Option adjusts a Portal.
type Option func(*Portal)

// WithLog sends what the Portal has to say (already redacted) to log.
func WithLog(log func(string)) Option { return func(p *Portal) { p.log = log } }

// WithSleep replaces the clock KeepAlive waits on.
func WithSleep(sleep func(context.Context, time.Duration) error) Option {
	return func(p *Portal) { p.sleep = sleep }
}

// New makes a Portal for cfg. Nothing is sent until Open.
func New(cfg Config, http Doer, opts ...Option) *Portal {
	p := &Portal{cfg: cfg, http: http, log: func(string) {}, sleep: sleepContext}
	for _, o := range opts {
		o(p)
	}
	return p
}

func sleepContext(ctx context.Context, d time.Duration) error {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-t.C:
		return nil
	}
}

// Open logs in: discovery if needed, handshake, then the box's profile.
func (p *Portal) Open(ctx context.Context) (Account, error) {
	p.loginLock.Lock()
	defer p.loginLock.Unlock()
	l, err := p.logIn(ctx, false)
	if err != nil {
		return Account{}, err
	}
	return l.account, nil
}

// Close forgets the session. It can be opened again.
func (p *Portal) Close() {
	p.loginLock.Lock()
	defer p.loginLock.Unlock()
	p.mu.Lock()
	p.login = nil
	p.mu.Unlock()
}

// Account is what the last login told us; false when not open.
func (p *Portal) Account() (Account, bool) {
	l := p.current()
	if l == nil {
		return Account{}, false
	}
	return l.account, true
}

// Base is the portal's base URL, as resolved; "" when not open.
func (p *Portal) Base() string {
	if l := p.current(); l != nil {
		return l.base
	}
	return ""
}

func (p *Portal) current() *login {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.login
}

var watchdog = []Param{
	{"type", "watchdog"}, {"action", "get_events"}, {"cur_play_type", "1"},
	{"event_active_id", "0"}, {"init", "0"},
}

// KeepAlive tells the portal the box is still on, every watchdog_timeout
// seconds, until ctx is done; it returns ctx's error then. A failed call is
// logged and does not end it. It returns ErrNotOpen once the session is closed.
func (p *Portal) KeepAlive(ctx context.Context) error {
	for {
		l := p.current()
		if l == nil {
			return ErrNotOpen
		}
		if err := p.sleep(ctx, time.Duration(l.account.WatchdogSeconds)*time.Second); err != nil {
			return err
		}
		if _, err := p.call(ctx, watchdog); err != nil {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			if errors.Is(err, ErrNotOpen) {
				return err
			}
			p.log("watchdog failed: " + err.Error())
		}
	}
}

// Genres lists the channel categories.
func (p *Portal) Genres(ctx context.Context) ([]Genre, error) {
	r, err := p.call(ctx, []Param{{"type", "itv"}, {"action", "get_genres"}})
	if err != nil {
		return nil, err
	}
	return parseGenres(r.js)
}

// Channels lists every channel, ordered by number.
func (p *Portal) Channels(ctx context.Context) ([]Channel, error) {
	var all []Channel
	r, err := p.call(ctx, []Param{{"type", "itv"}, {"action", "get_all_channels"}})
	if err == nil {
		var page channelPage
		if page, err = parseChannelPage(r.js); err == nil {
			all = page.channels
		}
	}
	if err != nil {
		if ctx.Err() != nil || IsKind(err, Network) || errors.Is(err, ErrNotOpen) {
			return nil, err
		}
		p.log("get_all_channels failed (" + err.Error() + "); paging instead")
	}
	if len(all) == 0 {
		if all, err = p.pagedChannels(ctx); err != nil {
			return nil, err
		}
	}
	sort.SliceStable(all, func(i, j int) bool { return all[i].Number < all[j].Number })
	return all, nil
}

const maxPages = 500

// pagedChannels reads get_ordered_list, a page at a time, for portals without
// get_all_channels.
func (p *Portal) pagedChannels(ctx context.Context) ([]Channel, error) {
	seen := map[string]bool{}
	var out []Channel
	for page := 1; page <= maxPages; page++ {
		r, err := p.call(ctx, []Param{
			{"type", "itv"}, {"action", "get_ordered_list"}, {"genre", All},
			{"force_ch_link_check", ""}, {"fav", "0"}, {"sortby", "number"}, {"hd", "0"},
			{"p", strconv.Itoa(page)},
		})
		if err != nil {
			return nil, err
		}
		result, err := parseChannelPage(r.js)
		if err != nil {
			return nil, err
		}
		before := len(out)
		for _, c := range result.channels {
			if !seen[c.ID] {
				seen[c.ID] = true
				out = append(out, c)
			}
		}
		if len(result.channels) == 0 || len(out) == before {
			break
		}
		if result.hasTotal && len(out) >= result.total {
			break
		}
	}
	return out, nil
}

// StreamURL gives a fresh link for a channel: it always asks the portal.
func (p *Portal) StreamURL(ctx context.Context, c Channel) (Stream, error) {
	r, err := p.call(ctx, []Param{
		{"type", "itv"}, {"action", "create_link"}, {"cmd", c.Cmd}, {"series", ""},
		{"forced_storage", "0"}, {"disable_ad", "0"}, {"download", "0"},
	})
	if err != nil {
		return Stream{}, err
	}
	return p.stream(parseLink(r.js))
}

func (p *Portal) stream(url string, err error) (Stream, error) {
	if err != nil {
		return Stream{}, err
	}
	return Stream{URL: url, Headers: StreamHeaders(p.cfg.Identity)}, nil
}

// ShortEPG gives now and next for one channel. Empty when the portal has no guide.
func (p *Portal) ShortEPG(ctx context.Context, channelID string) ([]Programme, error) {
	r, err := p.call(ctx, []Param{{"type", "itv"}, {"action", "get_short_epg"}, {"ch_id", channelID}, {"size", "2"}})
	if err != nil {
		return nil, err
	}
	return parseShortEPG(r.js), nil
}

// Guide gives every channel's programmes from now to hours ahead (1 to 24), by
// channel id (itv/get_epg_info). Channels the portal has no guide for are absent.
func (p *Portal) Guide(ctx context.Context, hours int) (map[string][]Programme, error) {
	if hours < 1 || hours > 24 {
		panic("stalker: the portal gives 1 to 24 hours of guide at once")
	}
	r, err := p.call(ctx, []Param{{"type", "itv"}, {"action", "get_epg_info"}, {"period", strconv.Itoa(hours)}})
	if err != nil {
		return nil, err
	}
	return parseEPGInfo(r.js)
}

// Day gives one channel's programmes on date ("2026-12-21"), in the portal's
// day, ordered by start, each saying whether it can be played back
// (epg/get_simple_data_table, every page).
func (p *Portal) Day(ctx context.Context, channelID, date string) ([]Programme, error) {
	seen := map[int64]bool{}
	var out []Programme
	for page := 1; page <= maxPages; page++ {
		r, err := p.call(ctx, []Param{
			{"type", "epg"}, {"action", "get_simple_data_table"}, {"ch_id", channelID},
			{"date", date}, {"p", strconv.Itoa(page)},
		})
		if err != nil {
			return nil, err
		}
		result, err := parseProgrammePage(r.js)
		if err != nil {
			return nil, err
		}
		before := len(out)
		for _, pr := range result.programmes {
			if !seen[pr.StartMillis] {
				seen[pr.StartMillis] = true
				out = append(out, pr)
			}
		}
		if len(result.programmes) == 0 || len(out) == before {
			break
		}
		if result.hasTotal && len(out) >= result.total {
			break
		}
		if result.hasSize && len(result.programmes) < result.pageSize {
			break
		}
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].StartMillis < out[j].StartMillis })
	return out, nil
}

// CatchupStream gives a fresh link for a programme the portal has kept
// (tv_archive/create_link), by the programme's id.
func (p *Portal) CatchupStream(ctx context.Context, programmeID string) (Stream, error) {
	if programmeID == "" {
		panic("stalker: a programme without an id cannot be played back")
	}
	r, err := p.call(ctx, []Param{
		{"type", "tv_archive"}, {"action", "create_link"}, {"cmd", "auto /media/" + programmeID + ".mpg"},
		{"series", ""}, {"forced_storage", ""}, {"disable_ad", "0"}, {"download", "0"},
		{"force_ch_link_check", "0"},
	})
	if err != nil {
		return Stream{}, err
	}
	return p.stream(parseLink(r.js))
}

// FavouriteIDs gives the ids of the favourite channels, in the portal's order
// (itv/get_fav_ids). They are kept on the portal, so every box of the account
// shares them.
func (p *Portal) FavouriteIDs(ctx context.Context) ([]string, error) {
	r, err := p.call(ctx, []Param{{"type", "itv"}, {"action", "get_fav_ids"}})
	if err != nil {
		return nil, err
	}
	return parseFavouriteIDs(r.js), nil
}

// SetFavourites replaces the whole set (itv/set_fav): the portal keeps no
// other kind of edit.
func (p *Portal) SetFavourites(ctx context.Context, ids []string) error {
	_, err := p.call(ctx, []Param{{"type", "itv"}, {"action", "set_fav"}, {"fav_ch", strings.Join(ids, ",")}})
	return err
}

// Categories lists a section's categories. Empty for sections that have none.
func (p *Portal) Categories(ctx context.Context, s Section) ([]Category, error) {
	if !s.HasCategories() {
		return nil, nil
	}
	r, err := p.call(ctx, []Param{{"type", string(s)}, {"action", "get_categories"}})
	if err != nil {
		return nil, err
	}
	return parseCategories(r.js)
}

// listParams is a list's request, as a MAG box asks for it: get_ordered_list,
// or an album's get_track_list.
func listParams(q Query, page int) []Param {
	if q.AlbumID != "" {
		// An audio club album: its tracks.
		return []Param{
			{"type", string(q.Section)}, {"action", "get_track_list"},
			{"album_id", q.AlbumID}, {"p", strconv.Itoa(page)},
		}
	}
	params := []Param{{"type", string(q.Section)}, {"action", "get_ordered_list"}}
	// As a MAG box asks: the category, and every genre within it. (genre
	// narrows a category by genre; given the category's id too, most
	// categories come back empty.)
	if q.Section.HasCategories() {
		params = append(params, Param{"category", orDefault(q.CategoryID, All)}, Param{"genre", "*"})
	}
	params = append(params,
		Param{"abc", "*"}, Param{"years", "*"}, Param{"p", strconv.Itoa(page)},
		Param{"sortby", "added"}, Param{"fav", "0"}, Param{"hd", "0"}, Param{"not_ended", "0"},
		Param{"movie_id", orDefault(q.MovieID, "0")},
		Param{"season_id", orDefault(q.SeasonID, "0")},
		Param{"episode_id", orDefault(q.EpisodeID, "0")},
		Param{"row", "0"},
	)
	if strings.TrimSpace(q.Search) != "" {
		params = append(params, Param{"search", q.Search})
	}
	return params
}

// Items gives one page (from 1) of a list.
func (p *Portal) Items(ctx context.Context, q Query, page int) (Page, error) {
	if page < 1 {
		panic("stalker: pages count from 1")
	}
	l := p.current()
	if l == nil {
		return Page{}, ErrNotOpen
	}
	r, err := p.call(ctx, listParams(q, page))
	if err != nil {
		// An empty category, on portals that say so with no payload.
		if IsKind(err, NotOffered) {
			return Page{Items: []Item{}, TotalKnown: true}, nil
		}
		return Page{}, err
	}
	return parseMediaPage(r.js, q, l.base, page)
}

// MediaStream gives a fresh link for an item, which must be Playable.
func (p *Portal) MediaStream(ctx context.Context, item Item) (Stream, error) {
	if !item.Playable() {
		panic("stalker: " + string(item.Kind) + " " + item.ID + " does not play")
	}
	cmd := item.Cmd
	direct := PlayableURL(cmd)
	// A station's cmd is its stream: nothing to ask the portal.
	if item.Section == Radio && direct != "" {
		return p.stream(direct, nil)
	}
	// Series files are linked through the VOD module, on every portal that has one.
	typ := string(item.Section)
	if item.Section == Series {
		typ = string(VOD)
	}
	series := ""
	if item.Episode != 0 {
		series = strconv.Itoa(item.Episode)
	}
	link := func(cmd string) (string, error) {
		r, err := p.call(ctx, []Param{
			{"type", typ}, {"action", "create_link"}, {"cmd", cmd}, {"series", series},
			{"forced_storage", ""}, {"disable_ad", "0"}, {"download", "0"}, {"force_ch_link_check", "0"},
		})
		if err != nil {
			return "", err
		}
		return parseLink(r.js)
	}
	url, err := link(cmd)
	if err == nil {
		return p.stream(url, nil)
	}
	if !IsKind(err, NoStream) && !IsKind(err, Malformed) && !IsKind(err, HTTP) {
		return Stream{}, err
	}
	// A server finds a film by /media/<id>.mpg in cmd; a list that gave the
	// cmd some other shape gets "nothing to play". Ask as a MAG would, by the
	// film's id, then fall back to a cmd that is already a link.
	if byID := byIDCmd(item); byID != "" && byID != cmd {
		if u, e := link(byID); e == nil {
			return p.stream(u, nil)
		} else if ctx.Err() != nil {
			return Stream{}, e
		}
	}
	// A film kept as files (has_files): the film itself has none on storage;
	// its first file does.
	if file := p.fileCmd(ctx, item); file != "" {
		if u, e := link(file); e == nil {
			return p.stream(u, nil)
		}
	}
	if direct != "" {
		return p.stream(direct, nil)
	}
	return Stream{}, err
}

var fileCmdPattern = regexp.MustCompile(`/media/file_\d+\.mpg`)

// fileCmd is the first file of a film kept as files, as a MAG finds it: the
// film's list (movie_id), taking only entries that are files
// (/media/file_<n>.mpg), so a portal that ignores movie_id cannot hand over
// some other title. "" for anything but a film, or with no files.
func (p *Portal) fileCmd(ctx context.Context, item Item) string {
	if !isFilm(item) {
		return ""
	}
	r, err := p.call(ctx, listParams(Query{Section: VOD, MovieID: item.ID}, 1))
	if err != nil {
		return ""
	}
	return firstVideoFile(r.js, fileCmdPattern)
}

// byIDCmd is the cmd a MAG asks for a film by: /media/<id>.mpg. "" for
// anything but a film in the video club.
func byIDCmd(item Item) string {
	if !isFilm(item) || item.ID == "" {
		return ""
	}
	for _, c := range item.ID {
		if c < '0' || c > '9' {
			return ""
		}
	}
	return "/media/" + item.ID + ".mpg"
}

// isFilm: a film in the video club's own lists, whose id is a film's id. Not
// an episode's file inside a series, which is listed the same way but whose id
// is a file's: asked about as a film, it would play some other title.
func isFilm(item Item) bool {
	q := item.Parent
	return item.Section == VOD && item.Kind == KindPlayable && item.Episode == 0 &&
		q.MovieID == "" && q.SeasonID == "" && q.EpisodeID == "" && q.AlbumID == ""
}

// AccountInfo gives the account as the portal describes it: name and value,
// in its order.
func (p *Portal) AccountInfo(ctx context.Context) ([]Field, error) {
	r, err := p.call(ctx, []Param{{"type", "account_info"}, {"action", "get_main_info"}})
	if err != nil {
		return nil, err
	}
	return parseAccountInfo(r.raw), nil
}

type answer int

const (
	answered answer = iota
	// refused: 401, 403 or "Authorization failed".
	refused
	// nothing: no payload: a forgotten token, or nothing to say.
	nothing
)

// call makes an authenticated call, refreshing the login once if the portal
// has forgotten it. Refused again after a good login, the box is not welcome;
// answered with nothing again, the portal has nothing for this.
func (p *Portal) call(ctx context.Context, params []Param) (reply, error) {
	first := p.current()
	if first == nil {
		return reply{}, ErrNotOpen
	}
	r, a, err := p.request(ctx, first, params)
	if err != nil {
		return reply{}, err
	}
	if a == answered {
		return r, nil
	}
	second, err := p.refresh(ctx, first)
	if err != nil {
		return reply{}, err
	}
	r, a, err = p.request(ctx, second, params)
	if err != nil {
		return reply{}, err
	}
	switch a {
	case refused:
		return reply{}, fail(MacNotRegistered)
	case nothing:
		return reply{}, fail(NotOffered)
	}
	return r, nil
}

func (p *Portal) request(ctx context.Context, with *login, params []Param) (reply, answer, error) {
	code, body, err := p.get(ctx, RequestURL(with.endpoint, params), Headers(p.cfg.Identity, with.base, with.token))
	if err != nil {
		return reply{}, 0, err
	}
	r, err := readReply(code, body)
	switch {
	case err != nil:
		return reply{}, 0, err
	case r.unauthorized:
		return r, refused, nil
	case emptyPayload(r.js):
		return r, nothing, nil
	}
	return r, answered, nil
}

func (p *Portal) refresh(ctx context.Context, stale *login) (*login, error) {
	p.loginLock.Lock()
	defer p.loginLock.Unlock()
	current := p.current()
	if current == nil {
		return nil, ErrNotOpen
	}
	if current.generation != stale.generation {
		return current, nil
	}
	p.log("token refused; logging in again")
	return p.logIn(ctx, false)
}

// logIn does the handshake and the profile. Call with loginLock held.
func (p *Portal) logIn(ctx context.Context, rediscover bool) (*login, error) {
	target := p.cfg
	if rediscover {
		target.Endpoint = ""
	}
	at, err := Resolve(ctx, p.http, target)
	if err != nil {
		return nil, err
	}
	hs, err := p.handshake(ctx, at)
	if err != nil {
		// A remembered endpoint that has moved: look for it again, once.
		moved := IsKind(err, HTTP) || IsKind(err, Malformed)
		if !rediscover && p.cfg.Endpoint != "" && moved {
			return p.logIn(ctx, true)
		}
		return nil, err
	}
	account, err := p.profile(ctx, at, hs)
	if err != nil {
		return nil, err
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	p.generation++
	p.login = &login{base: at.Base, endpoint: at.Endpoint, token: hs.token, account: account, generation: p.generation}
	return p.login, nil
}

var handshakeParams = []Param{{"type", "stb"}, {"action", "handshake"}, {"token", ""}, {"prehash", "0"}}

// readHandshake is the handshake's answer, shared by discovery and login.
func readHandshake(code int, body []byte) (handshake, error) {
	r, err := readReply(code, body)
	if err != nil {
		return handshake{}, err
	}
	if r.unauthorized {
		if code == 200 {
			code = 401
		}
		return handshake{}, httpError(code)
	}
	return parseHandshake(r.js)
}

func (p *Portal) handshake(ctx context.Context, at Resolved) (handshake, error) {
	code, body, err := p.get(ctx, RequestURL(at.Endpoint, handshakeParams), Headers(p.cfg.Identity, at.Base, ""))
	if err != nil {
		return handshake{}, err
	}
	return readHandshake(code, body)
}

const profileVer = "ImageDescription: 0.2.18-r23-250; ImageDate: Thu Sep 13 11:31:16 EEST 2018; " +
	"PORTAL version: 5.6.2; API Version: JS API version: 343; STB API version: 146; " +
	"Player Engine version: 0x58c"

func (p *Portal) profile(ctx context.Context, at Resolved, hs handshake) (Account, error) {
	id := p.cfg.Identity
	params := []Param{
		{"type", "stb"}, {"action", "get_profile"}, {"hd", "1"}, {"ver", profileVer},
		{"num_banks", "2"}, {"stb_type", id.model()}, {"client_type", "STB"},
		{"image_version", "218"}, {"video_out", "hdmi"}, {"auth_second_step", "1"},
		{"hw_version", "1.7-BD-00"}, {"not_valid_token", "0"}, {"api_signature", "262"},
	}
	add := func(k, v string) {
		if v != "" {
			params = append(params, Param{k, v})
		}
	}
	add("sn", id.Serial)
	add("device_id", id.DeviceID)
	add("device_id2", orDefault(id.DeviceID2, id.DeviceID))
	add("signature", id.Signature)
	add("random", hs.random)
	code, body, err := p.get(ctx, RequestURL(at.Endpoint, params), Headers(id, at.Base, hs.token))
	if err != nil {
		return Account{}, err
	}
	r, err := readReply(code, body)
	if err != nil {
		return Account{}, err
	}
	if r.unauthorized {
		return Account{}, fail(MacNotRegistered)
	}
	return parseProfile(r.js, at.Endpoint)
}

func (p *Portal) get(ctx context.Context, url string, headers map[string]string) (int, []byte, error) {
	code, body, err := p.http.Get(ctx, url, headers)
	if err != nil {
		if ctx.Err() != nil {
			return 0, nil, ctx.Err()
		}
		p.log("request failed: " + RedactURL(url) + ": " + RedactText(err.Error()))
		return 0, nil, networkError(err)
	}
	return code, body, nil
}

// Resolve normalizes the user's URL and finds the API endpoint, by asking each
// candidate for a handshake, in order (Candidates). A config that already
// carries an endpoint is trusted without a call.
//
// It fails with PortalNotFound when no candidate hands out a token, unless
// every candidate failed for want of a network, which is Network: "check your
// connection", not "check the address".
func Resolve(ctx context.Context, http Doer, cfg Config) (Resolved, error) {
	base, ok := NormalizeURL(cfg.URL)
	if !ok {
		return Resolved{}, fail(PortalNotFound)
	}
	if cfg.Endpoint != "" {
		return Resolved{Base: BaseOf(cfg.Endpoint), Endpoint: cfg.Endpoint}, nil
	}
	var netErr error
	anyAnswer := false
	for _, endpoint := range Candidates(base) {
		portalBase := BaseOf(endpoint)
		code, body, err := http.Get(ctx, RequestURL(endpoint, handshakeParams), Headers(cfg.Identity, portalBase, ""))
		if err != nil {
			if ctx.Err() != nil {
				return Resolved{}, ctx.Err()
			}
			netErr = err
			continue
		}
		anyAnswer = true
		if _, err := readHandshake(code, body); err == nil {
			return Resolved{Base: portalBase, Endpoint: endpoint}, nil
		}
	}
	if !anyAnswer && netErr != nil {
		return Resolved{}, networkError(netErr)
	}
	return Resolved{}, fail(PortalNotFound)
}
