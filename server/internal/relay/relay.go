package relay

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/chinmay28/cobalt/server/internal/signed"
)

// Source is a link a portal gave, and the headers its stream server wants.
type Source struct {
	URL     string
	Headers map[string]string
	// CutToHLS asks that a transport stream be handed out as HLS, for a
	// browser that can play nothing else that goes on for ever.
	CutToHLS bool
}

// Ticket is a stream as the page is to play it.
type Ticket struct {
	// ID names the stream to Close.
	ID string `json:"id"`
	// Kind says which player the page needs.
	Kind Kind `json:"kind"`
	// URL is where the page plays it from: a path on this server.
	URL string `json:"url"`
	// Seekable says the stream can be read from any byte: a file of known
	// length, rather than a broadcast.
	Seekable bool `json:"seekable"`
	// Type is the stream's media type, as far as it is known.
	Type string `json:"type,omitempty"`
}

// UpstreamError is a stream server's refusal: it answered, with Status.
type UpstreamError struct{ Status int }

func (e *UpstreamError) Error() string {
	return fmt.Sprintf("relay: the stream server answered HTTP %d", e.Status)
}

// Relay holds the streams being played, each under an id nobody can guess,
// and serves them at Prefix/<id>/….
//
// The contract:
//
//   - Open asks the stream server for the link once, and looks at what comes
//     back to tell what it is. That first answer is not thrown away: the
//     player's first request is given it, so a link that may be opened only
//     once (many portals' are) is opened only once.
//   - A stream nobody has asked about for TTL is forgotten, and so is the
//     oldest when there are more than Max.
//   - The Relay fetches only the link it was given and the addresses found in
//     that link's own playlists; each of those is signed, so a stream's id is
//     no licence to fetch anything else through this server.
//   - It is safe for use by many goroutines at once.
type Relay struct {
	// Prefix is the path streams are served under, without a trailing slash.
	Prefix string
	// Client fetches from stream servers. It must not have a Timeout: a
	// channel goes on for hours.
	Client *http.Client
	// TTL is how long an unused stream is kept; twelve hours when zero.
	TTL time.Duration
	// Max is how many streams are kept at once; 64 when zero.
	Max int
	// Now is the clock; time.Now when nil.
	Now func() time.Time
	// CutIdle is how long a stream that is being cut into HLS is read with
	// nobody asking for it; thirty seconds when zero.
	CutIdle time.Duration

	once     sync.Once
	signer   *signed.Signer
	mu       sync.Mutex
	sessions map[string]*session
}

type session struct {
	id       string
	src      Source
	client   *http.Client // for this stream alone
	kind     Kind
	mime     string
	size     int64 // -1 when the server did not say
	lastUsed time.Time

	mu sync.Mutex
	// first is the answer Open got, waiting for the player's first request.
	first *upstream
	// cutter is set, once and before the stream is known to anyone, when it
	// is a transport stream handed out as HLS.
	cutter *cutter
}

// end hangs up on whatever the stream still holds open.
func (s *session) end() {
	s.take().closeIfAny()
	if s.cutter != nil {
		s.cutter.stop()
	}
	s.client.CloseIdleConnections()
}

// upstream is an open answer from a stream server.
type upstream struct {
	res    *http.Response
	head   []byte // what Open read of the body to tell what it is
	cancel context.CancelFunc
	// final is the address that answered, after any redirects.
	final *url.URL
}

func (u *upstream) body() io.Reader { return io.MultiReader(bytes.NewReader(u.head), u.res.Body) }

func (u *upstream) close() {
	u.cancel()
	u.res.Body.Close()
}

const (
	defaultTTL = 12 * time.Hour
	defaultMax = 64
	// claimWithin is how long Open's answer waits for the player before the
	// connection is given up: a page that never plays must not hold a stream
	// slot on the account.
	claimWithin = 20 * time.Second
)

// NewClient is an http.Client fit for stream servers: patient with the body,
// not with the headers. over is the way out, a route.Router's transport; nil
// goes straight.
func NewClient(over *http.Transport) *http.Client {
	if over == nil {
		over = http.DefaultTransport.(*http.Transport)
	}
	t := over.Clone()
	t.ResponseHeaderTimeout = 20 * time.Second
	// A segment is a segment whatever its encoding; leave the bytes alone.
	t.DisableCompression = true
	return &http.Client{Transport: t}
}

