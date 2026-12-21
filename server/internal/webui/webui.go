// Package webui is the page: Cobalt TV as a browser runs it.
//
// It is plain JavaScript, embedded as it stands, with nothing to build: the
// files in app/ are the files a browser gets. So `go build` is the whole
// build, on a Raspberry Pi as much as anywhere, and the page updates with the
// server it is part of.
package webui

import (
	"embed"
	"io/fs"
)

//go:embed all:app
var files embed.FS

// Files is the page's files, index.html at the root.
func Files() fs.FS {
	sub, err := fs.Sub(files, "app")
	if err != nil {
		panic(err)
	}
	return sub
}
