// Package transfers saves what a portal plays to a WebDAV share that takes a
// file in parts (SAND Harbor's), with nothing kept on the way: a film, read
// from the portal's stream server into one in-memory part, sent, and the next
// read; or a channel, recorded for as long as was asked.
//
// Manager owns the list of jobs and does the work. A job keeps what it takes
// to ask the portal again and never a link: links last minutes, so LinkSource
// is asked for a fresh one every time a stream is opened. How much of a file
// the share holds is asked of the share, not remembered, which is what makes
// an interrupted part, a restarted server and a share that forgot all the
// same case: ask, and carry on from there.
package transfers

import (
	"context"
	"encoding/json"
	"strings"
	"time"

	"github.com/chinmay28/cobalt/server/internal/webdav"
)

// Kind is what is being saved: a file the portal holds, or a channel for as
// long as was asked.
type Kind string

const (
	File Kind = "file"
	Live Kind = "live"
)

// State is where a job has got to.
type State string

const (
	// Queued is waiting its turn.
	Queued State = "queued"
	// Running is being read and sent.
	Running State = "running"
	// Storing is the share's part: every byte is there, and it is putting the
	// file away in the vault.
	Storing State = "storing"
	// Done is stored.
	Done State = "done"
	// Failed could not go on; Job.Error says why.
	Failed State = "failed"
	// Cancelled was stopped by hand, and thrown away.
	Cancelled State = "cancelled"
	// Paused was set aside by hand, with what the share holds of it kept: it
	// waits there until it is resumed, and is not Active meanwhile.
	Paused State = "paused"
)

// Active reports whether the state is one of waiting or under way: something
// the server must stay up for.
func (s State) Active() bool { return s == Queued || s == Running || s == Storing }

// Unknown is Job.Total while nobody knows how long the file is.
const Unknown int64 = -1

// Origin is what to ask the portal for. A link to a stream lasts minutes, so
// a job keeps what it takes to ask for a new one, and never the link. Exactly
// one of Media and Live is set.
type Origin struct {
	Media *Media   `json:"media,omitempty"`
	Live  *Channel `json:"live,omitempty"`
}

// Media is a film, an episode or a file from a portal's library: the fields
// of a stalker.Item that create_link is asked with.
type Media struct {
	// Section is the part of the portal it is in: "vod", "series", …
	Section string `json:"section"`
	ID      string `json:"id"`
	Name    string `json:"name"`
	// Cmd is what create_link is asked about. With none there is nothing to
	// ask for.
	Cmd string `json:"cmd,omitempty"`
	// Kind is what the item is: "playable" or "episode".
	Kind string `json:"kind"`
	// Episode is the number create_link is asked for on a series an older
	// portal numbers; 0 for none.
	Episode int `json:"episode,omitempty"`
	// Within is the list it was found in, when that was inside another title;
	// nil for one from a section's own lists. A portal is asked for a film in
	// ways it must not be asked for a file inside a series, and this is what
	// tells the two apart when the job asks again.
	Within *Within `json:"within,omitempty"`
}

// Within is the list a title was found in, inside another: the ids a
// stalker.Query names it by.
type Within struct {
	Movie   string `json:"movie,omitempty"`
	Season  string `json:"season,omitempty"`
	Episode string `json:"episode,omitempty"`
	Album   string `json:"album,omitempty"`
}

// Channel is a channel to record.
type Channel struct {
	ID     string `json:"channelId"`
	Number int    `json:"number"`
	Name   string `json:"name"`
	// Cmd is what create_link is asked about. It is kept by FileStore and is
	// not part of a job's JSON, as stalker.Channel's is not: a page has no
	// use for it.
	Cmd string `json:"-"`
}

// clone is an Origin that shares nothing with o.
func (o Origin) clone() Origin {
	if o.Media != nil {
		m := *o.Media
		if m.Within != nil {
			w := *m.Within
			m.Within = &w
		}
		o.Media = &m
	}
	if o.Live != nil {
		c := *o.Live
		o.Live = &c
	}
	return o
}

