package stalker

import "strings"

// MAC is a MAC address as a portal expects it: six hex octets, upper case,
// colon separated ("00:1A:79:12:34:56").
//
// ParseMAC is the only way to make one that is not empty, so a MAC in hand is
// valid. The provider registers the MAC on their side, so nothing here ever
// makes one up: MAGPrefix is offered to the user as a starting point, no more.
type MAC string

// MAGPrefix is the prefix MAG boxes ship with, and that most portals expect.
const MAGPrefix = "00:1A:79"

// ParseMAC reads what a user typed: any case, with ':', '-', '.' or spaces
// between digits, or none. It reports false for anything that is not exactly
// six octets.
func ParseMAC(raw string) (MAC, bool) {
	var hex strings.Builder
	for _, c := range strings.TrimSpace(raw) {
		switch {
		case c == ':' || c == '-' || c == '.' || c == ' ':
			continue
		case c >= '0' && c <= '9', c >= 'A' && c <= 'F':
			hex.WriteRune(c)
		case c >= 'a' && c <= 'f':
			hex.WriteRune(c - 'a' + 'A')
		default:
			return "", false
		}
	}
	if hex.Len() != 12 {
		return "", false
	}
	h := hex.String()
	parts := make([]string, 0, 6)
	for i := 0; i < 12; i += 2 {
		parts = append(parts, h[i:i+2])
	}
	return MAC(strings.Join(parts, ":")), true
}

// ValidMAC reports whether ParseMAC would accept raw.
func ValidMAC(raw string) bool {
	_, ok := ParseMAC(raw)
	return ok
}
