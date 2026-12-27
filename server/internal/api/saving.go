package api

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"fmt"
	"net/http"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/chinmay28/cobalt/server/internal/hub"
	"github.com/chinmay28/cobalt/server/internal/profiles"
	"github.com/chinmay28/cobalt/server/internal/relay"
	"github.com/chinmay28/cobalt/server/internal/save"
	"github.com/chinmay28/cobalt/server/internal/stalker"
	"github.com/chinmay28/cobalt/server/internal/transfers"
	"github.com/chinmay28/cobalt/server/internal/webdav"
)

// Sessions is as much of the hub as saving asks of it: an open session of a
// profile, its channels, and a way to say the profile is in use. *hub.Hub is
// one.
type Sessions interface {
	// Portal is the open session of a profile; profiles.ErrNotFound for one
	// that is not kept, the portal's *stalker.Error when the login fails.
	Portal(ctx context.Context, profile string) (*stalker.Portal, error)
	// Live is the profile's channels, asked for again if refresh is set.
	Live(ctx context.Context, profile string, refresh bool) (*hub.Live, error)
	// Touch says the profile is in use.
	Touch(profile string)
}

const (
	// sandFile and transfersFile are what is kept in the data directory:
	// where things are saved to, and what is being saved.
	sandFile      = "sand.json"
	transfersFile = "transfers.json"

	// maxPlans plans are held at once, each until plansLapse after it was
	// last asked about. A page holds one, while its dialog is open.
	maxPlans   = 16
	plansLapse = 10 * time.Minute

	// awakeEvery is how often the profiles being saved from are said to be
	// in use, so that their sessions are not let go of half-way.
	awakeEvery = time.Minute

	// tryWithin bounds trying a share out; sizeWithin asking one link what
	// it is.
	tryWithin  = 45 * time.Second
	sizeWithin = 30 * time.Second

	// maxRecording is the longest a recording may be asked to run: 12 hours.
	maxRecording = 12 * 60
	// maxUnder is how many folders deep a page may say something was found.
	maxUnder = 8
)

// Saving is saving what the portal plays: where to (SAND Harbor's share, a
// NAS or any other WebDAV share, a folder on this machine), the queue of
// films and recordings on their way there, and the working out of what a
// folder holds before it is queued.
//
// The contract:
//
//   - NewSaving reads what is kept in the data directory and carries on with
//     the jobs that were waiting or under way; Close stops the work, which
//     the next Saving over the same directory picks up. Between the two,
//     Routes may be given any number of muxes.
//   - What is saved is read by this server and sent on a part at a time: no
//     file is ever held whole in memory, nor on disk unless a folder on
//     this machine is where it is being saved.
//   - The share's password is kept in the data directory, in a file only its
//     owner reads, and is never sent to a page or to the log. Nor is a link.
//   - It is safe for use by many goroutines at once.
//
// A nil *Saving is a server that does not save: Available says so, and
// Close does nothing.
type Saving struct {
	sessions Sessions
	logTo    func(string)
	settings *save.SettingsStore
	manager  *transfers.Manager
	http     *http.Client // to the stream servers
	share    *http.Client // to the share, straight from here
	plans    *plans
	now      func() time.Time

	ctx    context.Context
	cancel context.CancelFunc
	wg     sync.WaitGroup
	closed sync.Once
	// trying is held while a share is tried out and kept: one at a time.
	trying sync.Mutex
}

// NewSaving starts saving. dir is the data directory, where the share's
// settings (sand.json) and the queue (transfers.json) are kept; sessions is
// the hub; streams carries what is fetched from the portal's servers, straight
// from here when nil; log takes what there is to say, nothing when nil.
func NewSaving(dir string, sessions Sessions, streams *http.Client, log func(string)) *Saving {
	if streams == nil {
		streams = relay.NewClient(nil)
	}
	ctx, cancel := context.WithCancel(context.Background())
	s := &Saving{
		sessions: sessions, logTo: log, http: streams, share: relay.NewClient(nil), now: time.Now,
		plans: &plans{max: maxPlans, lapse: plansLapse, now: time.Now},
		ctx:   ctx, cancel: cancel,
	}
	settings, err := save.OpenSettings(filepath.Join(dir, sandFile))
	if err != nil {
		s.log(err.Error())
	}
	s.settings = settings
	s.manager = transfers.NewManager(transfers.Options{
		Links:  transfers.LinkFunc(s.link),
		Places: settings,
		Store:  transfers.FileStore(filepath.Join(dir, transfersFile)),
		HTTP:   s.http, ShareHTTP: s.share,
		Log: s.log,
	})
	s.manager.Start(ctx)
	s.wg.Add(1)
	go func() {
		defer s.wg.Done()
		keepAwake(ctx, awakeEvery, s.manager.Jobs, sessions.Touch)
	}()
	return s
}

