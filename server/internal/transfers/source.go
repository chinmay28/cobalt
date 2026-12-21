package transfers

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

// failed says a job cannot go on, and message is why, in words for the
// person who asked for it. again is whether trying it again could end any
// other way.
type failed struct {
	message string
	again   bool
}

func (e *failed) Error() string { return e.message }

func fail(message string) error { return &failed{message: message, again: true} }

// source is where a job's bytes come from, in order.
//
// A source does its own reconnecting: fill returns bytes, or fails with a
// *failed once it has given up, or with the context's error. It is used from
// one goroutine.
type source interface {
	// total is the whole length, once known; Unknown for a source that has
	// none.
	total() int64
	// cursor is the source's own note of where the next byte to come falls
	// in it; "" if a byte count says it all.
	cursor() string
	// start stands the source so that the next byte it gives is byte offset
	// of the file, and returns offset; or, if it cannot find that place
	// again, at the beginning, and returns 0. cursor is what cursor() said
	// when the file had reached offset, if that is known.
	start(ctx context.Context, offset int64, cursor string) (int64, error)
	// fill reads into the front of into, and reports how many bytes it read
	// and whether there are no more after these. It returns short only at
	// the end, or when it should not wait.
	fill(ctx context.Context, into []byte) (count int, ended bool, err error)
	close()
}

// noLink says the portal gave no link: the trouble is with the portal, not
// with the stream.
type noLink struct{ cause error }

func (e *noLink) Error() string { return e.cause.Error() }
func (e *noLink) Unwrap() error { return e.cause }

// linker asks for a fresh link, marking a refusal as what it is: the job's
// end if there is none to be had, else the portal's trouble.
type linker func(ctx context.Context) (Stream, error)

func freshLinks(links LinkSource, job Job) linker {
	return func(ctx context.Context) (Stream, error) {
		stream, err := links.Link(ctx, job)
		if err == nil {
			return stream, nil
		}
		var none *Unobtainable
		switch {
		case ctx.Err() != nil:
			return Stream{}, ctx.Err()
		case errors.As(err, &none):
			return Stream{}, &failed{message: none.Message, again: false}
		}
		return Stream{}, &noLink{cause: err}
	}
}

// env is what every source works with: the clock, the waits and the log.
type env struct {
	t     timing
	now   func() time.Time
	sleep func(context.Context, time.Duration) error
	log   func(string)
}

// trouble counts failures in a row, waits longer after each, and gives up at
// the limit.
type trouble struct {
	env
	what     string
	failures int
}

func (t *trouble) cleared() { t.failures = 0 }

// after notes a failure and waits before the next try. It returns nil to try
// again, and otherwise why not: the context is done, the failure is one
// there is no trying again after, or there have been too many.
func (t *trouble) after(ctx context.Context, err error) error {
	if ctx.Err() != nil {
		return ctx.Err()
	}
	var over *failed
	if errors.As(err, &over) {
		return err
	}
	t.failures++
	t.log(fmt.Sprintf("%s: %v (failure %d)", t.what, err, t.failures))
	if t.failures >= t.t.sourceFailures {
		var link *noLink
		var status *httpStatus
		switch {
		case errors.As(err, &link):
			return fail("The portal gave no link to this")
		case errors.As(err, &status):
			return fail(fmt.Sprintf("The portal refused to send this (HTTP %d)", status.code))
		}
		return fail("The portal stopped sending this")
	}
	return t.sleep(ctx, t.t.backoff(t.failures-1))
}

// fileSource is a film or a file. The first link opened says which kind it
// is: the bytes themselves, or a playlist of segments to be joined.
type fileSource struct {
	env
	fetch *fetcher
	links linker
	inner source
}

func (f *fileSource) total() int64 {
	if f.inner == nil {
		return Unknown
	}
	return f.inner.total()
}

func (f *fileSource) cursor() string {
	if f.inner == nil {
		return ""
	}
	return f.inner.cursor()
}

