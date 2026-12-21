package stalker

import (
	"regexp"
	"strings"
)

// Taking what identifies the user out of text bound for a log.

var (
	macPattern    = regexp.MustCompile(`(?i)\b([0-9a-f]{2})((?:[:-]|%3A)[0-9a-f]{2}){5}\b`)
	bearerPattern = regexp.MustCompile(`(?i)(Bearer\s+)\S+`)
	queryPattern  = regexp.MustCompile(`\?\S*`)
)

// RedactURL is a URL without its query, where stream servers put tokens.
func RedactURL(u string) string {
	if i := strings.IndexByte(u, '?'); i >= 0 {
		return u[:i] + "?…"
	}
	return u
}

// RedactText masks MACs, bearer tokens and queries.
func RedactText(s string) string {
	s = macPattern.ReplaceAllString(s, "$1:…")
	s = bearerPattern.ReplaceAllString(s, "$1…")
	return queryPattern.ReplaceAllString(s, "?…")
}
