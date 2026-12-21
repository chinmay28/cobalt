// Package diag keeps what was said between the server and a portal, so that
// it can be read on the screen when something fails: every request and its
// answer, and the server's own notes.
//
// Nothing is redacted but the bearer token, which is shortened: this is for
// the person whose account it is, on a page only they can open.
package diag

import (
	"context"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	// DefaultCapacity is how many entries a Log holds when not told.
	DefaultCapacity = 200
	// MaxBody is how much of an answer is kept, in bytes.
	MaxBody = 1500
)

// Entry is one thing that happened: a note, or a request and its answer.
type Entry struct {
	At time.Time `json:"at"`
	// Note is a line the server wrote about what it was doing; empty for a
	// request.
	Note string `json:"note,omitempty"`
	// URL is the request's address; Action is the API call it was, read
	// from its query ("handshake"), and Query its parameters, decoded.
	URL     string            `json:"url,omitempty"`
	Action  string            `json:"action,omitempty"`
	Query   []Pair            `json:"query,omitempty"`
	Headers map[string]string `json:"headers,omitempty"`
	// Millis is how long the answer took.
	Millis int64 `json:"millis,omitempty"`
	// Status is the answer's HTTP status; 0 when no answer came, and Failure
	// says why.
	Status int `json:"status,omitempty"`
	// Body is the answer cut to MaxBody bytes; BodyLength is the whole.
	Body       string `json:"body,omitempty"`
	BodyLength int    `json:"bodyLength,omitempty"`
	Failure    string `json:"failure,omitempty"`
}

// Pair is one parameter of a query.
type Pair struct {
	Name  string `json:"name"`
	Value string `json:"value"`
}

// Log holds the latest entries, dropping the oldest when there are more than
// Capacity. The zero Log is ready, and safe for many goroutines at once.
type Log struct {
	// Capacity is how many entries are held; DefaultCapacity when zero.
	Capacity int
	// Now is the clock; time.Now when nil.
	Now func() time.Time

	mu      sync.Mutex
	entries []Entry
}

func (l *Log) now() time.Time {
	if l.Now != nil {
		return l.Now()
	}
	return time.Now()
}

func (l *Log) add(e Entry) {
	limit := l.Capacity
	if limit <= 0 {
		limit = DefaultCapacity
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	l.entries = append(l.entries, e)
	if over := len(l.entries) - limit; over > 0 {
		l.entries = append(l.entries[:0:0], l.entries[over:]...)
	}
}

// Note writes a line of the server's own.
func (l *Log) Note(text string) {
	l.add(Entry{At: l.now(), Note: text})
}

// Entries is everything held, oldest first.
func (l *Log) Entries() []Entry {
	l.mu.Lock()
	defer l.mu.Unlock()
	return append([]Entry{}, l.entries...)
}

// Clear forgets everything held.
func (l *Log) Clear() {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.entries = nil
}

// Getter is one GET, as the portal protocol makes them.
type Getter interface {
	Get(ctx context.Context, url string, headers map[string]string) (status int, body []byte, err error)
}

// Recorder is a Getter that writes every request and its answer, or its
// failure, to Log, and hands the result on unchanged.
type Recorder struct {
	Next Getter
	Log  *Log
}

// Get asks Next, and records what came of it.
func (r Recorder) Get(ctx context.Context, address string, headers map[string]string) (int, []byte, error) {
	started := r.Log.now()
	status, body, err := r.Next.Get(ctx, address, headers)
	e := Entry{
		At:      started,
		URL:     address,
		Query:   queryOf(address),
		Headers: map[string]string{},
		Millis:  max(0, r.Log.now().Sub(started).Milliseconds()),
	}
	for _, p := range e.Query {
		if p.Name == "action" {
			e.Action = p.Value
		}
	}
	for name, value := range headers {
		if strings.EqualFold(name, "Authorization") {
			value = shortenToken(value)
		}
		e.Headers[name] = value
	}
	if err != nil {
		e.Failure = err.Error()
	} else {
		e.Status = status
		e.BodyLength = len(body)
		if len(body) > MaxBody {
			e.Body = strings.ToValidUTF8(string(body[:MaxBody]), "") + "…"
		} else {
			e.Body = strings.ToValidUTF8(string(body), "")
		}
	}
	r.Log.add(e)
	return status, body, err
}

// shortenToken keeps a bearer token's first six characters and says how long
// the whole was: enough to tell two tokens apart, and not enough to use.
func shortenToken(value string) string {
	scheme, token, found := strings.Cut(value, " ")
	if !found || len(token) <= 8 {
		return value
	}
	return scheme + " " + token[:6] + "…(" + strconv.Itoa(len(token)) + " chars)"
}

// queryOf is an address's parameters, decoded, in order.
func queryOf(address string) []Pair {
	_, query, found := strings.Cut(address, "?")
	if !found || query == "" {
		return nil
	}
	query, _, _ = strings.Cut(query, "#")
	var out []Pair
	for _, part := range strings.Split(query, "&") {
		if part == "" {
			continue
		}
		name, value, _ := strings.Cut(part, "=")
		out = append(out, Pair{decode(name), decode(value)})
	}
	return out
}

func decode(s string) string {
	if d, err := url.QueryUnescape(s); err == nil {
		return d
	}
	return s
}
