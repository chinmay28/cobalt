package transfers

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/chinmay28/cobalt/server/internal/webdav"
)

// progress is how far a job has got, as its transfer tells it.
type progress struct {
	state  State
	sent   int64
	total  int64
	cursor string
	rate   int64
}

// transfer is one job, from wherever the share has it to stored: read a part
// from the source, send it, and go by what the share answers.
//
// The share is the one that knows how much of the file it holds. Nothing
// here trusts its own count over the share's answer, which is what makes an
// interrupted part, a restarted server and a share that forgot all the same
// case: ask, and carry on from there.
//
// run returns the file's length once it is stored, and otherwise fails: with
// a *failed or a *webdav.Error for a job that cannot go on, with the
// context's error when cancelled. endsAt is when a recording stops, asked
// each time since it can be brought forward. meter is told of the bytes as
// they move, and speed what it makes of them, about once a second while the
// job runs.
type transfer struct {
	env
	job    Job
	client *webdav.Client
	src    source
	endsAt func() time.Time
	meter  *meter
	speed  func(int64)
	report func(progress)

	live    bool
	path    string
	folders []string
	sent    int64
	total   int64
	cursor  string
	// pace is what the last parts managed end to end: what the next part's
	// size goes by. 0 before any.
	pace int64
	// skipped is set once the share turned out to hold the file already, at
	// this path and length, before this job had sent any of it.
	skipped bool
}

func newTransfer(e env, job Job, client *webdav.Client, src source, endsAt func() time.Time, m *meter,
	speed func(int64), report func(progress)) *transfer {
	t := &transfer{env: e, job: job, client: client, src: src, endsAt: endsAt, meter: m, speed: speed, report: report,
		live: job.Kind == Live, path: job.Path, folders: job.Folders(), sent: job.Bytes, total: Unknown, cursor: job.Cursor}
	if !t.live && job.Total > 0 {
		t.total = job.Total
	}
	return t
}

// errLost says the share lost a file that was all there: begin it again.
var errLost = errors.New("the share lost the file")

// outcome is what became of a part.
type outcome int

const (
	// landed: the share has it, and is at the offset that goes with this.
	landed outcome = iota
	// moved: the share is somewhere else, at the offset that goes with this.
	moved
	// stored: it was the last, and the file is stored.
	stored
	// dropped: it could not be sent, and a recording goes on without it.
	dropped
)

func (t *transfer) run(ctx context.Context) (int64, error) {
	// The speed is said as it is, between parts as well as at them: a part
	// can take longer than anyone waits to see a number.
	ticking, stop := context.WithCancel(ctx)
	ticked := make(chan struct{})
	go func() {
		defer close(ticked)
		if t.t.speedEvery <= 0 {
			return
		}
		for t.sleep(ticking, t.t.speedEvery) == nil {
			t.speed(t.meter.rate())
		}
	}()
	defer func() {
		stop()
		<-ticked
	}()
	return t.untilStored(ctx)
}

func (t *transfer) untilStored(ctx context.Context) (int64, error) {
	restarts := 0
	for {
		length, err := t.once(ctx)
		if !errors.Is(err, errLost) {
			return length, err
		}
		if t.live {
			return 0, fail("SAND lost the recording before it was stored")
		}
		if restarts++; restarts > t.t.restarts {
			return 0, fail("SAND kept losing the file before it was stored")
		}
		t.log("the share lost the file; beginning it again")
	}
}