// Available reports whether this server saves at all: what the page's
// "saves" is.
func (s *Saving) Available() bool { return s != nil }

// Close stops the work and waits for it to have stopped. What was waiting or
// under way is kept, for the next time.
func (s *Saving) Close() {
	if s == nil {
		return
	}
	s.closed.Do(func() {
		s.cancel()
		s.plans.clear()
		s.manager.Wait()
		s.wg.Wait()
	})
}

func (s *Saving) log(m string) {
	if s.logTo != nil {
		s.logTo("saving: " + stalker.RedactText(m))
	}
}

// Routes adds saving's endpoints to mux, each behind guard: the login, when
// the server asks for one. A nil guard lets everyone in.
//
//	GET    /api/sand                        where things are saved: {configured, url, user, folder, hasPassword}
//	PUT    /api/sand                        try {url, user, password, folder} out, and keep it if the share takes a file
//	DELETE /api/sand                        forget it
//	GET    /api/transfers                   {jobs, share}: what is waiting, under way and over, oldest first
//	POST   /api/transfers/{id}/cancel       stop one, and have the share drop what it holds of it
//	POST   /api/transfers/{id}/stop         end a recording now, and keep it
//	POST   /api/transfers/{id}/retry        queue one that failed or was cancelled again
//	DELETE /api/transfers/{id}              take one that is over off the list
//	POST   /api/transfers/clear             take off all that are done with
//	POST   /api/transfers/clear-failed      take off all that failed, those that could be tried again too
//	POST   /api/transfers/cancel            cancel every file that is waiting, under way or paused
//	POST   /api/transfers/pause             set every file that is waiting or under way aside, keeping what the share holds
//	POST   /api/transfers/resume            have every paused file wait its turn again
//	POST   /api/profiles/{id}/record        record {channel, minutes} from now
//	POST   /api/profiles/{id}/plans         work out what saving {item, under} or {query, title, under} holds: {id}
//	GET    /api/plans/{id}                  how far that has got
//	POST   /api/plans/{id}/queue            queue what it found: {queued}
//	DELETE /api/plans/{id}                  done with it
func (s *Saving) Routes(mux *http.ServeMux, guard func(http.HandlerFunc) http.HandlerFunc) {
	if guard == nil {
		guard = func(h http.HandlerFunc) http.HandlerFunc { return h }
	}
	route := func(pattern string, h http.HandlerFunc) { mux.HandleFunc(pattern, guard(h)) }
	route("GET /api/sand", s.getSand)
	route("PUT /api/sand", s.putSand)
	route("DELETE /api/sand", s.forgetSand)
	route("GET /api/transfers", s.listTransfers)
	route("POST /api/transfers/clear", s.allTransfers(s.manager.ClearFinished))
	route("POST /api/transfers/clear-failed", s.allTransfers(s.manager.ClearFailed))
	route("POST /api/transfers/cancel", s.allTransfers(s.manager.CancelAll))
	route("POST /api/transfers/pause", s.allTransfers(s.manager.PauseAll))
	route("POST /api/transfers/resume", s.allTransfers(s.manager.ResumeAll))
	route("POST /api/transfers/{id}/cancel", s.changeTransfer(s.manager.Cancel))
	route("POST /api/transfers/{id}/stop", s.changeTransfer(s.manager.Stop))
	route("POST /api/transfers/{id}/retry", s.changeTransfer(s.manager.Retry))
	route("DELETE /api/transfers/{id}", s.removeTransfer)
	route("POST /api/profiles/{id}/record", s.record)
	route("POST /api/profiles/{id}/plans", s.startPlan)
	route("GET /api/plans/{id}", s.getPlan)
	route("POST /api/plans/{id}/queue", s.queuePlan)
	route("DELETE /api/plans/{id}", s.dropPlan)
}

