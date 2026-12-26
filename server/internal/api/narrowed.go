package api

import (
	"context"
	"sync"
	"time"

	"github.com/chinmay28/cobalt/server/internal/stalker"
)

// A section narrowed to some of its categories, listed as one: the portal is
// never asked for the whole section, which would hold what the policy leaves
// out, but for each category in turn.

// fetcher asks the portal for one page of one category.
type fetcher func(category string, page int) (stalker.Page, error)

// length is how long one category's list is.
type length struct {
	pages, items, size int
	at                 time.Time
}

// lengthsFor is how long a category's length is taken to hold.
const lengthsFor = 15 * time.Minute

// walked is the most pages of a category that are counted when the portal
// will not say how many there are.
const walked = 100

// narrowed remembers how long the categories' lists are, so that the
// thirtieth page of a section is not found by asking for the twenty-nine
// before it.
type narrowed struct {
	mu   sync.Mutex
	held map[string]length
}

// measure is how long category's list is, and its first page if that had to
// be fetched to find out.
func (n *narrowed) measure(key, category string, fetch fetcher) (length, *stalker.Page, error) {
	n.mu.Lock()
	got, ok := n.held[key+"\x00"+category]
	n.mu.Unlock()
	if ok && time.Since(got.at) < lengthsFor {
		return got, nil, nil
	}
	first, err := fetch(category, 1)
	if err != nil {
		return length{}, nil, err
	}
	l := length{size: first.PageSize, at: time.Now()}
	switch {
	case len(first.Items) == 0:
	case first.TotalKnown && first.PageSize > 0:
		l.items, l.pages = first.Total, (first.Total+first.PageSize-1)/first.PageSize
	case first.TotalKnown || first.PageSize == 0:
		l.items, l.pages = len(first.Items), 1
	default:
		// The portal will not say: the pages are counted, once.
		l.items, l.pages = len(first.Items), 1
		for last := len(first.Items); last >= first.PageSize && l.pages < walked; {
			next, err := fetch(category, l.pages+1)
			if err != nil {
				return length{}, nil, err
			}
			if last = len(next.Items); last == 0 {
				break
			}
			l.pages++
			l.items += last
		}
	}
	n.mu.Lock()
	if n.held == nil {
		n.held = map[string]length{}
	}
	n.held[key+"\x00"+category] = l
	n.mu.Unlock()
	return l, &first, nil
}

// page is the page-th page of the categories' lists laid end to end, each
// page of it one page of one category. Its Total is how many items there are
// in all, as far as is known: one more than have been listed while there are
// categories not yet measured, so that whoever is paging asks on.
//
// key names the section, for what is remembered of it.
func (n *narrowed) page(key string, categories []string, fetch fetcher, page int) (stalker.Page, error) {
	before := 0
	for i, category := range categories {
		l, first, err := n.measure(key, category, fetch)
		if err != nil {
			return stalker.Page{}, err
		}
		if page > l.pages {
			page -= l.pages
			before += l.items
			continue
		}
		var got stalker.Page
		if page == 1 && first != nil {
			got = *first
		} else if got, err = fetch(category, page); err != nil {
			return stalker.Page{}, err
		}
		total := before + l.items
		for _, later := range categories[i+1:] {
			n.mu.Lock()
			known, ok := n.held[key+"\x00"+later]
			n.mu.Unlock()
			if !ok {
				// Not known to be the end: at least what this page reaches, and one.
				total = max(total, before+(page-1)*l.size+len(got.Items)) + 1
				break
			}
			total += known.items
		}
		return stalker.Page{Items: got.Items, Total: total, PageSize: got.PageSize, TotalKnown: true}, nil
	}
	return stalker.Page{Items: []stalker.Item{}, Total: before, TotalKnown: true}, nil
}

// searchedAtOnce is the most categories one search is put to.
const searchedAtOnce = 40

// found is what a search finds in the categories, as one page: the first
// page of each one's answer, a title once. It fails only when every category
// did.
func found(ctx context.Context, categories []string, fetch fetcher, page int) (stalker.Page, error) {
	out := stalker.Page{Items: []stalker.Item{}, TotalKnown: true}
	if page > 1 {
		return out, nil
	}
	seen := map[string]bool{}
	var failure error
	worked := false
	for i, category := range categories {
		if i == searchedAtOnce {
			break
		}
		got, err := fetch(category, 1)
		if err != nil {
			if ctx.Err() != nil {
				return out, err
			}
			failure = err
			continue
		}
		worked = true
		for _, it := range got.Items {
			if !seen[it.ID] {
				seen[it.ID] = true
				out.Items = append(out.Items, it)
			}
		}
	}
	if !worked && failure != nil {
		return out, failure
	}
	out.Total, out.PageSize = len(out.Items), len(out.Items)
	return out, nil
}
