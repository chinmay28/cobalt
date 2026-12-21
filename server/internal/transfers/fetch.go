package transfers

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync/atomic"
	"time"

	"github.com/chinmay28/cobalt/server/internal/relay"
)

const (
	// sniffLength is how much of a link's answer is looked at to tell what
	// it is: what relay.Sniff wants.
	sniffLength = 1024
	// playlistLimit is the most of a playlist that is read.
	playlistLimit = 2 << 20
)

// httpStatus is a stream server that answered, with a status that is no use.
type httpStatus struct{ code int }

func (e *httpStatus) Error() string { return "HTTP " + strconv.Itoa(e.code) }

// fetched is a playlist as fetched: where from, after any redirect, and with
// which headers.
type fetched struct {
	url     string
	body    string
	headers map[string]string
}

// sniffed is what a link turned out to give: bytes, already open, or a
// playlist. For a playlist asked for from part-way in, text is nil: part of a
// playlist is no use, and whoever wants it fetches it whole.
type sniffed struct {
	open *opened
	text *fetched
}

// opened is an answer whose body is still to be read. Whoever holds one
// closes it.
type opened struct {
	res    *http.Response
	cancel context.CancelFunc
	// idle hangs up on a stream that has brought nothing for idleFor, and
	// stalled says that it did.
	idle    *time.Timer
	idleFor time.Duration
	stalled *atomic.Bool
	onRead  func(int)
	// head is what was read of the body to tell what it is, still to be
	// given out.
	head []byte
	// total is the whole length of what this is an answer for, or Unknown
	// when the server did not say.
	total int64
}

func (o *opened) code() int { return o.res.StatusCode }

// url is the address that answered, after any redirect.
func (o *opened) url() string { return o.res.Request.URL.String() }

func (o *opened) header(name string) string { return o.res.Header.Get(name) }

// next reads once: from what was looked at ahead, then from the connection.
func (o *opened) next(into []byte) (int, error) {
	if len(o.head) > 0 {
		n := copy(into, o.head)
		o.head = o.head[n:]
		return n, nil
	}
	n, err := o.res.Body.Read(into)
	if n > 0 {
		o.idle.Reset(o.idleFor)
	}
	return n, err
}

// read reads into into until it is full, the body ends, the connection
// fails, or more, asked after each read, says to stop. It reports how many
// bytes were read, whether the body ended, and why it stopped short if the
// connection failed. It blocks; cancelling the context the answer was asked
// for with makes it fail.
func (o *opened) read(into []byte, more func() bool) (count int, ended bool, err error) {
	for count < len(into) {
		n, err := o.next(into[count:])
		count += n
		if n > 0 && o.onRead != nil {
			o.onRead(n)
		}
		if errors.Is(err, io.EOF) {
			return count, true, nil
		}
		if err != nil {
			return count, false, o.why(err)
		}
		if more != nil && !more() {
			break
		}
	}
	return count, false, nil
}

// skip reads past n bytes.
func (o *opened) skip(n int64) error {
	scratch := make([]byte, 64<<10)
	for left := n; left > 0; {
		got, err := o.next(scratch[:min(left, int64(len(scratch)))])
		left -= int64(got)
		if errors.Is(err, io.EOF) && left > 0 {
			return fmt.Errorf("the stream ended before byte %d", n)
		}
		if err != nil && !errors.Is(err, io.EOF) {
			return o.why(err)
		}
	}
	return nil
}

// peek reads the first n bytes of the body without taking them: fewer if
// the body is shorter.
func (o *opened) peek(n int) ([]byte, error) {
	head := make([]byte, n)
	got, err := io.ReadFull(o.res.Body, head)
	o.idle.Reset(o.idleFor)
	o.head = head[:got]
	if err != nil && !errors.Is(err, io.EOF) && !errors.Is(err, io.ErrUnexpectedEOF) {
		return nil, o.why(err)
	}
	return o.head, nil
}

// text is the body as text, up to limit bytes of it.
func (o *opened) text(limit int) (string, error) {
	var all []byte
	scratch := make([]byte, 16<<10)
	for len(all) < limit {
		n, err := o.next(scratch[:min(len(scratch), limit-len(all))])
		all = append(all, scratch[:n]...)
		if errors.Is(err, io.EOF) {
			break
		}
		if err != nil {
			return "", o.why(err)
		}
	}
	return string(all), nil
}

// close hangs up. Closing twice is fine.
func (o *opened) close() {
	o.idle.Stop()
	o.cancel()
	o.res.Body.Close()
}

// why is the error a failed read is reported as.
func (o *opened) why(err error) error {
	if o.stalled.Load() {
		return errStalled
	}
	return bare(err)
}

// errStalled is a stream that was hung up on for bringing nothing.
var errStalled = errors.New("the stream server stopped answering")

// bare is err without the address it was for: a link carries a token, and an
// error ends up in a log.
func bare(err error) error {
	var with *url.Error
	if errors.As(err, &with) && with.Err != nil {
		return with.Err
	}
	return err
}

