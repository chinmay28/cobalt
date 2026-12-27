package save

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"github.com/chinmay28/cobalt/server/internal/sink"
	"github.com/chinmay28/cobalt/server/internal/webdav"
)

// The kinds of place there are to save to.
const (
	// KindShare is a WebDAV share: SAND Harbor's, a NAS's, any other.
	KindShare = "share"
	// KindFolder is a folder on the machine this server runs on.
	KindFolder = "folder"
)

// Settings is where things are saved, as a person set it. For a share: its
// address, who to say is asking, the password, and the folder in the share
// that everything goes under. For a folder on this machine: its path.
//
// Printing one never shows the password.
type Settings struct {
	// Kind is KindShare or KindFolder. "" is a share: what a file written
	// before there were folders holds.
	Kind string `json:"kind,omitempty"`
	// Path is the folder on this machine, absolute, for KindFolder:
	// "/mnt/nas/Cobalt".
	Path string `json:"path,omitempty"`
	// URL is the share's address, as NormalizeURL leaves it:
	// "http://sand.local:8080/dav/".
	URL string `json:"url"`
	// User is the user name sent; "" for the share's default.
	User string `json:"user,omitempty"`
	// Password opens the share.
	Password string `json:"password,omitempty"`
	// Folder is the folder in the share to save under, its names joined by
	// "/": "Cobalt". "" is the top of the share.
	Folder string `json:"folder,omitempty"`
}

// String is the settings without the password.
func (s Settings) String() string {
	if s.Local() {
		return s.Path
	}
	return fmt.Sprintf("%s (user %q, folder %q)", s.URL, s.User, s.Folder)
}

// GoString is String: %#v does not show the password either.
func (s Settings) GoString() string { return "save.Settings{" + s.String() + "}" }

// BadSettings says which of the settings cannot be used, and why, in words
// for the person who typed it.
type BadSettings struct{ Field, Reason string }

func (e *BadSettings) Error() string { return e.Reason }

// Local reports whether the settings are of a folder on this machine.
func (s Settings) Local() bool { return s.Kind == KindFolder }

const (
	maxPath     = 1024
	maxURL      = 2048
	maxUser     = 256
	maxPassword = 1024
	maxFolder   = 512
)

// Clean is the settings as they are kept: the address made into one a
// request can be sent to, the folder into names joined by "/". A user name
// and password written into the address ("http://me:secret@sand/dav/") are
// taken out of it, and used where none was given beside it.
//
// It fails with a *BadSettings for an address that is not one, a folder
// that leads out of the share ("..") and a name that could not be sent. The
// password is kept as it was typed, to the letter.
//
// Of a folder on this machine only the path is kept, made absolute and
// plain; one that is not absolute fails, since nobody could say where it
// would be.
func (s Settings) Clean() (Settings, error) {
	switch s.Kind {
	case "", KindShare:
	case KindFolder:
		path := strings.TrimSpace(s.Path)
		switch {
		case path == "":
			return Settings{}, &BadSettings{"path", "the folder's path is needed"}
		case len(path) > maxPath:
			return Settings{}, &BadSettings{"path", "the folder's path is too long"}
		case unsendable(path):
			return Settings{}, &BadSettings{"path", "the folder's path cannot be used"}
		case !filepath.IsAbs(path):
			return Settings{}, &BadSettings{"path", "the folder's path must start at the top; it looks like /mnt/nas/Cobalt"}
		}
		return Settings{Kind: KindFolder, Path: filepath.Clean(path)}, nil
	default:
		return Settings{}, &BadSettings{"kind", "there is no such kind of place to save to"}
	}
	typed := strings.TrimSpace(s.URL)
	if typed == "" {
		return Settings{}, &BadSettings{"url", "the share's address is needed"}
	}
	if len(typed) > maxURL {
		return Settings{}, &BadSettings{"url", "the share's address is too long"}
	}
	address, ok := webdav.NormalizeURL(typed)
	if !ok {
		return Settings{}, &BadSettings{"url", "that is not the address of a share; it looks like http://sand.local:8080/dav/"}
	}
	out := Settings{URL: address, User: strings.TrimSpace(s.User), Password: s.Password}
	if !strings.Contains(typed, "://") {
		typed = "http://" + typed
	}
	if u, err := url.Parse(typed); err == nil && u.User != nil {
		if out.User == "" {
			out.User = u.User.Username()
		}
		if password, given := u.User.Password(); given && out.Password == "" {
			out.Password = password
		}
	}
	switch {
	case len(out.User) > maxUser || unsendable(out.User) || strings.Contains(out.User, ":"):
		return Settings{}, &BadSettings{"user", "the user name cannot be sent to a share"}
	case len(out.Password) > maxPassword:
		return Settings{}, &BadSettings{"password", "the password is too long"}
	case len(s.Folder) > maxFolder:
		return Settings{}, &BadSettings{"folder", "the folder's name is too long"}
	}
	var names []string
	for _, name := range strings.FieldsFunc(s.Folder, func(r rune) bool { return r == '/' || r == '\\' }) {
		name = strings.TrimSpace(name)
		switch {
		case name == "":
			continue
		case name == "." || name == "..":
			return Settings{}, &BadSettings{"folder", "the folder must be inside the share"}
		case unsendable(name):
			return Settings{}, &BadSettings{"folder", "the folder's name cannot be used"}
		}
		names = append(names, name)
	}
	out.Folder = strings.Join(names, "/")
	return out, nil
}

