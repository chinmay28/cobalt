// Package davfake is SAND Harbor's WebDAV share, as far as saving a file in
// parts goes, in memory: the contract in SandHarbor's
// internal/davfs/partial.go, with switches for the things that go wrong on a
// real one.
//
// It is what the tests of webdav and transfers save to, and what the server's
// demo mode listens with, so that saving can be tried with no SAND Harbor at
// hand.
package davfake

import (
	"bytes"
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
)

// Prefix is the path the share is mounted at: folders and files live inside
// it, and anything outside it is not the share.
const Prefix = "/dav/"

// DefaultPassword opens a share made without one.
const DefaultPassword = "open sesame"

const (
	defaultMaxPartSize = 64 << 20
	defaultMaxUploads  = 8
	defaultIdle        = 30 * time.Minute
)

// Fault is what to do with a part, in place of taking it.
type Fault int

const (
	// Discard refuses the part as cut short: 400, and the share is where it
	// was.
	Discard Fault = iota + 1
	// Drop hangs up without an answer, having taken nothing.
	Drop
	// LoseAnswer takes the part, and hangs up before answering: the answer
	// that got lost.
	LoseAnswer
)

// Seen is one request the share has seen.
type Seen struct {
	Method string
	// Path is the path on the share, without Prefix: "/Cobalt/film.mkv".
	Path string
	// ContentRange is the request's Content-Range; "" if it had none.
	ContentRange string
	// BodySize is how many bytes the request carried.
	BodySize int64
}

// Options are how a share is made. The zero value is a share as SAND Harbor
// runs one: DefaultPassword, 64 MiB parts, eight files in parts at once, and
// no limit on what it holds.
type Options struct {
	// Password opens the share. Any user name does. DefaultPassword when empty.
	Password string
	// MaxPartSize is the most one part may hold; 64 MiB when zero.
	MaxPartSize int64
	// Capacity is the most bytes the share holds, stored files and uploads
	// under way together; 0 for no limit. A part that would not fit is
	// answered 507.
	Capacity int64
	// MaxUploads is how many files may be part-way here at once; 8 when zero.
	// One more is answered 429.
	MaxUploads int
	// Idle is how long an upload may go without a part before it is given up
	// on; thirty minutes when zero.
	Idle time.Duration
	// Now is the clock; time.Now when nil.
	Now func() time.Time
}

// Share is the fake share: an http.Handler serving Prefix.
//
// The contract, which is the real share's:
//
//   - Every request needs the password (HTTP Basic, any user name): 401
//     without.
//   - OPTIONS says "DAV" and "Upload-Parts: max-size=N".
//   - MKCOL makes one folder: 201, 405 if something is there, 409 if the
//     folder above is not.
//   - PUT with "Content-Range: bytes a-b/N" (or "/*") is one part. It must
//     start where the upload has got to, or at 0, which begins the file
//     again. 202 with Upload-Offset while more is expected; 201 (204 if it
//     replaced a file) when the last part lands and the file is stored; 409
//     with Upload-Offset for a part out of place; 409 without for a folder
//     that is not there; 400 with Upload-Offset for a part that was
//     discarded or names another length; 400 without for a range that makes
//     no sense; 413 for a part or a file that is too large; 429 for too many
//     uploads; 502 with Upload-Offset when storing failed.
//   - PUT with "Content-Range: bytes */N" and no body is the question: 202
//     with Upload-Offset, or the file is stored if that is all of it; 204 if
//     a file of that length is stored there already.
//   - DELETE gives an upload up and removes what is stored: 204, or 404 if
//     there was nothing.
//   - PUT with no Content-Range stores the whole body, and MOVE gives a
//     stored file the name in Destination: what any WebDAV server does.
//   - GET and HEAD read a stored file, with ranges.
//
// A Share is safe for use by many goroutines at once.
type Share struct {
	password   string
	capacity   int64
	maxUploads int
	idle       time.Duration
	now        func() time.Time

	mu            sync.Mutex
	dav           bool
	takesParts    bool
	maxPartSize   int64
	uploadLimit   int64
	storingAsks   int
	storeFailures int
	answerAll     int
	folders       map[string]bool
	files         map[string][]byte
	uploads       map[string]*upload
	faults        []Fault
	seen          []Seen
}

