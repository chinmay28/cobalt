package api

import (
	"crypto/sha256"
	"encoding/hex"
	"io/fs"
	"net/http"
	"path"
	"strings"
)

// pageCSP is what the page may do: load from this server, and nothing from
// anywhere else. Pictures and streams reach it through this server too, so
// there is nothing else it needs. blob: is how a player hands a stream it has
// repackaged to the video element, and how it starts its worker.
const pageCSP = "default-src 'self'; img-src 'self' data: blob:; media-src 'self' blob:; " +
	"style-src 'self'; script-src 'self'; connect-src 'self'; worker-src 'self' blob:; " +
	"frame-ancestors 'none'; base-uri 'none'; form-action 'none'"

// newPage serves the page: the files of ui as they stand.
//
// An embedded file has no modification time, and a browser left to guess how
// long to keep one guesses long: a phone would go on running last month's
// page against this month's server. So every file carries an ETag made from
// its bytes and is always checked ("no-cache"): unchanged, it costs a 304.
func newPage(ui fs.FS) http.Handler {
	etags := map[string]string{}
	fs.WalkDir(ui, ".", func(name string, d fs.DirEntry, err error) error {
		if err != nil || d.IsDir() {
			return err
		}
		data, err := fs.ReadFile(ui, name)
		if err != nil {
			return err
		}
		sum := sha256.Sum256(data)
		etags["/"+name] = `"` + hex.EncodeToString(sum[:8]) + `"`
		return nil
	})
	etags["/"] = etags["/index.html"]
	files := http.FileServer(http.FS(ui))
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			w.Header().Set("Allow", "GET, HEAD")
			fail(w, http.StatusMethodNotAllowed, "METHOD_NOT_ALLOWED", "the page is only read")
			return
		}
		// The page is one page: an address without a file's extension is it.
		if r.URL.Path != "/" && !strings.Contains(path.Base(r.URL.Path), ".") {
			r.URL.Path = "/"
		}
		h := w.Header()
		if tag, ok := etags[r.URL.Path]; ok {
			h.Set("ETag", tag)
		}
		h.Set("Cache-Control", "no-cache")
		h.Set("Content-Security-Policy", pageCSP)
		h.Set("X-Content-Type-Options", "nosniff")
		h.Set("Referrer-Policy", "no-referrer")
		files.ServeHTTP(w, r)
	})
}
