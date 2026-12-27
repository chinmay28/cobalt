package transfers

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"fmt"
	"net/http"
	"sync"
	"sync/atomic"
	"time"

	"github.com/chinmay28/cobalt/server/internal/relay"
	"github.com/chinmay28/cobalt/server/internal/sink"
	"github.com/chinmay28/cobalt/server/internal/webdav"
)

// Options are what a Manager works with.
type Options struct {
	// Links gives a fresh link for a job, each time a stream is opened.
	Links LinkSource
	// Places gives the place to save to, as it is set now.
	Places Places
	// Store keeps the jobs between runs; a MemoryStore when nil.
	Store Store
	// HTTP carries every request to the portal's stream servers;
	// relay.NewClient(nil) when nil. It must not have a Timeout: a film takes
	// as long as it takes.
	HTTP *http.Client
	// ShareHTTP carries every request to the share, which is at home however
	// far the streams come; HTTP when nil. No Timeout either.
	ShareHTTP *http.Client
	// Now is the clock, for when recordings end and for measuring;
	// time.Now when nil.
	Now func() time.Time
	// Sleep waits for d, or until ctx is done, when it returns ctx's error.
	// Every wait the manager makes on purpose goes through it, so a test can
	// run them on a clock of its own. A real wait when nil.
	Sleep func(ctx context.Context, d time.Duration) error
	// Log is told what goes wrong along the way, a line at a time. Lines
	// never hold a link or a password. Nothing when nil.
	Log func(string)

	// timing is how long to wait for what; the defaults when nil.
	timing *timing
}

// Manager is the queue of things being saved to the share, and the work of
// saving them.
//
// The contract:
//
//   - Files go one at a time, oldest first: two at once would only share the
//     same link. A recording starts the moment it is asked for, alongside,
//     because a channel does not wait its turn.
//   - Jobs is the truth about every job, and is written to the Store as it
//     changes, so a new Manager over the same store carries on where the
//     last one stopped. How much of a file the share holds is asked of the
//     share, not remembered: a file it already holds at that path and size
//     is done without a byte sent.
//   - Every method returns at once and none fails; the work happens on
//     goroutines of the manager's own, and a job that cannot go on ends as
//     Failed with a line saying why.
//   - A link is never kept: Links is asked for a fresh one every time a
//     stream is opened. A failure to give one is taken for the portal's and
//     tried again, ten times with a longer wait each time; an *Unobtainable
//     fails the job at once in the words it carries, and it is no longer
//     Retryable.
//   - A recording reads its channel until EndsAt; a stream that ends early
//     is reopened with a fresh link.
//   - A file that is Paused is left where it is, on the share as in the list,
//     until ResumeAll has it wait its turn again; it is not Active, so
//     nothing stays up for it.
//   - Nothing runs before Start, or once the context Start was given is
//     done; Wait then returns when the last goroutine has, leaving no
//     connection open. Jobs under way then are carried on with by the next
//     Manager.
//   - It is safe for use by many goroutines at once.
type Manager struct {
	links  LinkSource
	places Places
	store  Store
	http   *http.Client
	share  *http.Client
	env    env

	// ctx is what everything the manager runs is bound to; nil before Start.
	ctx  context.Context
	wg   sync.WaitGroup
	save chan struct{}

	mu      sync.Mutex
	jobs    []Job
	workers map[string]*worker
	subs    map[chan struct{}]struct{}
	// written is when each running job's progress was last written down.
	written map[string]time.Time
	// stopped says the context is done and the last save has been made:
	// changes from here on are saved as they are made.
	stopped bool
}

// worker is a job under way.
type worker struct {
	cancel context.CancelFunc
	// endsAt and wake are a recording's: when it ends, in nanoseconds since
	// 1970, which Stop may bring forward, and how to have it notice.
	endsAt atomic.Int64
	wake   func()
}

