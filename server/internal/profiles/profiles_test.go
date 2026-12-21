package profiles

import (
	"errors"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
)

var good = Draft{Name: " Home ", PortalURL: " http://portal.example/c/ ", MAC: "00-1a-79-12-34-56", Serial: " SN1 "}

func TestDraftErrors(t *testing.T) {
	long := strings.Repeat("x", MaxLength+1)
	cases := []struct {
		name  string
		draft Draft
		want  map[string]string
	}{
		{"a valid draft", good, map[string]string{}},
		{"nothing typed", Draft{}, map[string]string{"name": Required, "portalUrl": Required, "mac": InvalidMAC}},
		{"only the MAG prefix for a MAC", Draft{Name: "a", PortalURL: "p.example", MAC: "00:1A:79:"}, map[string]string{"mac": InvalidMAC}},
		{"an address that is none", Draft{Name: "a", PortalURL: "ftp://p.example", MAC: "001A79123456"}, map[string]string{"portalUrl": InvalidURL}},
		{"a bare host is an address", Draft{Name: "a", PortalURL: "p.example:8080", MAC: "001A79123456"}, map[string]string{}},
		{"fields too long", Draft{Name: long, PortalURL: "p.example", MAC: "001A79123456", Serial: long, Signature: long},
			map[string]string{"name": TooLong, "serial": TooLong, "signature": TooLong}},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			if got := c.draft.Errors(); !reflect.DeepEqual(got, c.want) {
				t.Errorf("Errors() = %v, want %v", got, c.want)
			}
		})
	}
}

func open(t *testing.T) (*Store, string) {
	t.Helper()
	path := filepath.Join(t.TempDir(), "state", "profiles.json")
	s, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	return s, path
}

func TestCreateTidiesAndKeeps(t *testing.T) {
	s, path := open(t)
	p, err := s.Create(good)
	if err != nil {
		t.Fatal(err)
	}
	want := Profile{ID: p.ID, Name: "Home", PortalURL: "http://portal.example/c/", MAC: "00:1A:79:12:34:56", Model: "MAG250", Serial: "SN1"}
	if p != want {
		t.Errorf("created %+v, want %+v", p, want)
	}
	if len(p.ID) != 16 {
		t.Errorf("id %q, want sixteen hex digits", p.ID)
	}

	// A new process finds it.
	again, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	if got := again.List(); len(got) != 1 || got[0] != want {
		t.Errorf("read back %+v, want %+v", got, want)
	}
	// The file names a box to a portal: nobody else's to read.
	info, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if mode := info.Mode().Perm(); mode != 0o600 {
		t.Errorf("file mode %o, want 600", mode)
	}
}

func TestAnInvalidDraftIsNotKept(t *testing.T) {
	s, _ := open(t)
	_, err := s.Create(Draft{Name: "x"})
	var invalid *Invalid
	if !errors.As(err, &invalid) || invalid.Fields["mac"] != InvalidMAC {
		t.Fatalf("err = %v, want the fields that are wrong", err)
	}
	if len(s.List()) != 0 {
		t.Error("an invalid draft was kept")
	}
}

func TestUpdateKeepsTheEndpointOnlyForTheSamePortalAndBox(t *testing.T) {
	s, _ := open(t)
	p, _ := s.Create(good)
	if err := s.SetEndpoint(p.ID, "http://portal.example/portal.php"); err != nil {
		t.Fatal(err)
	}

	renamed := good
	renamed.Name = "Living room"
	renamed.Serial = ""
	got, err := s.Update(p.ID, renamed)
	if err != nil {
		t.Fatal(err)
	}
	if got.Name != "Living room" || got.Serial != "" || got.Endpoint != "http://portal.example/portal.php" {
		t.Errorf("a renamed profile: %+v; the endpoint should stand", got)
	}

	for name, change := range map[string]func(*Draft){
		"another portal": func(d *Draft) { d.PortalURL = "http://other.example/c/" },
		"another MAC":    func(d *Draft) { d.MAC = "00:1A:79:00:00:02" },
	} {
		s.SetEndpoint(p.ID, "http://portal.example/portal.php")
		d := good
		change(&d)
		got, err := s.Update(p.ID, d)
		if err != nil {
			t.Fatal(err)
		}
		if got.Endpoint != "" {
			t.Errorf("%s: the endpoint found for the old one was kept: %q", name, got.Endpoint)
		}
		s.Update(p.ID, good)
	}

	if _, err := s.Update("nobody", good); !errors.Is(err, ErrNotFound) {
		t.Errorf("updating a profile that is not there: %v", err)
	}
}

func TestDeleteAndOrder(t *testing.T) {
	s, path := open(t)
	var ids []string
	for _, name := range []string{"one", "two", "three"} {
		d := good
		d.Name = name
		p, err := s.Create(d)
		if err != nil {
			t.Fatal(err)
		}
		ids = append(ids, p.ID)
	}
	if err := s.Delete(ids[1]); err != nil {
		t.Fatal(err)
	}
	if err := s.Delete(ids[1]); !errors.Is(err, ErrNotFound) {
		t.Errorf("deleting twice: %v", err)
	}
	if _, err := s.Get(ids[1]); !errors.Is(err, ErrNotFound) {
		t.Errorf("getting what was deleted: %v", err)
	}
	again, _ := Open(path)
	var names []string
	for _, p := range again.List() {
		names = append(names, p.Name)
	}
	if !reflect.DeepEqual(names, []string{"one", "three"}) {
		t.Errorf("kept %v, want one and three in the order added", names)
	}
}

func TestADamagedFileIsNotWrittenOver(t *testing.T) {
	path := filepath.Join(t.TempDir(), "profiles.json")
	os.WriteFile(path, []byte(`{"profiles": [{"id": "a", `), 0o600)
	if _, err := Open(path); err == nil {
		t.Fatal("a damaged file opened as an empty store, to be written over")
	}
}

func TestConfig(t *testing.T) {
	s, _ := open(t)
	p, _ := s.Create(good)
	cfg, err := p.Config("Europe/London")
	if err != nil {
		t.Fatal(err)
	}
	if cfg.URL != "http://portal.example/c/" || cfg.Identity.MAC != "00:1A:79:12:34:56" ||
		cfg.Identity.Timezone != "Europe/London" || cfg.Identity.Serial != "SN1" || cfg.Identity.Model != "MAG250" {
		t.Errorf("config %+v", cfg)
	}
	if _, err := (Profile{ID: "x", MAC: "nonsense"}).Config("UTC"); err == nil {
		t.Error("a profile with an invalid MAC made a config")
	}
}