// failWith answers for an error from the hub or a portal, as the rest of the
// API does.
func (s *Saving) failWith(w http.ResponseWriter, r *http.Request, err error) {
	portal := stalker.AsError(err)
	switch {
	case r.Context().Err() != nil:
		// The page went away; nobody is listening.
	case errors.Is(err, profiles.ErrNotFound):
		fail(w, http.StatusNotFound, "NO_SUCH_PROFILE", "no such profile")
	case portal != nil:
		writeJSON(w, http.StatusBadGateway, failure{
			Error:  stalker.RedactText(portal.Error()),
			Code:   "PORTAL_" + strings.ToUpper(portal.Kind.String()),
			Detail: portal.Detail,
			Status: portal.Code,
		})
	default:
		s.log("internal error: " + err.Error())
		fail(w, http.StatusInternalServerError, "INTERNAL", "something went wrong on the server")
	}
}

// --- where things are saved ---

// sandView is the share as a page is told of it: never its password.
type sandView struct {
	Configured bool `json:"configured"`
	// Kind is "share" or "folder"; "" while nothing is set.
	Kind string `json:"kind,omitempty"`
	// Path is the folder on the server, for a folder.
	Path string `json:"path,omitempty"`
	// Whole says the share takes no file in parts, so that one interrupted
	// begins again. It is said when a share has just been tried out.
	Whole       bool   `json:"whole,omitempty"`
	URL         string `json:"url"`
	User        string `json:"user"`
	Folder      string `json:"folder"`
	HasPassword bool   `json:"hasPassword"`
}

func (s *Saving) sand() sandView {
	kept, ok := s.settings.Get()
	if !ok {
		return sandView{}
	}
	if kept.Local() {
		return sandView{Configured: true, Kind: save.KindFolder, Path: kept.Path}
	}
	return sandView{Configured: true, Kind: save.KindShare, URL: kept.URL, User: kept.User, Folder: kept.Folder, HasPassword: kept.Password != ""}
}

func (s *Saving) getSand(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.sand())
}

// putSand tries a share out and keeps it if files can be saved to it; what
// was kept before stays if not.
func (s *Saving) putSand(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Kind     string `json:"kind"`
		Path     string `json:"path"`
		URL      string `json:"url"`
		User     string `json:"user"`
		Password string `json:"password"`
		Folder   string `json:"folder"`
	}
	if !read(w, r, &body) {
		return
	}
	next, err := save.Settings{Kind: body.Kind, Path: body.Path, URL: body.URL, User: body.User, Password: body.Password, Folder: body.Folder}.Clean()
	var bad *save.BadSettings
	if errors.As(err, &bad) {
		writeJSON(w, http.StatusBadRequest, failure{Error: bad.Reason, Code: "BAD_REQUEST", Fields: map[string]string{bad.Field: bad.Reason}})
		return
	}
	if err != nil {
		s.failWith(w, r, err)
		return
	}
	s.trying.Lock()
	defer s.trying.Unlock()
	// No password given keeps the one that is kept, for the server it was
	// given for and no other: a page must not be able to have it sent
	// somewhere else by changing the address beside it.
	if kept, ok := s.settings.Get(); ok && next.Password == "" && kept.SameServer(next) {
		next.Password = kept.Password
	}
	place, _ := next.Place()
	ctx, cancel := context.WithTimeout(r.Context(), tryWithin)
	defer cancel()
	info, err := save.TryPlace(ctx, s.share, place)
	if err != nil {
		if r.Context().Err() == nil {
			status, f := sandFailure(err, place.String())
			s.log("the share was tried and would not do: " + f.Error)
			writeJSON(w, status, f)
		}
		return
	}
	if err := s.settings.Put(next); err != nil {
		s.log("the share's settings could not be kept: " + err.Error())
		fail(w, http.StatusInternalServerError, "INTERNAL", "the share answered, and its settings could not be kept on the server")
		return
	}
	s.log("saving to " + place.String())
	view := s.sand()
	view.Whole = info.Whole
	writeJSON(w, http.StatusOK, view)
}

