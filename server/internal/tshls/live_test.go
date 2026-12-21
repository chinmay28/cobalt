package tshls

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"strings"
	"sync"
	"testing"
	"time"
)

// made is a segment as a Segmenter might emit it: numbered seq, lasting ms
// milliseconds, with bytes that say which it is.
func made(seq uint64, ms int, discontinuity bool) Segment {
	return Segment{
		Seq:           seq,
		Data:          []byte(fmt.Sprintf("segment %d", seq)),
		Duration:      time.Duration(ms) * time.Millisecond,
		Discontinuity: discontinuity,
	}
}

func named(seq uint64) string { return fmt.Sprintf("/hls/42/seg-%d.ts", seq) }

func playlist(lines ...string) string { return strings.Join(lines, "\n") + "\n" }

func samePlaylist(t *testing.T, got []byte, want string) {
	t.Helper()
	if string(got) != want {
		t.Errorf("the playlist is\n%s\nwant\n%s", got, want)
	}
}

// The playlist, tag for tag, as the window fills, slides and ends.
func TestLivePlaylist(t *testing.T) {
	l := NewLive(3)

	// A playlist with nothing in it is still one: the first segment to come
	// will be number 0.
	samePlaylist(t, l.Playlist(named), playlist(
		"#EXTM3U",
		"#EXT-X-VERSION:3",
		"#EXT-X-TARGETDURATION:1",
		"#EXT-X-MEDIA-SEQUENCE:0",
	))

	l.Add(made(0, 1600, false))
	l.Add(made(1, 2000, false))
	samePlaylist(t, l.Playlist(named), playlist(
		"#EXTM3U",
		"#EXT-X-VERSION:3",
		"#EXT-X-TARGETDURATION:2",
		"#EXT-X-MEDIA-SEQUENCE:0",
		"#EXTINF:1.600,",
		"/hls/42/seg-0.ts",
		"#EXTINF:2.000,",
		"/hls/42/seg-1.ts",
	))

	// A third, which follows a discontinuity and is a little over two
	// seconds: the target is rounded up.
	l.Add(made(2, 2001, true))
	samePlaylist(t, l.Playlist(named), playlist(
		"#EXTM3U",
		"#EXT-X-VERSION:3",
		"#EXT-X-TARGETDURATION:3",
		"#EXT-X-MEDIA-SEQUENCE:0",
		"#EXTINF:1.600,",
		"/hls/42/seg-0.ts",
		"#EXTINF:2.000,",
		"/hls/42/seg-1.ts",
		"#EXT-X-DISCONTINUITY",
		"#EXTINF:2.001,",
		"/hls/42/seg-2.ts",
	))

	// The window is full: the oldest slide out, and the first listed is
	// numbered accordingly. The discontinuity is still in the window.
	l.Add(made(3, 1234, false))
	l.Add(made(4, 80, false))
	samePlaylist(t, l.Playlist(named), playlist(
		"#EXTM3U",
		"#EXT-X-VERSION:3",
		"#EXT-X-TARGETDURATION:3",
		"#EXT-X-MEDIA-SEQUENCE:2",
		"#EXT-X-DISCONTINUITY",
		"#EXTINF:2.001,",
		"/hls/42/seg-2.ts",
		"#EXTINF:1.234,",
		"/hls/42/seg-3.ts",
		"#EXTINF:0.080,",
		"/hls/42/seg-4.ts",
	))

	// The marked segment slides out: it is counted, and the target is that of
	// what is left.
	l.Add(made(5, 1600, true))
	samePlaylist(t, l.Playlist(named), playlist(
		"#EXTM3U",
		"#EXT-X-VERSION:3",
		"#EXT-X-TARGETDURATION:2",
		"#EXT-X-MEDIA-SEQUENCE:3",
		"#EXT-X-DISCONTINUITY-SEQUENCE:1",
		"#EXTINF:1.234,",
		"/hls/42/seg-3.ts",
		"#EXTINF:0.080,",
		"/hls/42/seg-4.ts",
		"#EXT-X-DISCONTINUITY",
		"#EXTINF:1.600,",
		"/hls/42/seg-5.ts",
	))

	if l.Ended() {
		t.Error("ended before End")
	}
	l.End()
	l.End()
	if !l.Ended() {
		t.Error("not ended after End")
	}
	// Nothing can be added to a stream that is over.
	l.Add(made(6, 1600, false))
	ended := playlist(
		"#EXTM3U",
		"#EXT-X-VERSION:3",
		"#EXT-X-TARGETDURATION:2",
		"#EXT-X-MEDIA-SEQUENCE:3",
		"#EXT-X-DISCONTINUITY-SEQUENCE:1",
		"#EXTINF:1.234,",
		"/hls/42/seg-3.ts",
		"#EXTINF:0.080,",
		"/hls/42/seg-4.ts",
		"#EXT-X-DISCONTINUITY",
		"#EXTINF:1.600,",
		"/hls/42/seg-5.ts",
		"#EXT-X-ENDLIST",
	)
	samePlaylist(t, l.Playlist(named), ended)
	// Without a name, a segment is listed as its number.
	samePlaylist(t, l.Playlist(nil), strings.ReplaceAll(ended, "/hls/42/seg-", ""))
}

