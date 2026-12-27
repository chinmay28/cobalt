package webdav

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// Info is what a share says about itself.
type Info struct {
	// MaxPartSize is the most bytes one part may hold.
	MaxPartSize int64 `json:"maxPartSize"`
	// Whole says the place does not take a file in parts: the file goes in
	// one piece, and begins again if it is interrupted.
	Whole bool `json:"whole,omitempty"`
}

// Progress is the share's answer to a part, or to the question of how far a
// file has got. It is either Stored, or At an offset.
type Progress struct {
	// Stored says the file is stored. Offset means nothing then.
	Stored bool
	// Offset is how many bytes of the file are on the share, which is where
	// the next part starts. Equal to the file's whole length, every byte is
	// there and the file is being stored: ask again.
	Offset int64
}

// At is the answer "offset bytes of the file are here".
func At(offset int64) Progress { return Progress{Offset: offset} }

// Stored is the answer "the file is stored".
func Stored() Progress { return Progress{Stored: true} }

func (p Progress) String() string {
	if p.Stored {
		return "stored"
	}
	return "at " + strconv.FormatInt(p.Offset, 10)
}

// Unknown is the total to give PutPart and Ask while nobody knows how long
// the file is: it is sent as "*".
const Unknown int64 = -1

const (
	partsHeader  = "Upload-Parts"
	offsetHeader = "Upload-Offset"
	// maxMessage is how much of an answer's body is read for its first line.
	maxMessage = 4096
	// maxDepth is how many folders above the share's own are made for it.
	maxDepth = 8
	// piece is how much of a part is handed to the connection at a time, and
	// so how often its bytes are counted.
	piece = 32 << 10

	// controlWithin bounds the requests that carry nothing: an answer is
	// seconds away or not coming.
	controlWithin = 45 * time.Second
	// partWithin bounds a part: up to 16 MiB over a link that may be poor,
	// and an answer the share may hold back a little while it starts storing
	// the file.
	partWithin = 10 * time.Minute
)

// Client is one share, and the few requests saving a file to it takes.
//
// The contract:
//
//   - A method that fails for the share's or the network's reasons returns an
//     *Error, whose Kind says which; a context that is done returns the
//     context's error instead, and ends the request at once.
//   - Paths are names under the share's folder joined by "/", as people would
//     read them ("Series/Night Shift/Episode 1.mkv"); the client escapes each
//     name. Empty names are skipped.
//   - A part that fails is not quietly sent again: whoever is sending the
//     file needs to know, to ask where the share has got to.
//   - The password goes in the Authorization header and nowhere else: not
//     into an error, nor a log.
//   - A Client is safe for use by many goroutines at once.
type Client struct {
	share Share
	http  *http.Client
}

// New makes a client for share. client carries the requests; http.DefaultClient
// when nil. It should not have a Timeout shorter than a part may take.
func New(share Share, client *http.Client) *Client {
	if client == nil {
		client = http.DefaultClient
	}
	return &Client{share: share, http: client}
}

// Close does nothing: a Client holds nothing between requests. It is there
// so that a Client is used as the other places files are saved to are.
func (c *Client) Close() {}

// Probe asks the share what it is, and makes its folder if it is not there:
// what a Test button does. It fails with NotWebDAV or NoParts for a server
// files cannot be saved to this way.
func (c *Client) Probe(ctx context.Context) (Info, error) {
	base, err := c.base()
	if err != nil {
		return Info{}, err
	}
	a, err := c.send(ctx, http.MethodOptions, base, controlWithin, "", nil, nil)
	if err != nil {
		return Info{}, err
	}
	if err := refusal(a); err != nil {
		return Info{}, err
	}
	if a.header.Get("DAV") == "" {
		return Info{}, fail(NotWebDAV)
	}
	max, ok := maxSize(a.header.Get(partsHeader))
	if !ok {
		return Info{}, fail(NoParts)
	}
	if err := c.ensure(ctx, base, 0); err != nil {
		return Info{}, err
	}
	return Info{MaxPartSize: max}, nil
}

// Mkdirs makes folders, one inside the next, under the share's folder (which
// it makes too, if it has to). Those already there are left as they are.
func (c *Client) Mkdirs(ctx context.Context, folders []string) error {
	at, err := c.base()
	if err != nil {
		return err
	}
	if err := c.ensure(ctx, at, 0); err != nil {
		return err
	}
	for _, name := range folders {
		if name == "" {
			continue
		}
		at = at.child(name)
		a, err := c.send(ctx, "MKCOL", at, controlWithin, "", nil, nil)
		if err != nil {
			return err
		}
		switch a.code {
		case http.StatusCreated, http.StatusMethodNotAllowed:
			// 405: something is there already, which for a folder is the point.
		case http.StatusConflict, http.StatusForbidden, http.StatusNotFound:
			return fail(NoFolder)
		default:
			if err := refusal(a); err != nil {
				return err
			}
		}
	}
	return nil
}

