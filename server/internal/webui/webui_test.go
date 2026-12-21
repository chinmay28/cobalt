package webui

import (
	"encoding/json"
	"io/fs"
	"path"
	"regexp"
	"strings"
	"testing"
)

func read(t *testing.T, name string) string {
	t.Helper()
	b, err := fs.ReadFile(Files(), name)
	if err != nil {
		t.Fatalf("%s is not in the binary: %v", name, err)
	}
	return string(b)
}

// The page is files, served as they stand: nothing checks, as a bundler
// would, that one names another that is there. This does.
func TestEveryFileThePageNamesIsInTheBinary(t *testing.T) {
	index := read(t, "index.html")
	for _, m := range regexp.MustCompile(`(?:href|src)="/([^"]+)"`).FindAllStringSubmatch(index, -1) {
		read(t, m[1])
	}

	var manifest struct {
		Icons []struct {
			Src string `json:"src"`
		} `json:"icons"`
	}
	if err := json.Unmarshal([]byte(read(t, "manifest.json")), &manifest); err != nil {
		t.Fatalf("manifest.json: %v", err)
	}
	if len(manifest.Icons) < 3 {
		t.Errorf("the manifest names %d icons; a phone wants 192, 512 and a maskable one", len(manifest.Icons))
	}
	for _, icon := range manifest.Icons {
		read(t, icon.Src)
	}

	imports := regexp.MustCompile(`(?m)^\s*(?:import|export)\s[^'"]*?from\s+'([^']+)'`)
	asked := regexp.MustCompile(`'(/(?:vendor|icons)/[^']+)'`)
	modules := 0
	err := fs.WalkDir(Files(), "js", func(name string, d fs.DirEntry, err error) error {
		if err != nil || d.IsDir() {
			return err
		}
		modules++
		source := read(t, name)
		for _, m := range imports.FindAllStringSubmatch(source, -1) {
			if !strings.HasPrefix(m[1], ".") {
				t.Errorf("%s imports %q: a browser can only import a path", name, m[1])
				continue
			}
			read(t, path.Join(path.Dir(name), m[1]))
		}
		for _, m := range asked.FindAllStringSubmatch(source, -1) {
			read(t, strings.TrimPrefix(m[1], "/"))
		}
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	if modules < 10 {
		t.Errorf("only %d modules under js/: the app is not all here", modules)
	}
}

// The page's policy is default-src 'self' with no inline script or style, so
// neither may appear in the one HTML file.
func TestThePageHasNothingInline(t *testing.T) {
	index := read(t, "index.html")
	if regexp.MustCompile(`(?i)<script(?:\s[^>]*)?>\s*[^<\s]`).MatchString(index) {
		t.Error("index.html has an inline script, which the page's own policy refuses to run")
	}
	if regexp.MustCompile(`(?i)<style|\sstyle="|\son[a-z]+="`).MatchString(index) {
		t.Error("index.html has an inline style or handler, which the page's own policy refuses")
	}
}

// Nothing the page runs is fetched from anywhere else.
func TestNothingIsFetchedFromElsewhere(t *testing.T) {
	elsewhere := regexp.MustCompile(`(?:src|href)="(?:https?:)?//`)
	if elsewhere.MatchString(read(t, "index.html")) {
		t.Error("index.html loads something from another site")
	}
	for _, name := range []string{"vendor/hls.min.js", "vendor/mpegts.js"} {
		if strings.Contains(read(t, name), "sourceMappingURL") {
			t.Errorf("%s points at a source map that is not shipped", name)
		}
	}
}
