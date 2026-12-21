package save

import (
	"context"
	"strings"
	"sync"
	"time"

	"github.com/chinmay28/cobalt/server/internal/stalker"
	"github.com/chinmay28/cobalt/server/internal/transfers"
)

// Library is as much of a portal as planning asks of it. *stalker.Portal is
// one.
type Library interface {
	// Items is one page of a list, pages counted from 1.
	Items(ctx context.Context, q stalker.Query, page int) (stalker.Page, error)
	// MediaStream is a fresh link to an item that plays.
	MediaStream(ctx context.Context, item stalker.Item) (stalker.Stream, error)
}

// Prober looks at a link without taking what it gives: for its length and
// what kind of file it is. It fails if the link could not be asked.
type Prober func(ctx context.Context, stream stalker.Stream) (transfers.Probed, error)

// Target is what is to be saved: one title and all it holds, or everything
// in a list. Exactly one of Item, List and Items is set.
type Target struct {
	// Title is what the plan is called: the title's own name, or the list's.
	Title string
	// Item is a film or episode on its own, or a series, season or album and
	// all it holds.
	Item *stalker.Item
	// List is a whole list the portal pages out: a category, a season, a
	// search.
	List *stalker.Query
	// Items is a list already in hand, as an older portal's numbered
	// episodes are.
	Items []stalker.Item
	// Under is the folders it goes in below the section's own, as titles:
	// what was opened to reach it, without the category or a search.
	Under []string
}

// OneItem is the target that saves item, reached by opening under.
func OneItem(item stalker.Item, under ...string) Target {
	return Target{Title: item.Name, Item: &item, Under: under}
}

// WholeList is the target that saves everything q lists.
func WholeList(title string, q stalker.Query, under ...string) Target {
	return Target{Title: title, List: &q, Under: under}
}

// TheseItems is the target that saves a list already in hand.
func TheseItems(title string, items []stalker.Item, under ...string) Target {
	return Target{Title: title, Items: items, Under: under}
}

// File is one file found, where it goes, and what its link said of it once
// asked.
type File struct {
	Item stalker.Item
	// Folders are the folders below the section's own, as titles.
	Folders []string
	// Bytes is how long it is; transfers.Unknown (-1) until its link has been
	// asked, and after if the link did not say.
	Bytes int64
	// Extension is what kind of file its link said it is; "" if it did not.
	Extension string
	// Sized says its link has been asked; Bytes may still be unknown after.
	Sized bool
}

// Plan is a folder before it is saved: the files in it and how much they come
// to, as far as that is known yet. Finding the files and then asking each
// one's size both take a while on a large folder, so a plan is read as it
// fills.
type Plan struct {
	Title   string
	Section stalker.Section
	Files   []File
	// Listing says the folder is still being walked: Files is not all of
	// them yet.
	Listing bool
	// Truncated says the folder holds more than MaxFiles; only that many are
	// planned.
	Truncated bool
	// Err is the portal's failure that ended the walk early, if one did: the
	// files found before it can still be saved.
	Err error
	// Over says nothing more will change: everything is found and sized, or
	// the work was stopped, by the portal's failure or by hand.
	Over bool
}

// Sized is how many files' links have been asked.
func (p Plan) Sized() int {
	n := 0
	for _, f := range p.Files {
		if f.Sized {
			n++
		}
	}
	return n
}

// Bytes is the total of the sizes known so far.
func (p Plan) Bytes() int64 {
	var n int64
	for _, f := range p.Files {
		if f.Bytes > 0 {
			n += f.Bytes
		}
	}
	return n
}

// Unknown is how many files' links did not say how long they are (a stream,
// not a file), or could not be asked.
func (p Plan) Unknown() int {
	n := 0
	for _, f := range p.Files {
		if f.Sized && f.Bytes < 0 {
			n++
		}
	}
	return n
}

// Measuring says every file is found and their sizes are still being asked.
// (The Android app's plan goes on saying so after a walk that failed, when
// nothing is being asked; this one does not.)
func (p Plan) Measuring() bool { return !p.Listing && !p.Over && p.Sized() < len(p.Files) }

// Ready says everything is found; saving can start, sized or not.
func (p Plan) Ready() bool { return !p.Listing && len(p.Files) > 0 }

