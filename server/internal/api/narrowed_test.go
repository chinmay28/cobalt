package api

import (
	"context"
	"errors"
	"fmt"
	"testing"

	"github.com/chinmay28/cobalt/server/internal/stalker"
)

// shelf is a portal's categories: how many titles each has.
type shelf struct {
	sizes map[string]int
	// silent says the portal gives no totals.
	silent bool
	asked  []string
}

func (s *shelf) fetch(category string, page int) (stalker.Page, error) {
	s.asked = append(s.asked, fmt.Sprintf("%s/%d", category, page))
	n, ok := s.sizes[category]
	if !ok {
		return stalker.Page{}, errors.New("no such category")
	}
	out := stalker.Page{PageSize: 3, Total: n, TotalKnown: !s.silent}
	if s.silent {
		out.Total = 0
	}
	for i := (page - 1) * 3; i < n && i < page*3; i++ {
		out.Items = append(out.Items, stalker.Item{ID: fmt.Sprintf("%s%d", category, i+1)})
	}
	return out, nil
}

// all pages through the categories as a list on a screen does, and returns
// the ids it was given.
func all(t *testing.T, n *narrowed, s *shelf, categories []string) []string {
	t.Helper()
	var ids []string
	for page := 1; page < 50; page++ {
		got, err := n.page("vod", categories, s.fetch, page)
		if err != nil {
			t.Fatal(err)
		}
		if !got.TotalKnown {
			t.Fatal("a page with no total")
		}
		for _, it := range got.Items {
			ids = append(ids, it.ID)
		}
		// As the page and the Android app decide that a list is done.
		if len(got.Items) == 0 || len(ids) >= got.Total {
			if got.Total != len(ids) {
				t.Errorf("the list ended at %d with a total of %d", len(ids), got.Total)
			}
			return ids
		}
	}
	t.Fatal("the list never ended")
	return nil
}

func TestCategoriesListedAsOne(t *testing.T) {
	want := "[a1 a2 a3 a4 c1 c2 c3 c4 c5 c6 d1]"
	for _, silent := range []bool{false, true} {
		s := &shelf{sizes: map[string]int{"a": 4, "b": 0, "c": 6, "d": 1, "e": 0, "x": 9}, silent: silent}
		n := &narrowed{}
		if got := fmt.Sprint(all(t, n, s, []string{"a", "b", "c", "d", "e"})); got != want {
			t.Errorf("silent %v: listed %s, want %s", silent, got, want)
		}
		for _, asked := range s.asked {
			if asked[0] == 'x' {
				t.Fatal("a category that was not named was asked for")
			}
		}
		// Asked again, the lengths are known: a page deep in is one request,
		// and the total is exact from the first page.
		s.asked = nil
		got, _ := n.page("vod", []string{"a", "b", "c", "d", "e"}, s.fetch, 4)
		if fmt.Sprint(s.asked) != "[c/2]" || len(got.Items) != 3 || got.Items[0].ID != "c4" || got.Total != 11 {
			t.Errorf("silent %v: the fourth page asked %v and gave %+v of %d", silent, s.asked, got.Items, got.Total)
		}
	}
}

func TestNoCategoriesListNothing(t *testing.T) {
	got, err := (&narrowed{}).page("vod", nil, (&shelf{}).fetch, 1)
	if err != nil || len(got.Items) != 0 || got.Total != 0 || !got.TotalKnown || got.Items == nil {
		t.Errorf("%+v %v", got, err)
	}
}

func TestASearchOfTheCategories(t *testing.T) {
	s := &shelf{sizes: map[string]int{"a": 4, "c": 2}}
	got, err := found(context.Background(), []string{"a", "gone", "c"}, s.fetch, 1)
	if err != nil || len(got.Items) != 5 || got.Total != 5 || got.Items[3].ID != "c1" {
		t.Errorf("found %+v, %v", got.Items, err)
	}
	if more, _ := found(context.Background(), []string{"a"}, s.fetch, 2); len(more.Items) != 0 {
		t.Error("a search has a second page")
	}
	if _, err := found(context.Background(), []string{"gone"}, s.fetch, 1); err == nil {
		t.Error("a search that every category failed is no failure")
	}
}