// upload is one file part-way here.
type upload struct {
	bytes   []byte
	total   int64 // -1 until a part says
	storing bool
	touched time.Time
}

// New makes a share holding nothing but its own root folder.
func New(o Options) *Share {
	s := &Share{
		password:    o.Password,
		capacity:    o.Capacity,
		maxUploads:  o.MaxUploads,
		idle:        o.Idle,
		now:         o.Now,
		dav:         true,
		takesParts:  true,
		maxPartSize: o.MaxPartSize,
		folders:     map[string]bool{"/": true},
		files:       map[string][]byte{},
		uploads:     map[string]*upload{},
	}
	if s.password == "" {
		s.password = DefaultPassword
	}
	if s.maxPartSize <= 0 {
		s.maxPartSize = defaultMaxPartSize
	}
	if s.maxUploads <= 0 {
		s.maxUploads = defaultMaxUploads
	}
	if s.idle <= 0 {
		s.idle = defaultIdle
	}
	if s.now == nil {
		s.now = time.Now
	}
	return s
}

// URL is the address of folder on a share served at server
// ("http://127.0.0.1:8123"), the way a person would type it into Settings:
// "http://127.0.0.1:8123/dav/Cobalt/". With no folder it is the share's own.
func URL(server, folder string) string {
	address := strings.TrimRight(server, "/") + Prefix
	if folder = strings.Trim(folder, "/"); folder != "" {
		address += folder + "/"
	}
	return address
}

// Password is the password that opens the share.
func (s *Share) Password() string { return s.password }

// SetDAV sets whether OPTIONS says this is WebDAV at all.
func (s *Share) SetDAV(yes bool) { s.set(func() { s.dav = yes }) }

// SetTakesParts sets whether the share takes a file in parts.
func (s *Share) SetTakesParts(yes bool) { s.set(func() { s.takesParts = yes }) }

// SetMaxPartSize sets the most one part may hold.
func (s *Share) SetMaxPartSize(n int64) { s.set(func() { s.maxPartSize = n }) }

// SetUploadLimit sets the largest file the share takes; 0 for no limit.
func (s *Share) SetUploadLimit(n int64) { s.set(func() { s.uploadLimit = n }) }

// SetStoringAsks sets how many more times a whole file is answered "still
// being stored" before it is stored.
func (s *Share) SetStoringAsks(n int) { s.set(func() { s.storingAsks = n }) }

// SetStoreFailures sets how many more times storing a whole file fails with
// 502.
func (s *Share) SetStoreFailures(n int) { s.set(func() { s.storeFailures = n }) }

// AnswerAll has every request with the right password answered with status:
// the share refusing everything. 0 puts it back as it was.
func (s *Share) AnswerAll(status int) { s.set(func() { s.answerAll = status }) }

// Fail makes the next parts go wrong, each as said, in order.
func (s *Share) Fail(next ...Fault) { s.set(func() { s.faults = append(s.faults, next...) }) }

// Forget drops every upload under way, as locking the vault does.
func (s *Share) Forget() { s.set(func() { s.uploads = map[string]*upload{} }) }

func (s *Share) set(change func()) {
	s.mu.Lock()
	defer s.mu.Unlock()
	change()
}

// File is a stored file, by its path on the share ("/Cobalt/film.mkv"), and
// whether there is one. The bytes are the share's own: read them, do not
// change them.
func (s *Share) File(path string) ([]byte, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	b, ok := s.files[clean(path)]
	return b, ok
}

// Stored is every stored file's path, sorted.
func (s *Share) Stored() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]string, 0, len(s.files))
	for path := range s.files {
		out = append(out, path)
	}
	sort.Strings(out)
	return out
}

// HasFolder reports whether there is a folder at path.
func (s *Share) HasFolder(path string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.folders[clean(path)]
}

