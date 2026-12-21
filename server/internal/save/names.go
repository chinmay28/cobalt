// Package save works out what saving something to the share comes to, before
// anything is sent: what each file is called and where it goes (the rules of
// the Android app's Names), and which files a film, a season, a series or a
// whole list holds and how large they are (its DownloadPlanner). What it works
// out is handed to package transfers as jobs; nothing is saved here.
package save

import (
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode"

	"github.com/chinmay28/cobalt/server/internal/stalker"
	"github.com/chinmay28/cobalt/server/internal/transfers"
)

// What things are called on the share. A title is a portal's to choose, and a
// file's name is not: no slashes, nothing a Windows mount refuses, no name
// made only of dots.

// maxName is the most characters of a title a name keeps.
const maxName = 120

var (
	forbidden = regexp.MustCompile(`[\\/:*?"<>|\x00-\x1f\x7f]`)
	spaces    = regexp.MustCompile(`[ \t\n\x0b\f\r]+`)
)

// Safe is text as one path segment: what a name may not hold is taken for a
// space, runs of spaces for one, and spaces and dots are trimmed from its
// ends. It is never empty and never only dots ("Untitled"), and never longer
// than 120 characters.
func Safe(text string) string {
	cleaned := forbidden.ReplaceAllString(strings.ToValidUTF8(text, " "), " ")
	cleaned = spaces.ReplaceAllString(cleaned, " ")
	cleaned = strings.TrimSpace(strings.Trim(strings.TrimSpace(cleaned), "."))
	cleaned = strings.TrimSpace(take(cleaned, maxName))
	// The app trims dots once, which leaves ". .. ." as "..": the folder
	// above. Here a name of nothing but dots is no name.
	if strings.Trim(cleaned, ".") == "" {
		return "Untitled"
	}
	return cleaned
}

// take is the first n characters of s, counted as the Android app counts
// them (in UTF-16 units), so that both give a title the same name; a
// character that takes two is never cut in half.
func take(s string, n int) string {
	units := 0
	for i, r := range s {
		width := 1
		if r > 0xFFFF {
			width = 2
		}
		if units+width > n {
			return s[:i]
		}
		units += width
	}
	return s
}

// FileName is what an item's file is called, without its extension: a film
// as "Title (2019)", anything else by its title. An episode's year is its
// series', and is left out.
func FileName(item stalker.Item) string {
	year := strings.TrimSpace(item.Year)
	if item.Kind == stalker.KindPlayable && isYear(year) {
		return Safe(item.Name + " (" + year + ")")
	}
	return Safe(item.Name)
}

func isYear(s string) bool {
	digits := 0
	for _, r := range s {
		if !unicode.IsDigit(r) {
			return false
		}
		digits++
	}
	return digits == 4
}

// DefaultExtension is what a file is taken to be when its link does not say.
func DefaultExtension(section stalker.Section) string {
	if section == stalker.AudioClub {
		return "mp3"
	}
	return "mp4"
}

// Distinct is names with a number put after any that repeats, whatever its
// case: "Pilot", "Pilot (2)", "Finale", "pilot (3)".
func Distinct(names []string) []string {
	seen := map[string]int{}
	out := make([]string, len(names))
	for i, name := range names {
		key := strings.ToLower(name)
		seen[key]++
		if n := seen[key]; n > 1 {
			name += " (" + strconv.Itoa(n) + ")"
		}
		out[i] = name
	}
	return out
}

// RecordingName is what a recording of channel begun at start is called, by
// the clock of the zone start is in: "World Report 2026-12-20 21.30.ts".
func RecordingName(channel stalker.Channel, start time.Time) string {
	return Safe(channel.Name+" "+start.Format("2006-01-02 15.04")) + ".ts"
}

// MediaOrigin is what a job keeps of item: what the portal is asked for
// again, each time the job needs a fresh link.
func MediaOrigin(item stalker.Item) *transfers.Media {
	media := &transfers.Media{
		Section: string(item.Section), ID: item.ID, Name: item.Name, Cmd: item.Cmd,
		Kind: string(item.Kind), Episode: item.Episode,
	}
	if p := item.Parent; p.MovieID != "" || p.SeasonID != "" || p.EpisodeID != "" || p.AlbumID != "" {
		media.Within = &transfers.Within{Movie: p.MovieID, Season: p.SeasonID, Episode: p.EpisodeID, Album: p.AlbumID}
	}
	return media
}

// MediaItem is the item a job kept media of, as far as asking the portal for
// its link goes.
func MediaItem(media transfers.Media) stalker.Item {
	section := stalker.Section(media.Section)
	parent := stalker.Query{Section: section}
	if w := media.Within; w != nil {
		parent.MovieID, parent.SeasonID, parent.EpisodeID, parent.AlbumID = w.Movie, w.Season, w.Episode, w.Album
	}
	return stalker.Item{
		Section: section, ID: media.ID, Name: media.Name, Cmd: media.Cmd,
		Kind: stalker.ItemKind(media.Kind), Parent: parent, Episode: media.Episode,
	}
}

// LiveOrigin is what a job keeps of a channel to record.
func LiveOrigin(channel stalker.Channel) *transfers.Channel {
	return &transfers.Channel{ID: channel.ID, Number: channel.Number, Name: channel.Name, Cmd: channel.Cmd}
}

// LiveChannel is the channel a job kept origin of, as far as asking the
// portal for its link goes.
func LiveChannel(origin transfers.Channel) stalker.Channel {
	return stalker.Channel{ID: origin.ID, Number: origin.Number, Name: origin.Name, Cmd: origin.Cmd}
}

// RecordingsFolder is the folder recordings go in, under the share's own.
const RecordingsFolder = "Recordings"

// RecordingJob is the job that records channel of the profile from now for
// minutes, into Recordings on the share. The file is named by the clock of
// the zone now is in.
func RecordingJob(channel stalker.Channel, profile string, minutes int, now time.Time, id string) transfers.Job {
	return transfers.Job{
		ID:        id,
		Profile:   profile,
		Kind:      transfers.Live,
		Title:     channel.Name,
		Folder:    "Live TV",
		Path:      RecordingsFolder + "/" + RecordingName(channel, now),
		Total:     transfers.Unknown,
		CreatedAt: now,
		EndsAt:    now.Add(time.Duration(minutes) * time.Minute),
		Origin:    transfers.Origin{Live: LiveOrigin(channel)},
	}
}
