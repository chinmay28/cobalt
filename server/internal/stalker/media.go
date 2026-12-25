package stalker

import (
	"fmt"
	"strings"
)

// Everything a portal offers besides live TV. The Stalker API serves each
// section the same way: categories, then a paged list (get_ordered_list), then
// create_link for something to play. Series nest: a series holds seasons, a
// season episodes, and on some portals an episode holds files. Older portals
// list a series' episodes as numbers instead, played by asking create_link for
// that number.

// Section is a part of the portal, named by the type its API calls use.
type Section string

const (
	VOD       Section = "vod"
	Series    Section = "series"
	Radio     Section = "radio"
	Karaoke   Section = "karaoke"
	AudioClub Section = "audioclub"
)

// Sections is every section, in the order they are offered.
var Sections = []Section{VOD, Series, Radio, Karaoke, AudioClub}

// ParseSection reads a section's name. It reports false for any other word.
func ParseSection(s string) (Section, bool) {
	for _, sec := range Sections {
		if string(sec) == s {
			return sec, true
		}
	}
	return "", false
}

// Title is the section as a person reads it.
func (s Section) Title() string {
	switch s {
	case VOD:
		return "Video club"
	case Series:
		return "Series"
	case Radio:
		return "Radio"
	case Karaoke:
		return "Karaoke"
	case AudioClub:
		return "Audio club"
	}
	return string(s)
}

// HasCategories says whether the section has categories to choose from.
func (s Section) HasCategories() bool { return s == VOD || s == Series || s == AudioClub }

// Live says whether what the section plays is a live stream, as radio is.
func (s Section) Live() bool { return s == Radio }

// Category is one category of a section.
type Category struct {
	ID    string `json:"id"`
	Title string `json:"title"`
}

// Query is one list a portal can be asked for: a section's category, or the
// seasons of a series, the episodes of a season, the files of an episode, the
// tracks of an album.
type Query struct {
	Section    Section `json:"section"`
	CategoryID string  `json:"category,omitempty"` // "*" when empty
	Search     string  `json:"search,omitempty"`
	MovieID    string  `json:"movie,omitempty"`
	SeasonID   string  `json:"season,omitempty"`
	EpisodeID  string  `json:"episode,omitempty"`
	// EpisodeNumber is the portal's own number for the episode EpisodeID is,
	// where it listed one: what create_link is asked for along with one of
	// the episode's files. 0 for none.
	EpisodeNumber int    `json:"episodeNumber,omitempty"`
	AlbumID       string `json:"album,omitempty"`
}

// ItemKind is what choosing an item does.
type ItemKind string

const (
	// KindPlayable plays as it is: a film, a station, a track, an episode file.
	KindPlayable ItemKind = "playable"
	// KindSeries opens into seasons, or into numbered Episodes.
	KindSeries ItemKind = "series"
	KindSeason ItemKind = "season"
	// KindEpisode plays if it has a cmd; otherwise opens into its files.
	KindEpisode ItemKind = "episode"
	// KindFolder opens into what it holds, as an album holds tracks.
	KindFolder ItemKind = "folder"
)

// Item is one entry of a media list.
type Item struct {
	Section Section `json:"section"`
	ID      string  `json:"id"`
	Name    string  `json:"name"`
	// Cmd is what create_link is asked about.
	Cmd  string   `json:"cmd,omitempty"`
	Kind ItemKind `json:"kind"`
	// Parent is the list this came from, for working out what it opens into.
	Parent      Query  `json:"parent"`
	Description string `json:"description,omitempty"`
	Year        string `json:"year,omitempty"`
	// Poster is an absolute poster or cover URL.
	Poster string `json:"poster,omitempty"`
	Rating string `json:"rating,omitempty"`
	// Duration is the running time as the portal gives it, e.g. "112 min".
	Duration string `json:"duration,omitempty"`
	Genres   string `json:"genres,omitempty"`
	People   string `json:"people,omitempty"`
	// Episodes are an older portal's numbered episodes of a series, each asked
	// for through this item's Cmd.
	Episodes []int `json:"episodes,omitempty"`
	// Episode is the number to ask create_link for: on such a series, and
	// for a file of an episode the portal numbered; 0 for none.
	Episode int `json:"episodeNumber,omitempty"`
	// Number is the portal's own number for an episode that opens into its
	// files: the files are asked for by it, as Episode says. 0 for none.
	Number int `json:"number,omitempty"`
}

// Playable reports whether choosing the item plays it rather than opening it.
func (it Item) Playable() bool {
	return (it.Kind == KindPlayable || it.Kind == KindEpisode) && strings.TrimSpace(it.Cmd) != ""
}

// Children is the list the item opens into. It reports false if the item plays
// or holds numbered episodes, and for one of EpisodeItems with nothing to play
// it through: its id is made up here, and is not the portal's to look up.
//
// The list is asked for by what holds it and never by Query.Search: a title
// found by searching holds what it holds, and a portal sent both may answer
// the search again, or look for the words among the seasons.
func (it Item) Children() (Query, bool) {
	if it.Playable() || len(it.Episodes) > 0 {
		return Query{}, false
	}
	if it.Kind == KindEpisode && it.Episode != 0 {
		return Query{}, false
	}
	q := it.Parent
	q.Search = ""
	switch it.Kind {
	case KindSeries:
		q.MovieID, q.SeasonID, q.EpisodeID, q.EpisodeNumber = it.ID, "", "", 0
	case KindSeason:
		q.SeasonID, q.EpisodeID, q.EpisodeNumber = it.ID, "", 0
	case KindEpisode:
		q.EpisodeID, q.EpisodeNumber = it.ID, it.Number
	case KindFolder:
		q.AlbumID = it.ID
	default:
		return Query{}, false
	}
	return q, true
}

// EpisodeItems are an older portal's numbered episodes, as items to play. Each
// is asked for with this item's Cmd and its own number, so they play only if
// this item has a cmd.
func (it Item) EpisodeItems() []Item {
	out := make([]Item, 0, len(it.Episodes))
	for _, n := range it.Episodes {
		e := it
		e.ID = fmt.Sprintf("%s:%d", it.ID, n)
		e.Name = fmt.Sprintf("Episode %d", n)
		e.Kind = KindEpisode
		e.Episodes = nil
		e.Episode = n
		out = append(out, e)
	}
	return out
}

// Page is one page of a media list. Total and PageSize are 0 when the portal
// did not say.
type Page struct {
	Items    []Item `json:"items"`
	Total    int    `json:"total"`
	PageSize int    `json:"pageSize"`
	// TotalKnown tells a total of nothing from a total not given.
	TotalKnown bool `json:"totalKnown"`
}
