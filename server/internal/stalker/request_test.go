package stalker

import (
	"sort"
	"testing"
)

// The test box, as another model in another time zone.
func magIdentity() Identity {
	id := testIdentity
	id.Model = "MAG254"
	id.Timezone = "America/Los_Angeles"
	return id
}

func TestHeadersSayMAGAndCarryTheCookie(t *testing.T) {
	h := Headers(magIdentity(), "http://h:8080", "")
	equal(t, h["User-Agent"], UserAgent)
	equal(t, h["X-User-Agent"], "Model: MAG254; Link: WiFi")
	equal(t, h["Cookie"], "mac=00%3A1A%3A79%3A00%3A00%3A01; stb_lang=en; timezone=America%2FLos_Angeles")
	equal(t, h["Referer"], "http://h:8080/c/")
	_, authorized := h["Authorization"]
	isFalse(t, authorized, "Authorization before the handshake")
}

func TestHeadersCarryABearerAfterTheHandshake(t *testing.T) {
	equal(t, Headers(magIdentity(), "http://h", "T")["Authorization"], "Bearer T")
}

func TestStreamHeadersNeverCarryTheToken(t *testing.T) {
	var keys []string
	for k := range StreamHeaders(magIdentity()) {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	equal(t, keys, []string{"Cookie", "User-Agent"})
}

func TestRequestURLEncodesQueryValues(t *testing.T) {
	u := RequestURL("http://h/portal.php", []Param{{"cmd", "ffmpeg http://x/a?b=c&d"}, {"type", "itv"}})
	equal(t, u, "http://h/portal.php?cmd=ffmpeg%20http%3A%2F%2Fx%2Fa%3Fb%3Dc%26d&type=itv&JsHttpRequest=1-xml")
	equal(t, queryOf(u)["cmd"], "ffmpeg http://x/a?b=c&d")
}