func (f *fileSource) start(ctx context.Context, offset int64, cursor string) (int64, error) {
	if f.inner != nil {
		return f.inner.start(ctx, offset, cursor)
	}
	opening := &trouble{env: f.env, what: "opening"}
	for {
		// A note of where a playlist had got to means it was one: ask for
		// all of it.
		at := offset
		if cursor != "" {
			at = 0
		}
		var found sniffed
		stream, err := f.links(ctx)
		if err == nil {
			found, err = f.fetch.sniff(ctx, stream.URL, stream.Headers, at)
		}
		if err != nil {
			// The share holds more than the portal's file has: it is not the
			// file that was being sent, and none of what is there is any use.
			var status *httpStatus
			if at > 0 && errors.As(err, &status) && status.code == http.StatusRequestedRangeNotSatisfiable {
				offset = 0
				continue
			}
			if err := opening.after(ctx, err); err != nil {
				return 0, err
			}
			continue
		}
		if found.open != nil {
			file := &bytesFile{fetch: f.fetch, links: f.links, open: found.open, position: at, whole: found.open.total,
				trouble: trouble{env: f.env, what: "reading the file"}}
			f.inner = file
			if at == offset {
				return offset, nil
			}
			return file.start(ctx, offset, cursor)
		}
		list := &hlsFile{env: f.env, fetch: f.fetch, links: f.links, first: found.text,
			trouble: trouble{env: f.env, what: "reading the stream"}}
		f.inner = list
		return list.start(ctx, offset, cursor)
	}
}

func (f *fileSource) fill(ctx context.Context, into []byte) (int, bool, error) {
	if f.inner == nil {
		panic("transfers: start comes first")
	}
	return f.inner.fill(ctx, into)
}

func (f *fileSource) close() {
	if f.inner != nil {
		f.inner.close()
	}
}

// bytesFile is a file served as itself: found again by a byte count, with a
// Range.
type bytesFile struct {
	fetch    *fetcher
	links    linker
	trouble  trouble
	open     *opened
	position int64
	whole    int64
}

func (b *bytesFile) total() int64   { return b.whole }
func (b *bytesFile) cursor() string { return "" }

func (b *bytesFile) start(_ context.Context, offset int64, _ string) (int64, error) {
	at := offset
	if offset < 0 || (b.whole >= 0 && offset > b.whole) {
		at = 0
	}
	if at != b.position || b.open == nil {
		b.close()
		b.position = at
	}
	return at, nil
}

func (b *bytesFile) fill(ctx context.Context, into []byte) (int, bool, error) {
	count := 0
	for count < len(into) {
		whole := b.whole
		if whole >= 0 && b.position >= whole {
			return count, true, nil
		}
		if b.open == nil {
			if err := b.connect(ctx); err != nil {
				if err := b.trouble.after(ctx, err); err != nil {
					return count, false, err
				}
				continue
			}
			// The new link may have said how long the file is.
			whole = b.whole
		}
		n, ended, err := b.open.read(into[count:], nil)
		count += n
		b.position += int64(n)
		if n > 0 {
			b.trouble.cleared()
		}
		switch {
		case err != nil:
			b.close()
			if err := b.trouble.after(ctx, err); err != nil {
				return count, false, err
			}
		case ended:
			b.close()
			// With no length to go by, the end of the stream is the end of
			// the file.
			if whole < 0 {
				return count, true, nil
			}
			if b.position < whole {
				cut := fmt.Errorf("the stream ended at byte %d of %d", b.position, whole)
				if err := b.trouble.after(ctx, cut); err != nil {
					return count, false, err
				}
			}
		}
	}
	return count, b.whole >= 0 && b.position >= b.whole, nil
}

// connect opens a new link where the last one left off.
func (b *bytesFile) connect(ctx context.Context) error {
	stream, err := b.links(ctx)
	if err != nil {
		return err
	}
	next, err := b.fetch.openAt(ctx, stream.URL, stream.Headers, b.position)
	if err != nil {
		return err
	}
	if b.whole < 0 {
		b.whole = next.total
	}
	b.open = next
	return nil
}

func (b *bytesFile) close() {
	if b.open != nil {
		b.open.close()
		b.open = nil
	}
}

// hlsFile is a film served as a playlist of segments: the init segment if
// there is one, then every segment of the best variant, end to end. There is
// no length to know, and a byte count does not say which segment it falls
// in, so the place is kept as "segment:bytes into it".
type hlsFile struct {
	env
	fetch   *fetcher
	links   linker
	trouble trouble
	// first is the playlist the link gave when it was first opened, if it is
	// still to be read.
	first   *fetched
	items   []string
	headers map[string]string
	index   int
	into    int64
	open    *opened
}

func (h *hlsFile) total() int64   { return Unknown }
func (h *hlsFile) cursor() string { return strconv.Itoa(h.index) + ":" + strconv.FormatInt(h.into, 10) }