// ForOneTitle is a client like c with connections of its own, for one title
// and no other.
//
// Some stream servers settle what a connection is for by the first thing
// asked on it, and answer whatever is asked on it next with the same again. A
// client that keeps its connections, as Go's does, then plays the first film
// for every film after it. Within a title they are kept, for its segments.
func ForOneTitle(c *http.Client) *http.Client {
	t, ok := c.Transport.(*http.Transport)
	if !ok {
		return c // Something a test made: it keeps no connections of ours.
	}
	own := *c
	own.Transport = t.Clone()
	return &own
}

func (r *Relay) init() {
	r.once.Do(func() {
		r.signer = signed.New()
		r.sessions = map[string]*session{}
		if r.Client == nil {
			r.Client = NewClient(nil)
		}
		if r.Prefix == "" {
			r.Prefix = "/stream"
		}
	})
}

func (r *Relay) now() time.Time {
	if r.Now != nil {
		return r.Now()
	}
	return time.Now()
}

// Open asks the stream server for src and makes a stream of the answer. It
// fails with an *UpstreamError when the server refuses, and with the
// network's error when it does not answer.
func (r *Relay) Open(ctx context.Context, src Source) (Ticket, error) {
	r.init()
	client := ForOneTitle(r.Client)
	up, err := r.fetch(context.Background(), client, src.URL, src.Headers, "")
	if err != nil {
		return Ticket{}, err
	}
	// The caller's patience bounds the wait for the first bytes, not the
	// stream's life, which outlasts this call.
	stop := context.AfterFunc(ctx, up.cancel)
	head := make([]byte, sniffLength)
	n, err := io.ReadFull(up.res.Body, head)
	stop()
	if ctx.Err() != nil {
		up.close()
		return Ticket{}, ctx.Err()
	}
	if err != nil && !errors.Is(err, io.ErrUnexpectedEOF) && !errors.Is(err, io.EOF) {
		up.close()
		return Ticket{}, err
	}
	up.head = head[:n]
	contentType := up.res.Header.Get("Content-Type")

	s := &session{id: newID(), src: src, client: client, size: -1, first: up, lastUsed: r.now()}
	s.kind = Sniff(up.head, contentType, src.URL)
	switch s.kind {
	case HLS:
		s.mime = "application/vnd.apple.mpegurl"
	case MPEGTS:
		s.mime = "video/mp2t"
	default:
		s.mime = Container(up.head)
		if s.mime == "" {
			s.mime = contentType
		}
		if up.res.StatusCode == http.StatusOK && up.res.ContentLength > 0 {
			s.size = up.res.ContentLength
		}
	}
	// Whatever the stream is, the link's final address is where it lives now:
	// later requests go there, as a player following the redirect would.
	s.src.URL = up.final.String()

	if src.CutToHLS && s.kind == MPEGTS {
		r.cut(s, s.take())
	}
	r.mu.Lock()
	r.sessions[s.id] = s
	r.sweep()
	r.mu.Unlock()
	if s.cutter != nil {
		return Ticket{ID: s.id, Kind: HLS, URL: r.Prefix + "/" + s.id + "/" + cutEntry, Type: "application/vnd.apple.mpegurl"}, nil
	}
	time.AfterFunc(claimWithin, func() { s.take().closeIfAny() })

	return Ticket{ID: s.id, Kind: s.kind, URL: r.Prefix + "/" + s.id + "/" + entryName(s.kind), Seekable: s.size > 0, Type: s.mime}, nil
}

func entryName(k Kind) string {
	switch k {
	case HLS:
		return "index.m3u8"
	case MPEGTS:
		return "live.ts"
	}
	return "file"
}

// Close forgets a stream and hangs up on its server. Closing one that is not
// there is fine.
func (r *Relay) Close(id string) {
	r.init()
	r.mu.Lock()
	s := r.sessions[id]
	delete(r.sessions, id)
	r.mu.Unlock()
	if s != nil {
		s.end()
	}
}

// Len is how many streams are held.
func (r *Relay) Len() int {
	r.init()
	r.mu.Lock()
	defer r.mu.Unlock()
	return len(r.sessions)
}

// sweep forgets what has not been used for TTL, and the oldest beyond Max.
// Call with mu held.
func (r *Relay) sweep() {
	ttl, limit := r.TTL, r.Max
	if ttl <= 0 {
		ttl = defaultTTL
	}
	if limit <= 0 {
		limit = defaultMax
	}
	now := r.now()
	var live []*session
	for id, s := range r.sessions {
		if now.Sub(s.lastUsed) > ttl {
			delete(r.sessions, id)
			go s.end()
			continue
		}
		live = append(live, s)
	}
	if len(live) <= limit {
		return
	}
	sort.Slice(live, func(i, j int) bool { return live[i].lastUsed.Before(live[j].lastUsed) })
	for _, s := range live[:len(live)-limit] {
		delete(r.sessions, s.id)
		go s.end()
	}
}