// Put puts a file on the share as if it had been stored before, making the
// folders above it.
func (s *Share) Put(path string, content []byte) {
	s.mu.Lock()
	defer s.mu.Unlock()
	path = clean(path)
	s.mkdirs(parent(path))
	s.files[path] = bytes.Clone(content)
}

// Mkdirs makes a folder and those above it.
func (s *Share) Mkdirs(path string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.mkdirs(clean(path))
}

func (s *Share) mkdirs(path string) {
	at := ""
	for _, name := range strings.Split(path, "/") {
		if name == "" {
			continue
		}
		at += "/" + name
		s.folders[at] = true
	}
}

// Arrived is how many bytes of an upload under way at path have arrived, and
// whether one is under way there.
func (s *Share) Arrived(path string) (int64, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	up, ok := s.uploads[clean(path)]
	if !ok {
		return 0, false
	}
	return int64(len(up.bytes)), true
}

// Used is how many bytes the share holds: stored files and uploads under way.
func (s *Share) Used() int64 {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.used()
}

func (s *Share) used() int64 {
	var n int64
	for _, f := range s.files {
		n += int64(len(f))
	}
	for _, up := range s.uploads {
		n += int64(len(up.bytes))
	}
	return n
}

// Requests is every request so far that was for the share, oldest first.
func (s *Share) Requests() []Seen {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]Seen(nil), s.seen...)
}

// PartSizes is the sizes of the parts that were sent to path, landed or not,
// in order.
func (s *Share) PartSizes(path string) []int64 {
	path = clean(path)
	var out []int64
	for _, r := range s.Requests() {
		if r.Method == http.MethodPut && r.Path == path && r.ContentRange != "" && !strings.HasPrefix(r.ContentRange, "bytes */") {
			out = append(out, r.BodySize)
		}
	}
	return out
}

// ---------------------------------------------------------------------------

// reply is an answer worked out with the lock held, written once it is not.
type reply struct {
	code int
	// offset is the Upload-Offset to say, or -1 for none.
	offset  int64
	message string
	header  map[string]string
	// file is a stored file to send as the body.
	file []byte
	// hangUp ends the connection with no answer.
	hangUp bool
}

func text(code int, message string) reply { return reply{code: code, offset: -1, message: message} }

func status(code int) reply { return reply{code: code, offset: -1} }

func offset(code int, received int64, message string) reply {
	return reply{code: code, offset: received, message: message}
}

// ServeHTTP answers one request as the share would.
func (s *Share) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	rest, ok := strings.CutPrefix(r.URL.Path+"/", Prefix)
	if !ok {
		http.Error(w, "not the share", http.StatusNotFound)
		return
	}
	path := clean(rest)
	header := r.Header.Get("Content-Range")

	// The whole body is taken before the request is looked at, as far as a
	// part may go: what happens to it is decided in one piece.
	s.mu.Lock()
	most := s.maxPartSize
	s.mu.Unlock()
	body, err := io.ReadAll(io.LimitReader(r.Body, most+1))
	cut := err != nil

	s.mu.Lock()
	s.seen = append(s.seen, Seen{Method: r.Method, Path: path, ContentRange: header, BodySize: int64(len(body))})
	out := s.answer(r, path, header, body, cut)
	s.mu.Unlock()

	if out.hangUp {
		// The server closes the connection, and logs nothing for this.
		panic(http.ErrAbortHandler)
	}
	for name, value := range out.header {
		w.Header().Set(name, value)
	}
	if out.offset >= 0 {
		w.Header().Set("Upload-Offset", strconv.FormatInt(out.offset, 10))
	}
	switch {
	case out.file != nil:
		http.ServeContent(w, r, "", time.Time{}, bytes.NewReader(out.file))
	case out.message != "":
		http.Error(w, out.message, out.code)
	default:
		w.WriteHeader(out.code)
	}
}

