package localdir_test

import (
	"bytes"
	"context"
	"os"
	"path/filepath"
	"runtime"
	"testing"

	"github.com/chinmay28/cobalt/server/internal/localdir"
	"github.com/chinmay28/cobalt/server/internal/webdav"
)

var ctx = context.Background()

func content(n int) []byte {
	b := make([]byte, n)
	for i := range b {
		b[i] = byte(i*7 + i/13)
	}
	return b
}

func want(t *testing.T, want webdav.Progress) func(webdav.Progress, error) {
	t.Helper()
	return func(got webdav.Progress, err error) {
		t.Helper()
		if err != nil {
			t.Fatalf("got %v, want %v", err, want)
		}
		if got != want {
			t.Fatalf("got %v, want %v", got, want)
		}
	}
}

func kind(err error) webdav.Kind {
	if e := webdav.AsError(err); e != nil {
		return e.Kind
	}
	return ""
}

// names is every file under root, by its path from there.
func names(t *testing.T, root string) []string {
	t.Helper()
	var all []string
	filepath.Walk(root, func(path string, info os.FileInfo, err error) error {
		if err == nil && !info.IsDir() {
			rel, _ := filepath.Rel(root, path)
			all = append(all, filepath.ToSlash(rel))
		}
		return nil
	})
	return all
}

func TestAFileArrivesInPartsAndHasItsNameOnlyWhenItIsAllThere(t *testing.T) {
	root := filepath.Join(t.TempDir(), "not", "there", "yet")
	f := localdir.New(root)
	info, err := f.Probe(ctx)
	if err != nil || info.MaxPartSize <= 0 || info.Whole {
		t.Fatalf("probe: %+v, %v", info, err)
	}
	if left := names(t, root); len(left) != 0 {
		t.Errorf("probing left %v", left)
	}
	if err := f.Mkdirs(ctx, []string{"Series", "", "Night Shift"}); err != nil {
		t.Fatal(err)
	}
	data := content(3000)
	path := "Series/Night Shift/Episode 1.mkv"
	final := filepath.Join(root, "Series", "Night Shift", "Episode 1.mkv")
	sent := 0
	count := func(n int) { sent += n }

	want(t, webdav.At(0))(f.Ask(ctx, path, 3000))
	want(t, webdav.At(1000))(f.PutPartCounted(ctx, path, 0, data[:1000], 3000, count))
	want(t, webdav.At(2000))(f.PutPartCounted(ctx, path, 1000, data[1000:2000], 3000, count))
	if _, err := os.Stat(final); err == nil {
		t.Error("the file has its name before it is all there")
	}
	// Someone else carries on: what is there is asked, not remembered.
	again := localdir.New(root)
	want(t, webdav.At(2000))(again.Ask(ctx, path, 3000))
	want(t, webdav.Stored())(again.PutPartCounted(ctx, path, 2000, data[2000:], 3000, count))

	if got, _ := os.ReadFile(final); !bytes.Equal(got, data) {
		t.Fatalf("%d bytes stored, want the 3000 sent", len(got))
	}
	if all := names(t, root); len(all) != 1 {
		t.Errorf("left behind: %v", all)
	}
	if sent != 3000 {
		t.Errorf("%d bytes counted", sent)
	}
	// Stored, it says so to whoever asks with its length, and to nobody else.
	want(t, webdav.Stored())(f.Ask(ctx, path, 3000))
	want(t, webdav.At(0))(f.Ask(ctx, path, 2999))
	want(t, webdav.At(0))(f.Ask(ctx, path, webdav.Unknown))
}

func TestAPartOutOfPlaceIsNotTaken(t *testing.T) {
	root := t.TempDir()
	f := localdir.New(root)
	data := content(1000)
	want(t, webdav.At(0))(f.PutPartCounted(ctx, "a.bin", 500, data[500:], 1000, nil))
	want(t, webdav.At(400))(f.PutPartCounted(ctx, "a.bin", 0, data[:400], 1000, nil))
	want(t, webdav.At(400))(f.PutPartCounted(ctx, "a.bin", 500, data[500:], 1000, nil))
	want(t, webdav.At(400))(f.PutPartCounted(ctx, "a.bin", 300, data[300:], 1000, nil))
	// A part at 0 begins the file again, over what was there.
	want(t, webdav.At(600))(f.PutPartCounted(ctx, "a.bin", 0, data[:600], 1000, nil))
	want(t, webdav.Stored())(f.PutPartCounted(ctx, "a.bin", 600, data[600:], 1000, nil))
	if got, _ := os.ReadFile(filepath.Join(root, "a.bin")); !bytes.Equal(got, data) {
		t.Errorf("%d bytes stored", len(got))
	}
}

