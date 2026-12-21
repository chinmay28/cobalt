package stalker

import (
	"fmt"
	"strings"
)

// The shape of every request: who we say we are (headers) and the query a
// portal's API takes. Pure functions, so they are tested on their own.

// UserAgent is the one a MAG box sends.
const UserAgent = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) " +
	"MAG200 stbapp ver: 2 rev: 250 Safari/533.3"

// Param is one query parameter. A portal's API reads them in no particular
// order, but a MAG sends them in one, and so do we.
type Param struct{ Key, Value string }

// Headers for an API call. token is empty before the handshake.
func Headers(id Identity, base, token string) map[string]string {
	h := map[string]string{
		"User-Agent":   UserAgent,
		"X-User-Agent": "Model: " + id.model() + "; Link: WiFi",
		"Cookie":       Cookie(id),
		"Referer":      base + "/c/",
	}
	if token != "" {
		h["Authorization"] = "Bearer " + token
	}
	return h
}

// StreamHeaders are the headers the stream server may check too: the box's
// User-Agent and cookie, never the API token.
func StreamHeaders(id Identity) map[string]string {
	return map[string]string{"User-Agent": UserAgent, "Cookie": Cookie(id)}
}

// Cookie is the cookie a box sends: its MAC, language and time zone.
func Cookie(id Identity) string {
	return "mac=" + encode(string(id.MAC)) + "; stb_lang=" + encode(id.language()) +
		"; timezone=" + encode(id.timezone())
}

// RequestURL is the endpoint with params, each value URL-encoded, and
// JsHttpRequest=1-xml.
func RequestURL(endpoint string, params []Param) string {
	var b strings.Builder
	b.WriteString(endpoint)
	if strings.Contains(endpoint, "?") {
		b.WriteByte('&')
	} else {
		b.WriteByte('?')
	}
	for _, p := range params {
		b.WriteString(encode(p.Key))
		b.WriteByte('=')
		b.WriteString(encode(p.Value))
		b.WriteByte('&')
	}
	b.WriteString("JsHttpRequest=1-xml")
	return b.String()
}

// encode escapes as a MAG's requests are escaped: letters, digits and ".-*_"
// as they are, a space as %20, every other byte as %XX. (net/url's escaping
// differs on '*' and '~', and writes a space as '+'.)
func encode(value string) string {
	var b strings.Builder
	for i := 0; i < len(value); i++ {
		c := value[i]
		switch {
		case c >= 'a' && c <= 'z', c >= 'A' && c <= 'Z', c >= '0' && c <= '9',
			c == '.', c == '-', c == '*', c == '_':
			b.WriteByte(c)
		default:
			fmt.Fprintf(&b, "%%%02X", c)
		}
	}
	return b.String()
}
