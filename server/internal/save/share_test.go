package save

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"

	"github.com/chinmay28/cobalt/server/internal/davfake"
	"github.com/chinmay28/cobalt/server/internal/sink"
	"github.com/chinmay28/cobalt/server/internal/webdav"
)

func TestSettingsAreKeptAsARequestCanUseThem(t *testing.T) {
	for _, c := range []struct {
		typed Settings
		want  Settings
	}{
		{Settings{URL: " sand.local:8080/dav "}, Settings{URL: "http://sand.local:8080/dav/"}},
		{Settings{URL: "HTTPS://sand.local/dav/?x=1#top", User: " me ", Password: " as typed ", Folder: "/Cobalt/"},
			Settings{URL: "https://sand.local/dav/", User: "me", Password: " as typed ", Folder: "Cobalt"}},
		{Settings{URL: "http://sand/dav", Folder: ` Films \ New // 2026 `}, Settings{URL: "http://sand/dav/", Folder: "Films/New/2026"}},
		// What was written into the address is taken out of it.
		{Settings{URL: "http://me:secret@sand/dav/"}, Settings{URL: "http://sand/dav/", User: "me", Password: "secret"}},
		{Settings{URL: "me:secret@sand/dav/", User: "you", Password: "typed"}, Settings{URL: "http://sand/dav/", User: "you", Password: "typed"}},
	} {
		got, err := c.typed.Clean()
		if err != nil || got != c.want {
			t.Errorf("%#v cleaned: %#v, %v; want %#v", c.typed, got, err, c.want)
		}
		if strings.Contains(got.URL, "secret") {
			t.Errorf("the address still holds the password: %s", got.URL)
		}
	}

	for _, c := range []struct {
		typed Settings
		field string
	}{
		{Settings{}, "url"},
		{Settings{URL: "   "}, "url"},
		{Settings{URL: "ftp://sand/dav/"}, "url"},
		{Settings{URL: "http://"}, "url"},
		{Settings{URL: "http://sand/" + strings.Repeat("x", 3000)}, "url"},
		{Settings{URL: "http://sand/dav/", User: "a:b"}, "user"},
		{Settings{URL: "http://sand/dav/", User: "a\nb"}, "user"},
		{Settings{URL: "http://sand/dav/", Password: strings.Repeat("x", 2000)}, "password"},
		{Settings{URL: "http://sand/dav/", Folder: "../etc"}, "folder"},
		{Settings{URL: "http://sand/dav/", Folder: "a/./b"}, "folder"},
		{Settings{URL: "http://sand/dav/", Folder: `a\..\b`}, "folder"},
		{Settings{URL: "http://sand/dav/", Folder: "a\x00b"}, "folder"},
		{Settings{URL: "http://sand/dav/", Folder: strings.Repeat("x", 600)}, "folder"},
	} {
		_, err := c.typed.Clean()
		var bad *BadSettings
		if !errors.As(err, &bad) || bad.Field != c.field || bad.Reason == "" {
			t.Errorf("%#v: %v, want the %s refused", c.typed, err, c.field)
		}
	}
}

func TestSettingsNameTheFolderOnTheShare(t *testing.T) {
	s := Settings{URL: "http://sand/dav/", User: "me", Password: "secret", Folder: "My Films/100% new?"}
	share, ok := s.Share()
	want := webdav.Share{URL: "http://sand/dav/My%20Films/100%25%20new%3F/", User: "me", Password: "secret"}
	if !ok || share != want {
		t.Errorf("share %#v %v, want %#v", share, ok, want)
	}
	if share, ok := (Settings{URL: "http://sand/dav/"}).Share(); !ok || share.URL != "http://sand/dav/" {
		t.Errorf("with no folder: %#v %v", share, ok)
	}
	if _, ok := (Settings{}).Share(); ok {
		t.Error("settings that name nothing are a share")
	}
	if _, ok := (Settings{URL: "nonsense://"}).Share(); ok {
		t.Error("an address that is not one is a share")
	}
}