func (t *transfer) once(ctx context.Context) (int64, error) {
	var info webdav.Info
	err := t.patiently(ctx, func() (err error) {
		info, err = t.client.Probe(ctx)
		return err
	})
	if err != nil {
		return 0, err
	}
	if err := t.patiently(ctx, func() error { return t.client.Mkdirs(ctx, t.folders) }); err != nil {
		return 0, err
	}

	// Where the share is. Asked with the length, a file that is already
	// stored says so, and one that is all there gets stored.
	//
	// A job that replaces what is there asks without the length, until it
	// has sent something itself: the share then says only how much of this
	// upload it holds, and a file stored there before is no answer.
	first := t.total
	if t.job.Replace && t.sent == 0 {
		first = Unknown
	}
	var asked webdav.Progress
	err = t.patiently(ctx, func() (err error) {
		asked, err = t.client.Ask(ctx, t.path, first)
		return err
	})
	if err != nil {
		return 0, err
	}
	if asked.Stored {
		// Stored with nothing sent: it was there before this job began.
		t.skipped = t.sent == 0
		if t.total >= 0 {
			return t.total, nil
		}
		return t.sent, nil
	}
	at := asked.Offset

	// What has no length cannot be asked after by it. If nothing of it is
	// arriving any more, and a file as long as the share last said it held
	// is stored there, it was stored while nobody was asking: the server was
	// stopped while the share was putting it away.
	if t.total < 0 && at == 0 && t.sent > 0 {
		var kept webdav.Progress
		err = t.patiently(ctx, func() (err error) {
			kept, err = t.client.Ask(ctx, t.path, t.sent)
			return err
		})
		if err != nil {
			return 0, err
		}
		if kept.Stored {
			return t.sent, nil
		}
	}

	if t.live {
		if !t.now().Before(t.endsAt()) {
			// The time passed while the server was away. What reached the
			// share is the recording.
			if at == 0 {
				return 0, fail("The recording time has passed")
			}
			return t.finish(ctx, at)
		}
		if _, err := t.src.start(ctx, at, ""); err != nil {
			return 0, err
		}
	} else {
		if t.total >= 0 && at == t.total {
			return t.finish(ctx, at)
		}
		// The source's note is only good for the place it was made at.
		cursor := ""
		if at == t.sent {
			cursor = t.cursor
		}
		if at, err = t.src.start(ctx, at, cursor); err != nil {
			return 0, err
		}
		known := t.total
		t.total = t.src.total()
		// A different length is a different file: none of the old one is any
		// use.
		if at > 0 && known >= 0 && t.total >= 0 && known != t.total {
			if at, err = t.src.start(ctx, 0, ""); err != nil {
				return 0, err
			}
		}
		// A length nobody knew when the share was first asked is known now
		// the source has opened. Ask again with it, before a byte is sent: a
		// file the share already holds at that length is not sent again.
		if known < 0 && t.total >= 0 && at == 0 && t.sent == 0 && !t.job.Replace {
			var held webdav.Progress
			err = t.patiently(ctx, func() (err error) {
				held, err = t.client.Ask(ctx, t.path, t.total)
				return err
			})
			if err != nil {
				return 0, err
			}
			if held.Stored {
				t.skipped = true
				return t.total, nil
			}
		}
	}
	t.landed(at)

	var buffer []byte
	moves := 0
	for {
		size := PartSize(t.total, t.pace, info.MaxPartSize)
		if len(buffer) < size {
			buffer = make([]byte, size)
		}
		began := t.now()
		t.meter.reading()
		count, ended, err := t.src.fill(ctx, buffer[:size])
		t.meter.idle()
		if err != nil {
			return 0, err
		}
		after := t.src.cursor()
		if count > 0 {
			t.meter.sending()
			what, at, err := t.send(ctx, t.sent, buffer[:count])
			t.meter.idle()
			if err != nil {
				return 0, err
			}
			switch what {
			case landed:
				moves = 0
				t.measure(count, t.now().Sub(began))
				t.cursor = after
				t.landed(at)
			case stored:
				return t.sent + int64(count), nil
			case dropped:
				t.log("a part of the recording could not be sent, and was dropped")
			case moved:
				if t.total >= 0 && at == t.total {
					return t.finish(ctx, at)
				}
				if moves++; moves > t.t.restarts {
					return 0, fail("SAND kept losing its place in the file")
				}
				t.log(fmt.Sprintf("the share is at %d, not %d; going there", at, t.sent))
				t.cursor = ""
				if at, err = t.src.start(ctx, at, ""); err != nil {
					return 0, err
				}
				t.landed(at)
				continue
			}
		}
		if ended {
			if t.total >= 0 {
				return t.finish(ctx, t.total)
			}
			return t.finish(ctx, t.sent)
		}
	}
}

