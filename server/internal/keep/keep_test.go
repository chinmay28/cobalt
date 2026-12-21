package keep

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
)

func raw(s string) json.RawMessage { return json.RawMessage(s) }

func TestAProfileWithNothingKeptHasAnEmptyMap(t *testing.T) {
	s := &Store{Dir: t.TempDir()}
	all, err := s.All("p1")
	if err != nil || len(all) != 0 || all == nil {
		t.Fatalf("got %v, %v", all, err)
	}
}

func TestWhatIsPutIsThereForANewStore(t *testing.T) {
	dir := t.TempDir()
	s := &Store{Dir: dir}
	if err := s.Put("p1", "resume", raw(`[{"id":"7"}]`)); err != nil {
		t.Fatal(err)
	}
	if err := s.Put("p1", "cats.itv", raw(`{"pinned":["3"]}`)); err != nil {
		t.Fatal(err)
	}
	if err := s.Put("p2", "resume", raw(`[]`)); err != nil {
		t.Fatal(err)
	}
	all, _ := (&Store{Dir: dir}).All("p1")
	if string(all["resume"]) != `[{"id":"7"}]` || string(all["cats.itv"]) != `{"pinned":["3"]}` || len(all) != 2 {
		t.Fatalf("got %s", all)
	}
	info, err := os.Stat(filepath.Join(dir, "p1.json"))
	if err != nil || info.Mode().Perm() != 0o600 {
		t.Fatalf("the file is %v, %v; want it private", info.Mode(), err)
	}
}

func TestPutReplacesAndRemoveTakesAway(t *testing.T) {
	s := &Store{Dir: t.TempDir()}
	s.Put("p1", "recent", raw(`["1"]`))
	s.Put("p1", "recent", raw(`["2","1"]`))
	s.Put("p1", "other", raw(`1`))
	if err := s.Remove("p1", "other"); err != nil {
		t.Fatal(err)
	}
	if err := s.Remove("p1", "never-there"); err != nil {
		t.Fatal(err)
	}
	all, _ := s.All("p1")
	if len(all) != 1 || string(all["recent"]) != `["2","1"]` {
		t.Fatalf("got %s", all)
	}
}

func TestRemovingTheLastValueLeavesNoFile(t *testing.T) {
	dir := t.TempDir()
	s := &Store{Dir: dir}
	s.Put("p1", "a", raw(`1`))
	s.Remove("p1", "a")
	if _, err := os.Stat(filepath.Join(dir, "p1.json")); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("the file is still there: %v", err)
	}
}

func TestForgetGoesWithTheProfileAndLeavesTheOthers(t *testing.T) {
	s := &Store{Dir: t.TempDir()}
	s.Put("p1", "a", raw(`1`))
	s.Put("p2", "a", raw(`2`))
	if err := s.Forget("p1"); err != nil {
		t.Fatal(err)
	}
	if err := s.Forget("p1"); err != nil {
		t.Fatal("forgetting twice:", err)
	}
	one, _ := s.All("p1")
	two, _ := s.All("p2")
	if len(one) != 0 || string(two["a"]) != `2` {
		t.Fatalf("got %s and %s", one, two)
	}
}

func TestKeysAndValuesAndProfilesAreChecked(t *testing.T) {
	s := &Store{Dir: t.TempDir()}
	for _, key := range []string{"", "Resume", "a/b", "../x", ".hidden", strings.Repeat("k", 65), "a b"} {
		if err := s.Put("p1", key, raw(`1`)); !errors.Is(err, ErrKey) {
			t.Errorf("key %q: %v", key, err)
		}
		if err := s.Remove("p1", key); !errors.Is(err, ErrKey) {
			t.Errorf("removing key %q: %v", key, err)
		}
	}
	for _, value := range []string{"", "{", "nope", `"` + strings.Repeat("x", MaxValue) + `"`} {
		if err := s.Put("p1", "k", raw(value)); !errors.Is(err, ErrValue) {
			t.Errorf("value of %d bytes: %v", len(value), err)
		}
	}
	for _, profile := range []string{"", "../etc", "a/b", "a.b", strings.Repeat("p", 65)} {
		if err := s.Put(profile, "k", raw(`1`)); err == nil {
			t.Errorf("profile %q was taken", profile)
		}
		if _, err := s.All(profile); err == nil {
			t.Errorf("profile %q was read", profile)
		}
		if err := s.Forget(profile); err == nil {
			t.Errorf("profile %q was forgotten", profile)
		}
	}
	if all, _ := s.All("p1"); len(all) != 0 {
		t.Fatalf("something was kept: %s", all)
	}
}

func TestAProfileHoldsOnlySoManyValues(t *testing.T) {
	s := &Store{Dir: t.TempDir()}
	for i := 0; i < MaxKeys; i++ {
		if err := s.Put("p1", fmt.Sprintf("k%d", i), raw(`1`)); err != nil {
			t.Fatal(err)
		}
	}
	if err := s.Put("p1", "one-more", raw(`1`)); !errors.Is(err, ErrFull) {
		t.Fatalf("got %v", err)
	}
	// One already there can still be replaced.
	if err := s.Put("p1", "k0", raw(`2`)); err != nil {
		t.Fatal(err)
	}
}

func TestAFileThatIsNotOursCountsAsNothingAndIsReplaced(t *testing.T) {
	dir := t.TempDir()
	os.WriteFile(filepath.Join(dir, "p1.json"), []byte("not json"), 0o600)
	s := &Store{Dir: dir}
	if all, err := s.All("p1"); err != nil || len(all) != 0 {
		t.Fatalf("got %s, %v", all, err)
	}
	if err := s.Put("p1", "a", raw(`1`)); err != nil {
		t.Fatal(err)
	}
	if all, _ := s.All("p1"); string(all["a"]) != `1` {
		t.Fatalf("got %s", all)
	}
}

func TestManyWritersAtOnceLoseNothing(t *testing.T) {
	s := &Store{Dir: t.TempDir()}
	var wg sync.WaitGroup
	for i := 0; i < 20; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			if err := s.Put("p1", fmt.Sprintf("k%d", i), raw(fmt.Sprint(i))); err != nil {
				t.Error(err)
			}
		}(i)
	}
	wg.Wait()
	all, _ := s.All("p1")
	if len(all) != 20 {
		t.Fatalf("%d of 20 kept", len(all))
	}
	entries, _ := os.ReadDir(s.Dir)
	if len(entries) != 1 {
		t.Fatalf("%d files left behind", len(entries))
	}
}