func TestSettingsNeverPrintThePassword(t *testing.T) {
	s := Settings{URL: "http://sand/dav/", User: "me", Password: "hunter2", Folder: "Cobalt"}
	for _, text := range []string{fmt.Sprint(s), fmt.Sprintf("%v", s), fmt.Sprintf("%+v", s), fmt.Sprintf("%#v", s), fmt.Sprintf("%s", &s)} {
		if strings.Contains(text, "hunter2") {
			t.Errorf("printed with its password: %s", text)
		}
		if !strings.Contains(text, "http://sand/dav/") {
			t.Errorf("printed without its address: %s", text)
		}
	}
}

func TestAPasswordIsOnlyForTheServerItWasGivenFor(t *testing.T) {
	kept := Settings{URL: "http://sand.local:8080/dav/"}
	for address, same := range map[string]bool{
		"http://sand.local:8080/dav/":       true,
		"http://sand.local:8080/dav/Other/": true,
		"http://SAND.local:8080/elsewhere/": true,
		"https://sand.local:8080/dav/":      false,
		"http://sand.local:8081/dav/":       false,
		"http://sand.local/dav/":            false,
		"http://elsewhere:8080/dav/":        false,
		"":                                  false,
	} {
		if got := kept.SameServer(Settings{URL: address}); got != same {
			t.Errorf("%q the same server: %v, want %v", address, got, same)
		}
	}
}

func TestSettingsAreKeptInAFileOnlyItsOwnerReads(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "data")
	path := filepath.Join(dir, "sand.json")
	store, err := OpenSettings(path)
	if err != nil {
		t.Fatal(err)
	}
	if _, ok := store.Get(); ok {
		t.Error("a new store holds settings")
	}
	if _, ok := store.Share(); ok {
		t.Error("a new store has a share")
	}

	want := Settings{URL: "http://sand/dav/", User: "me", Password: "open sesame", Folder: "Cobalt"}
	if err := store.Put(want); err != nil {
		t.Fatal(err)
	}
	if got, ok := store.Get(); !ok || got != want {
		t.Errorf("got %#v %v", got, ok)
	}
	if share, ok := store.Share(); !ok || share.URL != "http://sand/dav/Cobalt/" || share.Password != "open sesame" {
		t.Errorf("share %#v %v", share, ok)
	}
	info, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if mode := info.Mode().Perm(); mode != 0o600 {
		t.Errorf("the file's mode is %o, want 600", mode)
	}
	if info, _ := os.Stat(dir); info.Mode().Perm() != 0o700 {
		t.Errorf("the directory's mode is %o, want 700", info.Mode().Perm())
	}
	// Nothing is left beside it.
	if names, _ := os.ReadDir(dir); len(names) != 1 {
		t.Errorf("%d files in the directory, want the one", len(names))
	}

	// A store opened later holds the same.
	again, err := OpenSettings(path)
	if err != nil {
		t.Fatal(err)
	}
	if got, ok := again.Get(); !ok || got != want {
		t.Errorf("a new store got %#v %v", got, ok)
	}

	// A change replaces it, and keeps the file its owner's.
	changed := Settings{URL: "http://sand/dav/", Password: "another"}
	if err := again.Put(changed); err != nil {
		t.Fatal(err)
	}
	if info, _ := os.Stat(path); info.Mode().Perm() != 0o600 {
		t.Errorf("after a change the file's mode is %o", info.Mode().Perm())
	}
	third, _ := OpenSettings(path)
	if got, _ := third.Get(); got != changed {
		t.Errorf("after a change a new store got %#v", got)
	}

	if err := third.Forget(); err != nil {
		t.Fatal(err)
	}
	if _, ok := third.Get(); ok {
		t.Error("forgotten settings are still held")
	}
	if _, err := os.Stat(path); !os.IsNotExist(err) {
		t.Errorf("the file is still there: %v", err)
	}
	if err := third.Forget(); err != nil {
		t.Errorf("forgetting twice: %v", err)
	}
	if fourth, err := OpenSettings(path); err != nil {
		t.Error(err)
	} else if _, ok := fourth.Get(); ok {
		t.Error("forgotten settings came back")
	}
}

