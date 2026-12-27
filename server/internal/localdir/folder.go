// Package localdir is a folder on this machine's own disk as somewhere files
// are saved: a drive plugged into it, a NAS mounted on it, its own storage.
//
// It keeps the contract a share that takes a file in parts keeps (package
// webdav), so that whatever sends a file a part at a time, and carries on
// after an interruption by asking how far the file got, does the same here.
package localdir

import (
	"context"
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
	"syscall"

	"github.com/chinmay28/cobalt/server/internal/webdav"
)

// maxPart is the most one part may hold: what is written in one go.
const maxPart = 16 << 20

// partSuffix ends the name of a file that is not all there yet. The name
// starts with a dot besides, so that nothing lists it as a film.
const partSuffix = ".part"

// Folder is a folder to save into.
//
// The contract:
//
//   - A file on its way is kept beside where it is bound for, as
//     ".name.part", and takes that name only when every byte is there and on
//     the disk: a file with a film's name is a whole film.
//   - A part is taken only at the end of what is there, or at 0, which
//     begins the file again. The answer says how many bytes are there now.
//   - Ask with the file's length stores a file that is all there, and says
//     Stored for one of that length already stored. So a file of unknown
//     length ends, and one saved before is not saved again.
//   - Paths are names under the folder joined by "/"; empty names are
//     skipped. A name that would lead out of the folder ("..", or one with a
//     separator in it) is refused.
//   - What fails is a *webdav.Error, as a share's failures are; a context
//     that is done returns the context's error.
//   - A Folder is safe for use by many goroutines at once, as long as each
//     file has one sender.
type Folder struct {
	root string
}

// New is the folder at root, which need not be there yet: Probe makes it.
func New(root string) *Folder { return &Folder{root: filepath.Clean(root)} }

// Close does nothing: a Folder holds nothing open between calls.
func (f *Folder) Close() {}

// Probe makes the folder if it is not there, and finds out whether it can
// be written to.
func (f *Folder) Probe(ctx context.Context) (webdav.Info, error) {
	if err := ctx.Err(); err != nil {
		return webdav.Info{}, err
	}
	if !filepath.IsAbs(f.root) {
		return webdav.Info{}, &webdav.Error{Kind: webdav.NoFolder}
	}
	if err := os.MkdirAll(f.root, 0o755); err != nil {
		return webdav.Info{}, failure(err, webdav.NoFolder)
	}
	probe, err := os.CreateTemp(f.root, ".cobalt-probe-*")
	if err != nil {
		return webdav.Info{}, failure(err, webdav.Denied)
	}
	probe.Close()
	os.Remove(probe.Name())
	return webdav.Info{MaxPartSize: maxPart}, nil
}

// Mkdirs makes folders, one inside the next, under the folder (which it
// makes too, if it has to).
func (f *Folder) Mkdirs(ctx context.Context, folders []string) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	dir := f.root
	for _, name := range folders {
		if name == "" {
			continue
		}
		if !safe(name) {
			return unsafe(name)
		}
		dir = filepath.Join(dir, name)
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return failure(err, webdav.NoFolder)
	}
	return nil
}

// PutPartCounted writes part as bytes start until start+len(part) of the
// file at path. total is the file's whole length, or negative while nobody
// knows. sent, if given, is told of the bytes once they are written.
//
// It panics if part is empty or path names no file.
func (f *Folder) PutPartCounted(ctx context.Context, path string, start int64, part []byte, total int64, sent func(n int)) (webdav.Progress, error) {
	if len(part) == 0 {
		panic("localdir: a part holds at least one byte")
	}
	final, partial, err := f.file(path)
	if err != nil {
		return webdav.Progress{}, err
	}
	if err := ctx.Err(); err != nil {
		return webdav.Progress{}, err
	}
	flags := os.O_WRONLY | os.O_CREATE | os.O_APPEND
	if start == 0 {
		flags |= os.O_TRUNC
	} else if have := size(partial); have != start {
		return webdav.At(have), nil
	}
	file, err := os.OpenFile(partial, flags, 0o644)
	if err != nil {
		return webdav.Progress{}, failure(err, webdav.NoFolder)
	}
	n, err := file.Write(part)
	if closed := file.Close(); err == nil {
		err = closed
	}
	if err != nil {
		// What was written of the part is taken back, so that the file is
		// where it was: the part is sent again, not half of it.
		os.Truncate(partial, start)
		return webdav.Progress{}, failure(err, webdav.Refused)
	}
	if sent != nil {
		sent(n)
	}
	at := start + int64(n)
	if total >= 0 && at == total {
		return f.store(partial, final)
	}
	return webdav.At(at), nil
}

