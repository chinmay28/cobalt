package transfers

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// hit is one request the pretend stream server has seen.
type hit struct {
	path  string
	token string
	rng   string // the Range header; "" if it had none
}

// portal is a portal's stream server: files with ranges, playlists, and
// links that are new each time. It is the Kotlin suite's Portal.
type portal struct {
	server *httptest.Server
	tokens atomic.Int32
	// open is how many requests it is in the middle of answering.
	open atomic.Int32

	mu     sync.Mutex
	seen   []hit
	routes map[string]http.HandlerFunc
}

func newPortal(t *testing.T) *portal {
	p := &portal{routes: map[string]http.HandlerFunc{}}
	p.server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		p.open.Add(1)
		defer p.open.Add(-1)
		p.mu.Lock()
		p.seen = append(p.seen, hit{path: r.URL.Path, token: r.URL.Query().Get("token"), rng: r.Header.Get("Range")})
		handler := p.routes[r.URL.Path]
		p.mu.Unlock()
		if handler == nil {
			http.NotFound(w, r)
			return
		}
		handler(w, r)
	}))
	t.Cleanup(func() {
		p.server.CloseClientConnections()
		p.server.Close()
	})
	return p
}

// linksGiven is how many links have been handed out.
func (p *portal) linksGiven() int { return int(p.tokens.Load()) }

// hits is every request so far, oldest first.
func (p *portal) hits() []hit {
	p.mu.Lock()
	defer p.mu.Unlock()
	return append([]hit(nil), p.seen...)
}

// hitsAt is every request for path so far.
func (p *portal) hitsAt(path string) []hit {
	var out []hit
	for _, h := range p.hits() {
		if h.path == path {
			out = append(out, h)
		}
	}
	return out
}

// link is a link to path that no earlier call gave.
func (p *portal) link(path string) Stream {
	return Stream{
		URL:     p.server.URL + path + "?token=" + strconv.Itoa(int(p.tokens.Add(1))),
		Headers: map[string]string{"X-Portal": "yes"},
	}
}

// links serves each job from the path named after it.
func (p *portal) links() LinkSource {
	return LinkFunc(func(_ context.Context, job Job) (Stream, error) { return p.link("/" + job.ID), nil })
}

func (p *portal) route(path string, handler http.HandlerFunc) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.routes[path] = handler
}

// text serves body at path, as a playlist unless typ says otherwise.
func (p *portal) text(path, body string, typ ...string) {
	kind := "application/vnd.apple.mpegurl"
	if len(typ) > 0 {
		kind = typ[0]
	}
	p.route(path, func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", kind)
		fmt.Fprint(w, body)
	})
}

// served is how a file is sent.
type served struct {
	// typ is its Content-Type; "video/x-matroska" when empty.
	typ string
	// noRanges has the server ignore Range, and send the whole file.
	noRanges bool
	// cuts is how many of the first requests are hung up on half-way.
	cuts int
	// stalls is how many of the first requests go quiet half-way, and stay
	// on the line.
	stalls int
	// chunk bytes are sent, then nothing for every; all at once when zero.
	chunk int
	every time.Duration
	// noLength leaves the Content-Length out: a stream, not a file.
	noLength bool
}

// file serves data at path, the way how says.
func (p *portal) file(path string, data []byte, how ...served) {
	var o served
	if len(how) > 0 {
		o = how[0]
	}
	left := new(atomic.Int32)
	left.Store(int32(o.cuts))
	quiet := new(atomic.Int32)
	quiet.Store(int32(o.stalls))
	p.route(path, func(w http.ResponseWriter, r *http.Request) {
		how := o
		how.stalls = 0
		if quiet.Add(-1) >= 0 {
			how.stalls = 1
		}
		serve(w, r, data, how, left.Add(-1) >= 0)
	})
}

// serve sends data, from the byte Range asks for if o allows; hung up on
// half-way if cut.
func serve(w http.ResponseWriter, r *http.Request, data []byte, o served, cut bool) {
	typ := o.typ
	if typ == "" {
		typ = "video/x-matroska"
	}
	w.Header().Set("Content-Type", typ)
	body, status := data, http.StatusOK
	if first, _, ok := strings.Cut(strings.TrimPrefix(r.Header.Get("Range"), "bytes="), "-"); ok && !o.noRanges {
		from, err := strconv.Atoi(first)
		if err != nil || from >= len(data) {
			w.Header().Set("Content-Range", fmt.Sprintf("bytes */%d", len(data)))
			w.WriteHeader(http.StatusRequestedRangeNotSatisfiable)
			return
		}
		w.Header().Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", from, len(data)-1, len(data)))
		body, status = data[from:], http.StatusPartialContent
	}
	if !o.noLength {
		w.Header().Set("Content-Length", strconv.Itoa(len(body)))
	}
	w.WriteHeader(status)
	flush := http.NewResponseController(w)
	// Flushed before the body, an answer with no length is sent in chunks.
	flush.Flush()
	if cut {
		w.Write(body[:len(body)/2])
		flush.Flush()
		panic(http.ErrAbortHandler)
	}
	if o.stalls > 0 {
		w.Write(body[:len(body)/2])
		flush.Flush()
		<-r.Context().Done()
		panic(http.ErrAbortHandler)
	}
	if o.chunk <= 0 {
		w.Write(body)
		return
	}
	for len(body) > 0 {
		n := min(o.chunk, len(body))
		if _, err := w.Write(body[:n]); err != nil {
			return
		}
		flush.Flush()
		body = body[n:]
		select {
		case <-r.Context().Done():
			return
		case <-time.After(o.every):
		}
	}
}