// PutPart sends part as bytes start until start+len(part) of the file at
// path. total is the file's whole length, or Unknown (any negative number)
// while nobody knows. A part at 0 begins the file again.
//
// The answer is where the share is, whatever it thought of the part: at the
// end of it if it landed, at start if it was discarded, somewhere else if the
// two had lost track of each other.
//
// It panics if part is empty or path names no file: a part holds at least one
// byte, and a file has a name.
func (c *Client) PutPart(ctx context.Context, path string, start int64, part []byte, total int64) (Progress, error) {
	return c.PutPartCounted(ctx, path, start, part, total, nil)
}

// PutPartCounted is PutPart, telling sent of the bytes as they go out, some
// tens of kilobytes at a time and from another goroutine: for showing a
// speed, not for counting what arrived, which only the answer says.
func (c *Client) PutPartCounted(ctx context.Context, path string, start int64, part []byte, total int64, sent func(n int)) (Progress, error) {
	if len(part) == 0 {
		panic("webdav: a part holds at least one byte")
	}
	at, err := c.file(path)
	if err != nil {
		return Progress{}, err
	}
	rng := fmt.Sprintf("bytes %d-%d/%s", start, start+int64(len(part))-1, length(total))
	a, err := c.send(ctx, http.MethodPut, at, partWithin, rng, part, sent)
	if err != nil {
		return Progress{}, err
	}
	return progress(a)
}

// Ask asks how far the file at path has got. If total is given (not Unknown)
// and that is all of it, the share stores it: how a file of unknown length
// ends. A file of that length already stored at path answers Stored.
//
// It panics if path names no file.
func (c *Client) Ask(ctx context.Context, path string, total int64) (Progress, error) {
	at, err := c.file(path)
	if err != nil {
		return Progress{}, err
	}
	a, err := c.send(ctx, http.MethodPut, at, controlWithin, "bytes */"+length(total), nil, nil)
	if err != nil {
		return Progress{}, err
	}
	return progress(a)
}

// Delete gives up the upload to path, and removes the file if one is stored
// there. Neither being there is fine.
//
// It panics if path names no file.
func (c *Client) Delete(ctx context.Context, path string) error {
	at, err := c.file(path)
	if err != nil {
		return err
	}
	a, err := c.send(ctx, http.MethodDelete, at, controlWithin, "", nil, nil)
	if err != nil {
		return err
	}
	if a.code == http.StatusNotFound {
		return nil
	}
	return refusal(a)
}

// ---------------------------------------------------------------------------

// length is a file's whole length as a Content-Range says it.
func length(total int64) string {
	if total < 0 {
		return "*"
	}
	return strconv.FormatInt(total, 10)
}

// answer is what the share said: the status, the headers, and the first line
// of the body.
type answer struct {
	code   int
	header http.Header
	body   string
}

// progress reads the answer to a part or a question.
func progress(a answer) (Progress, error) {
	offset, said := int64(0), false
	if n, err := strconv.ParseInt(strings.TrimSpace(a.header.Get(offsetHeader)), 10, 64); err == nil {
		offset, said = n, true
	}
	switch a.code {
	case http.StatusOK, http.StatusCreated, http.StatusNoContent:
		return Stored(), nil
	case http.StatusAccepted:
		if !said {
			return Progress{}, refused(a.code, "no "+offsetHeader+" in the answer")
		}
		return At(offset), nil
	case http.StatusConflict:
		// A part out of place, or one that was discarded: either way the
		// share says where it is. Without that, 409 is WebDAV's word for a
		// folder that is not there.
		if !said {
			return Progress{}, fail(NoFolder)
		}
		return At(offset), nil
	case http.StatusBadRequest:
		if !said {
			return Progress{}, refused(a.code, a.body)
		}
		return At(offset), nil
	}
	if err := refusal(a); err != nil {
		return Progress{}, err
	}
	return Progress{}, refused(a.code, a.body)
}

// refusal is the error an answer comes to, or nil for 2xx.
func refusal(a answer) error {
	switch {
	case a.code >= 200 && a.code <= 299:
		return nil
	case a.code == http.StatusUnauthorized:
		return fail(WrongPassword)
	case a.code == http.StatusNotFound, a.code == http.StatusMethodNotAllowed:
		return fail(NotWebDAV)
	case a.code == http.StatusRequestEntityTooLarge:
		return fail(TooLarge)
	case a.code == http.StatusLocked:
		return fail(Locked)
	case a.code == http.StatusTooManyRequests:
		return fail(Busy)
	case a.code == http.StatusBadGateway:
		return &Error{Kind: StoreFailed, Message: a.body}
	}
	return refused(a.code, a.body)
}