// NewManager makes a manager that holds no jobs and does nothing until
// Start.
func NewManager(o Options) *Manager {
	m := &Manager{
		links:   o.Links,
		places:  o.Places,
		store:   o.Store,
		http:    o.HTTP,
		share:   o.ShareHTTP,
		save:    make(chan struct{}, 1),
		workers: map[string]*worker{},
		subs:    map[chan struct{}]struct{}{},
		written: map[string]time.Time{},
	}
	if m.links == nil {
		m.links = LinkFunc(func(context.Context, Job) (Stream, error) {
			return Stream{}, &Unobtainable{Message: "There is no portal to ask for this"}
		})
	}
	if m.places == nil {
		m.places = PlaceFunc(func() (sink.Place, bool) { return sink.Place{}, false })
	}
	if m.store == nil {
		m.store = MemoryStore()
	}
	if m.http == nil {
		m.http = relay.NewClient(nil)
	}
	if m.share == nil {
		m.share = m.http
	}
	m.env = env{t: defaultTiming(), now: o.Now, sleep: o.Sleep, log: o.Log}
	if o.timing != nil {
		m.env.t = *o.timing
	}
	if m.env.now == nil {
		m.env.now = time.Now
	}
	if m.env.sleep == nil {
		m.env.sleep = sleep
	}
	if m.env.log == nil {
		m.env.log = func(string) {}
	}
	return m
}

// sleep waits for d, or until ctx is done.
func sleep(ctx context.Context, d time.Duration) error {
	if d <= 0 {
		return ctx.Err()
	}
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-timer.C:
		return nil
	}
}

// Start reads the jobs the store holds and carries on with those that were
// not finished, for as long as ctx is not done. It reads the store before it
// returns, so that Jobs is right as soon as it does, and then returns: the
// work goes on behind it. Calling it again does nothing.
func (m *Manager) Start(ctx context.Context) {
	m.mu.Lock()
	if m.ctx != nil {
		m.mu.Unlock()
		return
	}
	m.ctx = ctx
	kept, err := m.store.Load()
	if err != nil {
		m.env.log(fmt.Sprintf("reading the saved jobs: %v", err))
		kept = nil
	}
	// Whatever was under way when the last process died is waiting again.
	waiting := cloneJobs(kept)
	have := map[string]bool{}
	for i := range waiting {
		if waiting[i].Active() {
			waiting[i].State, waiting[i].Rate = Queued, 0
		}
		have[waiting[i].ID] = true
	}
	added := false
	for _, job := range m.jobs {
		if !have[job.ID] {
			waiting = append(waiting, job)
			added = true
		}
	}
	m.jobs = waiting
	if added {
		m.dirty()
	}
	m.changed()
	m.wg.Add(1)
	m.mu.Unlock()

	go m.keep()
	m.schedule()
}

// Wait returns once everything Start set going has stopped, which it does
// when Start's context is done: no goroutine of the manager's is left, and
// no connection of its own open. It returns at once if Start was not called.
func (m *Manager) Wait() { m.wg.Wait() }

// keep writes the jobs to the store when they have changed, and once more
// when the manager stops.
func (m *Manager) keep() {
	defer m.wg.Done()
	for {
		select {
		case <-m.save:
			m.write(m.Jobs())
		case <-m.ctx.Done():
			// Written with the lock held, as every save from here on is: a
			// change made while this one is on its way to the store must not
			// be written first and then written over.
			m.mu.Lock()
			m.stopped = true
			m.write(cloneJobs(m.jobs))
			m.mu.Unlock()
			return
		}
	}
}

func (m *Manager) write(jobs []Job) {
	if err := m.store.Save(jobs); err != nil {
		m.env.log(fmt.Sprintf("saving the jobs: %v", err))
	}
}

// Jobs is every job, in the order they were asked for, which is oldest
// first. It is a copy: changing it changes nothing here.
func (m *Manager) Jobs() []Job {
	m.mu.Lock()
	defer m.mu.Unlock()
	return cloneJobs(m.jobs)
}

// Active reports whether anything is waiting or under way: what the server
// must stay up for.
func (m *Manager) Active() bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, job := range m.jobs {
		if job.Active() {
			return true
		}
	}
	return false
}

// Subscribe gives a channel that is sent to whenever Jobs would answer
// differently than it did. Changes that come close together are told as
// one, and a subscriber that is not listening never holds the manager up:
// read Jobs after each tick for how things stand. cancel ends it.
func (m *Manager) Subscribe() (ch <-chan struct{}, cancel func()) {
	tick := make(chan struct{}, 1)
	m.mu.Lock()
	m.subs[tick] = struct{}{}
	m.mu.Unlock()
	return tick, func() {
		m.mu.Lock()
		delete(m.subs, tick)
		m.mu.Unlock()
	}
}