func (s *Saving) forgetSand(w http.ResponseWriter, r *http.Request) {
	s.trying.Lock()
	defer s.trying.Unlock()
	if err := s.settings.Forget(); err != nil {
		s.failWith(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// sandFailure is how a share's failure is put to the page: 502, since it is
// the share's and not this server's, with a code the page has words for.
// address is the share's, without its password.
func sandFailure(err error, address string) (int, failure) {
	e := webdav.AsError(err)
	if e == nil {
		if errors.Is(err, context.DeadlineExceeded) {
			return http.StatusBadGateway, failure{Error: "the share did not answer in time", Code: "SAND_UNREACHABLE"}
		}
		return http.StatusBadGateway, failure{Error: "the share could not be tried", Code: "SAND_FAILED", Detail: stalker.RedactText(err.Error())}
	}
	words := strings.TrimRight(e.Text(address), ".")
	f := failure{Error: words, Code: "SAND_FAILED", Status: e.Code}
	switch {
	case e.Kind == webdav.Unreachable:
		f.Code = "SAND_UNREACHABLE"
	case e.Kind == webdav.WrongPassword:
		f.Code = "SAND_AUTH"
	case e.Kind == webdav.NotWebDAV:
		f.Code = "SAND_NOT_DAV"
	case e.Kind == webdav.NoFolder, e.Kind == webdav.Denied, e.Kind == webdav.Refused && e.Code == http.StatusForbidden:
		f.Code = "SAND_FORBIDDEN"
	case e.Kind == webdav.Full, e.Kind == webdav.Refused && e.Code == http.StatusInsufficientStorage:
		f.Code = "SAND_FULL"
	default:
		// The page shows what the share said, where it said anything.
		if f.Detail = strings.TrimSpace(e.Message); f.Detail == "" {
			f.Detail = words
		}
	}
	return http.StatusBadGateway, f
}

// configured reports whether there is a share to save to; false, having
// answered, if there is none.
func (s *Saving) configured(w http.ResponseWriter) bool {
	if _, ok := s.settings.Place(); !ok {
		fail(w, http.StatusConflict, "SAND_NOT_SET", "there is nowhere to save to yet: choose where in Settings first")
		return false
	}
	return true
}

// --- what is being saved ---

// transferView is a job as a page is sent it: how it is doing, and nothing
// of what the portal is asked for it.
type transferView struct {
	ID      string          `json:"id"`
	Profile string          `json:"profile"`
	Kind    transfers.Kind  `json:"kind"`
	State   transfers.State `json:"state"`
	Title   string          `json:"title"`
	Folder  string          `json:"folder,omitempty"`
	Path    string          `json:"path"`
	Bytes   int64           `json:"bytes"`
	// Total is -1 while nobody knows.
	Total     int64  `json:"total"`
	Rate      int64  `json:"rate"`
	Error     string `json:"error"`
	Retryable bool   `json:"retryable"`
	// The times are RFC 3339, to the millisecond; those not set are left out.
	EndsAt     *time.Time `json:"endsAt,omitempty"`
	CreatedAt  time.Time  `json:"createdAt"`
	FinishedAt *time.Time `json:"finishedAt,omitempty"`
}

func viewOf(job transfers.Job) transferView {
	at := func(t time.Time) *time.Time {
		if t.IsZero() {
			return nil
		}
		t = t.UTC().Truncate(time.Millisecond)
		return &t
	}
	v := transferView{
		ID: job.ID, Profile: job.Profile, Kind: job.Kind, State: job.State, Title: job.Title,
		Folder: job.Folder, Path: job.Path, Bytes: job.Bytes, Total: job.Total, Rate: job.Rate,
		Error: job.Error, Retryable: job.Retryable,
		EndsAt: at(job.EndsAt), FinishedAt: at(job.FinishedAt),
		CreatedAt: job.CreatedAt.UTC().Truncate(time.Millisecond),
	}
	if v.Total <= 0 {
		v.Total = transfers.Unknown
	}
	return v
}

// shareView is where things are saved as the list of transfers names it:
// a share's address and folder, or a folder's path.
type shareView struct {
	Configured bool   `json:"configured"`
	Kind       string `json:"kind,omitempty"`
	Path       string `json:"path,omitempty"`
	URL        string `json:"url"`
	Folder     string `json:"folder"`
}

func (s *Saving) listTransfers(w http.ResponseWriter, r *http.Request) {
	jobs := s.manager.Jobs()
	out := struct {
		Jobs []transferView `json:"jobs"`
		// Share is null while there is nowhere to save to.
		Share *shareView `json:"share"`
	}{Jobs: make([]transferView, len(jobs))}
	for i, job := range jobs {
		out.Jobs[i] = viewOf(job)
	}
	if kept, ok := s.settings.Get(); ok {
		out.Share = &shareView{Configured: true, Kind: save.KindShare, URL: kept.URL, Folder: kept.Folder}
		if kept.Local() {
			out.Share = &shareView{Configured: true, Kind: save.KindFolder, Path: kept.Path}
		}
	}
	writeJSON(w, http.StatusOK, out)
}

// transfer is the job with id as it stands, and false if there is none.
func (s *Saving) transfer(id string) (transfers.Job, bool) {
	for _, job := range s.manager.Jobs() {
		if job.ID == id {
			return job, true
		}
	}
	return transfers.Job{}, false
}

// changeTransfer is the handler that does change to a job and answers with
// the job as that left it. What cannot be done to a job as it stands (a
// second cancel, a retry of one under way) changes nothing and is no error.
func (s *Saving) changeTransfer(change func(id string)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		id := r.PathValue("id")
		if _, ok := s.transfer(id); !ok {
			fail(w, http.StatusNotFound, "NO_SUCH_TRANSFER", "no such download or recording")
			return
		}
		change(id)
		job, ok := s.transfer(id)
		if !ok {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		writeJSON(w, http.StatusOK, viewOf(job))
	}
}

func (s *Saving) removeTransfer(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	s.manager.Remove(id)
	if job, ok := s.transfer(id); ok && (job.Active() || job.State == transfers.Paused) {
		fail(w, http.StatusConflict, "TRANSFER_ACTIVE", "that is still waiting, under way or paused: cancel it first")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// allTransfers is the handler that does change to the whole list. With
// nothing for it to change it changes nothing, and that is no error.
func (s *Saving) allTransfers(change func()) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		change()
		w.WriteHeader(http.StatusNoContent)
	}
}

// link asks the portal for a fresh link to what a job saves: what the
// transfers ask every time they open a stream.
func (s *Saving) link(ctx context.Context, job transfers.Job) (transfers.Stream, error) {
	const again = "Remove it, and save it again."
	media, live := job.Origin.Media, job.Origin.Live
	if (media == nil && live == nil) || (media != nil && !save.MediaItem(*media).Playable()) {
		return transfers.Stream{}, &transfers.Unobtainable{Message: "This was queued in a way the portal cannot be asked for. " + again}
	}
	portal, err := s.sessions.Portal(ctx, job.Profile)
	if errors.Is(err, profiles.ErrNotFound) {
		return transfers.Stream{}, &transfers.Unobtainable{Message: "The portal this was saved from is no longer set up. " + again}
	}
	var stream stalker.Stream
	switch {
	case err != nil:
	case media != nil:
		stream, err = portal.MediaStream(ctx, save.MediaItem(*media))
	default:
		stream, err = portal.StreamURL(ctx, save.LiveChannel(*live))
	}
	if err != nil {
		if ctx.Err() != nil {
			return transfers.Stream{}, ctx.Err()
		}
		// What went wrong is logged by the transfer: never with a link in it.
		return transfers.Stream{}, errors.New(stalker.RedactText(err.Error()))
	}
	s.sessions.Touch(job.Profile)
	return transfers.Stream{URL: stream.URL, Headers: stream.Headers}, nil
}

// keepAwake says, every so often until ctx is done, that the profiles with a
// job under way are in use: a film takes hours, and asks the portal for
// nothing after its link.
func keepAwake(ctx context.Context, every time.Duration, jobs func() []transfers.Job, touch func(profile string)) {
	tick := time.NewTicker(every)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
		told := map[string]bool{}
		for _, job := range jobs() {
			if (job.State == transfers.Running || job.State == transfers.Storing) && !told[job.Profile] {
				told[job.Profile] = true
				touch(job.Profile)
			}
		}
	}
}

// --- recording ---

// channelOf finds a channel of a profile by id: in the list held, or in a
// fresh one if it is not there.
func (s *Saving) channelOf(ctx context.Context, profile, id string) (stalker.Channel, error) {
	for _, refresh := range []bool{false, true} {
		live, err := s.sessions.Live(ctx, profile, refresh)
		if err != nil {
			return stalker.Channel{}, err
		}
		for _, c := range live.Channels {
			if c.ID == id {
				return c, nil
			}
		}
	}
	return stalker.Channel{}, &stalker.Error{Kind: stalker.NoStream, Detail: "no such channel"}
}

// record starts recording a channel, from now and for as long as asked.
func (s *Saving) record(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Channel string `json:"channel"`
		Minutes int    `json:"minutes"`
	}
	if !read(w, r, &body) {
		return
	}
	switch {
	case body.Channel == "":
		fail(w, http.StatusBadRequest, "BAD_REQUEST", "record what? (channel)")
		return
	case body.Minutes < 1 || body.Minutes > maxRecording:
		fail(w, http.StatusBadRequest, "BAD_REQUEST", fmt.Sprintf("a recording runs from 1 to %d minutes", maxRecording))
		return
	}
	if !s.configured(w) {
		return
	}
	profile := r.PathValue("id")
	channel, err := s.channelOf(r.Context(), profile, body.Channel)
	if err != nil {
		s.failWith(w, r, err)
		return
	}
	added := s.manager.Add(save.RecordingJob(channel, profile, body.Minutes, s.now(), ""))
	if len(added) == 0 {
		fail(w, http.StatusConflict, "ALREADY_SAVING", "that channel is already being recorded")
		return
	}
	s.sessions.Touch(profile)
	writeJSON(w, http.StatusCreated, viewOf(added[0]))
}

// --- plans ---

// underFolders is where a page says something was found, as the folders it
// goes in below its section's own. The page says it as it shows it: the
// section's title first ("Video club"), and what was opened since, which it
// may have joined with " · " ("Video club · Harbour Lights"). The section
// is the top folder already, and is left out here.
func underFolders(section stalker.Section, under []string) []string {
	var names []string
	for _, shown := range under {
		for _, name := range strings.Split(shown, " · ") {
			if name = strings.TrimSpace(name); name != "" {
				names = append(names, name)
			}
		}
	}
	if len(names) > 0 && strings.EqualFold(names[0], section.Title()) {
		names = names[1:]
	}
	if len(names) > maxUnder {
		names = names[:maxUnder]
	}
	return names
}

// portalLibrary is a profile's portal as a planner asks it: by whichever
// session the profile has when it asks.
type portalLibrary struct {
	sessions Sessions
	profile  string
}

func (l portalLibrary) Items(ctx context.Context, q stalker.Query, page int) (stalker.Page, error) {
	portal, err := l.sessions.Portal(ctx, l.profile)
	if err != nil {
		return stalker.Page{}, err
	}
	return portal.Items(ctx, q, page)
}

func (l portalLibrary) MediaStream(ctx context.Context, item stalker.Item) (stalker.Stream, error) {
	portal, err := l.sessions.Portal(ctx, l.profile)
	if err != nil {
		return stalker.Stream{}, err
	}
	return portal.MediaStream(ctx, item)
}

// size asks a link what it is, without taking what it gives.
func (s *Saving) size(ctx context.Context, stream stalker.Stream) (transfers.Probed, error) {
	ctx, cancel := context.WithTimeout(ctx, sizeWithin)
	defer cancel()
	return transfers.Probe(ctx, s.http, transfers.Stream{URL: stream.URL, Headers: stream.Headers})
}

// startPlan begins working out what saving a title, or a whole list, would
// send. The answer is the plan's id, to ask about.
func (s *Saving) startPlan(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Item  *stalker.Item  `json:"item"`
		Query *stalker.Query `json:"query"`
		Title string         `json:"title"`
		Under []string       `json:"under"`
	}
	if !read(w, r, &body) {
		return
	}
	if (body.Item == nil) == (body.Query == nil) {
		fail(w, http.StatusBadRequest, "BAD_REQUEST", "save what? (item, or query)")
		return
	}
	named := body.Query
	if body.Item != nil {
		named = &stalker.Query{Section: body.Item.Section}
	}
	section, ok := stalker.ParseSection(string(named.Section))
	if !ok {
		fail(w, http.StatusBadRequest, "NO_SUCH_SECTION", "no such section")
		return
	}
	under := underFolders(section, body.Under)
	var target save.Target
	if body.Item != nil {
		body.Item.Section = section
		target = save.OneItem(*body.Item, under...)
	} else {
		body.Query.Section = section
		title := strings.TrimSpace(body.Title)
		if title == "" {
			title = section.Title()
		}
		target = save.WholeList(title, *body.Query, under...)
	}
	if !s.configured(w) {
		return
	}
	profile := r.PathValue("id")
	// Now, where the page can be told, rather than in a plan that finds
	// nothing: is the profile there, and does its portal let it in?
	if _, err := s.sessions.Portal(r.Context(), profile); err != nil {
		s.failWith(w, r, err)
		return
	}
	planner := save.Start(s.ctx, portalLibrary{s.sessions, profile}, s.size, target, section)
	writeJSON(w, http.StatusCreated, map[string]string{"id": s.plans.add(profile, planner)})
}

