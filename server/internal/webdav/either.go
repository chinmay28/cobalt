package webdav

import (
	"context"
	"net/http"
	"sync"
)

// Either is a WebDAV share of whichever sort it turns out to be: one that
// takes a file in parts, as SAND Harbor's does, is sent parts (Client); any
// other is sent the file whole (Whole). Which it is, is asked of the share
// the first time it matters, and again at each Probe.
//
// Its methods are Client's, and so is their contract, with what Whole says
// of a share that takes no parts. An Either must be closed.
type Either struct {
	parts *Client
	whole *Whole

	mu    sync.Mutex
	asked bool
	plain bool
}

// Open makes a sender to share. client carries the requests;
// http.DefaultClient when nil. It must have no Timeout.
func Open(share Share, client *http.Client) *Either {
	return &Either{parts: New(share, client), whole: NewWhole(share, client)}
}

// Probe asks the share what it is, and makes its folder if it is not there.
// Info.Whole says the share takes no parts.
func (e *Either) Probe(ctx context.Context) (Info, error) {
	info, err := e.parts.Probe(ctx)
	plain := IsKind(err, NoParts)
	if plain {
		info, err = e.whole.Probe(ctx)
	}
	if err != nil {
		return Info{}, err
	}
	e.mu.Lock()
	e.asked, e.plain = true, plain
	e.mu.Unlock()
	return info, nil
}

// sort is whether the share takes no parts, asking it if nobody has.
func (e *Either) sort(ctx context.Context) (plain bool, err error) {
	e.mu.Lock()
	asked, plain := e.asked, e.plain
	e.mu.Unlock()
	if asked {
		return plain, nil
	}
	info, err := e.Probe(ctx)
	return info.Whole, err
}

// Mkdirs makes folders, one inside the next, under the share's folder.
func (e *Either) Mkdirs(ctx context.Context, folders []string) error {
	return e.parts.Mkdirs(ctx, folders)
}

// PutPartCounted sends a part of the file at path. See Client and Whole.
func (e *Either) PutPartCounted(ctx context.Context, path string, start int64, part []byte, total int64, sent func(n int)) (Progress, error) {
	plain, err := e.sort(ctx)
	if err != nil {
		return Progress{}, err
	}
	if plain {
		return e.whole.PutPartCounted(ctx, path, start, part, total, sent)
	}
	return e.parts.PutPartCounted(ctx, path, start, part, total, sent)
}

// Ask asks how far the file at path has got. See Client and Whole.
func (e *Either) Ask(ctx context.Context, path string, total int64) (Progress, error) {
	plain, err := e.sort(ctx)
	if err != nil {
		return Progress{}, err
	}
	if plain {
		return e.whole.Ask(ctx, path, total)
	}
	return e.parts.Ask(ctx, path, total)
}

// Delete gives up what is on its way to path and removes the file if one is
// there. Where the share cannot be asked which sort it is, both sorts' names
// for a file on its way are removed.
func (e *Either) Delete(ctx context.Context, path string) error {
	e.mu.Lock()
	asked, plain := e.asked, e.plain
	e.mu.Unlock()
	if !asked {
		takes, err := e.parts.takesParts(ctx)
		if ctx.Err() != nil {
			return ctx.Err()
		}
		plain = err != nil || !takes
	}
	if plain {
		return e.whole.Delete(ctx, path)
	}
	return e.parts.Delete(ctx, path)
}

// Close gives up whatever is under way.
func (e *Either) Close() { e.whole.Close() }