func TestSettingsThatCannotBeReadAreSaidSoAndReplaced(t *testing.T) {
	path := filepath.Join(t.TempDir(), "sand.json")
	for _, written := range []string{"{not json", `{"url": "nowhere://"}`, `[]`} {
		os.WriteFile(path, []byte(written), 0o600)
		store, err := OpenSettings(path)
		if store == nil {
			t.Fatalf("%s: no store", written)
		}
		if _, ok := store.Get(); ok {
			t.Errorf("%s: read as settings", written)
		}
		if written != `{"url": "nowhere://"}` && err == nil {
			t.Errorf("%s: read without a word", written)
		}
		want := Settings{URL: "http://sand/dav/"}
		if err := store.Put(want); err != nil {
			t.Fatal(err)
		}
		if again, err := OpenSettings(path); err != nil {
			t.Error(err)
		} else if got, _ := again.Get(); got != want {
			t.Errorf("%s: replaced by %#v", written, got)
		}
	}
}

func TestAWriteThatFailsLeavesWhatWasThere(t *testing.T) {
	dir := t.TempDir()
	// The settings' own place is taken by a directory: the rename fails.
	path := filepath.Join(dir, "sand.json")
	store, _ := OpenSettings(path)
	first := Settings{URL: "http://sand/dav/"}
	if err := store.Put(first); err != nil {
		t.Fatal(err)
	}
	os.Remove(path)
	os.MkdirAll(filepath.Join(path, "in the way"), 0o700)
	if err := store.Put(Settings{URL: "http://other/dav/"}); err == nil {
		t.Fatal("a write over a directory worked")
	}
	if got, ok := store.Get(); !ok || got != first {
		t.Errorf("after a failed write: %#v %v", got, ok)
	}
	if names, _ := os.ReadDir(dir); len(names) != 1 {
		t.Errorf("%d names in the directory, want the one: a half-written file was left", len(names))
	}
}

func TestSettingsAreSafeFromManyAtOnce(t *testing.T) {
	store, _ := OpenSettings(filepath.Join(t.TempDir(), "sand.json"))
	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			store.Put(Settings{URL: fmt.Sprintf("http://sand%d/dav/", i)})
			store.Get()
			store.Share()
		}()
	}
	wg.Wait()
	if got, ok := store.Get(); !ok || !strings.HasPrefix(got.URL, "http://sand") {
		t.Errorf("got %#v %v", got, ok)
	}
}

// fakeShare is a pretend SAND, and the share that names folder on it.
func fakeShare(t *testing.T, o davfake.Options, folder string) (*davfake.Share, webdav.Share) {
	t.Helper()
	fake := davfake.New(o)
	server := httptest.NewServer(fake)
	t.Cleanup(server.Close)
	return fake, webdav.Share{URL: davfake.URL(server.URL, folder), Password: davfake.DefaultPassword}
}

func TestTryingAShareWritesAFileAndTakesItAway(t *testing.T) {
	fake, share := fakeShare(t, davfake.Options{}, "Cobalt/Films")
	if err := Try(context.Background(), nil, share); err != nil {
		t.Fatal(err)
	}
	if !fake.HasFolder("Cobalt/Films") {
		t.Error("the folder was not made")
	}
	if left := fake.Stored(); len(left) != 0 {
		t.Errorf("left on the share: %q", left)
	}
	var put, deleted string
	for _, seen := range fake.Requests() {
		switch seen.Method {
		case http.MethodPut:
			put = seen.Path
			if seen.ContentRange != fmt.Sprintf("bytes 0-%d/%d", len(probeFile)-1, len(probeFile)) {
				t.Errorf("the test file went as %q", seen.ContentRange)
			}
		case http.MethodDelete:
			deleted = seen.Path
		}
	}
	if put == "" || put != deleted || !strings.Contains(put, "Cobalt/Films/.cobalt-test-") {
		t.Errorf("wrote %q and deleted %q", put, deleted)
	}
	// Each try has a file of its own: two at once do not collide.
	if err := Try(context.Background(), nil, share); err != nil {
		t.Fatal(err)
	}
	last := fake.Requests()[len(fake.Requests())-1]
	if last.Path == deleted {
		t.Errorf("two tries used one name: %q", last.Path)
	}
}