// Add queues jobs, and returns them as they were queued. Each is given an ID
// if it has none, and a CreatedAt of now if it has none; it starts Queued,
// Retryable, with nothing sent. One whose ID is already in the list is left
// out, and so is one bound for the Path a job of the same Profile is already
// waiting, under way or paused for: the same file is not saved twice at once.
func (m *Manager) Add(jobs ...Job) []Job {
	m.mu.Lock()
	now := m.env.now()
	var added []Job
	for _, job := range jobs {
		job.Origin = job.Origin.clone()
		if job.ID == "" {
			job.ID = newID()
		}
		if m.index(job.ID) >= 0 || m.bound(job.Profile, job.Path) {
			continue
		}
		if job.CreatedAt.IsZero() {
			job.CreatedAt = now
		}
		if job.Total <= 0 {
			job.Total = Unknown
		}
		job.State, job.Retryable = Queued, true
		job.Rate, job.Error, job.FinishedAt = 0, "", time.Time{}
		m.jobs = append(m.jobs, job)
		added = append(added, job)
	}
	if len(added) > 0 {
		m.dirty()
		m.changed()
	}
	m.mu.Unlock()
	m.schedule()
	return cloneJobs(added)
}

// bound reports whether a job of profile is waiting, under way or paused for
// path.
// Call with mu held.
func (m *Manager) bound(profile, path string) bool {
	for _, job := range m.jobs {
		if (job.Active() || job.State == Paused) && job.Profile == profile && job.Path == path {
			return true
		}
	}
	return false
}

// Cancel stops a job that is waiting, under way or paused, and has the share
// drop what it holds of it. The job stays in the list as Cancelled, and can
// be tried again.
func (m *Manager) Cancel(id string) {
	m.cancelWhere(func(job Job) bool { return job.ID == id })
}

// CancelAll cancels every file that is waiting, under way or paused, as
// Cancel would each, and all at once: none of those waiting is started on the
// way. Recordings are left alone: one is cancelled, or stopped and kept, by
// name.
func (m *Manager) CancelAll() {
	m.cancelWhere(func(job Job) bool { return job.Kind == File })
}

// cancelWhere cancels the jobs which says to, of those that can be.
func (m *Manager) cancelWhere(which func(Job) bool) {
	var stop []*worker
	var drop []Job
	m.mu.Lock()
	now := m.env.now()
	cancelled := false
	for i := range m.jobs {
		job := m.jobs[i]
		if !(job.Active() || job.State == Paused) || !which(job) {
			continue
		}
		m.jobs[i].State, m.jobs[i].FinishedAt, m.jobs[i].Rate = Cancelled, now, 0
		cancelled = true
		if w := m.workers[job.ID]; w != nil {
			// The worker tidies the share as it stops, before the next job
			// can start.
			stop = append(stop, w)
		} else if job.Bytes > 0 && m.running() {
			job.Origin = job.Origin.clone()
			drop = append(drop, job)
		}
	}
	if !cancelled {
		m.mu.Unlock()
		return
	}
	m.dirty()
	m.changed()
	if len(drop) > 0 {
		m.wg.Add(1)
	}
	m.mu.Unlock()

	for _, w := range stop {
		w.cancel()
	}
	if len(drop) > 0 {
		go func() {
			defer m.wg.Done()
			for _, job := range drop {
				m.discard(job)
			}
		}()
	}
}

// PauseAll sets every file that is waiting or under way aside as Paused. The
// one under way stops where it is, and the share keeps what it holds of it,
// so ResumeAll carries on from there. Recordings are left alone: a channel
// does not wait. A file added afterwards is not paused, and goes ahead.
func (m *Manager) PauseAll() {
	var stop []*worker
	m.mu.Lock()
	paused := false
	for i := range m.jobs {
		job := &m.jobs[i]
		if job.Kind != File || !job.Active() {
			continue
		}
		job.State, job.Rate = Paused, 0
		delete(m.written, job.ID)
		paused = true
		if w := m.workers[job.ID]; w != nil {
			stop = append(stop, w)
		}
	}
	if paused {
		m.dirty()
		m.changed()
	}
	m.mu.Unlock()
	for _, w := range stop {
		w.cancel()
	}
}

