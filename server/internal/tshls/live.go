package tshls

import (
	"bytes"
	"context"
	"strconv"
	"sync"
	"time"
)

// lingering is how many segments are still held after they have slid out of
// the playlist. A player fetches a playlist and then the segments in it, one
// after another: by the time it asks for the first of them, the playlist may
// have moved on by a segment or two.
const lingering = 2

// Live is the sliding window a live HLS playlist is made of: the last few
// segments of a stream, and the playlist that lists them.
//
// The contract:
//
//   - Add takes segments in the order a Segmenter emits them. The last keep
//     are listed in the Playlist; older ones slide out of it, and the two that
//     slid out last can still be had from Segment.
//   - The Playlist counts what has slid out, as a player needs it to: the
//     number of the first segment listed, and how many discontinuities came
//     before it.
//   - End says the stream is over. The Playlist then ends with
//     #EXT-X-ENDLIST, which tells a player to stop asking for a newer one,
//     and nothing more can be added.
//   - It is safe for use by many goroutines at once.
type Live struct {
	mu   sync.Mutex
	keep int
	// held is the segments that lingered, oldest first, and then the listed.
	held []Segment
	// added is how many segments there have ever been, and past how many of
	// those that slid out of the playlist were marked Discontinuity.
	added, past int
	ended       bool
	// changed is closed, and made anew, whenever added or ended changes.
	changed chan struct{}
}

// NewLive makes a Live that lists the last keep segments: six when keep is
// zero or less. Six segments of two seconds is as short as a live playlist may
// well be: a player starts three segments from the end, and a list much
// shorter than that leaves it nothing to fall back on.
func NewLive(keep int) *Live {
	if keep <= 0 {
		keep = 6
	}
	return &Live{keep: keep, changed: make(chan struct{})}
}

// Add puts a segment at the end of the window, and the oldest slides out if
// the window is full. The segment's Data must not be changed afterwards.
// After End, Add does nothing.
func (l *Live) Add(s Segment) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.ended {
		return
	}
	l.held = append(l.held, s)
	l.added++
	if out := len(l.held) - l.keep - 1; out >= 0 && l.held[out].Discontinuity {
		l.past++
	}
	if len(l.held) > l.keep+lingering {
		// Let go of the bytes, not only of the place in the slice.
		l.held[0] = Segment{}
		l.held = l.held[1:]
	}
	l.wake()
}

// End says the stream is over. Ending twice is fine.
func (l *Live) End() {
	l.mu.Lock()
	defer l.mu.Unlock()
	if !l.ended {
		l.ended = true
		l.wake()
	}
}

// Ended says End has been called.
func (l *Live) Ended() bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.ended
}

// wake lets everyone in Wait look again. Call with mu held.
func (l *Live) wake() {
	close(l.changed)
	l.changed = make(chan struct{})
}

// Wait returns nil once at least n segments have ever been added, or the
// stream has ended; if ctx is done first, it returns ctx.Err(). A player that
// is given a playlist with nothing in it gives up, so wait for one segment
// before serving the first playlist, or for three, which is where a player
// would rather start.
func (l *Live) Wait(ctx context.Context, n int) error {
	for {
		l.mu.Lock()
		ready, changed := l.added >= n || l.ended, l.changed
		l.mu.Unlock()
		if ready {
			return nil
		}
		select {
		case <-changed:
		case <-ctx.Done():
			return ctx.Err()
		}
	}
}

// listed is the segments the playlist lists. Call with mu held.
func (l *Live) listed() []Segment {
	return l.held[max(len(l.held)-l.keep, 0):]
}

// Playlist is the media playlist of the window as it stands: HLS version 3,
// the listed segments each with its length and, where the clocks jumped
// before it, a discontinuity. name gives the address a segment is listed
// under, from its Seq, as the player is to ask for it (relative to the
// playlist's own address, or absolute); "<seq>.ts" when name is nil.
//
// The target duration it declares is the longest listed segment's, rounded up
// to whole seconds, and never less than one: a player wants no segment to be
// longer than it says. So it follows the stream: it grows when a segment
// longer than any listed comes, and shrinks again when that one has slid out.
// The discontinuity sequence is left out while it is zero, which is what it
// is taken to be then. Serve the playlist uncached: it changes with every
// Add.
func (l *Live) Playlist(name func(seq uint64) string) []byte {
	if name == nil {
		name = func(seq uint64) string { return strconv.FormatUint(seq, 10) + ".ts" }
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	listed := l.listed()
	// With nothing listed yet, the first segment to come is the first listed.
	first := uint64(l.added)
	if len(listed) > 0 {
		first = listed[0].Seq
	}
	target := time.Second
	for _, s := range listed {
		target = max(target, s.Duration)
	}

	var b bytes.Buffer
	b.WriteString("#EXTM3U\n#EXT-X-VERSION:3\n")
	b.WriteString("#EXT-X-TARGETDURATION:" + strconv.FormatInt(int64((target+time.Second-1)/time.Second), 10) + "\n")
	b.WriteString("#EXT-X-MEDIA-SEQUENCE:" + strconv.FormatUint(first, 10) + "\n")
	if l.past > 0 {
		b.WriteString("#EXT-X-DISCONTINUITY-SEQUENCE:" + strconv.Itoa(l.past) + "\n")
	}
	for _, s := range listed {
		if s.Discontinuity {
			b.WriteString("#EXT-X-DISCONTINUITY\n")
		}
		b.WriteString("#EXTINF:" + strconv.FormatFloat(s.Duration.Seconds(), 'f', 3, 64) + ",\n")
		b.WriteString(name(s.Seq) + "\n")
	}
	if l.ended {
		b.WriteString("#EXT-X-ENDLIST\n")
	}
	return b.Bytes()
}

// Segment is the bytes of the segment numbered seq, if it is listed or slid
// out of the playlist only just now. They are not to be changed.
func (l *Live) Segment(seq uint64) ([]byte, bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, s := range l.held {
		if s.Seq == seq {
			return s.Data, true
		}
	}
	return nil, false
}