func TestTryingAShareSaysWhatIsWrongWithIt(t *testing.T) {
	try := func(change func(*davfake.Share, *webdav.Share), o davfake.Options) (*davfake.Share, error) {
		fake, share := fakeShare(t, o, "Cobalt")
		if change != nil {
			change(fake, &share)
		}
		return fake, Try(context.Background(), nil, share)
	}
	kind := func(err error) webdav.Kind {
		if e := webdav.AsError(err); e != nil {
			return e.Kind
		}
		return webdav.Kind(fmt.Sprint(err))
	}

	if _, err := try(func(_ *davfake.Share, s *webdav.Share) { s.Password = "wrong" }, davfake.Options{}); kind(err) != webdav.WrongPassword {
		t.Errorf("a wrong password: %v", err)
	}
	if _, err := try(func(f *davfake.Share, _ *webdav.Share) { f.SetDAV(false) }, davfake.Options{}); kind(err) != webdav.NotWebDAV {
		t.Errorf("not a share: %v", err)
	}
	if _, err := try(func(_ *davfake.Share, s *webdav.Share) { s.URL = "http://127.0.0.1:1/dav/" }, davfake.Options{}); kind(err) != webdav.Unreachable {
		t.Errorf("nothing there: %v", err)
	}
	// Room for less than the test file.
	fake, err := try(nil, davfake.Options{Capacity: 10})
	if e := webdav.AsError(err); e == nil || e.Kind != webdav.Refused || e.Code != http.StatusInsufficientStorage {
		t.Errorf("a full share: %v", err)
	}
	if left := fake.Stored(); len(left) != 0 {
		t.Errorf("left on a full share: %q", left)
	}
	// It answers, and then refuses everything.
	fake, share := fakeShare(t, davfake.Options{}, "")
	fake.AnswerAll(http.StatusForbidden)
	if err := Try(context.Background(), nil, share); webdav.AsError(err) == nil {
		t.Errorf("a share that refuses everything: %v", err)
	}
}

func TestTryingAShareWaitsWhileItStoresTheFile(t *testing.T) {
	fake, share := fakeShare(t, davfake.Options{}, "Cobalt")
	fake.SetStoringAsks(2)
	if err := Try(context.Background(), nil, share); err != nil {
		t.Fatal(err)
	}
	if left := fake.Stored(); len(left) != 0 {
		t.Errorf("left on the share: %q", left)
	}
}

func TestTryingAShareStopsWhenNobodyIsWaiting(t *testing.T) {
	_, share := fakeShare(t, davfake.Options{}, "Cobalt")
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if err := Try(ctx, nil, share); !errors.Is(err, context.Canceled) {
		t.Errorf("after the context was done: %v", err)
	}
}

// --- places that are not SAND's share ---

func TestAFolderOnThisMachineIsKeptByItsPathAlone(t *testing.T) {
	got, err := Settings{Kind: KindFolder, Path: " /mnt/nas//Cobalt/ ", URL: "http://sand/dav/", Password: "left over"}.Clean()
	if want := (Settings{Kind: KindFolder, Path: "/mnt/nas/Cobalt"}); err != nil || got != want {
		t.Fatalf("cleaned: %#v, %v; want %#v", got, err, want)
	}
	place, ok := got.Place()
	if !ok || !place.Local() || place.Dir != "/mnt/nas/Cobalt" || got.String() != "/mnt/nas/Cobalt" {
		t.Errorf("place %#v %v, reads %q", place, ok, got)
	}
	if _, ok := got.Share(); ok {
		t.Error("a folder is a share")
	}
	if got.SameServer(got) {
		t.Error("a folder is on a server a password may be sent to")
	}
	for _, c := range []struct {
		typed Settings
		field string
	}{
		{Settings{Kind: KindFolder}, "path"},
		{Settings{Kind: KindFolder, Path: "Videos"}, "path"},
		{Settings{Kind: KindFolder, Path: "./Videos"}, "path"},
		{Settings{Kind: KindFolder, Path: "/mnt/a\x00b"}, "path"},
		{Settings{Kind: KindFolder, Path: "/" + strings.Repeat("x", 2000)}, "path"},
		{Settings{Kind: "tape", URL: "http://sand/dav/"}, "kind"},
	} {
		_, err := c.typed.Clean()
		var bad *BadSettings
		if !errors.As(err, &bad) || bad.Field != c.field || bad.Reason == "" {
			t.Errorf("%#v: %v, want the %s refused", c.typed, err, c.field)
		}
	}
	// A share says so, or says nothing, as a file from before there were
	// folders does.
	for _, kind := range []string{"", KindShare} {
		share, err := Settings{Kind: kind, URL: "sand/dav"}.Clean()
		if place, ok := share.Place(); err != nil || !ok || place.Local() || place.Share.URL != "http://sand/dav/" {
			t.Errorf("kind %q: %#v, %v", kind, share, err)
		}
	}
}