// ResumeAll has every paused job wait its turn again, each carrying on from
// what the share holds of it.
func (m *Manager) ResumeAll() {
	m.mu.Lock()
	resumed := false
	for i := range m.jobs {
		if m.jobs[i].State == Paused {
			m.jobs[i].State = Queued
			resumed = true
		}
	}
	if resumed {
		m.dirty()
		m.changed()
	}
	m.mu.Unlock()
	m.schedule()
}

// Stop ends a recording now, as if its time were up, and keeps what was
// recorded: the share stores it and the job ends as Done. For anything with
// nothing to keep (a file, or a recording that has not begun) this is
// Cancel.
func (m *Manager) Stop(id string) {
	m.mu.Lock()
	i := m.index(id)
	if i < 0 || !m.jobs[i].Active() {
		m.mu.Unlock()
		return
	}
	job := m.jobs[i]
	if keeps := job.Kind == Live && (job.State != Queued || job.Bytes > 0); !keeps {
		m.mu.Unlock()
		m.Cancel(id)
		return
	}
	now := m.env.now()
	if !job.EndsAt.IsZero() && !job.EndsAt.After(now) {
		m.mu.Unlock()
		return
	}
	m.jobs[i].EndsAt = now
	m.dirty()
	m.changed()
	w := m.workers[id]
	var wake func()
	if w != nil {
		w.endsAt.Store(now.UnixNano())
		wake = w.wake
	}
	m.mu.Unlock()
	if wake != nil {
		wake()
	}
}

// Retry queues a job that failed or was cancelled again. It carries on from
// what the share still holds. One that is not Retryable is left as it is: it
// would only fail the same way.
func (m *Manager) Retry(id string) {
	m.mu.Lock()
	if i := m.index(id); i >= 0 {
		job := &m.jobs[i]
		if (job.State == Failed || job.State == Cancelled) && job.Retryable {
			job.State, job.Error, job.FinishedAt, job.Rate = Queued, "", time.Time{}, 0
			m.dirty()
			m.changed()
		}
	}
	m.mu.Unlock()
	m.schedule()
}

// Remove takes a job that is over off the list. Cancel one that is waiting,
// under way or paused, first.
func (m *Manager) Remove(id string) {
	m.drop(func(job Job) bool { return job.ID == id && !job.Active() && job.State != Paused })
}

// ClearFinished takes the jobs that are done or were cancelled off the list,
// and those that failed and are not Retryable. Other failed ones stay, to be
// tried again or removed.
func (m *Manager) ClearFinished() {
	m.drop(func(job Job) bool {
		return job.State == Done || job.State == Cancelled || (job.State == Failed && !job.Retryable)
	})
}

// ClearFailed takes every job that failed off the list, those that could be
// tried again among them. What is done, cancelled, waiting or under way stays.
func (m *Manager) ClearFailed() {
	m.drop(func(job Job) bool { return job.State == Failed })
}

// ---------------------------------------------------------------------------

// drop takes the jobs gone says to off the list.
func (m *Manager) drop(gone func(Job) bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	kept := make([]Job, 0, len(m.jobs))
	for _, job := range m.jobs {
		if gone(job) {
			delete(m.written, job.ID)
			continue
		}
		kept = append(kept, job)
	}
	if len(kept) == len(m.jobs) {
		return
	}
	m.jobs = kept
	m.dirty()
	m.changed()
}

// index is where the job with id is in the list, or -1. Call with mu held.
func (m *Manager) index(id string) int {
	for i := range m.jobs {
		if m.jobs[i].ID == id {
			return i
		}
	}
	return -1
}

// running reports whether the manager has been started and not yet stopped:
// whether a goroutine may still be set going. Call with mu held.
func (m *Manager) running() bool { return m.ctx != nil && !m.stopped && m.ctx.Err() == nil }

