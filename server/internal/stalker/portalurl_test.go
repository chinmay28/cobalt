package stalker

import (
	"fmt"
	"testing"
)

func TestNormalizeURLGivesABase(t *testing.T) {
	for _, c := range []struct{ raw, base string }{
		{"http://host:8080/c/", "http://host:8080"},
		{"http://host:8080/c", "http://host:8080"},
		{"host.example", "http://host.example"},
		{"host.example:88/", "http://host.example:88"},
		{"http://host/stalker_portal/c/", "http://host/stalker_portal"},
		{"HTTPS://Host.example/c/?x=1#top", "https://Host.example"},
		{"  http://host//c//  ", "http://host"},
		{"http://host/portal.php", "http://host/portal.php"},
	} {
		t.Run(fmt.Sprintf("%q", c.raw), func(t *testing.T) {
			base, ok := NormalizeURL(c.raw)
			isTrue(t, ok, "accepted")
			equal(t, base, c.base)
		})
	}
}

func TestNormalizeURLRefusesWhatCannotBeAPortal(t *testing.T) {
	for _, raw := range []string{"", "ftp://host/c/", "http://", "http://bad host/"} {
		t.Run(fmt.Sprintf("%q", raw), func(t *testing.T) {
			base, ok := NormalizeURL(raw)
			isFalse(t, ok, "accepted")
			equal(t, base, "")
		})
	}
}

func TestCandidatesAreTriedInTheDocumentedOrder(t *testing.T) {
	equal(t, Candidates("http://h"), []string{
		"http://h/portal.php",
		"http://h/stalker_portal/server/load.php",
		"http://h/server/load.php",
	})
}

func TestCandidatesTryAPastedEndpointFirst(t *testing.T) {
	equal(t, Candidates("http://h/stalker_portal/server/load.php")[0], "http://h/stalker_portal/server/load.php")
}

func TestBaseOfAnEndpoint(t *testing.T) {
	equal(t, BaseOf("http://h:1/portal.php"), "http://h:1")
	equal(t, BaseOf("http://h/stalker_portal/server/load.php"), "http://h/stalker_portal")
}

func TestCleartext(t *testing.T) {
	isTrue(t, Cleartext("http://h"))
	isFalse(t, Cleartext("https://h"))
}