// Jobs are the jobs that save the plan for a profile, in the order found.
// Each goes under the section's folder, then its own; names that would
// collide in one folder are numbered. newID names each job; with none, the
// jobs have no ID and transfers.Manager gives them one.
func (p Plan) Jobs(profile string, now time.Time, newID func() string) []transfers.Job {
	section := Safe(p.Section.Title())
	// Told apart by the folder as it will be on the share, which two titles
	// can come to share.
	folders := make([]string, len(p.Files))
	byFolder := map[string][]int{}
	for i, f := range p.Files {
		safe := make([]string, len(f.Folders))
		for j, name := range f.Folders {
			safe[j] = Safe(name)
		}
		folders[i] = strings.Join(append([]string{section}, safe...), "/")
		byFolder[folders[i]] = append(byFolder[folders[i]], i)
	}
	names := make([]string, len(p.Files))
	for _, group := range byFolder {
		plain := make([]string, len(group))
		for j, i := range group {
			plain[j] = FileName(p.Files[i].Item)
		}
		for j, name := range Distinct(plain) {
			names[group[j]] = name
		}
	}

	jobs := make([]transfers.Job, len(p.Files))
	for i, f := range p.Files {
		extension := f.Extension
		if extension == "" {
			extension = DefaultExtension(p.Section)
		}
		total := f.Bytes
		if total <= 0 {
			total = transfers.Unknown
		}
		id := ""
		if newID != nil {
			id = newID()
		}
		jobs[i] = transfers.Job{
			ID:        id,
			Profile:   profile,
			Kind:      transfers.File,
			Title:     f.Item.Name,
			Folder:    strings.Join(append([]string{p.Section.Title()}, f.Folders...), " › "),
			Path:      folders[i] + "/" + names[i] + "." + extension,
			Total:     total,
			CreatedAt: now,
			Origin:    transfers.Origin{Media: MediaOrigin(f.Item)},
		}
	}
	return jobs
}

const (
	// MaxFiles is the most files a plan holds. More than this is a library,
	// not a folder: the plan stops and says so.
	MaxFiles     = 500
	maxPages     = 200
	maxDepth     = 4
	sizingAtOnce = 2
)

// Planner works out one Plan: it walks what a target holds (a category's
// pages, a series' seasons and episodes), then asks the portal for each
// file's link and the link for the file's length, two at a time. Nothing is
// saved here.
//
// The contract:
//
//   - Start returns at once; the work goes on behind it, on the Library it
//     was given, until it is done or Cancel is called or the context Start
//     was given is done.
//   - Plan is how things stand now: a copy, safe to read while the work goes
//     on.
//   - A list the portal will not give ends the walk with what was found, and
//     Plan.Err says why; nothing is sized then. A file whose link cannot be
//     asked is sized as unknown, and the rest go on.
//   - Only what the portal can be asked for again is planned: an item that
//     plays. Live sections (radio) are never a file.
//   - It is safe for use by many goroutines at once.
type Planner struct {
	lib    Library
	probe  Prober
	cancel context.CancelFunc
	listed chan struct{}
	done   chan struct{}

	mu   sync.Mutex
	plan Plan
}

// Start plans target, in section of lib.
func Start(ctx context.Context, lib Library, probe Prober, target Target, section stalker.Section) *Planner {
	ctx, cancel := context.WithCancel(ctx)
	p := &Planner{
		lib: lib, probe: probe, cancel: cancel,
		listed: make(chan struct{}), done: make(chan struct{}),
		plan: Plan{Title: target.Title, Section: section, Listing: true},
	}
	go p.run(ctx, target)
	return p
}

// Plan is the plan as far as it has got.
func (p *Planner) Plan() Plan {
	p.mu.Lock()
	defer p.mu.Unlock()
	out := p.plan
	out.Files = append([]File(nil), p.plan.Files...)
	return out
}

// Listed is closed once the walk is over: every file is found, or as many as
// will be.
func (p *Planner) Listed() <-chan struct{} { return p.listed }

// Done is closed once nothing more will change: everything is found and
// sized, or the planner was cancelled.
func (p *Planner) Done() <-chan struct{} { return p.done }

// Cancel stops the work. The plan stays as it was found so far, and no longer
// says it is listing.
func (p *Planner) Cancel() { p.cancel() }

func (p *Planner) run(ctx context.Context, target Target) {
	defer close(p.done)
	defer func() {
		p.mu.Lock()
		p.plan.Over = true
		p.mu.Unlock()
	}()
	defer p.cancel()
	err := p.list(ctx, target)
	p.mu.Lock()
	p.plan.Listing = false
	if err != nil && ctx.Err() == nil {
		p.plan.Err = err
	}
	p.mu.Unlock()
	close(p.listed)
	if err != nil || ctx.Err() != nil {
		return
	}
	p.measure(ctx)
}

