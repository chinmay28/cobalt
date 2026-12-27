package sink_test

import (
	"fmt"
	"path/filepath"
	"strings"
	"testing"

	"github.com/chinmay28/cobalt/server/internal/localdir"
	"github.com/chinmay28/cobalt/server/internal/sink"
	"github.com/chinmay28/cobalt/server/internal/webdav"
)

func TestAPlaceOpensAsTheSortOfPlaceItIs(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "Cobalt")
	folder := sink.Place{Dir: dir}
	if _, ok := folder.Open(nil).(*localdir.Folder); !ok || !folder.Local() || folder.String() != dir {
		t.Errorf("a folder opened as %T, reads %q", folder.Open(nil), folder)
	}
	share := sink.Place{Share: webdav.Share{URL: "http://nas.lan/dav", Password: "open sesame"}}
	opened := share.Open(nil)
	defer opened.Close()
	if _, ok := opened.(*webdav.Either); !ok || share.Local() || share.String() != "http://nas.lan/dav/" {
		t.Errorf("a share opened as %T, reads %q", opened, share)
	}
	for _, printed := range []string{fmt.Sprint(share), fmt.Sprintf("%v %+v %#v", share, share, share)} {
		if strings.Contains(printed, "sesame") {
			t.Errorf("printing a place shows the password: %s", printed)
		}
	}
}
