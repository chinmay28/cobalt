package webdav

import (
	"context"
	"errors"
	"io"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

// wholePart is the most a part holds on its way into a file sent whole. The
// parts are only how the file is handed over, so the size is the sender's.
const wholePart = 16 << 20

// Whole is a WebDAV share that does not take a file in parts: a NAS, or any
// server that speaks plain WebDAV. The file goes in one PUT, whose body is
// fed a part at a time as the parts are given.
//
// The contract is Client's, as far as one request for one file allows:
//
//   - The file is sent under another name, ".name.part", and given its own
//     with a MOVE once the server has all of it: a server may keep what it
//     had of a PUT that was cut off, and a file with a film's name is a
//     whole film.
//   - A part at 0 begins the file: whatever was on its way is given up, and
//     a new PUT is opened. A part anywhere else is taken only where the PUT
//     has got to; otherwise the answer says where that is.
//   - A file whose PUT was interrupted is not carried on with: nothing of it
//     is kept here, so the answer to Ask is At(0), and it begins again.
//   - The file is stored when its last byte has gone and the server has
//     said so: after the part that completes a known length, or when Ask is
//     given the length a file of unknown length came to.
//   - The offsets are what has been handed to the server, not what it has
//     confirmed: a plain server confirms nothing until the end.
//   - Close gives up a PUT that is under way. A Whole must be closed.
//
// A Whole is for one sender at a time, though its methods may be called from
// different goroutines.
type Whole struct {
	c *Client

	mu   sync.Mutex
	open *put
}

// put is one PUT under way.
type put struct {
	path   string
	offset int64
	total  int64
	body   *io.PipeWriter
	cancel context.CancelFunc
	// done gets the server's answer, or why there was none, once.
	done chan putResult
}

type putResult struct {
	a   answer
	err error
}

// NewWhole makes a sender to share. client carries the requests;
// http.DefaultClient when nil. It must have no Timeout: a film takes as long
// as it takes.
func NewWhole(share Share, client *http.Client) *Whole {
	return &Whole{c: New(share, client)}
}

// Probe asks the server whether it is a WebDAV share, and makes the share's
// folder if it is not there.
func (w *Whole) Probe(ctx context.Context) (Info, error) {
	base, err := w.c.base()
	if err != nil {
		return Info{}, err
	}
	a, err := w.c.send(ctx, http.MethodOptions, base, controlWithin, "", nil, nil)
	if err != nil {
		return Info{}, err
	}
	if err := refusal(a); err != nil {
		return Info{}, err
	}
	if a.header.Get("DAV") == "" {
		return Info{}, fail(NotWebDAV)
	}
	if err := w.c.ensure(ctx, base, 0); err != nil {
		return Info{}, err
	}
	return Info{MaxPartSize: wholePart, Whole: true}, nil
}

// Mkdirs makes folders, one inside the next, under the share's folder.
func (w *Whole) Mkdirs(ctx context.Context, folders []string) error {
	return w.c.Mkdirs(ctx, folders)
}

// PutPartCounted hands part to the PUT of the file at path. See Whole.
//
// It panics if part is empty or path names no file.
func (w *Whole) PutPartCounted(ctx context.Context, path string, start int64, part []byte, total int64, sent func(n int)) (Progress, error) {
	if len(part) == 0 {
		panic("webdav: a part holds at least one byte")
	}
	if _, err := w.c.file(path); err != nil {
		return Progress{}, err
	}
	w.mu.Lock()
	defer w.mu.Unlock()
	if start == 0 {
		w.abandon()
		w.open = w.begin(path, total)
	}
	p := w.open
	if p == nil || p.path != path {
		return At(0), nil
	}
	if p.offset != start {
		return At(p.offset), nil
	}
	if err := w.feed(ctx, p, part, sent); err != nil {
		return Progress{}, err
	}
	if p.total >= 0 && p.offset >= p.total {
		return w.finish(ctx, p)
	}
	return At(p.offset), nil
}

// Ask says how far the file at path has got. Given the length a file under
// way has come to, it ends the PUT and waits for the server to store the
// file; with nothing under way, a file of that length already on the share
// answers Stored.
//
// It panics if path names no file.
func (w *Whole) Ask(ctx context.Context, path string, total int64) (Progress, error) {
	at, err := w.c.file(path)
	if err != nil {
		return Progress{}, err
	}
	w.mu.Lock()
	defer w.mu.Unlock()
	if p := w.open; p != nil && p.path == path {
		if total >= 0 && p.offset == total {
			return w.finish(ctx, p)
		}
		return At(p.offset), nil
	}
	if total < 0 {
		return At(0), nil
	}
	a, err := w.c.send(ctx, http.MethodHead, at, controlWithin, "", nil, nil)
	if err != nil {
		return Progress{}, err
	}
	switch {
	case a.code == http.StatusUnauthorized:
		return Progress{}, fail(WrongPassword)
	case a.code >= 500 || a.code == http.StatusTooManyRequests:
		return Progress{}, refusal(a)
	case a.code != http.StatusOK:
		return At(0), nil
	}
	if n, err := strconv.ParseInt(a.header.Get("Content-Length"), 10, 64); err == nil && n == total {
		return Stored(), nil
	}
	return At(0), nil
}

// Delete gives up the PUT to path, if one is under way, and removes what is
// there of the file: on its way, or stored.
func (w *Whole) Delete(ctx context.Context, path string) error {
	w.mu.Lock()
	if p := w.open; p != nil && p.path == path {
		w.abandon()
	}
	w.mu.Unlock()
	// The one on its way first, and whatever comes of that: it is the file
	// with the film's name that someone would miss.
	partial := w.c.Delete(ctx, partPath(path))
	if err := w.c.Delete(ctx, path); err != nil {
		return err
	}
	if ctx.Err() != nil {
		return partial
	}
	return nil
}

// partPath is where the file at path is kept while it is on its way.
func partPath(path string) string {
	names := strings.Split(strings.TrimRight(path, "/"), "/")
	names[len(names)-1] = "." + names[len(names)-1] + ".part"
	return strings.Join(names, "/")
}

// Close gives up whatever is under way.
func (w *Whole) Close() {
	w.mu.Lock()
	defer w.mu.Unlock()
	w.abandon()
}

// begin opens a PUT for the file at at. Its request outlives the call that
// opened it, so it is not bound to that call's context: Close ends it.
func (w *Whole) begin(path string, total int64) *put {
	// path names a file: PutPartCounted has seen to that.
	at, _ := w.c.file(partPath(path))
	ctx, cancel := context.WithCancel(context.Background())
	reader, writer := io.Pipe()
	p := &put{path: path, total: total, body: writer, cancel: cancel, done: make(chan putResult, 1)}
	go func() {
		a, err := w.c.stream(ctx, at, reader, total)
		// Whatever has not been read never will be.
		reader.CloseWithError(io.ErrClosedPipe)
		p.done <- putResult{a, err}
	}()
	return p
}

// abandon gives up the PUT under way, if there is one. w.mu is held.
func (w *Whole) abandon() {
	p := w.open
	if p == nil {
		return
	}
	w.open = nil
	p.cancel()
	p.body.CloseWithError(context.Canceled)
}

// feed writes part into p's request. A request that ended before taking it
// is the failure: the server said no, or the connection went.
func (w *Whole) feed(ctx context.Context, p *put, part []byte, sent func(int)) error {
	wrote := make(chan error, 1)
	go func() {
		for rest := part; len(rest) > 0; {
			n, err := p.body.Write(rest[:min(len(rest), piece)])
			if n > 0 && sent != nil {
				sent(n)
			}
			if err != nil {
				wrote <- err
				return
			}
			rest = rest[n:]
		}
		wrote <- nil
	}()
	timer := time.NewTimer(partWithin)
	defer timer.Stop()
	select {
	case err := <-wrote:
		if err == nil {
			p.offset += int64(len(part))
			return nil
		}
		// The request ended without taking the part. Why it ended is the
		// reason, and is known by now or about to be.
		var why error = &Error{Kind: Unreachable, Err: err}
		select {
		case r := <-p.done:
			why = ended(r)
		case <-time.After(2 * time.Second):
		}
		w.abandon()
		if ctx.Err() != nil {
			return ctx.Err()
		}
		return why
	case <-ctx.Done():
		// Closing the pipe is what has the write under way return.
		w.abandon()
		<-wrote
		return ctx.Err()
	case <-timer.C:
		w.abandon()
		<-wrote
		return &Error{Kind: Unreachable, Err: errors.New("the share stopped taking the file")}
	}
}

// finish ends p's body and waits for the server to say the file is stored.
func (w *Whole) finish(ctx context.Context, p *put) (Progress, error) {
	p.body.Close()
	timer := time.NewTimer(partWithin)
	defer timer.Stop()
	select {
	case r := <-p.done:
		w.open = nil
		p.cancel()
		if r.err != nil || r.a.code < 200 || r.a.code > 299 {
			return Progress{}, ended(r)
		}
		if err := w.c.move(ctx, partPath(p.path), p.path); err != nil {
			return Progress{}, err
		}
		return Stored(), nil
	case <-ctx.Done():
		w.abandon()
		return Progress{}, ctx.Err()
	case <-timer.C:
		w.abandon()
		return Progress{}, &Error{Kind: Unreachable, Err: errors.New("the share did not say the file was stored")}
	}
}

// ended is the failure a PUT that did not store its file came to.
func ended(r putResult) error {
	if r.err != nil {
		return &Error{Kind: Unreachable, Err: r.err}
	}
	switch r.a.code {
	case http.StatusConflict:
		return fail(NoFolder)
	case http.StatusInsufficientStorage:
		return fail(Full)
	case http.StatusForbidden:
		return fail(Denied)
	case http.StatusLengthRequired:
		return refused(r.a.code, "this server takes no file whose length is not known beforehand, which a recording is")
	}
	if err := refusal(r.a); err != nil {
		return err
	}
	return &Error{Kind: Unreachable, Err: errors.New("the share answered before the file was all sent")}
}
