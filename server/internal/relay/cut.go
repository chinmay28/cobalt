package relay

import (
	"context"
	"io"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/chinmay28/cobalt/server/internal/tshls"
)

// A phone's browser plays HLS and nothing else that goes on for ever: it has
// no way to be fed a transport stream. So a transport stream is, when the
// page asks for it (Source.CutToHLS), cut into HLS here as it arrives:
// nothing is decoded or encoded, the stream's own packets are handed out in
// pieces of a couple of seconds with a playlist that lists the last few.
//
// The contract, on top of the Relay's:
//
//   - The stream server is read from Open on, whether or not anybody plays,
//     and is hung up on when nothing has been asked of the stream for
//     CutIdle. The stream is then forgotten, so that the next request is
//     answered 410 and the page asks for a fresh link.
//   - What is held is the last few pieces: some seconds of the channel.
//   - The first playlist waits for the first three pieces, so that a player
//     is handed a list it can start on. That wait is the price of this way
//     of playing: three key frames' worth of the channel, less whatever the
//     stream server sends at once to begin with.

const (
	defaultCutIdle = 30 * time.Second
	// cutStart is how many pieces the first playlist waits for, and
	// cutPatience how long it waits for them. Three, because a player starts
	// three pieces from the end of a list that goes on, and some (Chromium's
	// own) will not start on a shorter one at all.
	cutStart    = 3
	cutPatience = 25 * time.Second
	// cutTarget is how long a piece is let grow before it is cut at the next
	// key frame: short, so that the three a player waits for come soon. A
	// channel whose key frames are further apart has longer pieces.
	cutTarget = time.Second
	// cutKept is how many pieces the playlist lists.
	cutKept   = 8
	cutEntry  = "index.m3u8"
	cutPieces = "s/"
)

// cutter is a transport stream being cut into HLS.
type cutter struct {
	live *tshls.Live
	// done is closed when the stream is hung up on.
	done chan struct{}
	once sync.Once
	hang context.CancelFunc

	mu    sync.Mutex
	asked time.Time
}

func (c *cutter) touch(now time.Time) {
	c.mu.Lock()
	c.asked = now
	c.mu.Unlock()
}

func (c *cutter) idle(now time.Time) time.Duration {
	c.mu.Lock()
	defer c.mu.Unlock()
	return now.Sub(c.asked)
}

func (c *cutter) stop() {
	c.once.Do(func() {
		c.hang()
		close(c.done)
	})
}

// cut starts cutting what up sends, for the stream s, until the stream server
// stops sending or the stream is closed.
func (r *Relay) cut(s *session, up *upstream) {
	c := &cutter{live: tshls.NewLive(cutKept), done: make(chan struct{}), hang: up.cancel, asked: r.now()}
	s.cutter = c
	seg := tshls.NewSegmenter(tshls.Options{Target: cutTarget}, c.live.Add)
	go func() {
		defer up.close()
		io.Copy(seg, up.body())
		seg.Close()
		c.live.End()
	}()
	idle := r.CutIdle
	if idle <= 0 {
		idle = defaultCutIdle
	}
	go func() {
		tick := time.NewTicker(max(idle/4, 5*time.Millisecond))
		defer tick.Stop()
		for {
			select {
			case <-c.done:
				return
			case <-tick.C:
				if c.idle(r.now()) > idle {
					r.Close(s.id)
					return
				}
			}
		}
	}()
}

// serveCut answers a request for a stream that is being cut: its playlist,
// or one of the pieces the playlist lists.
func (r *Relay) serveCut(w http.ResponseWriter, req *http.Request, s *session, what string) {
	c := s.cutter
	c.touch(r.now())
	h := w.Header()
	h.Set("Cache-Control", "no-store")
	h.Set("Content-Security-Policy", "default-src 'none'; sandbox")
	switch {
	case what == cutEntry:
		ctx, cancel := context.WithTimeout(req.Context(), cutPatience)
		c.live.Wait(ctx, cutStart)
		cancel()
		if req.Context().Err() != nil {
			return
		}
		if c.live.Wait(expired, 1) != nil {
			// Not one piece in all that time: it is not a stream that can be cut.
			http.Error(w, "the stream has not started", http.StatusBadGateway)
			return
		}
		body := c.live.Playlist(func(seq uint64) string { return cutPieces + strconv.FormatUint(seq, 10) + ".ts" })
		h.Set("Content-Type", "application/vnd.apple.mpegurl")
		h.Set("Content-Length", strconv.Itoa(len(body)))
		if req.Method == http.MethodGet {
			w.Write(body)
		}
	case strings.HasPrefix(what, cutPieces) && strings.HasSuffix(what, ".ts"):
		seq, err := strconv.ParseUint(strings.TrimSuffix(strings.TrimPrefix(what, cutPieces), ".ts"), 10, 64)
		if err != nil {
			http.NotFound(w, req)
			return
		}
		data, ok := c.live.Segment(seq)
		if !ok {
			// Too old to be held any more, or not cut yet.
			http.NotFound(w, req)
			return
		}
		h.Set("Content-Type", "video/mp2t")
		h.Set("Content-Length", strconv.Itoa(len(data)))
		if req.Method == http.MethodGet {
			w.Write(data)
		}
	default:
		http.NotFound(w, req)
	}
}

// expired is a context that is already over: to ask Wait what is so now.
var expired = func() context.Context {
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	return ctx
}()