// Every discontinuity that has slid out is counted, and only those.
func TestLiveDiscontinuitySequence(t *testing.T) {
	l := NewLive(2)
	for seq := range uint64(9) {
		// Segments 0, 3 and 6 are marked.
		l.Add(made(seq, 1000, seq%3 == 0))
		// Those listed are the last two; all before them have slid out.
		slid := 0
		for old := uint64(0); old+2 <= seq; old += 3 {
			slid++
		}
		got := string(l.Playlist(nil))
		want := fmt.Sprintf("#EXT-X-DISCONTINUITY-SEQUENCE:%d\n", slid)
		if slid == 0 {
			if strings.Contains(got, "#EXT-X-DISCONTINUITY-SEQUENCE") {
				t.Errorf("after segment %d: a discontinuity sequence, with none slid out:\n%s", seq, got)
			}
		} else if !strings.Contains(got, want) {
			t.Errorf("after segment %d: no %q in\n%s", seq, want, got)
		}
		if first := fmt.Sprintf("#EXT-X-MEDIA-SEQUENCE:%d\n", max(int(seq)-1, 0)); !strings.Contains(got, first) {
			t.Errorf("after segment %d: no %q in\n%s", seq, first, got)
		}
	}
}

// Six segments are listed when no number is asked for.
func TestLiveDefaultWindow(t *testing.T) {
	for _, keep := range []int{0, -3} {
		l := NewLive(keep)
		for seq := range uint64(10) {
			l.Add(made(seq, 2000, false))
		}
		got := string(l.Playlist(nil))
		if n := strings.Count(got, "#EXTINF:"); n != 6 {
			t.Errorf("NewLive(%d) lists %d segments, want 6", keep, n)
		}
		if !strings.Contains(got, "#EXT-X-MEDIA-SEQUENCE:4\n") || !strings.HasSuffix(got, "\n9.ts\n") {
			t.Errorf("NewLive(%d) does not list segments 4 to 9:\n%s", keep, got)
		}
	}
}

// A segment can be had while it is listed and for two more after that: a
// player asks for it some time after it read the playlist.
func TestLiveSegment(t *testing.T) {
	l := NewLive(3)
	if _, ok := l.Segment(0); ok {
		t.Error("a segment, before any was added")
	}
	for seq := range uint64(10) {
		l.Add(made(seq, 2000, false))
	}
	l.End()
	for seq := range uint64(12) {
		data, ok := l.Segment(seq)
		// Listed: 7, 8, 9. Lingering: 5, 6.
		if want := seq >= 5 && seq <= 9; ok != want {
			t.Errorf("segment %d: held %v, want %v", seq, ok, want)
		}
		if ok && string(data) != fmt.Sprintf("segment %d", seq) {
			t.Errorf("segment %d is %q", seq, data)
		}
	}
}

func TestLiveWait(t *testing.T) {
	// waiting starts a Wait and returns where its result will come.
	waiting := func(l *Live, ctx context.Context, n int) <-chan error {
		done := make(chan error, 1)
		go func() { done <- l.Wait(ctx, n) }()
		return done
	}
	// still says the Wait has not returned, having been given time to.
	still := func(t *testing.T, done <-chan error) {
		t.Helper()
		select {
		case err := <-done:
			t.Fatalf("Wait returned %v too soon", err)
		case <-time.After(20 * time.Millisecond):
		}
	}
	// returned is what the Wait returns, which it must without delay.
	returned := func(t *testing.T, done <-chan error) error {
		t.Helper()
		select {
		case err := <-done:
			return err
		case <-time.After(5 * time.Second):
			t.Fatal("Wait did not return")
			return nil
		}
	}
	ctx := context.Background()

	t.Run("for nothing", func(t *testing.T) {
		if err := NewLive(0).Wait(ctx, 0); err != nil {
			t.Errorf("Wait = %v", err)
		}
	})

	t.Run("until enough segments have been added", func(t *testing.T) {
		l := NewLive(2)
		done := waiting(l, ctx, 3)
		still(t, done)
		l.Add(made(0, 2000, false))
		l.Add(made(1, 2000, false))
		still(t, done)
		l.Add(made(2, 2000, false))
		if err := returned(t, done); err != nil {
			t.Errorf("Wait = %v", err)
		}
	})

	t.Run("counts segments that have slid out", func(t *testing.T) {
		l := NewLive(1)
		for seq := range uint64(5) {
			l.Add(made(seq, 2000, false))
		}
		if err := returned(t, waiting(l, ctx, 5)); err != nil {
			t.Errorf("Wait = %v", err)
		}
		still(t, waiting(l, ctx, 6))
	})

	t.Run("until the stream ends", func(t *testing.T) {
		l := NewLive(0)
		l.Add(made(0, 2000, false))
		done := waiting(l, ctx, 3)
		still(t, done)
		l.End()
		if err := returned(t, done); err != nil {
			t.Errorf("Wait = %v", err)
		}
		// And at once, ever after.
		if err := returned(t, waiting(l, ctx, 100)); err != nil {
			t.Errorf("Wait after End = %v", err)
		}
	})

	t.Run("until the context is cancelled", func(t *testing.T) {
		l := NewLive(0)
		ctx, cancel := context.WithCancel(ctx)
		done := waiting(l, ctx, 1)
		still(t, done)
		cancel()
		if err := returned(t, done); !errors.Is(err, context.Canceled) {
			t.Errorf("Wait = %v, want %v", err, context.Canceled)
		}
	})

	t.Run("until the context runs out", func(t *testing.T) {
		l := NewLive(0)
		ctx, cancel := context.WithTimeout(ctx, 10*time.Millisecond)
		defer cancel()
		if err := returned(t, waiting(l, ctx, 1)); !errors.Is(err, context.DeadlineExceeded) {
			t.Errorf("Wait = %v, want %v", err, context.DeadlineExceeded)
		}
	})

	t.Run("many at once", func(t *testing.T) {
		l := NewLive(2)
		var waits []<-chan error
		for n := 1; n <= 8; n++ {
			waits = append(waits, waiting(l, ctx, n))
		}
		for seq := range uint64(8) {
			l.Add(made(seq, 2000, false))
		}
		for n, done := range waits {
			if err := returned(t, done); err != nil {
				t.Errorf("Wait for %d = %v", n+1, err)
			}
		}
	})
}