// dirty has the jobs written down, soon. Call with mu held.
func (m *Manager) dirty() {
	switch {
	case m.ctx == nil:
		// Not started: the store has not been read, and is not written over.
	case m.stopped:
		m.write(cloneJobs(m.jobs))
	default:
		select {
		case m.save <- struct{}{}:
		default:
		}
	}
}

// changed tells whoever is listening that Jobs has changed. Call with mu
// held.
func (m *Manager) changed() {
	for tick := range m.subs {
		select {
		case tick <- struct{}{}:
		default:
		}
	}
}

// schedule starts whatever may start now: every waiting recording, and the
// oldest waiting file if none is under way.
func (m *Manager) schedule() {
	m.mu.Lock()
	defer m.mu.Unlock()
	for m.running() {
		next := -1
		filing := false
		for i, job := range m.jobs {
			if _, busy := m.workers[job.ID]; busy {
				filing = filing || job.Kind == File
				continue
			}
			if job.State == Queued && job.Kind == Live {
				next = i
				break
			}
		}
		if next < 0 && !filing {
			for i, job := range m.jobs {
				if job.State != Queued || job.Kind != File {
					continue
				}
				if _, busy := m.workers[job.ID]; busy {
					continue
				}
				if next < 0 || job.CreatedAt.Before(m.jobs[next].CreatedAt) {
					next = i
				}
			}
		}
		if next < 0 {
			return
		}
		job := &m.jobs[next]
		job.State, job.Error, job.FinishedAt = Running, "", time.Time{}
		m.dirty()
		m.changed()

		id := job.ID
		ctx, cancel := context.WithCancel(m.ctx)
		w := &worker{cancel: cancel}
		m.workers[id] = w
		m.wg.Add(1)
		go func() {
			defer m.wg.Done()
			m.work(ctx, id, w)
			cancel()
			m.mu.Lock()
			if m.workers[id] == w {
				delete(m.workers, id)
			}
			m.mu.Unlock()
			m.schedule()
		}()
	}
}

// work is one job, start to finish. It never fails: what goes wrong is
// written on the job.
func (m *Manager) work(ctx context.Context, id string, w *worker) {
	m.mu.Lock()
	i := m.index(id)
	if i < 0 {
		m.mu.Unlock()
		return
	}
	job := m.jobs[i]
	job.Origin = job.Origin.clone()
	m.mu.Unlock()

	to, have := m.places.Place()
	length, err := m.transfer(ctx, job, to, have, w)

	// Cancelled by hand, the share is told to drop it. Stopped with the
	// server, it is left as it is, to be carried on with next time.
	if m.cancelled(id) {
		if have {
			m.discard(job)
		}
		return
	}
	// A file that was stored as the server stopped is stored all the same:
	// left as under way, the next run would look for an upload that is gone.
	if err != nil && ctx.Err() != nil {
		return
	}

	var gaveUp *failed
	var refused *webdav.Error
	ended := m.end(id, func(job *Job) {
		switch {
		case err == nil:
			job.State, job.Bytes, job.Total, job.Error = Done, length, length, ""
		case errors.As(err, &gaveUp):
			job.State, job.Error, job.Retryable = Failed, gaveUp.message, gaveUp.again
		case errors.As(err, &refused):
			job.State, job.Error = Failed, refused.Text(to.String())
		default:
			m.env.log(fmt.Sprintf("job %s: %v", id, err))
			job.State, job.Error = Failed, fmt.Sprintf("Something went wrong: %v", err)
		}
	})
	// Cancelled as it ended: it is thrown away all the same.
	if !ended && have && m.cancelled(id) {
		m.discard(job)
	}
}

// cancelled reports whether the job with id stands as Cancelled.
func (m *Manager) cancelled(id string) bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	i := m.index(id)
	return i >= 0 && m.jobs[i].State == Cancelled
}

