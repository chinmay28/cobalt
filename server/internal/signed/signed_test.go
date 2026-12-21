package signed

import (
	"strings"
	"testing"
)

func TestTokens(t *testing.T) {
	s := New()
	const value = "http://cdn.example/seg 1.ts?token=a/b+c"
	token := s.Token("stream-1", value)
	if strings.ContainsAny(token, "/+?= ") {
		t.Errorf("token %q is not safe in a URL path", token)
	}
	if got, ok := s.Open("stream-1", token); !ok || got != value {
		t.Errorf("Open = %q, %v; want the value back", got, ok)
	}

	other := s.Token("stream-1", "http://cdn.example/other")
	enc, _, _ := strings.Cut(other, ".")
	_, sig, _ := strings.Cut(token, ".")
	for name, c := range map[string]struct{ scope, token string }{
		"another scope":                        {"stream-2", token},
		"another value under a real signature": {"stream-1", enc + "." + sig},
		"no signature":                         {"stream-1", enc},
		"an empty signature":                   {"stream-1", enc + "."},
		"not base64":                           {"stream-1", "!!!." + sig},
		"nothing":                              {"stream-1", ""},
		"a scope and value that join the same": {"stream", "-1\x00" + value},
		"another signer's token":               {"stream-1", New().Token("stream-1", value)},
	} {
		if got, ok := s.Open(c.scope, c.token); ok {
			t.Errorf("%s: opened as %q", name, got)
		}
	}
}