// Ask says how far the file at path has got, and stores it if total is
// given and that is all of it.
//
// It panics if path names no file.
func (f *Folder) Ask(ctx context.Context, path string, total int64) (webdav.Progress, error) {
	final, partial, err := f.file(path)
	if err != nil {
		return webdav.Progress{}, err
	}
	if err := ctx.Err(); err != nil {
		return webdav.Progress{}, err
	}
	have := size(partial)
	if total < 0 {
		return webdav.At(have), nil
	}
	switch {
	case have == total && have > 0:
		return f.store(partial, final)
	case have > total:
		// More than the file holds is not this file.
		os.Remove(partial)
		have = 0
	}
	if have == 0 {
		if info, err := os.Stat(final); err == nil && info.Mode().IsRegular() && info.Size() == total {
			return webdav.Stored(), nil
		}
	}
	return webdav.At(have), nil
}

// Delete removes what is there of the file at path, on its way or stored.
// Neither being there is fine.
//
// It panics if path names no file.
func (f *Folder) Delete(ctx context.Context, path string) error {
	final, partial, err := f.file(path)
	if err != nil {
		return err
	}
	for _, name := range []string{partial, final} {
		if err := os.Remove(name); err != nil && !errors.Is(err, fs.ErrNotExist) {
			return failure(err, webdav.Refused)
		}
	}
	return nil
}

// store gives a file that is all there its name, once it is on the disk.
func (f *Folder) store(partial, final string) (webdav.Progress, error) {
	file, err := os.OpenFile(partial, os.O_WRONLY, 0)
	if err == nil {
		err = file.Sync()
		if closed := file.Close(); err == nil {
			err = closed
		}
	}
	if err == nil {
		err = os.Rename(partial, final)
	}
	if err != nil {
		return webdav.Progress{}, &webdav.Error{Kind: webdav.StoreFailed, Message: reason(err)}
	}
	return webdav.Stored(), nil
}

// file is where the file at path goes, and where it is kept on its way.
func (f *Folder) file(path string) (final, partial string, err error) {
	dir, name := f.root, ""
	for _, next := range strings.Split(path, "/") {
		if next == "" {
			continue
		}
		if !safe(next) {
			return "", "", unsafe(next)
		}
		if name != "" {
			dir = filepath.Join(dir, name)
		}
		name = next
	}
	if name == "" {
		panic("localdir: a file has a name")
	}
	return filepath.Join(dir, name), filepath.Join(dir, "."+name+partSuffix), nil
}

// size is how long the file at name is; 0 if it is not there.
func size(name string) int64 {
	info, err := os.Stat(name)
	if err != nil || !info.Mode().IsRegular() {
		return 0
	}
	return info.Size()
}

// safe reports whether name is one name, and stays in its folder.
func safe(name string) bool {
	return name != "." && name != ".." && !strings.ContainsAny(name, "/\\\x00") &&
		!strings.ContainsRune(name, filepath.Separator)
}

func unsafe(name string) error {
	return &webdav.Error{Kind: webdav.Refused, Message: "a file cannot be named " + name}
}

// failure is err as a place's failure. missing is what a folder that is not
// there counts as.
func failure(err error, missing webdav.Kind) error {
	switch {
	case errors.Is(err, syscall.ENOSPC), errors.Is(err, syscall.EDQUOT):
		return &webdav.Error{Kind: webdav.Full}
	case errors.Is(err, fs.ErrPermission), errors.Is(err, syscall.EROFS):
		return &webdav.Error{Kind: webdav.Denied}
	case errors.Is(err, fs.ErrNotExist), errors.Is(err, syscall.ENOTDIR):
		return &webdav.Error{Kind: missing}
	}
	return &webdav.Error{Kind: webdav.Refused, Message: reason(err)}
}

// reason is err without the path it happened at, which the person has.
func reason(err error) string {
	var at *fs.PathError
	if errors.As(err, &at) {
		return at.Err.Error()
	}
	var link *os.LinkError
	if errors.As(err, &link) {
		return link.Err.Error()
	}
	return err.Error()
}
