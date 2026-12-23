package server

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"io"
	"os"
	"strings"
	"testing"
)

func TestTheQuickStartCarriedIsTheQuickStart(t *testing.T) {
	want, err := os.ReadFile("../scripts/quickstart.sh")
	if err != nil {
		t.Skip("not in a whole checkout: ", err)
	}
	got, _ := os.ReadFile("deploy/quickstart.sh")
	if !bytes.Equal(got, want) {
		t.Fatal("server/deploy/quickstart.sh is not scripts/quickstart.sh: cp ../scripts/quickstart.sh deploy/")
	}
}

func TestTheSourceIsACheckout(t *testing.T) {
	var b bytes.Buffer
	if err := WriteSource(&b, []byte("program")); err != nil {
		t.Fatal(err)
	}
	if b.Len() > 4<<20 {
		t.Errorf("it is %d bytes", b.Len())
	}
	z, err := gzip.NewReader(&b)
	if err != nil {
		t.Fatal(err)
	}
	have := map[string]bool{}
	for r := tar.NewReader(z); ; {
		h, err := r.Next()
		if err == io.EOF {
			break
		}
		if err != nil {
			t.Fatal(err)
		}
		have[h.Name] = true
		if strings.HasSuffix(h.Name, "_test.go") {
			t.Errorf("a test was packed: %s", h.Name)
		}
	}
	for _, name := range []string{"cobalt", "scripts/quickstart.sh", "server/go.mod", "server/go.sum", "server/Makefile", "server/cmd/cobalt/main.go",
		"server/deploy/cobalt.service", "server/deploy/cobalt.env", "server/internal/webui/app/index.html", "server/internal/vps/remote/install.sh"} {
		if !have[name] {
			t.Errorf("%s is missing", name)
		}
	}
}