// One goroutine adds while others read: run with -race.
func TestLiveConcurrent(t *testing.T) {
	const segments = 200
	l := NewLive(4)
	var readers sync.WaitGroup
	for range 4 {
		readers.Add(1)
		go func() {
			defer readers.Done()
			for n := 1; !l.Ended(); n++ {
				if err := l.Wait(context.Background(), n); err != nil {
					t.Errorf("Wait = %v", err)
					return
				}
				got := l.Playlist(named)
				if !bytes.HasPrefix(got, []byte("#EXTM3U\n")) {
					t.Errorf("not a playlist:\n%s", got)
					return
				}
				// What is listed can be had, unless the window has moved on
				// by more than the two that linger.
				for _, line := range strings.Split(string(got), "\n") {
					var seq uint64
					if _, err := fmt.Sscanf(line, "/hls/42/seg-%d.ts", &seq); err != nil {
						continue
					}
					if data, ok := l.Segment(seq); ok && string(data) != fmt.Sprintf("segment %d", seq) {
						t.Errorf("segment %d is %q", seq, data)
					}
				}
			}
		}()
	}
	for seq := range uint64(segments) {
		l.Add(made(seq, 2000, seq%7 == 3))
	}
	l.End()
	readers.Wait()
	if got := string(l.Playlist(nil)); !strings.HasSuffix(got, "\n199.ts\n#EXT-X-ENDLIST\n") || strings.Count(got, "#EXTINF:") != 4 {
		t.Errorf("the playlist does not end with the last four segments:\n%s", got)
	}
}

// A Segmenter's segments, added as they come: the playlist lists the last of
// them by the lengths the stream gave them, and each can be had as emitted.
func TestLiveOfAStream(t *testing.T) {
	data := channel.read(t)
	in := append(bytes.Clone(data), data...)
	var segs []Segment
	l := NewLive(3)
	s := NewSegmenter(Options{Target: time.Second}, func(seg Segment) {
		segs = append(segs, seg)
		l.Add(seg)
	})
	if _, err := s.Write(in); err != nil {
		t.Fatal(err)
	}
	s.Close()
	l.End()
	if len(segs) != 8 {
		t.Fatalf("%d segments, want 8", len(segs))
	}
	// The clip twice over: the second round starts at segment 4, which has
	// slid out of a window of three.
	samePlaylist(t, l.Playlist(nil), playlist(
		"#EXTM3U",
		"#EXT-X-VERSION:3",
		"#EXT-X-TARGETDURATION:2",
		"#EXT-X-MEDIA-SEQUENCE:5",
		"#EXT-X-DISCONTINUITY-SEQUENCE:1",
		"#EXTINF:1.600,",
		"5.ts",
		"#EXTINF:1.600,",
		"6.ts",
		"#EXTINF:1.600,",
		"7.ts",
		"#EXT-X-ENDLIST",
	))
	for _, seg := range segs[3:] {
		if got, ok := l.Segment(seg.Seq); !ok || !bytes.Equal(got, seg.Data) {
			t.Errorf("segment %d is not held as it was emitted", seg.Seq)
		}
	}
	if _, ok := l.Segment(2); ok {
		t.Error("segment 2 is still held")
	}
}