// unsendable reports whether text holds what a name cannot: a control
// character, or what is not text at all.
func unsendable(text string) bool {
	for _, r := range text {
		if r < 0x20 || r == 0x7f {
			return true
		}
	}
	return !utf8.ValidString(text)
}

// Share is the folder on the share to save into, and what opens it. It
// reports false if the settings name no share. The settings should have
// been through Clean.
func (s Settings) Share() (webdav.Share, bool) {
	if s.Local() {
		return webdav.Share{}, false
	}
	address, ok := webdav.NormalizeURL(s.URL)
	if !ok {
		return webdav.Share{}, false
	}
	for _, name := range strings.Split(s.Folder, "/") {
		if name != "" {
			address += url.PathEscape(name) + "/"
		}
	}
	return webdav.Share{URL: address, User: s.User, Password: s.Password}, true
}

// Place is where the settings say to save: the share, or the folder. It
// reports false if they name nowhere.
func (s Settings) Place() (sink.Place, bool) {
	if s.Local() {
		if !filepath.IsAbs(s.Path) {
			return sink.Place{}, false
		}
		return sink.Place{Dir: s.Path}, true
	}
	share, ok := s.Share()
	return sink.Place{Share: share}, ok
}

// SameServer reports whether two sets of settings are of one server: the
// one a password that was kept may be sent to again.
func (s Settings) SameServer(other Settings) bool {
	if s.Local() || other.Local() {
		return false
	}
	a, errA := url.Parse(s.URL)
	b, errB := url.Parse(other.URL)
	return errA == nil && errB == nil && a.Host != "" && a.Scheme == b.Scheme && strings.EqualFold(a.Host, b.Host)
}

// SettingsStore keeps the Settings in one file.
//
// The contract:
//
//   - The file holds the password, so it is only its owner's to read (0600),
//     and so is the directory, if the store has to make it. It is written
//     whole to a file beside it, then renamed over: it is never seen half
//     written, and a failed write leaves what was there.
//   - Get is what was last Put, here or by a store before this one; nothing
//     after Forget.
//   - It is safe for use by many goroutines at once.
type SettingsStore struct {
	path string

	mu   sync.Mutex
	kept *Settings
}

// OpenSettings is the store kept in the file at path, which need not be
// there yet. A file that is there and cannot be read is an error, and the
// store is given all the same, holding nothing: the next Put replaces the
// file.
func OpenSettings(path string) (*SettingsStore, error) {
	store := &SettingsStore{path: path}
	data, err := os.ReadFile(path)
	if errors.Is(err, fs.ErrNotExist) {
		return store, nil
	}
	if err != nil {
		return store, fmt.Errorf("the share's settings cannot be read: %w", err)
	}
	var kept Settings
	if err := json.Unmarshal(data, &kept); err != nil {
		return store, fmt.Errorf("the share's settings in %s are not what was written there: %w", path, err)
	}
	if _, ok := kept.Place(); ok {
		store.kept = &kept
	}
	return store, nil
}