// planView is a plan as a page is sent it.
type planView struct {
	Title string     `json:"title"`
	Files []planFile `json:"files"`
	// Bytes is the total of the sizes known so far.
	Bytes     int64 `json:"bytes"`
	Sized     int   `json:"sized"`
	Unknown   int   `json:"unknown"`
	Listing   bool  `json:"listing"`
	Measuring bool  `json:"measuring"`
	Truncated bool  `json:"truncated"`
	// Error is a sentence about what ended the listing early; "" if nothing
	// did.
	Error string `json:"error"`
	// Folder is the folder it all goes in, from the top of the share.
	Folder string `json:"folder"`
}

type planFile struct {
	Title string `json:"title"`
	// Path is where it goes, under the share's folder.
	Path string `json:"path"`
	// Bytes is -1 while nobody knows, and after if the link did not say.
	Bytes int64 `json:"bytes"`
	// Sized says its link has been asked.
	Sized bool `json:"sized"`
}

func (s *Saving) viewOfPlan(plan save.Plan) planView {
	v := planView{
		Title: plan.Title, Files: make([]planFile, len(plan.Files)),
		Bytes: plan.Bytes(), Sized: plan.Sized(), Unknown: plan.Unknown(),
		Listing: plan.Listing, Measuring: plan.Measuring(), Truncated: plan.Truncated,
	}
	if plan.Err != nil {
		v.Error = "The portal did not give the whole list."
		if e := stalker.AsError(plan.Err); e != nil {
			v.Error = "The portal did not give the whole list (" + strings.TrimPrefix(stalker.RedactText(e.Error()), "portal: ") + ")."
		}
	}
	var common []string
	for i, job := range plan.Jobs("", time.Time{}, nil) {
		v.Files[i] = planFile{Title: job.Title, Path: job.Path, Bytes: job.Total, Sized: plan.Files[i].Sized}
		folders := job.Folders()
		if i == 0 {
			common = folders
		}
		for n := range common {
			if n >= len(folders) || folders[n] != common[n] {
				common = common[:n]
				break
			}
		}
	}
	if kept, ok := s.settings.Get(); ok && len(plan.Files) > 0 {
		switch {
		case kept.Local():
			// A folder on this machine is named whole: there is no share
			// whose name would say where it is.
			common = append([]string{strings.TrimRight(filepath.ToSlash(kept.Path), "/")}, common...)
		case kept.Folder != "":
			common = append([]string{kept.Folder}, common...)
		}
		v.Folder = strings.Join(common, "/")
	}
	return v
}