// answer works out what to say. Call with mu held.
func (s *Share) answer(r *http.Request, path, header string, body []byte, cut bool) reply {
	if strings.Contains(r.URL.Path, "/../") || strings.HasSuffix(r.URL.Path, "/..") {
		return text(http.StatusForbidden, "that path leaves the share")
	}
	if _, password, ok := r.BasicAuth(); !ok || password != s.password {
		out := text(http.StatusUnauthorized, "the vault password is required")
		out.header = map[string]string{"WWW-Authenticate": `Basic realm="SAND Vault", charset="UTF-8"`}
		return out
	}
	if s.answerAll != 0 {
		return text(s.answerAll, "refused")
	}

	switch r.Method {
	case http.MethodOptions:
		out := status(http.StatusOK)
		out.header = map[string]string{"Allow": "OPTIONS, LOCK, PUT, MKCOL"}
		if s.dav {
			out.header["DAV"] = "1, 2"
			if s.takesParts {
				out.header["Upload-Parts"] = "max-size=" + strconv.FormatInt(s.maxPartSize, 10)
			}
		}
		return out

	case "MKCOL":
		_, file := s.files[path]
		switch {
		case s.folders[path] || file:
			return text(http.StatusMethodNotAllowed, "something is there already")
		case !s.folders[parent(path)]:
			return text(http.StatusConflict, "the folder above is not there")
		}
		s.folders[path] = true
		return status(http.StatusCreated)

	case http.MethodDelete:
		_, wasUpload := s.uploads[path]
		_, wasFile := s.files[path]
		wasFolder := path != "/" && s.folders[path]
		delete(s.uploads, path)
		delete(s.files, path)
		if wasFolder {
			under := path + "/"
			delete(s.folders, path)
			for folder := range s.folders {
				if strings.HasPrefix(folder, under) {
					delete(s.folders, folder)
				}
			}
			for file := range s.files {
				if strings.HasPrefix(file, under) {
					delete(s.files, file)
				}
			}
			for up := range s.uploads {
				if strings.HasPrefix(up, under) {
					delete(s.uploads, up)
				}
			}
		}
		if wasUpload || wasFile || wasFolder {
			return status(http.StatusNoContent)
		}
		return text(http.StatusNotFound, "nothing there")

	case "MOVE":
		// A file takes another name, over whatever had it: how a server
		// that takes no parts is given a file that is whole or not there.
		file, ok := s.files[path]
		if !ok {
			return text(http.StatusNotFound, "nothing there")
		}
		to, err := url.Parse(r.Header.Get("Destination"))
		rest, inside := strings.CutPrefix(to.Path+"/", Prefix)
		if err != nil || !inside || clean(rest) == "/" {
			return text(http.StatusBadGateway, "the destination is not on the share")
		}
		dest := clean(rest)
		if !s.folders[parent(dest)] {
			return text(http.StatusConflict, "the folder is not there")
		}
		_, replaced := s.files[dest]
		if replaced && strings.EqualFold(r.Header.Get("Overwrite"), "F") {
			return text(http.StatusPreconditionFailed, "something is there already")
		}
		delete(s.files, path)
		s.files[dest] = file
		if replaced {
			return status(http.StatusNoContent)
		}
		return status(http.StatusCreated)

	case http.MethodGet, http.MethodHead:
		file, ok := s.files[path]
		if !ok {
			return text(http.StatusNotFound, "nothing there")
		}
		return reply{code: http.StatusOK, offset: -1, file: file}

	case http.MethodPut:
		if header == "" {
			return s.putWhole(path, body, cut)
		}
		return s.putPart(r, path, header, body, cut)
	}
	return text(http.StatusMethodNotAllowed, "not a method the share takes")
}

// putWhole stores a PUT with no Content-Range: the whole file in one request.
func (s *Share) putWhole(path string, body []byte, cut bool) reply {
	if path == "/" || s.folders[path] {
		return text(http.StatusMethodNotAllowed, "that is a folder, not a file")
	}
	if !s.folders[parent(path)] {
		return text(http.StatusConflict, "the folder is not there")
	}
	if cut || int64(len(body)) > s.maxPartSize {
		return text(http.StatusRequestEntityTooLarge, "that is more than the fake share takes in one request")
	}
	old, replaced := s.files[path]
	if s.capacity > 0 && s.used()-int64(len(old))+int64(len(body)) > s.capacity {
		return text(http.StatusInsufficientStorage, "the share is full")
	}
	s.files[path] = body
	if replaced {
		return status(http.StatusNoContent)
	}
	return status(http.StatusCreated)
}

