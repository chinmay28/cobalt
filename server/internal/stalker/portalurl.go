package stalker

import (
	"net/url"
	"regexp"
	"strings"
)

// What people paste as a portal address, made into something to call.
//
// Users paste many shapes — http://host:8080/c/, http://host/stalker_portal/c/,
// a bare host — and all of them name the same portal.

var schemePrefix = regexp.MustCompile(`^[a-zA-Z][a-zA-Z0-9+.-]*://`)

// NormalizeURL gives the portal's base: scheme added if missing (http, as
// portals mostly are), query and fragment dropped, and a trailing /c/ and
// slashes stripped. It reports false when there is no host to talk to or the
// scheme is not http(s).
func NormalizeURL(raw string) (string, bool) {
	text := strings.TrimSpace(raw)
	if text == "" {
		return "", false
	}
	if !schemePrefix.MatchString(text) {
		text = "http://" + text
	}
	u, err := url.Parse(text)
	if err != nil {
		return "", false
	}
	scheme := strings.ToLower(u.Scheme)
	if scheme != "http" && scheme != "https" {
		return "", false
	}
	if u.Hostname() == "" || strings.ContainsAny(u.Host, " \t") {
		return "", false
	}
	path := strings.TrimRight(u.EscapedPath(), "/")
	if strings.HasSuffix(path, "/c") {
		path = strings.TrimRight(strings.TrimSuffix(path, "/c"), "/")
	}
	return scheme + "://" + u.Host + path, true
}

// Candidates lists the endpoints to try, in order. A base that already names a
// .php endpoint is tried as it stands first.
func Candidates(base string) []string {
	root := base
	var out []string
	if strings.HasSuffix(base, ".php") {
		out = append(out, base)
		root = base[:strings.LastIndex(base, "/")]
	}
	for _, c := range []string{
		root + "/portal.php",
		root + "/stalker_portal/server/load.php",
		root + "/server/load.php",
	} {
		dup := false
		for _, have := range out {
			dup = dup || have == c
		}
		if !dup {
			out = append(out, c)
		}
	}
	return out
}

// BaseOf gives the base an endpoint belongs to: what the Referer is built
// from. A stalker_portal endpoint keeps that segment, as a MAG's Referer does
// (http://host/stalker_portal/c/).
func BaseOf(endpoint string) string {
	return strings.TrimSuffix(strings.TrimSuffix(endpoint, "/portal.php"), "/server/load.php")
}

// Cleartext reports whether the portal is spoken to in the clear.
func Cleartext(base string) bool { return strings.HasPrefix(base, "http://") }