func (s *Saving) getPlan(w http.ResponseWriter, r *http.Request) {
	_, planner, ok := s.plans.get(r.PathValue("id"))
	if !ok {
		fail(w, http.StatusNotFound, "NO_SUCH_PLAN", "no such plan: it was dropped, or nobody asked about it for too long")
		return
	}
	writeJSON(w, http.StatusOK, s.viewOfPlan(planner.Plan()))
}

// queuePlan queues what a plan found, once it has found it all, and is done
// with the plan. Sizes not asked yet are found out as each file is saved.
func (s *Saving) queuePlan(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	profile, planner, ok := s.plans.get(id)
	if !ok {
		fail(w, http.StatusNotFound, "NO_SUCH_PLAN", "no such plan: it was dropped, or nobody asked about it for too long")
		return
	}
	if !s.configured(w) {
		return
	}
	select {
	case <-planner.Listed():
	case <-r.Context().Done():
		return
	}
	jobs := planner.Plan().Jobs(profile, s.now(), nil)
	if len(jobs) == 0 {
		fail(w, http.StatusConflict, "NOTHING_TO_SAVE", "there is nothing here to save")
		return
	}
	added := s.manager.Add(jobs...)
	s.plans.drop(id)
	s.sessions.Touch(profile)
	writeJSON(w, http.StatusOK, map[string]int{"queued": len(added)})
}

