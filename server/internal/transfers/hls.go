package transfers

import (
	"net/url"
	"regexp"
	"strconv"
	"strings"
)

// playlist is an HLS playlist, as far as saving what it lists goes. It is a
// master playlist (variants) or a media playlist (segments).
type playlist struct {
	// master says this lists the same thing at several qualities, in
	// variants; otherwise the rest describes a list of segments.
	master   bool
	variants []variant

	segments []segment
	// init is the header every segment needs in front of it, for the formats
	// that have one; "" if none.
	init          string
	targetSeconds float64
	// ended is false for a live list, which grows.
	ended bool
	// encrypted and ranged mark lists whose segments cannot simply be joined
	// end to end.
	encrypted bool
	ranged    bool
}

type variant struct {
	url       string
	bandwidth int64
}

type segment struct {
	url      string
	sequence int64
}

// best is the variant a recording should be: the most bits. It reports false
// if the playlist lists none.
func (p playlist) best() (variant, bool) {
	var out variant
	found := false
	for _, v := range p.variants {
		if !found || v.bandwidth > out.bandwidth {
			out, found = v, true
		}
	}
	return out, found
}

// parsePlaylist reads text, fetched from address. It reports false if text
// is not a playlist.
func parsePlaylist(text, address string) (playlist, bool) {
	var lines []string
	// Some servers put a byte order mark before the first line, which would
	// otherwise be read as the first segment's address.
	for _, line := range strings.Split(strings.TrimPrefix(text, "\uFEFF"), "\n") {
		if line = strings.TrimSpace(line); line != "" {
			lines = append(lines, line)
		}
	}
	if len(lines) == 0 || !strings.HasPrefix(lines[0], "#EXTM3U") {
		return playlist{}, false
	}
	base, _ := url.Parse(address)
	resolve := func(ref string) string {
		if base == nil {
			return ref
		}
		to, err := url.Parse(ref)
		if err != nil {
			return ref
		}
		return base.ResolveReference(to).String()
	}

	out := playlist{targetSeconds: 6}
	var sequence int64
	bandwidth, pending := int64(0), false
	for _, line := range lines {
		value := func() string {
			_, v, _ := strings.Cut(line, ":")
			return strings.TrimSpace(v)
		}
		switch {
		case strings.HasPrefix(line, "#EXT-X-STREAM-INF:"):
			out.master = true
			bandwidth, _ = strconv.ParseInt(attribute(line, bandwidthAttribute), 10, 64)
			pending = true
		case strings.HasPrefix(line, "#EXT-X-MEDIA-SEQUENCE:"):
			sequence, _ = strconv.ParseInt(value(), 10, 64)
		case strings.HasPrefix(line, "#EXT-X-TARGETDURATION:"):
			if seconds, err := strconv.ParseFloat(value(), 64); err == nil {
				out.targetSeconds = seconds
			}
		case strings.HasPrefix(line, "#EXT-X-ENDLIST"):
			out.ended = true
		case strings.HasPrefix(line, "#EXT-X-MAP:"):
			if uri := attribute(line, uriAttribute); uri != "" {
				out.init = resolve(uri)
			}
		case strings.HasPrefix(line, "#EXT-X-KEY:"):
			out.encrypted = strings.ToUpper(attribute(line, methodAttribute)) != "NONE"
		case strings.HasPrefix(line, "#EXT-X-BYTERANGE:"):
			out.ranged = true
		case strings.HasPrefix(line, "#"):
		case pending:
			out.variants = append(out.variants, variant{url: resolve(line), bandwidth: bandwidth})
			pending = false
		default:
			out.segments = append(out.segments, segment{url: resolve(line), sequence: sequence})
			sequence++
		}
	}
	return out, true
}

// The few attributes read here, each found by its own name: BANDWIDTH must
// not be found inside AVERAGE-BANDWIDTH.
var (
	bandwidthAttribute = attributePattern("BANDWIDTH")
	uriAttribute       = attributePattern("URI")
	methodAttribute    = attributePattern("METHOD")
)

func attributePattern(key string) *regexp.Regexp {
	return regexp.MustCompile(`(?:^|[:,])\s*` + key + `=("([^"]*)"|[^,]*)`)
}

// attribute is KEY=value or KEY="value" out of a tag's attribute list; "" if
// the tag has none.
func attribute(line string, key *regexp.Regexp) string {
	found := key.FindStringSubmatch(line)
	if found == nil {
		return ""
	}
	if strings.HasPrefix(found[1], `"`) {
		return found[2]
	}
	return strings.TrimSpace(found[1])
}
