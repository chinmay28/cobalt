// Package sink is somewhere files are saved, whatever sort of place it is:
// SAND Harbor's share, a NAS or any other WebDAV server, a folder on this
// machine. One contract covers them, so that what saves a file does not
// care which it is given.
package sink

import (
	"context"
	"net/http"

	"github.com/chinmay28/cobalt/server/internal/localdir"
	"github.com/chinmay28/cobalt/server/internal/webdav"
)

// Sink takes files a part at a time.
//
// The contract, which webdav.Client states in full and every Sink keeps:
//
//   - Probe says what the place takes, and makes its folder if it is not
//     there. It is asked before a file is begun.
//   - PutPartCounted is given the bytes of the file at path from start on.
//     The answer is where the place is: Stored, or At the offset the next
//     part starts at. A part at 0 begins the file again; a part anywhere but
//     where the place is, is not taken.
//   - Ask says where the place is without sending anything, and with the
//     file's whole length has a file that is all there stored. A file of
//     that length already there answers Stored.
//   - Delete gives up what is there of a file, on its way or stored.
//   - A failure that is the place's is a *webdav.Error; a context that is
//     done returns the context's error.
//   - Close lets go of whatever is held for a file under way. It is called
//     once, when the Sink is done with.
type Sink interface {
	Probe(ctx context.Context) (webdav.Info, error)
	Mkdirs(ctx context.Context, folders []string) error
	PutPartCounted(ctx context.Context, path string, start int64, part []byte, total int64, sent func(n int)) (webdav.Progress, error)
	Ask(ctx context.Context, path string, total int64) (webdav.Progress, error)
	Delete(ctx context.Context, path string) error
	Close()
}

// Place is where files are saved, as it is set: a share, or a folder. The
// zero Place is nowhere.
//
// Printing a Place never shows a share's password.
type Place struct {
	// Share is a WebDAV share: SAND Harbor's, a NAS's, any other. It is the
	// place when Dir is empty.
	Share webdav.Share
	// Dir is a folder on this machine, by its absolute path.
	Dir string
}

// Local reports whether the place is a folder on this machine.
func (p Place) Local() bool { return p.Dir != "" }

// Open is the place as a Sink. client carries the requests to a share;
// http.DefaultClient when nil.
func (p Place) Open(client *http.Client) Sink {
	if p.Local() {
		return localdir.New(p.Dir)
	}
	return webdav.Open(p.Share, client)
}

// String is the place as a person would know it: the folder's path, or the
// share's address.
func (p Place) String() string {
	if p.Local() {
		return p.Dir
	}
	return p.Share.Folder()
}

// GoString is String: %#v does not show a password either.
func (p Place) GoString() string { return "sink.Place{" + p.String() + "}" }