// ensure makes the folder at at and, if it has to, the ones above it. MKCOL
// makes one level, and says 409 when the level above is missing.
func (c *Client) ensure(ctx context.Context, at place, depth int) error {
	made := func(code int) bool { return code == http.StatusCreated || code == http.StatusMethodNotAllowed }
	a, err := c.send(ctx, "MKCOL", at, controlWithin, "", nil, nil)
	if err != nil {
		return err
	}
	switch {
	case made(a.code):
		return nil
	case a.code == http.StatusConflict:
		parent, ok := at.parent()
		if !ok || depth >= maxDepth {
			return fail(NoFolder)
		}
		if err := c.ensure(ctx, parent, depth+1); err != nil {
			return err
		}
		again, err := c.send(ctx, "MKCOL", at, controlWithin, "", nil, nil)
		if err != nil {
			return err
		}
		if !made(again.code) {
			return fail(NoFolder)
		}
		return nil
	case a.code == http.StatusUnauthorized:
		return fail(WrongPassword)
	case a.code == http.StatusForbidden, a.code == http.StatusNotFound:
		return fail(NoFolder)
	}
	return refusal(a)
}

// place is an address on the share's server: the server, and an escaped path
// with no slash at its end ("" for the root).
type place struct {
	server string // "http://sand.lan:8123"
	path   string // "/dav/Cobalt"
}

func (p place) String() string {
	if p.path == "" {
		return p.server + "/"
	}
	return p.server + p.path
}

func (p place) child(name string) place {
	return place{server: p.server, path: p.path + "/" + escapeSegment(name)}
}

// parent is the folder above, or false at the root.
func (p place) parent() (place, bool) {
	if strings.Trim(p.path, "/") == "" {
		return place{}, false
	}
	return place{server: p.server, path: strings.TrimRight(p.path[:strings.LastIndexByte(p.path, '/')], "/")}, true
}

// base is the share's folder.
func (c *Client) base() (place, error) {
	u, ok := parseAddress(c.share.Folder())
	if !ok {
		return place{}, &Error{Kind: Unreachable, Err: fmt.Errorf("%q is not a web address", strings.TrimSpace(c.share.URL))}
	}
	server := (&url.URL{Scheme: u.Scheme, Host: u.Host}).String()
	// "…/Cobalt/" ends in a slash; names are added in its place.
	return place{server: server, path: strings.TrimRight(u.EscapedPath(), "/")}, nil
}

// file is the address of the file at path under the share's folder.
func (c *Client) file(path string) (place, error) {
	at, err := c.base()
	if err != nil {
		return place{}, err
	}
	named := false
	for _, name := range strings.Split(path, "/") {
		if name == "" {
			continue
		}
		at = at.child(name)
		named = true
	}
	if !named {
		panic("webdav: a file has a name")
	}
	return at, nil
}

// escapeSegment writes one name as one path segment. Everything that would
// end the segment, or that an address may not hold as it stands, is
// percent-encoded as UTF-8; the rest is left as it is: the set a browser (and
// the Android app's client) uses for a path segment.
func escapeSegment(name string) string {
	const hex = "0123456789ABCDEF"
	var b strings.Builder
	for i := 0; i < len(name); i++ {
		ch := name[i]
		if ch <= 0x20 || ch >= 0x7f || strings.IndexByte("\"<>^`{}|/\\?#%", ch) >= 0 {
			b.WriteByte('%')
			b.WriteByte(hex[ch>>4])
			b.WriteByte(hex[ch&0x0f])
			continue
		}
		b.WriteByte(ch)
	}
	return b.String()
}

// send makes one request and reads its answer. contentRange and body are for
// a PUT; sent, if given, is told of the body's bytes as they go out.
func (c *Client) send(ctx context.Context, method string, at place, within time.Duration, contentRange string, body []byte, sent func(int)) (answer, error) {
	limited, cancel := context.WithTimeout(ctx, within)
	defer cancel()

	// Why the request failed, as the caller is to hear it: its own context's
	// error if that is what ended it, else the share being out of reach.
	unreachable := func(err error) error {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		return &Error{Kind: Unreachable, Err: err}
	}

	var reader io.Reader = http.NoBody
	if len(body) > 0 {
		reader = &counted{from: bytes.NewReader(body), sent: sent}
	}
	req, err := http.NewRequestWithContext(limited, method, at.String(), reader)
	if err != nil {
		return answer{}, unreachable(err)
	}
	req.ContentLength = int64(len(body))
	req.SetBasicAuth(c.share.user(), c.share.Password)
	if contentRange != "" {
		req.Header.Set("Content-Range", contentRange)
	}
	if len(body) > 0 {
		req.Header.Set("Content-Type", "application/octet-stream")
	}

	res, err := c.http.Do(req)
	if err != nil {
		return answer{}, unreachable(err)
	}
	defer res.Body.Close()
	text, err := io.ReadAll(io.LimitReader(res.Body, maxMessage))
	if err != nil {
		return answer{}, unreachable(err)
	}
	// What is left of a short answer is read past, so the connection can be
	// used again; a long one is hung up on.
	_, _ = io.Copy(io.Discard, io.LimitReader(res.Body, 16*maxMessage))

	line, _, _ := strings.Cut(strings.TrimSpace(string(text)), "\n")
	return answer{code: res.StatusCode, header: res.Header, body: strings.TrimSpace(line)}, nil
}