func (h *hlsFile) start(ctx context.Context, offset int64, cursor string) (int64, error) {
	h.close()
	for len(h.items) == 0 {
		if err := h.load(ctx); err != nil {
			if err := h.trouble.after(ctx, err); err != nil {
				return 0, err
			}
		}
	}
	h.index, h.into = 0, 0
	if cursor == "" || offset <= 0 {
		return 0, nil
	}
	index, into, ok := h.place(cursor)
	if !ok {
		return 0, nil
	}
	h.index, h.into = index, into
	return offset, nil
}

// place reads a cursor, if it names a place in this playlist.
func (h *hlsFile) place(cursor string) (index int, into int64, ok bool) {
	item, bytes, found := strings.Cut(cursor, ":")
	if !found {
		return 0, 0, false
	}
	index, err := strconv.Atoi(item)
	if err != nil || index < 0 || index > len(h.items) {
		return 0, 0, false
	}
	into, err = strconv.ParseInt(bytes, 10, 64)
	if err != nil || into < 0 {
		return 0, 0, false
	}
	return index, into, true
}

// load reads the playlist, through a new link unless the first is still in
// hand, and takes the addresses it lists.
func (h *hlsFile) load(ctx context.Context) error {
	text := h.first
	h.first = nil
	if text == nil {
		stream, err := h.links(ctx)
		if err != nil {
			return err
		}
		if text, err = h.fetch.text(ctx, stream.URL, stream.Headers); err != nil {
			return err
		}
	}
	list, _, err := mediaPlaylist(ctx, h.fetch, text)
	if err != nil {
		return err
	}
	switch {
	case list.encrypted:
		return fail("This stream is encrypted, and cannot be saved")
	case list.ranged:
		return fail("This kind of stream cannot be saved yet")
	case !list.ended:
		return fail("The portal gave a live stream where a file was expected")
	case len(list.segments) == 0:
		return errors.New("the playlist lists nothing")
	}
	h.headers = text.headers
	h.items = h.items[:0:0]
	if list.init != "" {
		h.items = append(h.items, list.init)
	}
	for _, s := range list.segments {
		h.items = append(h.items, s.url)
	}
	return nil
}

// mediaPlaylist reads text as a list of segments: its own, or its best
// variant's, fetched with the same headers. from is the address the list of
// segments came from.
func mediaPlaylist(ctx context.Context, fetch *fetcher, text *fetched) (list playlist, from string, err error) {
	list, ok := parsePlaylist(text.body, text.url)
	if !ok {
		return playlist{}, "", errors.New("the link gave no playlist")
	}
	from = text.url
	if list.master {
		best, ok := list.best()
		if !ok {
			return playlist{}, "", errors.New("the playlist lists nothing")
		}
		media, err := fetch.text(ctx, best.url, text.headers)
		if err != nil {
			return playlist{}, "", err
		}
		if list, ok = parsePlaylist(media.body, media.url); !ok {
			return playlist{}, "", errors.New("the link gave no playlist")
		}
		from = media.url
	}
	if list.master {
		return playlist{}, "", errors.New("a playlist of playlists of playlists")
	}
	return list, from, nil
}

func (h *hlsFile) fill(ctx context.Context, into []byte) (int, bool, error) {
	count := 0
	failures := 0
	for count < len(into) {
		if h.index >= len(h.items) {
			return count, true, nil
		}
		if h.open == nil {
			next, err := h.fetch.openAt(ctx, h.items[h.index], h.headers, h.into)
			if err != nil {
				// Segment links can go stale along with the one they came from.
				if failures++; failures%3 == 0 {
					if err := h.refresh(ctx); err != nil {
						return count, false, err
					}
				}
				if err := h.trouble.after(ctx, err); err != nil {
					return count, false, err
				}
				continue
			}
			h.open = next
		}
		n, ended, err := h.open.read(into[count:], nil)
		count += n
		h.into += int64(n)
		if n > 0 {
			h.trouble.cleared()
		}
		switch {
		case err != nil:
			h.close()
			if err := h.trouble.after(ctx, err); err != nil {
				return count, false, err
			}
		case ended:
			h.close()
			h.index++
			h.into = 0
		}
	}
	return count, h.index >= len(h.items), nil
}