func (s *Saving) dropPlan(w http.ResponseWriter, r *http.Request) {
	s.plans.drop(r.PathValue("id"))
	w.WriteHeader(http.StatusNoContent)
}

// plans holds the plans being worked out, by id.
//
// The contract:
//
//   - A plan is held until it is dropped, or until lapse after it was last
//     asked about (get); then it is stopped and forgotten.
//   - No more than max are held: one more pushes out whichever was asked
//     about longest ago.
//   - It is safe for use by many goroutines at once.
type plans struct {
	max   int
	lapse time.Duration
	now   func() time.Time

	mu   sync.Mutex
	held map[string]*heldPlan
}

type heldPlan struct {
	profile string
	planner *save.Planner
	asked   time.Time
}

// add holds a plan of profile's, and gives the id it is held by.
func (p *plans) add(profile string, planner *save.Planner) string {
	var random [12]byte
	rand.Read(random[:])
	id := hex.EncodeToString(random[:])
	p.mu.Lock()
	defer p.mu.Unlock()
	p.sweep()
	for len(p.held) > 0 && len(p.held) >= p.max {
		oldest := ""
		for id, plan := range p.held {
			if oldest == "" || plan.asked.Before(p.held[oldest].asked) {
				oldest = id
			}
		}
		p.forget(oldest)
	}
	if p.held == nil {
		p.held = map[string]*heldPlan{}
	}
	p.held[id] = &heldPlan{profile: profile, planner: planner, asked: p.now()}
	return id
}

// get is the plan held by id and whose it is, and false if none is.
func (p *plans) get(id string) (profile string, planner *save.Planner, ok bool) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.sweep()
	plan := p.held[id]
	if plan == nil {
		return "", nil, false
	}
	plan.asked = p.now()
	return plan.profile, plan.planner, true
}

// drop stops and forgets the plan held by id, if one is.
func (p *plans) drop(id string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.forget(id)
}

// clear stops and forgets them all.
func (p *plans) clear() {
	p.mu.Lock()
	defer p.mu.Unlock()
	for id := range p.held {
		p.forget(id)
	}
}

// count is how many are held.
func (p *plans) count() int {
	p.mu.Lock()
	defer p.mu.Unlock()
	return len(p.held)
}

// sweep forgets the plans nobody has asked about for lapse. Call with mu
// held.
func (p *plans) sweep() {
	now := p.now()
	for id, plan := range p.held {
		if now.Sub(plan.asked) > p.lapse {
			p.forget(id)
		}
	}
}

// forget stops a plan and lets it go. Call with mu held.
func (p *plans) forget(id string) {
	if plan := p.held[id]; plan != nil {
		plan.planner.Cancel()
		delete(p.held, id)
	}
}