// counted is a part's bytes, read a piece at a time so that each piece can be
// counted as it goes.
type counted struct {
	from io.Reader
	sent func(int)
}

func (c *counted) Read(p []byte) (int, error) {
	if len(p) > piece {
		p = p[:piece]
	}
	n, err := c.from.Read(p)
	if n > 0 && c.sent != nil {
		c.sent(n)
	}
	return n, err
}

// maxSize reads "max-size=67108864", among whatever else the header comes to
// say.
func maxSize(header string) (int64, bool) {
	for _, field := range strings.FieldsFunc(header, func(r rune) bool { return r == ',' || r == ';' }) {
		value, ok := strings.CutPrefix(strings.TrimSpace(field), "max-size=")
		if !ok {
			continue
		}
		n, err := strconv.ParseInt(strings.TrimSpace(value), 10, 64)
		if err != nil || n <= 0 {
			return 0, false
		}
		return n, true
	}
	return 0, false
}

// takesParts asks the share whether it takes a file in parts, and nothing
// else: no folder is made.
func (c *Client) takesParts(ctx context.Context) (bool, error) {
	base, err := c.base()
	if err != nil {
		return false, err
	}
	a, err := c.send(ctx, http.MethodOptions, base, controlWithin, "", nil, nil)
	if err != nil {
		return false, err
	}
	if err := refusal(a); err != nil {
		return false, err
	}
	_, ok := maxSize(a.header.Get(partsHeader))
	return ok, nil
}

// move gives the file at from the name at to, over whatever has it.
func (c *Client) move(ctx context.Context, from, to string) error {
	source, err := c.file(from)
	if err != nil {
		return err
	}
	dest, err := c.file(to)
	if err != nil {
		return err
	}
	limited, cancel := context.WithTimeout(ctx, controlWithin)
	defer cancel()
	req, err := http.NewRequestWithContext(limited, "MOVE", source.String(), http.NoBody)
	if err != nil {
		return &Error{Kind: Unreachable, Err: err}
	}
	req.SetBasicAuth(c.share.user(), c.share.Password)
	req.Header.Set("Destination", dest.String())
	req.Header.Set("Overwrite", "T")
	res, err := c.http.Do(req)
	if err != nil {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		return &Error{Kind: Unreachable, Err: err}
	}
	defer res.Body.Close()
	text, _ := io.ReadAll(io.LimitReader(res.Body, maxMessage))
	line, _, _ := strings.Cut(strings.TrimSpace(string(text)), "\n")
	a := answer{code: res.StatusCode, header: res.Header, body: strings.TrimSpace(line)}
	switch a.code {
	case http.StatusConflict:
		return fail(NoFolder)
	case http.StatusForbidden:
		return fail(Denied)
	case http.StatusInsufficientStorage:
		return fail(Full)
	case http.StatusNotFound, http.StatusMethodNotAllowed, http.StatusNotImplemented:
		return refused(a.code, "this server would not give the file its name once it had it")
	}
	return refusal(a)
}

// stream sends one PUT of the file at at whose body is read from body until
// it ends: total bytes, or however many there turn out to be when total is
// Unknown. It has no time limit of its own; ctx ends it.
func (c *Client) stream(ctx context.Context, at place, body io.Reader, total int64) (answer, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodPut, at.String(), body)
	if err != nil {
		return answer{}, err
	}
	if total >= 0 {
		req.ContentLength = total
	} else {
		req.ContentLength = -1
	}
	req.SetBasicAuth(c.share.user(), c.share.Password)
	req.Header.Set("Content-Type", "application/octet-stream")
	res, err := c.http.Do(req)
	if err != nil {
		return answer{}, err
	}
	defer res.Body.Close()
	text, _ := io.ReadAll(io.LimitReader(res.Body, maxMessage))
	line, _, _ := strings.Cut(strings.TrimSpace(string(text)), "\n")
	return answer{code: res.StatusCode, header: res.Header, body: strings.TrimSpace(line)}, nil
}