// transfer does a job's work, and returns the file's length once it is
// stored. A panic along the way fails the one job, not the server.
func (m *Manager) transfer(ctx context.Context, job Job, to sink.Place, have bool, w *worker) (length int64, err error) {
	defer func() {
		if r := recover(); r != nil {
			err = fmt.Errorf("%v", r)
		}
	}()
	if !have {
		return 0, fail("There is nowhere to save to. Choose where in Settings.")
	}
	if len(pathNames(job.Path)) == 0 {
		return 0, &failed{message: "This was queued with no name to save it under", again: false}
	}
	began := m.env.now()
	meter := newMeter(func() int64 { return m.env.now().Sub(began).Milliseconds() })
	client := relay.ForOneTitle(m.http)
	defer client.CloseIdleConnections()
	fetch := &fetcher{client: client, idleFor: m.env.t.readIdle, onRead: meter.read}
	links := freshLinks(m.links, job)
	endsAt := func() time.Time { return time.Unix(0, w.endsAt.Load()) }

	var src source
	if job.Kind == Live {
		live := &liveSource{env: m.env, fetch: fetch, links: links, endsAt: endsAt}
		src = live
		// Read and made known together, so that a Stop falls on one side or
		// the other.
		m.mu.Lock()
		if i := m.index(job.ID); i >= 0 && !m.jobs[i].EndsAt.IsZero() {
			// One with no end at all is taken as over (the zero the worker
			// starts with): there is no telling how long was meant.
			w.endsAt.Store(m.jobs[i].EndsAt.UnixNano())
		}
		w.wake = live.wake
		m.mu.Unlock()
		defer func() {
			m.mu.Lock()
			w.wake = nil
			m.mu.Unlock()
		}()
	} else {
		src = &fileSource{env: m.env, fetch: fetch, links: links}
	}
	defer src.close()

	into := to.Open(m.share)
	defer into.Close()
	t := newTransfer(m.env, job, into, src, endsAt, meter,
		func(rate int64) { m.speed(job.ID, rate) },
		func(p progress) { m.progress(job.ID, p) })
	return t.run(ctx)
}

// discard has the share drop what it holds of job. Best effort: an upload
// nobody asks after is dropped there in time.
func (m *Manager) discard(job Job) {
	to, ok := m.places.Place()
	if !ok || len(pathNames(job.Path)) == 0 {
		return
	}
	ctx, cancel := context.WithTimeout(m.ctx, m.env.t.discardWithin)
	defer cancel()
	into := to.Open(m.share)
	defer into.Close()
	if err := into.Delete(ctx, job.Path); err != nil {
		m.env.log(fmt.Sprintf("dropping %s from the share: %v", job.Title, err))
	}
}

// progress takes in a running job's progress. It is written down at once
// when the state changes, else now and then.
func (m *Manager) progress(id string, to progress) {
	m.mu.Lock()
	defer m.mu.Unlock()
	i := m.index(id)
	if i < 0 {
		return
	}
	job := &m.jobs[i]
	if job.State != Running && job.State != Storing {
		return
	}
	before := *job
	job.State, job.Bytes, job.Total, job.Cursor, job.Rate = to.state, to.sent, to.total, to.cursor, to.rate
	if job.State == before.State && job.Bytes == before.Bytes && job.Total == before.Total &&
		job.Cursor == before.Cursor && job.Rate == before.Rate {
		return
	}
	m.changed()
	now := m.env.now()
	if job.State != before.State || now.Sub(m.written[id]) >= m.env.t.checkpointEvery {
		m.written[id] = now
		m.dirty()
	}
}

// speed takes in how fast a running job is going. Shown, and not written
// down: it is stale as soon as it is said.
func (m *Manager) speed(id string, rate int64) {
	m.mu.Lock()
	defer m.mu.Unlock()
	i := m.index(id)
	if i < 0 || m.jobs[i].State != Running || m.jobs[i].Rate == rate {
		return
	}
	m.jobs[i].Rate = rate
	m.changed()
}

// end ends a job that is still under way, and reports whether it did; one
// cancelled meanwhile stays cancelled.
func (m *Manager) end(id string, how func(*Job)) bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	i := m.index(id)
	if i < 0 || (m.jobs[i].State != Running && m.jobs[i].State != Storing) {
		return false
	}
	how(&m.jobs[i])
	m.jobs[i].FinishedAt, m.jobs[i].Rate = m.env.now(), 0
	delete(m.written, id)
	m.dirty()
	m.changed()
	return true
}

func newID() string {
	b := make([]byte, 8)
	if _, err := rand.Read(b); err != nil {
		panic("transfers: no randomness: " + err.Error())
	}
	return hex.EncodeToString(b)
}