func TestAFolderIsKeptAndReadBack(t *testing.T) {
	path := filepath.Join(t.TempDir(), "sand.json")
	store, _ := OpenSettings(path)
	want := Settings{Kind: KindFolder, Path: "/mnt/nas/Cobalt"}
	if err := store.Put(want); err != nil {
		t.Fatal(err)
	}
	again, err := OpenSettings(path)
	if got, ok := again.Get(); err != nil || !ok || got != want {
		t.Fatalf("read back %#v %v %v", got, ok, err)
	}
	if place, ok := again.Place(); !ok || place.Dir != "/mnt/nas/Cobalt" {
		t.Errorf("place %#v %v", place, ok)
	}
	if _, ok := again.Share(); ok {
		t.Error("a folder was given as a share")
	}
}

// A file written before there were kinds holds a share, and a version from
// then reads a share written now: the keys it knows are as they were.
func TestSettingsFromBeforeThereWereFoldersAreAShare(t *testing.T) {
	path := filepath.Join(t.TempDir(), "sand.json")
	old := `{"url": "http://sand/dav/", "user": "me", "password": "open sesame", "folder": "Cobalt"}`
	if err := os.WriteFile(path, []byte(old), 0o600); err != nil {
		t.Fatal(err)
	}
	store, err := OpenSettings(path)
	if err != nil {
		t.Fatal(err)
	}
	place, ok := store.Place()
	if !ok || place.Local() || place.Share.URL != "http://sand/dav/Cobalt/" || place.Share.Password != "open sesame" {
		t.Fatalf("place %#v %v", place, ok)
	}
	kept, _ := store.Get()
	if err := store.Put(kept); err != nil {
		t.Fatal(err)
	}
	var written map[string]any
	data, _ := os.ReadFile(path)
	if err := json.Unmarshal(data, &written); err != nil {
		t.Fatal(err)
	}
	for key, want := range map[string]string{"url": "http://sand/dav/", "user": "me", "password": "open sesame", "folder": "Cobalt"} {
		if written[key] != want {
			t.Errorf("%s written as %v, want %q", key, written[key], want)
		}
	}
	if _, has := written["kind"]; has {
		t.Error("a share is written with a kind an older version would not know")
	}
}

func TestTryingAFolderWritesIntoItAndLeavesNothing(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "new", "Cobalt")
	info, err := TryPlace(context.Background(), nil, sink.Place{Dir: dir})
	if err != nil || info.Whole {
		t.Fatalf("trying a folder: %+v, %v", info, err)
	}
	left, err := os.ReadDir(dir)
	if err != nil || len(left) != 0 {
		t.Errorf("the folder holds %v: %v", left, err)
	}
	blocked := filepath.Join(t.TempDir(), "a file")
	os.WriteFile(blocked, nil, 0o644)
	if _, err := TryPlace(context.Background(), nil, sink.Place{Dir: filepath.Join(blocked, "x")}); !webdav.IsKind(err, webdav.NoFolder) {
		t.Errorf("a folder under a file: %v", err)
	}
}

func TestTryingAShareThatTakesNoPartsSaysSoAndLeavesNothing(t *testing.T) {
	fake, share := fakeShare(t, davfake.Options{}, "Cobalt")
	fake.SetTakesParts(false)
	info, err := TryPlace(context.Background(), nil, sink.Place{Share: share})
	if err != nil || !info.Whole {
		t.Fatalf("trying a plain share: %+v, %v", info, err)
	}
	if stored := fake.Stored(); len(stored) != 0 {
		t.Errorf("left on the share: %v", stored)
	}
	fake.SetTakesParts(true)
	if info, err := TryPlace(context.Background(), nil, sink.Place{Share: share}); err != nil || info.Whole {
		t.Errorf("trying SAND's share: %+v, %v", info, err)
	}
}