// Get is the settings kept, and false if there are none.
func (s *SettingsStore) Get() (Settings, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.kept == nil {
		return Settings{}, false
	}
	return *s.kept, true
}

// Share is the share to save to as it is set now, and false if none is, or
// what is set is not a share.
func (s *SettingsStore) Share() (webdav.Share, bool) {
	kept, ok := s.Get()
	if !ok {
		return webdav.Share{}, false
	}
	return kept.Share()
}

// Place is the place to save to as it is set now, and false if none is. It
// is what a transfers.Manager asks.
func (s *SettingsStore) Place() (sink.Place, bool) {
	kept, ok := s.Get()
	if !ok {
		return sink.Place{}, false
	}
	return kept.Place()
}

// Put keeps settings in place of what was kept.
func (s *SettingsStore) Put(settings Settings) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	data, err := json.MarshalIndent(settings, "", "  ")
	if err != nil {
		return err
	}
	dir := filepath.Dir(s.path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(dir, ".sand-*")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	err = tmp.Chmod(0o600)
	if err == nil {
		_, err = tmp.Write(append(data, '\n'))
	}
	if err == nil {
		err = tmp.Sync()
	}
	if closed := tmp.Close(); err == nil {
		err = closed
	}
	if err == nil {
		err = os.Rename(tmp.Name(), s.path)
	}
	if err != nil {
		return err
	}
	s.kept = &settings
	return nil
}

// Forget keeps nothing from here on, and removes the file.
func (s *SettingsStore) Forget() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if err := os.Remove(s.path); err != nil && !errors.Is(err, fs.ErrNotExist) {
		return err
	}
	s.kept = nil
	return nil
}

// probeFile is what Try writes: small, and plainly ours if it is ever left.
const probeFile = "Cobalt TV was here: this file can be deleted.\n"

const (
	// storedAsks is how many times Try asks after a file the share is still
	// putting away, and storedEvery how long it waits between.
	storedAsks  = 10
	storedEvery = 300 * time.Millisecond
)

// Try finds out whether files can be saved to share. See TryPlace.
func Try(ctx context.Context, client *http.Client, share webdav.Share) error {
	_, err := TryPlace(ctx, client, sink.Place{Share: share})
	return err
}

// TryPlace finds out whether files can be saved to place, the way saving
// one goes: it asks the place what it is, makes the folder if it is not
// there, writes a small file into it in a part, and deletes it again. It
// returns what the place said of itself: whether it takes a file in parts.
//
// It fails with the place's *webdav.Error (read it with webdav.AsError) if
// any of that does, and with the context's error if ctx is done first. The
// file is removed either way, as far as the place allows. client carries
// the requests to a share; http.DefaultClient when nil.
func TryPlace(ctx context.Context, client *http.Client, place sink.Place) (webdav.Info, error) {
	c := place.Open(client)
	defer c.Close()
	info, err := c.Probe(ctx)
	if err != nil {
		return webdav.Info{}, err
	}
	var random [6]byte
	if _, err := rand.Read(random[:]); err != nil {
		return webdav.Info{}, err
	}
	name := ".cobalt-test-" + hex.EncodeToString(random[:])
	data := []byte(probeFile)
	// Not ctx: if the page has gone, the file still should.
	defer func() {
		tidy, cancel := context.WithTimeout(context.WithoutCancel(ctx), 20*time.Second)
		defer cancel()
		c.Delete(tidy, name)
	}()
	got, err := c.PutPartCounted(ctx, name, 0, data, int64(len(data)), nil)
	for asked := 0; err == nil && !got.Stored; asked++ {
		if got.Offset != int64(len(data)) || asked >= storedAsks {
			return webdav.Info{}, &webdav.Error{Kind: webdav.Refused, Message: "a test file was taken and not stored"}
		}
		select {
		case <-ctx.Done():
			return webdav.Info{}, ctx.Err()
		case <-time.After(storedEvery):
		}
		got, err = c.Ask(ctx, name, int64(len(data)))
	}
	return info, err
}
