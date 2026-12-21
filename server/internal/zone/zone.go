// Package zone finds the name of the time zone this machine is in.
//
// A set-top box tells its portal its zone by name ("Europe/London"), and the
// portal sets the guide's times by it. Go knows the local zone's rules but
// not what it is called, so the name is read from where the system keeps it.
package zone

import (
	"os"
	"path/filepath"
	"strings"
	"time"
)

// Local is the IANA name of the machine's time zone: TZ if it is set to one,
// else what /etc/timezone says, else where /etc/localtime points. "UTC" when
// none of them names a zone Go knows.
func Local() string {
	return find(os.Getenv("TZ"), readFile("/etc/timezone"), readLink("/etc/localtime"))
}

func find(tz, etcTimezone, localtimeTarget string) string {
	for _, name := range []string{strings.TrimPrefix(tz, ":"), strings.TrimSpace(etcTimezone), FromLink(localtimeTarget)} {
		if Valid(name) {
			return name
		}
	}
	return "UTC"
}

// FromLink is the zone a link into a zoneinfo directory names:
// "/usr/share/zoneinfo/Europe/London" is "Europe/London". "" for a link that
// leads nowhere of the kind.
func FromLink(target string) string {
	const dir = "zoneinfo/"
	i := strings.LastIndex(filepath.ToSlash(target), dir)
	if i < 0 {
		return ""
	}
	name := filepath.ToSlash(target)[i+len(dir):]
	// Some systems keep copies under posix/ and right/.
	name = strings.TrimPrefix(strings.TrimPrefix(name, "posix/"), "right/")
	return name
}

// Valid reports whether name is a zone's name, and not a path or "Local".
func Valid(name string) bool {
	if name == "" || name == "Local" || strings.HasPrefix(name, "/") || strings.Contains(name, "..") {
		return false
	}
	_, err := time.LoadLocation(name)
	return err == nil
}

func readFile(path string) string {
	b, _ := os.ReadFile(path)
	return string(b)
}

func readLink(path string) string {
	target, _ := os.Readlink(path)
	return target
}
