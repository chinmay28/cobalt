package fakeportal

import (
	"bytes"
	"fmt"
	"net/http"
	"strings"
	"time"
)

// The stream server behind the portal. It is as particular as a real one: it
// wants to be asked as a MAG box asks, and a channel's link opens once.

func (p *Portal) stream(w http.ResponseWriter, r *http.Request) {
	if !strings.Contains(r.Header.Get("User-Agent"), "MAG200") || !strings.Contains(r.Header.Get("Cookie"), "mac=") {
		http.Error(w, "not a set-top box", http.StatusForbidden)
		return
	}
	path := r.URL.Path
	switch {
	case strings.HasPrefix(path, "/vod/"), strings.HasPrefix(path, "/archive/"):
		// A film, or a programme played back: an MP4, any range of it.
		w.Header().Set("Content-Type", "application/octet-stream")
		http.ServeContent(w, r, "", time.Time{}, bytes.NewReader(filmClip))
	case strings.HasSuffix(path, "/index.m3u8"):
		p.playlist(w)
	case strings.Contains(path, "/segment"):
		var n int
		fmt.Sscanf(path[strings.LastIndex(path, "/segment"):], "/segment%d.ts", &n)
		w.Header().Set("Content-Type", "video/mp2t")
		w.Write(segments[n%len(segments)])
	case strings.HasPrefix(path, "/radio/"):
		// A station's address is its stream, good for as long as it is on the air.
		p.send(w, r)
	default:
		p.broadcast(w, r)
	}
}

// playlist is a channel on the air as HLS: the last few segments, moving on
// with the clock. The four segments come round again and again; where they
// start over, the playlist says the clocks do (EXT-X-DISCONTINUITY).
func (p *Portal) playlist(w http.ResponseWriter) {
	const window = 4
	first := int64(float64(p.now().UnixMilli())/1000/segmentSeconds) - window
	var b strings.Builder
	fmt.Fprintf(&b, "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:%d\n", first)
	// How many starts-over have already left the playlist.
	fmt.Fprintf(&b, "#EXT-X-DISCONTINUITY-SEQUENCE:%d\n", (first+int64(len(segments))-1)/int64(len(segments)))
	for i := first; i < first+window; i++ {
		n := i % int64(len(segments))
		if n == 0 {
			b.WriteString("#EXT-X-DISCONTINUITY\n")
		}
		fmt.Fprintf(&b, "#EXTINF:%.1f,\nsegment%d.ts?seq=%d\n", segmentSeconds, n, i)
	}
	w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
	fmt.Fprint(w, b.String())
}

// broadcast is a channel on the air as a transport stream: it goes on until
// the viewer hangs up, at the speed it plays. Its link opens once.
func (p *Portal) broadcast(w http.ResponseWriter, r *http.Request) {
	token := r.URL.Query().Get("play_token")
	p.mu.Lock()
	spent := token == "" || p.used[token]
	p.used[token] = true
	p.mu.Unlock()
	if spent {
		http.Error(w, "this link has been used", http.StatusForbidden)
		return
	}
	p.send(w, r)
}

// send is the clip, round and round, at the speed it plays, until the
// listener hangs up.
func (p *Portal) send(w http.ResponseWriter, r *http.Request) {
	pace := p.Pace
	if pace <= 0 {
		pace = 1
	}
	w.Header().Set("Content-Type", "application/octet-stream")
	flush := http.NewResponseController(w)
	// A round of the clip goes out in slices, each when its time comes; the
	// first round at once, as a stream server sends what it has buffered.
	const slices = 32
	round := time.Duration(float64(p.loop.span) / 90000 / pace * float64(time.Second))
	began := time.Now()
	for n := 0; ; n++ {
		data := p.loop.round(n)
		step := len(data) / slices / tsPacket * tsPacket
		for i := 0; i < slices; i++ {
			from, to := i*step, (i+1)*step
			if i == slices-1 {
				to = len(data)
			}
			if n > 0 {
				due := began.Add(time.Duration(n-1)*round + time.Duration(i)*round/slices)
				select {
				case <-r.Context().Done():
					return
				case <-time.After(time.Until(due)):
				}
			}
			if _, err := w.Write(data[from:to]); err != nil {
				return
			}
			flush.Flush()
		}
	}
}