func TestAFileOfUnknownLengthEndsWhenItsLengthIsSaid(t *testing.T) {
	root := t.TempDir()
	f := localdir.New(root)
	data := content(5000)
	want(t, webdav.At(3000))(f.PutPartCounted(ctx, "rec.ts", 0, data[:3000], webdav.Unknown, nil))
	want(t, webdav.At(5000))(f.PutPartCounted(ctx, "rec.ts", 3000, data[3000:], webdav.Unknown, nil))
	want(t, webdav.At(5000))(f.Ask(ctx, "rec.ts", webdav.Unknown))
	want(t, webdav.Stored())(f.Ask(ctx, "rec.ts", 5000))
	want(t, webdav.Stored())(f.Ask(ctx, "rec.ts", 5000))
	if got, _ := os.ReadFile(filepath.Join(root, "rec.ts")); !bytes.Equal(got, data) {
		t.Errorf("%d bytes stored", len(got))
	}
}

func TestAFileSavedAgainReplacesTheOneThere(t *testing.T) {
	root := t.TempDir()
	f := localdir.New(root)
	os.WriteFile(filepath.Join(root, "a.bin"), []byte("an older, longer file"), 0o644)
	// More on its way than the file holds is not this file.
	os.WriteFile(filepath.Join(root, ".a.bin.part"), content(50), 0o644)
	want(t, webdav.At(0))(f.Ask(ctx, "a.bin", 10))
	want(t, webdav.Stored())(f.PutPartCounted(ctx, "a.bin", 0, content(10), 10, nil))
	if got, _ := os.ReadFile(filepath.Join(root, "a.bin")); !bytes.Equal(got, content(10)) {
		t.Errorf("stored %q", got)
	}
}

func TestDeleteRemovesWhatIsThereAndMindsNothingBeingThere(t *testing.T) {
	root := t.TempDir()
	f := localdir.New(root)
	if err := f.Delete(ctx, "Films/a.bin"); err != nil {
		t.Fatalf("deleting nothing: %v", err)
	}
	f.Mkdirs(ctx, []string{"Films"})
	want(t, webdav.At(4))(f.PutPartCounted(ctx, "Films/a.bin", 0, content(4), 10, nil))
	want(t, webdav.Stored())(f.PutPartCounted(ctx, "Films/b.bin", 0, content(4), 4, nil))
	for _, path := range []string{"Films/a.bin", "Films/b.bin"} {
		if err := f.Delete(ctx, path); err != nil {
			t.Fatal(err)
		}
	}
	if left := names(t, root); len(left) != 0 {
		t.Errorf("left behind: %v", left)
	}
}

func TestNamesThatLeadOutOfTheFolderAreRefused(t *testing.T) {
	root := filepath.Join(t.TempDir(), "in")
	f := localdir.New(root)
	for _, path := range []string{"../out.bin", "Films/../../out.bin", "..", `a\..\b.bin`} {
		if _, err := f.PutPartCounted(ctx, path, 0, content(4), 4, nil); kind(err) != webdav.Refused {
			t.Errorf("writing %q: %v", path, err)
		}
		if _, err := f.Ask(ctx, path, 4); kind(err) != webdav.Refused {
			t.Errorf("asking after %q: %v", path, err)
		}
		if err := f.Delete(ctx, path); kind(err) != webdav.Refused {
			t.Errorf("deleting %q: %v", path, err)
		}
	}
	if err := f.Mkdirs(ctx, []string{"Films", ".."}); kind(err) != webdav.Refused {
		t.Errorf("making ..: %v", err)
	}
	if left := names(t, filepath.Dir(root)); len(left) != 0 {
		t.Errorf("written all the same: %v", left)
	}
}

func TestWhatIsWrongWithAFolderIsSaidAsAShareWouldSayIt(t *testing.T) {
	dir := t.TempDir()
	if _, err := localdir.New("not/absolute").Probe(ctx); kind(err) != webdav.NoFolder {
		t.Errorf("a path that starts nowhere: %v", err)
	}
	// A file where the folder should be.
	os.WriteFile(filepath.Join(dir, "file"), nil, 0o644)
	if _, err := localdir.New(filepath.Join(dir, "file", "under")).Probe(ctx); kind(err) != webdav.NoFolder {
		t.Errorf("a folder under a file: %v", err)
	}
	// The folder a file is bound for is not there: the sender makes it and
	// sends again, as with a share.
	if _, err := localdir.New(dir).PutPartCounted(ctx, "Films/a.bin", 0, content(4), 4, nil); kind(err) != webdav.NoFolder {
		t.Errorf("a file into no folder: %v", err)
	}
	if runtime.GOOS != "windows" && os.Getuid() != 0 {
		locked := filepath.Join(dir, "locked")
		os.Mkdir(locked, 0o555)
		if _, err := localdir.New(locked).Probe(ctx); kind(err) != webdav.Denied {
			t.Errorf("a folder that may not be written to: %v", err)
		}
	}
	done, cancel := context.WithCancel(ctx)
	cancel()
	if _, err := localdir.New(dir).Probe(done); err != context.Canceled {
		t.Errorf("with the context done: %v", err)
	}
	if _, err := localdir.New(dir).PutPartCounted(done, "a.bin", 0, content(4), 4, nil); err != context.Canceled {
		t.Errorf("a part with the context done: %v", err)
	}
}