// fetcher is the portal's stream server, read the few ways saving needs.
// onRead is told of the bytes of a file or a channel as they arrive, a read
// at a time; not of playlists, nor of what is read past.
type fetcher struct {
	client *http.Client
	// idleFor is how long a stream may bring nothing before it is hung up
	// on: there is no limit on the whole request, since a film takes as long
	// as it takes.
	idleFor time.Duration
	onRead  func(int)
}

// get starts a GET, from byte from on if that is over 0. Any status comes
// back; only no answer fails.
func (f *fetcher) get(ctx context.Context, address string, headers map[string]string, from int64) (*opened, error) {
	limited, cancel := context.WithCancel(ctx)
	req, err := http.NewRequestWithContext(limited, http.MethodGet, address, nil)
	if err != nil || (req.URL.Scheme != "http" && req.URL.Scheme != "https") || req.URL.Host == "" {
		cancel()
		return nil, errors.New("the portal gave something that is not a link")
	}
	for name, value := range headers {
		req.Header.Set(name, value)
	}
	// Asked for as it is: a compressed answer hides its length.
	req.Header.Set("Accept-Encoding", "identity")
	if from > 0 {
		req.Header.Set("Range", "bytes="+strconv.FormatInt(from, 10)+"-")
	}
	stalled := new(atomic.Bool)
	idle := time.AfterFunc(f.idleFor, func() {
		stalled.Store(true)
		cancel()
	})
	res, err := f.client.Do(req)
	if err != nil {
		idle.Stop()
		cancel()
		switch {
		case ctx.Err() != nil:
			return nil, ctx.Err()
		case stalled.Load():
			return nil, errStalled
		}
		return nil, bare(err)
	}
	idle.Reset(f.idleFor)
	return &opened{res: res, cancel: cancel, idle: idle, idleFor: f.idleFor, stalled: stalled, onRead: f.onRead, total: Unknown}, nil
}

// openAt opens address with its body standing at byte at, whether or not the
// server does ranges.
func (f *fetcher) openAt(ctx context.Context, address string, headers map[string]string, at int64) (*opened, error) {
	o, err := f.get(ctx, address, headers, at)
	if err != nil {
		return nil, err
	}
	if err := f.settle(o, at); err != nil {
		return nil, err
	}
	return o, nil
}

// settle checks that o is an answer with a body, and leaves that body
// standing at byte at: a server that ignored the range sent the whole file,
// and the front of it is read past. It closes o and fails if not.
func (f *fetcher) settle(o *opened, at int64) error {
	err := func() error {
		switch o.code() {
		case http.StatusPartialContent:
			rng := strings.TrimSpace(strings.TrimPrefix(o.header("Content-Range"), "bytes"))
			first, _, _ := strings.Cut(rng, "-")
			start, err := strconv.ParseInt(strings.TrimSpace(first), 10, 64)
			if err != nil || start != at {
				return fmt.Errorf("asked for byte %d, was sent %q", at, rng)
			}
			o.total = Unknown
			if _, size, ok := strings.Cut(rng, "/"); ok {
				if total, err := strconv.ParseInt(strings.TrimSpace(size), 10, 64); err == nil {
					o.total = total
				}
			}
			return nil
		case http.StatusOK:
			o.total = Unknown
			if o.res.ContentLength >= 0 {
				o.total = o.res.ContentLength
			}
			if at > 0 {
				return o.skip(at)
			}
			return nil
		}
		return &httpStatus{code: o.code()}
	}()
	if err != nil {
		o.close()
	}
	return err
}

// text fetches a playlist.
func (f *fetcher) text(ctx context.Context, address string, headers map[string]string) (*fetched, error) {
	o, err := f.get(ctx, address, headers, 0)
	if err != nil {
		return nil, err
	}
	defer o.close()
	if o.code() < 200 || o.code() > 299 {
		return nil, &httpStatus{code: o.code()}
	}
	body, err := o.text(playlistLimit)
	if err != nil {
		return nil, err
	}
	return &fetched{url: o.url(), body: body, headers: headers}, nil
}

// sniff opens a link and looks at what it gives. A playlist says so in its
// first line, its type or its name (relay.Sniff, so that what plays as a
// playlist is saved as one); anything else is the bytes themselves, left
// open at byte at.
func (f *fetcher) sniff(ctx context.Context, address string, headers map[string]string, at int64) (sniffed, error) {
	o, err := f.get(ctx, address, headers, at)
	if err != nil {
		return sniffed{}, err
	}
	if o.code() < 200 || o.code() > 299 {
		o.close()
		return sniffed{}, &httpStatus{code: o.code()}
	}
	head, err := o.peek(sniffLength)
	if err != nil {
		o.close()
		return sniffed{}, err
	}
	if relay.Sniff(head, o.header("Content-Type"), o.url()) != relay.HLS {
		if err := f.settle(o, at); err != nil {
			return sniffed{}, err
		}
		return sniffed{open: o}, nil
	}
	defer o.close()
	if at > 0 {
		return sniffed{}, nil
	}
	body, err := o.text(playlistLimit)
	if err != nil {
		return sniffed{}, err
	}
	return sniffed{text: &fetched{url: o.url(), body: body, headers: headers}}, nil
}