func (p *Planner) list(ctx context.Context, target Target) error {
	switch {
	case target.Item != nil:
		return p.take(ctx, *target.Item, target.Under, 0)
	case target.List != nil:
		return p.walk(ctx, *target.List, target.Under, 0)
	}
	for _, item := range target.Items {
		if err := p.take(ctx, item, target.Under, 0); err != nil {
			return err
		}
	}
	return nil
}

// over reports whether one file more than the plan holds has turned up: stop
// looking.
func (p *Planner) over() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.plan.Truncated
}

func (p *Planner) add(item stalker.Item, folders []string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if len(p.plan.Files) >= MaxFiles {
		p.plan.Truncated = true
		return
	}
	p.plan.Files = append(p.plan.Files, File{Item: item, Folders: folders, Bytes: transfers.Unknown})
}

// walk takes every page of q, each item in turn.
func (p *Planner) walk(ctx context.Context, q stalker.Query, folders []string, depth int) error {
	seen := map[string]bool{}
	for page := 1; page <= maxPages; page++ {
		if p.over() {
			return nil
		}
		if err := ctx.Err(); err != nil {
			return err
		}
		got, err := p.lib.Items(ctx, q, page)
		if err != nil {
			return err
		}
		fresh := 0
		for _, item := range got.Items {
			if seen[item.ID] {
				continue
			}
			seen[item.ID] = true
			fresh++
			if p.over() {
				return nil
			}
			if err := p.take(ctx, item, folders, depth); err != nil {
				return err
			}
		}
		// A page of nothing new is the end, whatever the portal says of how
		// many there are.
		if fresh == 0 || (got.TotalKnown && len(seen) >= got.Total) {
			return nil
		}
	}
	return nil
}

// under is folders with one more inside: a list of its own, so that two
// items of one list never share what they add to.
func under(folders []string, name string) []string {
	return append(append(make([]string, 0, len(folders)+1), folders...), name)
}

// take is one item: a file to save, or a folder to go into.
func (p *Planner) take(ctx context.Context, item stalker.Item, folders []string, depth int) error {
	if item.Section.Live() {
		return nil
	}
	switch {
	case item.Playable():
		p.add(item, folders)
	case len(item.Episodes) > 0:
		// An older portal's numbered episodes: each plays through its series,
		// and with nothing to play it through there is nothing to ask for.
		inside := under(folders, item.Name)
		for _, episode := range item.EpisodeItems() {
			if episode.Playable() {
				p.add(episode, inside)
			}
		}
	case depth >= maxDepth:
	case item.Kind == stalker.KindEpisode:
		// An episode that holds files holds the one episode several ways: the
		// first is the one OK would play. A list of them that will not come
		// is an episode with nothing to save, not the end of the plan.
		q, ok := item.Children()
		if !ok {
			return nil
		}
		files, err := p.lib.Items(ctx, q, 1)
		if err != nil {
			return ctx.Err()
		}
		for _, file := range files.Items {
			if file.Playable() {
				file.Name = item.Name
				p.add(file, folders)
				break
			}
		}
	default:
		if q, ok := item.Children(); ok {
			return p.walk(ctx, q, under(folders, item.Name), depth+1)
		}
	}
	return nil
}

// measure asks each file's link how long it is, a few at a time.
func (p *Planner) measure(ctx context.Context) {
	files := p.Plan().Files
	gate := make(chan struct{}, sizingAtOnce)
	var wg sync.WaitGroup
	for i, file := range files {
		select {
		case gate <- struct{}{}:
		case <-ctx.Done():
			wg.Wait()
			return
		}
		wg.Add(1)
		go func() {
			defer wg.Done()
			defer func() { <-gate }()
			probed, ok := p.size(ctx, file.Item)
			if ctx.Err() != nil {
				return
			}
			p.mu.Lock()
			defer p.mu.Unlock()
			sized := &p.plan.Files[i]
			sized.Sized = true
			if ok {
				sized.Extension = probed.Extension
				if probed.Bytes > 0 {
					sized.Bytes = probed.Bytes
				}
			}
		}()
	}
	wg.Wait()
}

// size is what an item's link says of it, and false if it could not be
// asked. A panic in the asking is one file unsized, not the server down.
func (p *Planner) size(ctx context.Context, item stalker.Item) (probed transfers.Probed, ok bool) {
	defer func() {
		if recover() != nil {
			probed, ok = transfers.Probed{}, false
		}
	}()
	stream, err := p.lib.MediaStream(ctx, item)
	if err != nil {
		return transfers.Probed{}, false
	}
	probed, err = p.probe(ctx, stream)
	return probed, err == nil
}
