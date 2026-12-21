// Package webdav is a WebDAV share that takes a file in parts, as SAND
// Harbor's does, seen from the side that sends.
//
// A PUT is one request for one file, and a server that is only passing a
// film along has nowhere to keep it for a second try. So the file goes a part
// at a time: each PUT carries a Content-Range, and the share answers with
// Upload-Offset, how many bytes of the file it now holds. A part that did not
// arrive whole is discarded there, so only that part is sent again. When the
// last has landed the share stores the file. The share's side of this is
// SandHarbor's internal/davfs/partial.go.
package webdav

import (
	"net/url"
	"strings"
)

// DefaultUser is the user name sent when a Share names none. SAND ignores it;
// it is sent because HTTP Basic has one.
const DefaultUser = "cobalt"

// Share is where files are saved: the address of a folder on the share, and
// the password that opens it.
//
// URL is used as it stands, so it should have been through NormalizeURL (or
// Normalized) when a person typed it. Printing a Share never shows the
// password.
type Share struct {
	URL      string
	User     string // DefaultUser when empty
	Password string
}

// Folder is the folder's address with one trailing slash, however it was
// typed.
func (s Share) Folder() string {
	return strings.TrimRight(strings.TrimSpace(s.URL), "/") + "/"
}

// Normalized is the share with its address made into one a request can be
// sent to (see NormalizeURL). It reports false, and no share, if the address
// is not one: there is nowhere to save to.
func (s Share) Normalized() (Share, bool) {
	address, ok := NormalizeURL(s.URL)
	if !ok {
		return Share{}, false
	}
	s.URL = address
	return s, true
}

// String is the share's address. The password is left out, so that a share
// printed into a log or an error gives nothing away.
func (s Share) String() string { return s.Folder() }

// GoString is String: %#v does not show the password either.
func (s Share) GoString() string { return "webdav.Share{" + s.Folder() + "}" }

func (s Share) user() string {
	if s.User == "" {
		return DefaultUser
	}
	return s.User
}

// NormalizeURL makes a share's address as typed into an http(s) address
// ending in one slash, without query or fragment: "192.168.1.20:8123/dav"
// gets http:// put before it. It reports false if text is not an address.
func NormalizeURL(text string) (string, bool) {
	typed := strings.TrimSpace(text)
	if typed == "" {
		return "", false
	}
	if !strings.Contains(typed, "://") {
		typed = "http://" + typed
	}
	u, ok := parseAddress(typed)
	if !ok {
		return "", false
	}
	return strings.TrimRight(u.String(), "/") + "/", true
}

// parseAddress reads an http(s) address with a host, and drops what a folder
// has no use for: the query, the fragment and any credentials written into
// it (the password travels in a header, and must not show in an error).
func parseAddress(address string) (*url.URL, bool) {
	u, err := url.Parse(address)
	if err != nil {
		return nil, false
	}
	u.Scheme = strings.ToLower(u.Scheme)
	if (u.Scheme != "http" && u.Scheme != "https") || u.Hostname() == "" || u.Opaque != "" {
		return nil, false
	}
	u.User = nil
	u.RawQuery, u.ForceQuery = "", false
	u.Fragment, u.RawFragment = "", ""
	if u.Path == "" {
		u.Path = "/"
	}
	return u, true
}