// putPart answers a PUT that carries a Content-Range: a part, or the question.
func (s *Share) putPart(r *http.Request, path, header string, body []byte, cut bool) reply {
	if !s.takesParts {
		return text(http.StatusBadRequest, "a partial PUT is not supported; send the whole file")
	}
	rng, err := parseContentRange(header)
	if err != nil {
		return text(http.StatusBadRequest, err.Error())
	}
	if path == "/" || s.folders[path] {
		return text(http.StatusMethodNotAllowed, "that is a folder, not a file")
	}
	if !s.folders[parent(path)] {
		return text(http.StatusConflict, "the folder "+parent(path)+" does not exist")
	}
	tooLarge := text(http.StatusRequestEntityTooLarge, "that file is over what this machine is set to take in one upload")
	if s.uploadLimit > 0 && rng.total > s.uploadLimit {
		return tooLarge
	}

	if rng.query {
		if len(body) > 0 || r.ContentLength > 0 {
			return text(http.StatusBadRequest, "a Content-Range with no bytes in it is a question, and carries no body")
		}
		return s.question(path, rng.total)
	}
	if rng.length > s.maxPartSize {
		return text(http.StatusRequestEntityTooLarge, fmt.Sprintf("one part may be at most %d bytes", s.maxPartSize))
	}
	if r.ContentLength >= 0 && r.ContentLength != rng.length {
		return text(http.StatusBadRequest, fmt.Sprintf("the body is %d bytes and its Content-Range covers %d", r.ContentLength, rng.length))
	}
	if s.uploadLimit > 0 && rng.start+rng.length > s.uploadLimit {
		return tooLarge
	}

	up := s.uploads[path]
	received := func() int64 {
		if up == nil {
			return 0
		}
		return int64(len(up.bytes))
	}
	var fault Fault
	if len(s.faults) > 0 {
		fault, s.faults = s.faults[0], s.faults[1:]
	}
	switch fault {
	case Drop:
		return reply{hangUp: true}
	case Discard:
		return offset(http.StatusBadRequest, received(), "the part did not arrive whole, and was discarded")
	}

	// A part at 0 begins the file, in place of whatever had arrived: unless
	// that is being stored at this moment, when every byte of it arrived and
	// the sender has only not heard so yet.
	if rng.start == 0 && (up == nil || !up.storing) {
		delete(s.uploads, path)
		s.sweep()
		if len(s.uploads) >= s.maxUploads {
			return text(http.StatusTooManyRequests, "too many files are already arriving in parts; wait for one to finish")
		}
		up = &upload{total: -1, touched: s.now()}
		s.uploads[path] = up
	}
	misplaced := func() reply {
		return offset(http.StatusConflict, received(), fmt.Sprintf("that does not start where the upload has got to (%d bytes)", received()))
	}
	if up == nil || up.storing || rng.start != received() {
		return misplaced()
	}
	if rng.total >= 0 {
		if up.total >= 0 && up.total != rng.total {
			return offset(http.StatusBadRequest, received(), "that is not the length this file was said to have")
		}
		up.total = rng.total
	}
	// The part is all or nothing: one that did not arrive whole is not kept.
	if cut || int64(len(body)) < rng.length {
		return offset(http.StatusBadRequest, received(), "the part did not arrive whole, and was discarded")
	}
	if int64(len(body)) > rng.length {
		return offset(http.StatusBadRequest, received(), "more was sent than the part was said to hold; it was discarded")
	}
	if s.capacity > 0 && s.used()+rng.length > s.capacity {
		return text(http.StatusInsufficientStorage, "the share is full")
	}
	up.bytes = append(up.bytes, body...)
	up.touched = s.now()

	out := offset(http.StatusAccepted, received(), "")
	if rng.total >= 0 && received() >= rng.total {
		out = s.finish(path, up, rng.total)
	}
	if fault == LoseAnswer {
		return reply{hangUp: true}
	}
	return out
}