// Job is one thing to save, and how far it has got. Its JSON is what a page
// is sent.
type Job struct {
	// ID names the job. Manager.Add gives one to a job that has none.
	ID string `json:"id"`
	// Profile is the id of the portal it is saved from.
	Profile string `json:"profile"`
	Kind    Kind   `json:"kind"`
	State   State  `json:"state"`
	Title   string `json:"title"`
	// Folder is where it goes as a person reads it: "Video club › Harbour
	// Lights › Season 2".
	Folder string `json:"folder,omitempty"`
	// Path is where it goes under the share's folder, the file's name last:
	// "Video club/Harbour Lights/Season 2/Episode 1.mkv".
	Path string `json:"path"`
	// Bytes is how many bytes the share has said it holds. It only ever
	// counts what the share has confirmed.
	Bytes int64 `json:"bytes"`
	// Total is the whole length, or Unknown (-1) while nobody knows: a
	// recording, a stream in segments.
	Total int64 `json:"total"`
	// Rate is how fast bytes are moving now, in bytes a second, said about
	// once a second while the job runs; 0 for a job that is waiting, being
	// stored or over.
	Rate int64 `json:"rate"`
	// Error is why a failed job failed, in words for the person who queued
	// it.
	Error string `json:"error,omitempty"`
	// Retryable is false once a job has failed in a way that trying again
	// cannot mend (Unobtainable): all there is to do with it is remove it.
	Retryable bool `json:"retryable"`
	// EndsAt is when a recording stops, by the clock. Zero for a file, and
	// then left out of the JSON.
	EndsAt time.Time `json:"endsAt"`
	// CreatedAt is when the job was asked for. Files go oldest first.
	CreatedAt time.Time `json:"createdAt"`
	// FinishedAt is when the job ended: done, failed or cancelled. Zero
	// until then, and then left out of the JSON.
	FinishedAt time.Time `json:"finishedAt"`
	// Cursor is the source's own note of where Bytes falls in it, for
	// sources that cannot be found again by a byte count (a film in
	// segments). It is the manager's to keep.
	Cursor string `json:"cursor,omitempty"`
	// Origin is what the portal is asked for, each time a link is needed.
	Origin Origin `json:"origin"`
	// Replace has the job send the file even though the share already holds
	// one at Path of the same length, and put it in that one's place.
	// Without it such a file is left as it is, and the job is done with
	// nothing sent.
	Replace bool `json:"replace,omitempty"`
	// Skipped is set on a job that is Done because the share already held
	// the file, at Path and of the same length: nothing was sent.
	Skipped bool `json:"skipped,omitempty"`
}

// Active reports whether the job is waiting or under way.
func (j Job) Active() bool { return j.State.Active() }

// Folders are the folders the file goes in, outermost first: Path without
// the file's name.
func (j Job) Folders() []string {
	names := pathNames(j.Path)
	if len(names) == 0 {
		return nil
	}
	return names[:len(names)-1]
}

// pathNames is a path's names, without the empty ones.
func pathNames(path string) []string {
	var names []string
	for _, name := range strings.Split(path, "/") {
		if name != "" {
			names = append(names, name)
		}
	}
	return names
}

// MarshalJSON writes the job as a page is sent it. The times that are not
// set are left out, rather than sent as year 1.
func (j Job) MarshalJSON() ([]byte, error) {
	type plain Job
	out := struct {
		plain
		EndsAt     *time.Time `json:"endsAt,omitempty"`
		FinishedAt *time.Time `json:"finishedAt,omitempty"`
	}{plain: plain(j)}
	if !j.EndsAt.IsZero() {
		out.EndsAt = &j.EndsAt
	}
	if !j.FinishedAt.IsZero() {
		out.FinishedAt = &j.FinishedAt
	}
	return json.Marshal(out)
}

// Stream is a link to play, with the headers the stream server wants.
type Stream struct {
	URL     string
	Headers map[string]string
}

// LinkSource asks the portal for a link to what a job saves. It is called
// every time a stream is opened, since the last link may have expired, and
// from more than one goroutine at once.
//
// It fails if the portal gives no link: with an *Unobtainable if asking again
// would change nothing, with anything else if the next try may fare better.
type LinkSource interface {
	Link(ctx context.Context, job Job) (Stream, error)
}

// LinkFunc is a function as a LinkSource.
type LinkFunc func(ctx context.Context, job Job) (Stream, error)

// Link calls f.
func (f LinkFunc) Link(ctx context.Context, job Job) (Stream, error) { return f(ctx, job) }

// Unobtainable says that what a job saves cannot be asked for at all, and
// Message is why, in words for the person who queued it. A LinkSource returns
// it where trying again is no use: the job fails at once, saying this, and is
// no longer Retryable; any other failure is taken for the portal's and tried
// again.
type Unobtainable struct{ Message string }

func (e *Unobtainable) Error() string { return e.Message }

// Shares gives the share to save to as it is set now, and false while none
// is. It is asked each time a job starts, so a change in Settings counts from
// the next job.
type Shares interface {
	Share() (webdav.Share, bool)
}

// ShareFunc is a function as a Shares.
type ShareFunc func() (webdav.Share, bool)

// Share calls f.
func (f ShareFunc) Share() (webdav.Share, bool) { return f() }