func (r *Relay) session(id string) *session {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.sweep()
	s := r.sessions[id]
	if s != nil {
		s.lastUsed = r.now()
	}
	return s
}

// take gives up the answer Open got, to whoever asks first.
func (s *session) take() *upstream {
	s.mu.Lock()
	defer s.mu.Unlock()
	up := s.first
	s.first = nil
	return up
}

func (u *upstream) closeIfAny() {
	if u != nil {
		u.close()
	}
}

func newID() string {
	b := make([]byte, 18)
	if _, err := rand.Read(b); err != nil {
		panic("relay: no randomness: " + err.Error())
	}
	return base64.RawURLEncoding.EncodeToString(b)
}

// fetch asks a stream server for an address, with rng as the Range if given.
// A refusal is an *UpstreamError.
func (r *Relay) fetch(ctx context.Context, client *http.Client, address string, headers map[string]string, rng string) (*upstream, error) {
	ctx, cancel := context.WithCancel(ctx)
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, address, nil)
	if err != nil {
		cancel()
		return nil, err
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	if rng != "" {
		req.Header.Set("Range", rng)
	}
	res, err := client.Do(req)
	if err != nil {
		cancel()
		return nil, err
	}
	if res.StatusCode >= 400 {
		res.Body.Close()
		cancel()
		return nil, &UpstreamError{Status: res.StatusCode}
	}
	return &upstream{res: res, cancel: cancel, final: res.Request.URL}, nil
}