// question answers "bytes */total": how far the file has got, storing it if
// the answer is all the way.
func (s *Share) question(path string, total int64) reply {
	up := s.uploads[path]
	if up == nil {
		// Nothing is arriving. Either nothing ever did, or it all did and was
		// stored: a file of the length named is the sender's file.
		if file, ok := s.files[path]; ok && total >= 0 && int64(len(file)) == total {
			return status(http.StatusNoContent)
		}
		return offset(http.StatusAccepted, 0, "")
	}
	received := int64(len(up.bytes))
	if total < 0 || (!up.storing && received != total) {
		code := http.StatusAccepted
		if total >= 0 && total < received {
			// More is here than the file is now said to hold.
			code = http.StatusConflict
		}
		return offset(code, received, "")
	}
	return s.finish(path, up, total)
}

// finish stores a file all of whose bytes are here: or not yet, or not this
// time, as the switches say.
func (s *Share) finish(path string, up *upload, total int64) reply {
	if up.total >= 0 && up.total != total {
		return offset(http.StatusBadRequest, total, "that is not the length this file was said to have")
	}
	up.total = total
	up.touched = s.now()
	if s.storeFailures > 0 {
		s.storeFailures--
		up.storing = false
		return offset(http.StatusBadGateway, total, "storing "+path[strings.LastIndexByte(path, '/')+1:]+": an account is not answering")
	}
	if s.storingAsks > 0 {
		s.storingAsks--
		up.storing = true
		out := offset(http.StatusAccepted, total, "")
		out.header = map[string]string{"Retry-After": "5"}
		return out
	}
	_, replaced := s.files[path]
	s.files[path] = up.bytes
	delete(s.uploads, path)
	if replaced {
		return status(http.StatusNoContent)
	}
	return status(http.StatusCreated)
}

// sweep gives up on the uploads that have gone too long without a part. One
// being stored is not idle. Call with mu held.
func (s *Share) sweep() {
	now := s.now()
	for path, up := range s.uploads {
		if !up.storing && now.Sub(up.touched) > s.idle {
			delete(s.uploads, path)
		}
	}
}

func parent(path string) string {
	if i := strings.LastIndexByte(path, '/'); i > 0 {
		return path[:i]
	}
	return "/"
}

// clean is a path as the share keeps it: one leading slash, none trailing,
// no empty names.
func clean(path string) string {
	var names []string
	for _, name := range strings.Split(path, "/") {
		if name != "" {
			names = append(names, name)
		}
	}
	return "/" + strings.Join(names, "/")
}

// contentRange is a PUT's Content-Range, read as SAND reads it.
type contentRange struct {
	start, length int64
	// total is the whole file's length, or -1 for "*".
	total int64
	// query is "bytes */total": a question, not a part.
	query bool
}

// parseContentRange reads "bytes first-last/total", "bytes first-last/*",
// "bytes */total" and "bytes */*".
func parseContentRange(header string) (contentRange, error) {
	bad := fmt.Errorf("Content-Range %q is not `bytes first-last/length`", header)
	rest, ok := strings.CutPrefix(strings.TrimSpace(header), "bytes ")
	if !ok {
		return contentRange{}, bad
	}
	span, size, ok := strings.Cut(strings.TrimSpace(rest), "/")
	if !ok {
		return contentRange{}, bad
	}
	out := contentRange{total: -1}
	if size != "*" {
		total, err := strconv.ParseInt(size, 10, 64)
		if err != nil || total < 0 {
			return contentRange{}, bad
		}
		out.total = total
	}
	if span == "*" {
		out.query = true
		return out, nil
	}
	first, last, ok := strings.Cut(span, "-")
	if !ok {
		return contentRange{}, bad
	}
	start, err := strconv.ParseInt(first, 10, 64)
	if err != nil || start < 0 {
		return contentRange{}, bad
	}
	end, err := strconv.ParseInt(last, 10, 64)
	if err != nil || end < start {
		return contentRange{}, bad
	}
	out.start, out.length = start, end-start+1
	if out.total >= 0 && end >= out.total {
		return contentRange{}, errors.New("Content-Range " + strconv.Quote(header) + " runs past the length it gives")
	}
	return out, nil
}
