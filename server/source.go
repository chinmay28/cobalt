// Package server holds the source it was itself built from, so that a Cobalt
// can put another of the same version on a machine that cannot fetch one.
package server

import (
	"archive/tar"
	"compress/gzip"
	"embed"
	"io"
	"io/fs"
	"strings"
)

// deploy/quickstart.sh is a copy of ../scripts/quickstart.sh, which an embed
// cannot reach; source_test.go holds the two to being the same.
//
//go:embed cmd internal deploy Makefile go.mod go.sum source.go
var source embed.FS

// WriteSource writes the source, as a .tar.gz of a checkout: server/ and
// scripts/quickstart.sh. The tests, and what only they need, are left out.
// program, unless nil, is a build of it, which goes at the top as "cobalt".
func WriteSource(w io.Writer, program []byte) error {
	z := gzip.NewWriter(w)
	t := tar.NewWriter(z)
	err := fs.WalkDir(source, ".", func(name string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if d.IsDir() {
			if d.Name() == "testdata" || name == "internal/webui/test" || name == "cmd/fakevps" || name == "internal/vpsfake" {
				return fs.SkipDir
			}
			return nil
		}
		if strings.HasSuffix(name, "_test.go") {
			return nil
		}
		data, err := source.ReadFile(name)
		if err != nil {
			return err
		}
		at, mode := "server/"+name, int64(0o644)
		if strings.HasSuffix(name, ".sh") {
			mode = 0o755
		}
		if name == "deploy/quickstart.sh" {
			at = "scripts/quickstart.sh"
			if err := add(t, "server/"+name, mode, data); err != nil {
				return err // It is embedded again by what is built from this.
			}
		}
		return add(t, at, mode, data)
	})
	if err == nil && program != nil {
		err = add(t, "cobalt", 0o755, program)
	}
	if err != nil {
		return err
	}
	if err := t.Close(); err != nil {
		return err
	}
	return z.Close()
}

func add(t *tar.Writer, name string, mode int64, data []byte) error {
	if err := t.WriteHeader(&tar.Header{Name: name, Mode: mode, Size: int64(len(data)), Typeflag: tar.TypeReg}); err != nil {
		return err
	}
	_, err := t.Write(data)
	return err
}
