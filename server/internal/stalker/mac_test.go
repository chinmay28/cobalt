package stalker

import (
	"fmt"
	"testing"
)

func TestParseMACAcceptsTheShapesPeopleType(t *testing.T) {
	for _, raw := range []string{
		"00:1A:79:12:34:5F",
		"00:1a:79:12:34:5f",
		"00-1A-79-12-34-5F",
		"001A7912345F",
		" 00 1a 79 12 34 5f ",
		"001A.7912.345F",
	} {
		t.Run(fmt.Sprintf("%q", raw), func(t *testing.T) {
			mac, ok := ParseMAC(raw)
			isTrue(t, ok, "accepted")
			equal(t, mac, MAC("00:1A:79:12:34:5F"))
			isTrue(t, ValidMAC(raw), "valid")
		})
	}
}

func TestParseMACRejectsAnythingButSixOctets(t *testing.T) {
	for _, raw := range []string{
		"",
		"00:1A:79:12:34",
		"00:1A:79:12:34:56:78",
		"00:1A:79:12:34:5G",
		"00:1A:79/12:34:56",
		"mac",
	} {
		t.Run(fmt.Sprintf("%q", raw), func(t *testing.T) {
			mac, ok := ParseMAC(raw)
			isFalse(t, ok, "accepted")
			equal(t, mac, MAC(""))
			isFalse(t, ValidMAC(raw), "valid")
		})
	}
}
