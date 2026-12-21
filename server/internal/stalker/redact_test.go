package stalker

import "testing"

func TestRedactMasksMACsTokensAndQueries(t *testing.T) {
	equal(t,
		RedactText("mac 00:1A:79:00:00:01 sent Bearer abc123 to http://h/x?token=s"),
		"mac 00:… sent Bearer … to http://h/x?…",
	)
	equal(t, RedactText("mac=00%3A1A%3A79%3A00%3A00%3A01;"), "mac=00:…;")
	equal(t, RedactURL("http://h/a.ts?token=1"), "http://h/a.ts?…")
	equal(t, RedactURL("http://h/a.ts"), "http://h/a.ts")
}