// refresh reads the playlist again from a new link, and takes its addresses
// if it lists the same segments. It fails only where there is no going on.
func (h *hlsFile) refresh(ctx context.Context) error {
	before := h.items
	if err := h.load(ctx); err != nil {
		var over *failed
		if errors.As(err, &over) {
			return err
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
		h.log(fmt.Sprintf("reading the playlist again: %v", err))
	}
	if len(h.items) != len(before) {
		h.items = before
	}
	return nil
}

func (h *hlsFile) close() {
	if h.open != nil {
		h.open.close()
		h.open = nil
	}
}

// liveSource is a channel, until endsAt by the clock. Whatever the channel
// sends is the recording: a stream of bytes as it comes, or a live
// playlist's segments as each appears. It never gives up before the time is
// up, since the next minute of a programme may still be had; a gap is better
// than no end.
//
// endsAt is asked each time, so the end can be brought forward while the
// recording runs; wake then makes a read that is waiting notice.
type liveSource struct {
	env
	fetch    *fetcher
	links    linker
	endsAt   func() time.Time
	open     *opened
	release  func()
	segments *liveSegments
	failures int

	// waiting is what wake hangs up on: whatever is being waited for on the
	// network at this moment.
	mu      sync.Mutex
	waiting map[int]context.CancelFunc
	serial  int
}

func (l *liveSource) total() int64   { return Unknown }
func (l *liveSource) cursor() string { return "" }

// wake stops whatever is being waited for on the channel, so that a changed
// endsAt is seen now and not when the channel next sends something. What was
// read stays read. Safe from any goroutine.
func (l *liveSource) wake() {
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, cancel := range l.waiting {
		cancel()
	}
}

// attend is ctx as wake can end it, and what lets go of it.
func (l *liveSource) attend(ctx context.Context) (context.Context, func()) {
	ctx, cancel := context.WithCancel(ctx)
	l.mu.Lock()
	if l.waiting == nil {
		l.waiting = map[int]context.CancelFunc{}
	}
	l.serial++
	id := l.serial
	l.waiting[id] = cancel
	l.mu.Unlock()
	return ctx, func() {
		l.mu.Lock()
		delete(l.waiting, id)
		l.mu.Unlock()
		cancel()
	}
}

func (l *liveSource) over() bool { return !l.now().Before(l.endsAt()) }

// start: a channel has no place to go back to: what comes next goes wherever
// the file has got to.
func (l *liveSource) start(_ context.Context, offset int64, _ string) (int64, error) {
	return offset, nil
}

func (l *liveSource) fill(ctx context.Context, into []byte) (int, bool, error) {
	count := 0
	began := l.now()
	// What has been read is sent on after a while even if the part is not
	// full, so that a slow channel's recording is not all in one basket.
	due := func() bool { return l.now().Sub(began) >= l.t.liveFlushAfter }
	for count < len(into) {
		if l.over() {
			return count, true, nil
		}
		if count > 0 && due() {
			break
		}
		n, ended, err := l.step(ctx, into[count:], due)
		count += n
		if ended {
			return count, true, nil
		}
		if err == nil {
			continue
		}
		var stop *failed
		switch {
		case ctx.Err() != nil:
			return count, false, ctx.Err()
		case errors.As(err, &stop):
			return count, false, err
		}
		l.closeStream()
		// Whatever went wrong, the next try is through a new link.
		if l.segments != nil {
			l.segments.stale = true
		}
		if l.over() {
			// Woken to be told the time is up: nothing went wrong.
			continue
		}
		l.failures++
		l.log(fmt.Sprintf("recording: %v (failure %d)", err, l.failures))
		if err := l.pause(ctx, l.t.backoff(l.failures-1)); err != nil {
			return count, false, err
		}
	}
	return count, false, nil
}

// step does the next thing the recording needs: reads from the stream that
// is open, or opens the next. ended says the channel's playlist is over.
func (l *liveSource) step(ctx context.Context, into []byte, due func() bool) (n int, ended bool, err error) {
	list := l.segments
	switch {
	case l.open != nil:
		n, done, err := l.open.read(into, func() bool { return !l.over() && !due() })
		if n > 0 {
			l.failures = 0
		}
		if done || err != nil {
			l.closeStream()
			// A segment ends; a channel's own stream should not.
			if list == nil {
				if err == nil {
					err = errors.New("the channel's stream ended")
				}
				return n, false, err
			}
		}
		return n, false, nil
	case list == nil || list.stale:
		return 0, false, l.connect(ctx)
	}
	attended, release := l.attend(ctx)
	next, err := list.next(attended)
	switch {
	case err != nil:
		release()
		return 0, false, err
	case next == "" && list.ended:
		release()
		return 0, true, nil
	case next == "":
		release()
		return 0, false, l.sleep(ctx, min(list.wait(), l.t.slice))
	}
	open, err := l.fetch.openAt(attended, next, list.headers, 0)
	if err != nil {
		release()
		return 0, false, err
	}
	l.open, l.release = open, release
	return 0, false, nil
}

// pause waits, but not past the end of the recording, wherever that has
// moved to.
func (l *liveSource) pause(ctx context.Context, d time.Duration) error {
	until := l.now().Add(d)
	for {
		left := until.Sub(l.now())
		if left <= 0 || l.over() {
			return nil
		}
		if err := l.sleep(ctx, min(l.t.slice, left)); err != nil {
			return err
		}
	}
}

// connect opens a new link: the channel's bytes, or its playlist.
func (l *liveSource) connect(ctx context.Context) error {
	attended, release := l.attend(ctx)
	stream, err := l.links(attended)
	if err != nil {
		release()
		if ctx.Err() == nil && attended.Err() != nil {
			return errors.New("woken while asking for a link")
		}
		return err
	}
	found, err := l.fetch.sniff(attended, stream.URL, stream.Headers, 0)
	if err != nil {
		release()
		return err
	}
	if found.open != nil {
		l.open, l.release = found.open, release
		return nil
	}
	defer release()
	text := found.text
	if text == nil {
		if text, err = l.fetch.text(attended, stream.URL, stream.Headers); err != nil {
			return err
		}
	}
	if l.segments == nil {
		l.segments = &liveSegments{env: l.env, fetch: l.fetch, last: -1}
	}
	return l.segments.adopt(attended, text)
}

func (l *liveSource) closeStream() {
	if l.open != nil {
		l.open.close()
		l.release()
		l.open, l.release = nil, nil
	}
}

func (l *liveSource) close() { l.closeStream() }

// liveSegments is a live playlist, read again and again: each segment it
// lists is handed out once, in order, however many times it is listed.
type liveSegments struct {
	env
	fetch       *fetcher
	url         string
	headers     map[string]string
	queue       []string
	last        int64
	init        string
	readAgainAt time.Time
	// ended: the playlist said it is over: what is queued is the last of it.
	ended bool
	// stale: something would not read; the playlist is to be had through a
	// new link before it is read again.
	stale bool
}

// adopt takes a playlist just fetched through a new link.
func (s *liveSegments) adopt(ctx context.Context, text *fetched) error {
	s.stale = false
	s.headers = text.headers
	return s.take(ctx, text)
}

// wait is how long until the playlist is worth reading again.
func (s *liveSegments) wait() time.Duration {
	return max(time.Millisecond, s.readAgainAt.Sub(s.now()))
}

// next is the next segment not yet handed out, reading the playlist again if
// it is time; "" if there is none yet.
func (s *liveSegments) next(ctx context.Context) (string, error) {
	if len(s.queue) == 0 {
		if s.ended || s.now().Before(s.readAgainAt) {
			return "", nil
		}
		if s.url == "" {
			return "", errors.New("no playlist has been read")
		}
		text, err := s.fetch.text(ctx, s.url, s.headers)
		if err != nil {
			return "", err
		}
		if err := s.take(ctx, text); err != nil {
			return "", err
		}
		if len(s.queue) == 0 {
			return "", nil
		}
	}
	next := s.queue[0]
	s.queue = s.queue[1:]
	return next, nil
}

func (s *liveSegments) take(ctx context.Context, text *fetched) error {
	list, from, err := mediaPlaylist(ctx, s.fetch, &fetched{url: text.url, body: text.body, headers: s.headers})
	if err != nil {
		return err
	}
	switch {
	case list.encrypted:
		return fail("This channel is encrypted, and cannot be recorded")
	case list.ranged:
		return fail("This kind of stream cannot be recorded yet")
	}
	s.url = from
	if list.init != "" && list.init != s.init {
		s.init = list.init
		s.queue = append(s.queue, list.init)
	}
	// A list that has gone back to the start is a stream that was begun
	// again.
	if n := len(list.segments); n > 0 && list.segments[n-1].sequence < s.last {
		s.last = -1
	}
	for _, seg := range list.segments {
		if seg.sequence > s.last {
			s.queue = append(s.queue, seg.url)
			s.last = seg.sequence
		}
	}
	s.ended = list.ended
	again := time.Duration(list.targetSeconds * float64(time.Second) * s.t.reloadShare)
	s.readAgainAt = s.now().Add(max(s.t.reloadSoonest, again))
	return nil
}
