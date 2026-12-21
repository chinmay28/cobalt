package relay

import (
	"bufio"
	"bytes"
	"net/url"
	"regexp"
	"strings"
)

// uriAttribute is a URI="…" attribute of a playlist tag: a key, an
// initialisation section, an alternative rendition, a part.
var uriAttribute = regexp.MustCompile(`URI="([^"]*)"`)

// RewritePlaylist returns an HLS playlist with every address in it replaced by
// rewrite's answer for that address made absolute against base, the playlist's
// own. Segments, variant playlists and the URIs of tags are all addresses; a
// player follows whichever it is given, so each has to lead back to the relay.
//
// Lines that are not addresses are returned as they are. An address that will
// not parse is left alone: the player will fail on that one line, as it would
// have.
func RewritePlaylist(playlist []byte, base *url.URL, rewrite func(absolute string) string) []byte {
	resolve := func(ref string) (string, bool) {
		u, err := url.Parse(strings.TrimSpace(ref))
		if err != nil || ref == "" {
			return "", false
		}
		abs := base.ResolveReference(u)
		if abs.Scheme != "http" && abs.Scheme != "https" {
			return "", false
		}
		return rewrite(abs.String()), true
	}
	var out bytes.Buffer
	lines := bufio.NewScanner(bytes.NewReader(playlist))
	lines.Buffer(make([]byte, 0, 64<<10), maxPlaylist)
	for lines.Scan() {
		line := strings.TrimRight(lines.Text(), "\r")
		switch trimmed := strings.TrimSpace(line); {
		case trimmed == "":
		case strings.HasPrefix(trimmed, "#EXT"):
			line = uriAttribute.ReplaceAllStringFunc(line, func(attr string) string {
				if to, ok := resolve(uriAttribute.FindStringSubmatch(attr)[1]); ok {
					return `URI="` + to + `"`
				}
				return attr
			})
		case strings.HasPrefix(trimmed, "#"):
		default:
			if to, ok := resolve(trimmed); ok {
				line = to
			}
		}
		out.WriteString(line)
		out.WriteByte('\n')
	}
	return out.Bytes()
}

// maxPlaylist bounds a playlist. A day of four-second segments is a few
// hundred kilobytes.
const maxPlaylist = 4 << 20

// isPlaylist reports whether a response is a playlist rather than a segment.
func isPlaylist(head []byte, contentType string) bool {
	trimmed := bytes.TrimLeft(bytes.TrimPrefix(head, []byte("\xEF\xBB\xBF")), " \t\r\n")
	return bytes.HasPrefix(trimmed, []byte("#EXTM3U")) ||
		(len(trimmed) == 0 && strings.Contains(strings.ToLower(contentType), "mpegurl"))
}
