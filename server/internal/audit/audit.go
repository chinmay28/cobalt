// Package audit keeps what the clients of one VPS watched, for a year, to be
// read a page at a time, newest first.
package audit

import (
	"bufio"
	"bytes"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"sync"
	"time"
)

// Kept is how long what was watched is kept.
const Kept = 365 * 24 * time.Hour

// MaxPage is the most entries one page holds.
const MaxPage = 200

// Entry is one thing a client played.
type Entry struct {
	// Seq numbers the entries in the order they were told of; a page is
	// asked for by the Seq it comes before.
	Seq int64 `json:"seq"`
	// At is when it was played, by the client's clock, and never later than
	// when it was told of.
	At     time.Time `json:"at"`
	Client string    `json:"client"`
	// ClientName is filled in by whoever reads the log out.
	ClientName string `json:"clientName,omitempty"`
	// Portal is the portal as the client calls it; PortalKey its address
	// (control.PortalKey).
	Portal    string `json:"portal,omitempty"`
	PortalKey string `json:"portalKey,omitempty"`
	// Kind is "channel", "catchup", or a library item: "film", "episode",
	// "radio", "karaoke", "audio".
	Kind string `json:"kind"`
	// Title is the channel, the film, the episode or the programme. Under is
	// what it belongs to: the series and season, or a programme's channel.
	Title string `json:"title"`
	Under string `json:"under,omitempty"`
	// Category is the name of the category it was in, where that is known.
	Category string `json:"category,omitempty"`
}

// Log is the entries, in a file a month, in Dir.
//
// The contract:
//
//   - Add keeps entries in the order given, each with the next Seq, and has
//     them on disk before it returns.
//   - Page gives the newest entries that come before a Seq, at most limit of
//     them, and the Seq to ask for the page after by: 0 when there is none.
//   - Nothing older than Kept is given, and a month all of which is older is
//     deleted.
//   - It is safe for use by many goroutines at once.
type Log struct {
	Dir string
	// Now tells the time; time.Now when nil.
	Now func() time.Time

	mu     sync.Mutex
	seq    int64
	loaded bool
}

func (l *Log) now() time.Time {
	if l.Now != nil {
		return l.Now()
	}
	return time.Now()
}

var monthFile = regexp.MustCompile(`^(\d{4}-\d{2})\.jsonl$`)

// months is the files there are, newest first.
func (l *Log) months() []string {
	list, _ := os.ReadDir(l.Dir)
	var out []string
	for _, f := range list {
		if monthFile.MatchString(f.Name()) {
			out = append(out, f.Name())
		}
	}
	sort.Sort(sort.Reverse(sort.StringSlice(out)))
	return out
}

func (l *Log) read(name string) []Entry {
	data, err := os.ReadFile(filepath.Join(l.Dir, name))
	if err != nil {
		return nil
	}
	var out []Entry
	lines := bufio.NewScanner(bytes.NewReader(data))
	lines.Buffer(nil, 1<<20)
	for lines.Scan() {
		var e Entry
		// A line cut short by a power cut is passed over.
		if json.Unmarshal(lines.Bytes(), &e) == nil && e.Seq > 0 {
			out = append(out, e)
		}
	}
	return out
}

// load finds where the numbering had got to. Call with mu held.
func (l *Log) load() {
	if l.loaded {
		return
	}
	l.loaded = true
	for _, name := range l.months() {
		if list := l.read(name); len(list) > 0 {
			l.seq = list[len(list)-1].Seq
			return
		}
	}
}

// ErrEmpty is an entry with nothing to say what was played.
var ErrEmpty = errors.New("audit: an entry needs a title and a kind")

// Add keeps entries as client's, and returns how many it kept. One with no
// title or kind is passed over; a time ahead of now is taken for now.
func (l *Log) Add(client string, entries []Entry) (int, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.load()
	now := l.now()
	var out bytes.Buffer
	kept := 0
	seq := l.seq
	for _, e := range entries {
		e.Title, e.Kind = cut(e.Title, 300), cut(e.Kind, 20)
		if e.Title == "" || e.Kind == "" {
			continue
		}
		if e.At.IsZero() || e.At.After(now) {
			e.At = now
		}
		seq++
		e.Seq, e.Client, e.ClientName, e.At = seq, client, "", e.At.UTC()
		e.Portal, e.PortalKey, e.Under, e.Category = cut(e.Portal, 80), cut(e.PortalKey, 300), cut(e.Under, 300), cut(e.Category, 120)
		line, err := json.Marshal(e)
		if err != nil {
			return 0, err
		}
		out.Write(line)
		out.WriteByte('\n')
		kept++
	}
	if kept == 0 {
		return 0, nil
	}
	if err := os.MkdirAll(l.Dir, 0o700); err != nil {
		return 0, err
	}
	f, err := os.OpenFile(filepath.Join(l.Dir, now.UTC().Format("2006-01")+".jsonl"), os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0o600)
	if err != nil {
		return 0, err
	}
	_, err = f.Write(out.Bytes())
	if err == nil {
		err = f.Sync()
	}
	if closing := f.Close(); err == nil {
		err = closing
	}
	if err != nil {
		return 0, err
	}
	l.seq = seq
	l.prune(now)
	return kept, nil
}

// prune deletes the months that ended more than Kept ago. Call with mu held.
func (l *Log) prune(now time.Time) {
	cut := now.Add(-Kept).UTC()
	for _, name := range l.months() {
		month, err := time.Parse("2006-01", monthFile.FindStringSubmatch(name)[1])
		if err == nil && !month.AddDate(0, 1, 0).After(cut) {
			os.Remove(filepath.Join(l.Dir, name))
		}
	}
}

// Page is the newest entries with a Seq below before (any, for 0), of client
// alone unless that is empty, at most limit of them; and the Seq to ask for
// the next page by, 0 when these are the last.
func (l *Log) Page(client string, before int64, limit int) ([]Entry, int64) {
	if limit < 1 || limit > MaxPage {
		limit = MaxPage
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	oldest := l.now().Add(-Kept)
	out := []Entry{}
	for _, name := range l.months() {
		list := l.read(name)
		for i := len(list) - 1; i >= 0; i-- {
			e := list[i]
			if (before > 0 && e.Seq >= before) || (client != "" && e.Client != client) || e.At.Before(oldest) {
				continue
			}
			if len(out) == limit {
				return out, out[len(out)-1].Seq
			}
			out = append(out, e)
		}
	}
	return out, 0
}

func cut(s string, most int) string {
	if len(s) <= most {
		return s
	}
	r := []rune(s)
	for len(string(r)) > most {
		r = r[:len(r)-1]
	}
	return string(r)
}

// Time is what the log takes for now.
func (l *Log) Time() time.Time { return l.now() }