// ServeHTTP serves Prefix/<id>/<what>: a stream's entry (index.m3u8, live.ts
// or file), or x/<token> for an address out of one of its playlists.
func (r *Relay) ServeHTTP(w http.ResponseWriter, req *http.Request) {
	r.init()
	if req.Method != http.MethodGet && req.Method != http.MethodHead {
		w.Header().Set("Allow", "GET, HEAD")
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	rest, ok := strings.CutPrefix(req.URL.Path, r.Prefix+"/")
	if !ok {
		http.NotFound(w, req)
		return
	}
	id, what, _ := strings.Cut(rest, "/")
	s := r.session(id)
	if s == nil {
		// Gone, not missing: the page asks for a fresh link when it sees this.
		http.Error(w, "this stream has ended", http.StatusGone)
		return
	}
	switch {
	case s.cutter != nil:
		r.serveCut(w, req, s, what)
	case what == entryName(s.kind):
		r.serve(w, req, s, s.src.URL, true)
	case strings.HasPrefix(what, "x/"):
		address, ok := r.signer.Open(s.id, strings.TrimPrefix(what, "x/"))
		if !ok {
			http.Error(w, "not an address of this stream", http.StatusForbidden)
			return
		}
		r.serve(w, req, s, address, false)
	default:
		http.NotFound(w, req)
	}
}

// serve answers one request for address, a part of the stream s. entry is
// true for the stream's own link, which may still have Open's answer waiting.
func (r *Relay) serve(w http.ResponseWriter, req *http.Request, s *session, address string, entry bool) {
	rng := req.Header.Get("Range")
	var up *upstream
	// limit is how much of Open's answer this request asked for, when it
	// asked for less than all of it; -1 otherwise.
	limit := int64(-1)
	if entry && req.Method == http.MethodGet {
		switch last, fromStart := firstBytes(rng, s.size); {
		case rng == "" || rng == "bytes=0-":
			up = s.take()
		case fromStart:
			// An iPhone asks for a file's first two bytes, to learn how long
			// it is and that it may ask for parts, and then for all of it by
			// its length. Neither is a reason to open the link a second time:
			// the two bytes are in hand, and the rest is Open's answer.
			if head := s.peek(last + 1); head != nil {
				r.answerPart(w, s, head, last)
				return
			}
			if up = s.take(); up != nil {
				limit = last + 1
			}
		}
	}
	if up == nil {
		var err error
		if up, err = r.fetch(req.Context(), s.client, address, s.src.Headers, rng); err != nil {
			var refused *UpstreamError
			switch {
			case errors.As(err, &refused):
				http.Error(w, err.Error(), refused.Status)
			case req.Context().Err() != nil:
			default:
				http.Error(w, "the stream server did not answer", http.StatusBadGateway)
			}
			return
		}
		if len(up.head) == 0 && s.kind == HLS {
			// A playlist has to be read whole to be rewritten; a segment is
			// passed on as it comes. Which this is shows in its first bytes.
			head := make([]byte, 16)
			n, _ := io.ReadFull(up.res.Body, head)
			up.head = head[:n]
		}
	} else {
		// Open's answer was asked for without the request that now takes it:
		// it ends when that request does.
		stop := context.AfterFunc(req.Context(), up.cancel)
		defer stop()
	}
	defer up.close()

	h := w.Header()
	h.Set("Cache-Control", "no-store")
	h.Set("Content-Security-Policy", "default-src 'none'; sandbox")

	if s.kind == HLS && isPlaylist(up.head, up.res.Header.Get("Content-Type")) {
		body, err := io.ReadAll(io.LimitReader(up.body(), maxPlaylist))
		if err != nil {
			http.Error(w, "the playlist was cut short", http.StatusBadGateway)
			return
		}
		out := RewritePlaylist(body, up.final, func(absolute string) string {
			return r.Prefix + "/" + s.id + "/x/" + r.signer.Token(s.id, absolute)
		})
		h.Set("Content-Type", "application/vnd.apple.mpegurl")
		h.Set("Content-Length", strconv.Itoa(len(out)))
		if req.Method == http.MethodGet {
			w.Write(out)
		}
		return
	}

	status := up.res.StatusCode
	contentType := up.res.Header.Get("Content-Type")
	if entry && s.mime != "" {
		contentType = s.mime
	}
	if contentType != "" {
		h.Set("Content-Type", contentType)
	}
	for _, k := range []string{"Content-Range", "Accept-Ranges", "Last-Modified", "ETag"} {
		if v := up.res.Header.Get(k); v != "" {
			h.Set(k, v)
		}
	}
	length := up.res.ContentLength
	if entry && s.size > 0 {
		h.Set("Accept-Ranges", "bytes")
		// The player asked from the first byte and the server sent the whole
		// file: the same bytes, said the way a Range is answered, so the
		// player knows it may seek.
		if rng == "bytes=0-" && status == http.StatusOK {
			status = http.StatusPartialContent
			h.Set("Content-Range", fmt.Sprintf("bytes 0-%d/%d", s.size-1, s.size))
		}
		if limit >= 0 {
			status, length = http.StatusPartialContent, limit
			h.Set("Content-Range", fmt.Sprintf("bytes 0-%d/%d", limit-1, s.size))
		}
	}
	if length >= 0 {
		h.Set("Content-Length", strconv.FormatInt(length, 10))
	}
	w.WriteHeader(status)
	if req.Method == http.MethodHead {
		return
	}
	if limit >= 0 {
		copyFlushing(w, io.LimitReader(up.body(), limit))
		return
	}
	copyFlushing(w, up.body())
}

// firstBytes reads a Range that starts at a file's first byte, "bytes=0-N",
// for a file of size bytes: the last byte it asks for, no further than the
// file's own. It is false for any other Range, and for a stream of no known
// size.
func firstBytes(rng string, size int64) (last int64, ok bool) {
	n, found := strings.CutPrefix(rng, "bytes=0-")
	if !found || n == "" || size <= 0 {
		return 0, false
	}
	last, err := strconv.ParseInt(n, 10, 64)
	if err != nil || last < 0 {
		return 0, false
	}
	return min(last, size-1), true
}

// peek is the first n bytes of the stream, if Open's answer is still waiting
// and that much of it was read: the answer stays where it is.
func (s *session) peek(n int64) []byte {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.first == nil || int64(len(s.first.head)) < n {
		return nil
	}
	return append([]byte(nil), s.first.head[:n]...)
}

// answerPart answers a request for the first bytes of a file with bytes in
// hand: head, which ends at the file's byte last.
func (r *Relay) answerPart(w http.ResponseWriter, s *session, head []byte, last int64) {
	h := w.Header()
	h.Set("Cache-Control", "no-store")
	h.Set("Content-Security-Policy", "default-src 'none'; sandbox")
	if s.mime != "" {
		h.Set("Content-Type", s.mime)
	}
	h.Set("Accept-Ranges", "bytes")
	h.Set("Content-Range", fmt.Sprintf("bytes 0-%d/%d", last, s.size))
	h.Set("Content-Length", strconv.Itoa(len(head)))
	w.WriteHeader(http.StatusPartialContent)
	w.Write(head)
}

// copyFlushing passes a stream on as it arrives: a broadcast trickles, and a
// player waiting on a buffer to fill sees nothing.
func copyFlushing(w http.ResponseWriter, from io.Reader) {
	flush := http.NewResponseController(w)
	buf := make([]byte, 32<<10)
	for {
		n, err := from.Read(buf)
		if n > 0 {
			if _, werr := w.Write(buf[:n]); werr != nil {
				return
			}
			flush.Flush()
		}
		if err != nil {
			return
		}
	}
}