// send sends one part until the share has it, and says what became of it. A
// part the share did not keep is sent again from the same bytes; a part
// whose answer was lost is asked after before it is sent again.
func (t *transfer) send(ctx context.Context, from int64, part []byte) (outcome, int64, error) {
	start := from
	tries := 0
	madeFolder := false
	began := t.now()
	patience := t.t.sinkPatience
	if t.live {
		patience = t.t.livePartPatience
	}
	spent := func() bool { return t.now().Sub(began) >= patience }

	for {
		asked := false
		answer, err := t.client.PutPartCounted(ctx, t.path, start, part, t.total, t.meter.sent)
		if err != nil {
			e := webdav.AsError(err)
			switch {
			case e == nil:
				return 0, 0, err
			case e.Kind == webdav.NoFolder && !madeFolder:
				madeFolder = true
				if err := t.client.Mkdirs(ctx, t.folders); err != nil {
					return 0, 0, err
				}
				continue
			case !e.Passing():
				return 0, 0, err
			case spent():
				if t.live {
					return dropped, 0, nil
				}
				return 0, 0, err
			}
			t.log("sending a part: " + e.Error())
			if err := t.sleep(ctx, t.t.backoff(tries)); err != nil {
				return 0, 0, err
			}
			tries++
			asked = true
			if answer, err = t.client.Ask(ctx, t.path, t.total); err != nil {
				if e := webdav.AsError(err); e == nil || !e.Passing() {
					return 0, 0, err
				}
				continue
			}
		}
		switch {
		case answer.Stored:
			return stored, 0, nil
		case answer.Offset == start+int64(len(part)):
			return landed, answer.Offset, nil
		case answer.Offset == start:
			if asked {
				// It is where it was: the part never arrived. Send it again.
				continue
			}
			// The share took the part and threw it away: it did not arrive
			// whole.
			if spent() {
				if t.live {
					return dropped, 0, nil
				}
				return 0, 0, fail("SAND kept discarding what was sent to it")
			}
			if err := t.sleep(ctx, t.t.backoff(tries)); err != nil {
				return 0, 0, err
			}
			tries++
		case t.live:
			// A channel's bytes go wherever the file has got to.
			start = answer.Offset
		default:
			// A file's own must match.
			return moved, answer.Offset, nil
		}
	}
}

// finish asks the share to store the file, now that every byte has been
// sent, and waits until it has. It returns the file's length.
func (t *transfer) finish(ctx context.Context, length int64) (int64, error) {
	if length == 0 {
		if t.live {
			return 0, fail("The channel sent nothing to record")
		}
		return 0, fail("The portal sent an empty file")
	}
	failures, tries := 0, 0
	began := t.now()
	for {
		answer, err := t.client.Ask(ctx, t.path, length)
		if err != nil {
			e := webdav.AsError(err)
			if e == nil {
				return 0, err
			}
			wait := t.t.storingPoll
			if e.Kind == webdav.StoreFailed {
				// The share has the bytes and could not put them away; asking
				// again has it try again.
				if failures++; failures >= t.t.storeTries {
					return 0, err
				}
			} else {
				if !e.Passing() || t.now().Sub(began) >= t.t.sinkPatience {
					return 0, err
				}
				wait = t.t.backoff(tries)
				tries++
			}
			t.log("storing: " + e.Error())
			if err := t.sleep(ctx, wait); err != nil {
				return 0, err
			}
			continue
		}
		tries = 0
		began = t.now()
		switch {
		case answer.Stored:
			return length, nil
		case answer.Offset == length:
			t.sent = length
			total := t.total
			if total < 0 {
				total = length
			}
			t.report(progress{state: Storing, sent: t.sent, total: total, cursor: t.cursor})
			if err := t.sleep(ctx, t.t.storingPoll); err != nil {
				return 0, err
			}
		default:
			return 0, errLost
		}
	}
}

func (t *transfer) landed(at int64) {
	t.sent = at
	t.report(progress{state: Running, sent: t.sent, total: t.total, cursor: t.cursor, rate: t.meter.rate()})
}

// measure folds a part's speed into the running measure: recent parts count
// for more, one odd part for little.
func (t *transfer) measure(bytes int, took time.Duration) {
	millis := max(took.Milliseconds(), 1)
	now := int64(bytes) * 1000 / millis
	if t.pace > 0 {
		now = (t.pace*7 + now*3) / 10
	}
	t.pace = now
}

// patiently does something the share may be briefly unable to do, until it
// does or patience runs out.
func (t *transfer) patiently(ctx context.Context, do func() error) error {
	tries := 0
	began := t.now()
	for {
		err := do()
		if err == nil {
			return nil
		}
		e := webdav.AsError(err)
		if e == nil || !e.Passing() || t.now().Sub(began) >= t.t.sinkPatience {
			return err
		}
		t.log("asking the share: " + e.Error())
		if err := t.sleep(ctx, t.t.backoff(tries)); err != nil {
			return err
		}
		tries++
	}
}
