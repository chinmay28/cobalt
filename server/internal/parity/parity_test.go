package parity

import (
	"os"
	"strings"
	"testing"
)

const sample = `# What Cobalt TV does

Some words that are not a table.

| Not | A | Feature | Table |
|---|---|---|---|
| a | b | c | d |

## Live TV

| Feature | Android | Web | Notes |
|---|---|:-:|---|
| Channel list | yes | yes | |
| Cast to a Chromecast | Yes | no | The page offers AirPlay instead |
| Cuts \| bars | partly | yes | Only on a phone |

## Library

| Feature | Android | Web | Notes |
|---|---|---|---|
| Posters | yes | yes | Remembered |
`

func TestTheListIsRead(t *testing.T) {
	got, err := Parse(sample)
	if err != nil {
		t.Fatal(err)
	}
	want := []Feature{
		{Section: "Live TV", Name: "Channel list", Android: Yes, Web: Yes, Line: 13},
		{Section: "Live TV", Name: "Cast to a Chromecast", Android: Yes, Web: No, Notes: "The page offers AirPlay instead", Line: 14},
		{Section: "Live TV", Name: "Cuts | bars", Android: Partly, Web: Yes, Notes: "Only on a phone", Line: 15},
		{Section: "Library", Name: "Posters", Android: Yes, Web: Yes, Notes: "Remembered", Line: 21},
	}
	if len(got) != len(want) {
		t.Fatalf("read %d features, want %d: %+v", len(got), len(want), got)
	}
	for i := range want {
		if got[i] != want[i] {
			t.Errorf("feature %d = %+v, want %+v", i, got[i], want[i])
		}
	}
	if gaps := Gaps(got); len(gaps) != 0 {
		t.Errorf("a list with every gap explained has gaps: %v", gaps)
	}
}

func TestARowThatCannotBeReadIsAnError(t *testing.T) {
	head := "| Feature | Android | Web | Notes |\n|---|---|---|---|\n"
	for name, row := range map[string]string{
		"a status that is none of the three": "| Guide | yes | soon | |",
		"too few cells":                      "| Guide | yes | yes |",
		"too many cells":                     "| Guide | yes | yes | a | b |",
		"no name":                            "| | yes | yes | |",
	} {
		if _, err := Parse(head + row + "\n"); err == nil {
			t.Errorf("%s: read without complaint", name)
		} else if !strings.Contains(err.Error(), "line 3") {
			t.Errorf("%s: the error does not say where: %v", name, err)
		}
	}
}

func TestAGapMustSayWhy(t *testing.T) {
	head := "| Feature | Android | Web | Notes |\n|---|---|---|---|\n"
	for row, wanted := range map[string]string{
		"| Guide | yes | no | |":                            "do not say why",
		"| Guide | partly | yes | |":                        "do not say why",
		"| Guide | no | no | We mean to |":                  "neither app",
		"| Guide | yes | yes | |\n| guide | yes | yes | |":  "already on line 3",
		"| Guide | yes | no | Browsers cannot |":            "",
		"| Guide | yes | yes | |\n| Search | yes | yes | |": "",
	} {
		features, err := Parse(head + row + "\n")
		if err != nil {
			t.Fatalf("%s: %v", row, err)
		}
		gaps := Gaps(features)
		switch {
		case wanted == "" && len(gaps) != 0:
			t.Errorf("%s: gaps %v, want none", row, gaps)
		case wanted != "" && (len(gaps) != 1 || !strings.Contains(gaps[0], wanted)):
			t.Errorf("%s: gaps %v, want one that says %q", row, gaps, wanted)
		}
	}
}

func TestAChangeToAnAppAccountsForItself(t *testing.T) {
	android := "app/src/main/java/tv/cobalt/ui/Guide.kt"
	web := "server/internal/webui/app/js/screens/guide.js"
	for name, c := range map[string]struct {
		files, messages []string
		wanted          string
	}{
		"neither app touched":              {files: []string{"server/internal/relay/relay.go", "README.md", "app/src/test/GuideTest.kt"}},
		"an app and the list":              {files: []string{android, List}},
		"an app, and a line saying why":    {files: []string{web}, messages: []string{"Fix the guide's layout\n\nParity: none, a fix"}},
		"the line may be in any commit":    {files: []string{web}, messages: []string{"One", "Two\n\n  Parity: none, tidying\n"}},
		"an app and nothing said":          {files: []string{android}, messages: []string{"Add a thing"}, wanted: "the Android app without"},
		"both apps and nothing said":       {files: []string{web, android}, wanted: "the Android app and the web app"},
		"a line that says nothing":         {files: []string{web}, messages: []string{"Parity:   "}, wanted: "the web app"},
		"the word in the middle of a line": {files: []string{web}, messages: []string{"This keeps Parity: honest"}, wanted: "the web app"},
	} {
		got := Unaccounted(c.files, c.messages)
		switch {
		case c.wanted == "" && got != "":
			t.Errorf("%s: %q, want nothing", name, got)
		case c.wanted != "" && !strings.Contains(got, c.wanted):
			t.Errorf("%s: %q, want it to say %q", name, got, c.wanted)
		}
	}
}

// The list itself, as it stands in the repository.
func TestTheRealListHasNoUnexplainedGaps(t *testing.T) {
	text, err := os.ReadFile("../../../" + List)
	if err != nil {
		t.Fatal(err)
	}
	features, err := Parse(string(text))
	if err != nil {
		t.Fatal(err)
	}
	if len(features) < 30 {
		t.Fatalf("only %d features were read from %s: has its table changed shape?", len(features), List)
	}
	for _, gap := range Gaps(features) {
		t.Errorf("%s, %s", List, gap)
	}
}
