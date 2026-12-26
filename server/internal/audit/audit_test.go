package audit

import (
	"fmt"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestPagesNewestFirstAndByClient(t *testing.T) {
	at := time.Date(2026, 11, 29, 12, 0, 0, 0, time.UTC)
	l := &Log{Dir: t.TempDir(), Now: func() time.Time { return at }}
	// Over the end of a month, so that a page is made of two files.
	for i := 1; i <= 25; i++ {
		who := "a"
		if i%5 == 0 {
			who = "b"
		}
		n, err := l.Add(who, []Entry{{Kind: "film", Title: fmt.Sprintf("Film %d", i)}, {Kind: "film"}, {Title: "no kind"}})
		if err != nil || n != 1 {
			t.Fatalf("Add = %d, %v", n, err)
		}
		at = at.Add(4 * time.Hour)
	}
	if files, _ := os.ReadDir(l.Dir); len(files) != 2 {
		t.Fatalf("%d files, want one for each month", len(files))
	}
	first, next := l.Page("", 0, 10)
	if len(first) != 10 || first[0].Title != "Film 25" || first[9].Title != "Film 16" || next != first[9].Seq {
		t.Fatalf("first page: %d entries, %q to %q, next %d", len(first), first[0].Title, first[len(first)-1].Title, next)
	}
	second, next := l.Page("", next, 10)
	third, last := l.Page("", next, 10)
	if len(second) != 10 || second[0].Title != "Film 15" || len(third) != 5 || third[4].Title != "Film 1" || last != 0 {
		t.Errorf("then %d from %q, and %d, next %d", len(second), second[0].Title, len(third), last)
	}
	// Exactly a page's worth says there is no more.
	if all, next := l.Page("", 0, 25); len(all) != 25 || next != 0 {
		t.Errorf("25 of 25: %d, next %d", len(all), next)
	}
	b, next := l.Page("b", 0, 3)
	if len(b) != 3 || b[0].Title != "Film 25" || b[2].Title != "Film 15" || next == 0 {
		t.Errorf("b's: %+v, next %d", b, next)
	}
	if rest, next := l.Page("b", next, 3); len(rest) != 2 || rest[1].Title != "Film 5" || next != 0 {
		t.Errorf("b's rest: %+v, next %d", rest, next)
	}

	// Another Log on the same files carries the numbering on.
	again := &Log{Dir: l.Dir, Now: l.Now}
	again.Add("a", []Entry{{Kind: "channel", Title: "News", At: at.Add(time.Hour)}})
	if got, _ := again.Page("", 0, 1); got[0].Seq != 26 || !got[0].At.Equal(at) {
		t.Errorf("after reopening: seq %d at %v; a time ahead of now is taken for now", got[0].Seq, got[0].At)
	}
}

func TestKeptForAYear(t *testing.T) {
	at := time.Date(2025, 11, 20, 0, 0, 0, 0, time.UTC)
	l := &Log{Dir: t.TempDir(), Now: func() time.Time { return at }}
	l.Add("a", []Entry{{Kind: "film", Title: "Old"}})
	at = time.Date(2025, 12, 28, 0, 0, 0, 0, time.UTC)
	l.Add("a", []Entry{{Kind: "film", Title: "Within the year"}})
	at = time.Date(2026, 12, 26, 0, 0, 0, 0, time.UTC)
	l.Add("a", []Entry{{Kind: "film", Title: "New"}})
	got, _ := l.Page("", 0, 10)
	if len(got) != 2 || got[0].Title != "New" || got[1].Title != "Within the year" {
		t.Errorf("after a year: %+v", got)
	}
	if _, err := os.Stat(filepath.Join(l.Dir, "2025-11.jsonl")); !os.IsNotExist(err) {
		t.Error("a month that ended more than a year ago is still there")
	}
	// The month it is in is kept, and what is too old in it is not given.
	at = time.Date(2026, 12, 29, 0, 0, 0, 0, time.UTC)
	if got, _ := l.Page("", 0, 10); len(got) != 1 {
		t.Errorf("a day past the year: %+v", got)
	}
}
