package zone

import "testing"

func TestFind(t *testing.T) {
	cases := []struct {
		name                string
		tz, etc, link, want string
	}{
		{"TZ wins", "America/New_York", "Europe/Paris\n", "/usr/share/zoneinfo/Asia/Tokyo", "America/New_York"},
		{"TZ with a colon", ":Europe/Berlin", "", "", "Europe/Berlin"},
		{"TZ that is a file, not a name", "/etc/localtime", "Europe/Paris\n", "", "Europe/Paris"},
		{"/etc/timezone", "", "Asia/Kolkata\n", "/usr/share/zoneinfo/Asia/Tokyo", "Asia/Kolkata"},
		{"where /etc/localtime points", "", "", "/usr/share/zoneinfo/Europe/London", "Europe/London"},
		{"a relative link, as some systems make", "", "", "../usr/share/zoneinfo/Australia/Sydney", "Australia/Sydney"},
		{"a posix copy", "", "", "/usr/share/zoneinfo/posix/Europe/Rome", "Europe/Rome"},
		{"nothing says", "", "", "", "UTC"},
		{"nonsense everywhere", "Not/AZone", "nor this", "/somewhere/else", "UTC"},
		{"a name that climbs out", "../../etc/passwd", "", "", "UTC"},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			if got := find(c.tz, c.etc, c.link); got != c.want {
				t.Errorf("find = %q, want %q", got, c.want)
			}
		})
	}
}

func TestLocalIsAlwaysAZone(t *testing.T) {
	if got := Local(); !Valid(got) {
		t.Errorf("Local() = %q, which is no zone", got)
	}
}
