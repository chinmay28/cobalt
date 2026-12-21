// Package parity keeps the two Cobalt TV apps in step.
//
// There is one list of what Cobalt TV does, docs/FEATURES.md, with a column
// for the Android app and one for the web app. This package reads it and
// says what is wrong with it, and says whether a change to either app has
// accounted for itself in it.
//
// The contract:
//
//   - A feature is a row of a table whose heading row is
//     "| Feature | Android | Web | Notes |". Each app's cell is yes, partly
//     or no.
//   - A feature both apps have in full needs no note. One that either app
//     lacks, or has in part, must say why in Notes: a gap is allowed, an
//     unexplained one is not.
//   - A change that touches either app's own code must change the list too,
//     or carry a "Parity:" line in one of its commit messages saying why it
//     changes no feature.
//
// It reads no files and runs no commands: callers hand it text.
package parity

import (
	"fmt"
	"strings"
)

// Status is how far an app has a feature.
type Status string

const (
	Yes    Status = "yes"
	Partly Status = "partly"
	No     Status = "no"
)

// Feature is one row of the list.
type Feature struct {
	// Section is the heading the row's table is under.
	Section string
	Name    string
	Android Status
	Web     Status
	Notes   string
	// Line is where the row is in the file, from 1.
	Line int
}

// Parse reads the list. It fails on a row it cannot read: a wrong number of
// cells, an empty name, or a status that is not yes, partly or no.
func Parse(markdown string) ([]Feature, error) {
	var out []Feature
	section, inTable := "", false
	for i, line := range strings.Split(markdown, "\n") {
		text := strings.TrimSpace(line)
		if title, ok := strings.CutPrefix(text, "#"); ok {
			section, inTable = strings.TrimSpace(strings.TrimLeft(title, "#")), false
			continue
		}
		if !strings.HasPrefix(text, "|") {
			inTable = false
			continue
		}
		cells := cellsOf(text)
		if isHeading(cells) {
			inTable = true
			continue
		}
		if !inTable || isRule(cells) {
			continue
		}
		if len(cells) != 4 {
			return nil, fmt.Errorf("line %d: a feature has four cells (feature, Android, web, notes), this has %d", i+1, len(cells))
		}
		f := Feature{Section: section, Name: cells[0], Notes: cells[3], Line: i + 1}
		if f.Name == "" {
			return nil, fmt.Errorf("line %d: a feature with no name", i+1)
		}
		var err error
		if f.Android, err = statusOf(cells[1]); err != nil {
			return nil, fmt.Errorf("line %d (%s), Android: %w", i+1, f.Name, err)
		}
		if f.Web, err = statusOf(cells[2]); err != nil {
			return nil, fmt.Errorf("line %d (%s), web: %w", i+1, f.Name, err)
		}
		out = append(out, f)
	}
	return out, nil
}

// cellsOf splits a table row. A bar inside a cell is written \| and stays.
func cellsOf(row string) []string {
	row = strings.TrimSuffix(strings.TrimPrefix(row, "|"), "|")
	const kept = "\x00"
	parts := strings.Split(strings.ReplaceAll(row, `\|`, kept), "|")
	for i, p := range parts {
		parts[i] = strings.TrimSpace(strings.ReplaceAll(p, kept, "|"))
	}
	return parts
}

func isHeading(cells []string) bool {
	want := []string{"feature", "android", "web", "notes"}
	if len(cells) != len(want) {
		return false
	}
	for i, w := range want {
		if strings.ToLower(cells[i]) != w {
			return false
		}
	}
	return true
}

// isRule says the row is the line of dashes under a heading.
func isRule(cells []string) bool {
	for _, c := range cells {
		if strings.Trim(c, "-: ") != "" {
			return false
		}
	}
	return true
}

func statusOf(cell string) (Status, error) {
	switch s := Status(strings.ToLower(cell)); s {
	case Yes, Partly, No:
		return s, nil
	}
	return "", fmt.Errorf("%q is not yes, partly or no", cell)
}

// Gaps is what is wrong with the list, one line each, in the list's order:
// features one app lacks or has in part with no reason given, features
// neither app has, and names that are there twice. Empty when all is well.
func Gaps(features []Feature) []string {
	var out []string
	seen := map[string]int{}
	for _, f := range features {
		key := strings.ToLower(f.Section + "\x00" + f.Name)
		if first, twice := seen[key]; twice {
			out = append(out, fmt.Sprintf("line %d: %q is already on line %d", f.Line, f.Name, first))
		}
		seen[key] = f.Line
		switch {
		case f.Android == No && f.Web == No:
			out = append(out, fmt.Sprintf("line %d: %q is in neither app: build it or take it off the list", f.Line, f.Name))
		case (f.Android != Yes || f.Web != Yes) && f.Notes == "":
			out = append(out, fmt.Sprintf("line %d: %q is %s on Android and %s on the web, and the notes do not say why", f.Line, f.Name, f.Android, f.Web))
		}
	}
	return out
}

// List is the path of the list, from the top of the repository.
const List = "docs/FEATURES.md"

// appCode is where each app's own code lives, from the top of the repository.
var appCode = map[string]string{
	"the Android app": "app/src/main/",
	"the web app":     "server/internal/webui/app/",
}

// Unaccounted says why a change has not accounted for itself in the list:
// it touches an app's code (files are the paths it changes, from the top of
// the repository), does not change the list, and none of its commit messages
// has a line that starts "Parity:" with something after it. Empty when it
// has, or when it touches neither app.
func Unaccounted(files, messages []string) string {
	touched := map[string]bool{}
	for _, f := range files {
		if f == List {
			return ""
		}
		for app, prefix := range appCode {
			if strings.HasPrefix(f, prefix) {
				touched[app] = true
			}
		}
	}
	if len(touched) == 0 {
		return ""
	}
	for _, m := range messages {
		for _, line := range strings.Split(m, "\n") {
			if rest, ok := strings.CutPrefix(strings.TrimSpace(line), "Parity:"); ok && strings.TrimSpace(rest) != "" {
				return ""
			}
		}
	}
	var apps []string
	for _, app := range []string{"the Android app", "the web app"} {
		if touched[app] {
			apps = append(apps, app)
		}
	}
	return fmt.Sprintf("this changes %s without changing %s. If it adds or changes a feature, give it a row there (and build it in the other app, or say in the row why not). If it does not, say so in a commit message with a line like \"Parity: none, a fix to the guide's layout\".",
		strings.Join(apps, " and "), List)
}
