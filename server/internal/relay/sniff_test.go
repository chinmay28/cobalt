package relay

import (
	"bytes"
	"testing"
)

// ts is n transport stream packets, after lead bytes of something else.
func ts(lead, n int) []byte {
	out := bytes.Repeat([]byte{0xAA}, lead)
	for i := 0; i < n; i++ {
		packet := bytes.Repeat([]byte{byte(i + 1)}, tsPacket)
		packet[0] = tsSync
		out = append(out, packet...)
	}
	return out
}

func TestSniff(t *testing.T) {
	mp4 := append([]byte{0, 0, 0, 0x20}, []byte("ftypisom\x00\x00\x02\x00")...)
	mkv := []byte{0x1A, 0x45, 0xDF, 0xA3, 0x93, 0x42, 0x82, 0x88}
	cases := []struct {
		name        string
		head        []byte
		contentType string
		url         string
		want        Kind
	}{
		{"a playlist by its first line", []byte("#EXTM3U\n#EXT-X-VERSION:3\n"), "text/plain", "http://s/play/1", HLS},
		{"a playlist after a byte order mark", []byte("\xEF\xBB\xBF#EXTM3U\n"), "", "http://s/x", HLS},
		{"a transport stream by its bytes, whatever it is called", ts(0, 5), "application/octet-stream", "http://s/play/token", MPEGTS},
		{"a transport stream joined part-way through a packet", ts(77, 5), "", "http://s/live", MPEGTS},
		{"a transport stream named .mp4 is still one", ts(0, 5), "video/mp4", "http://s/film.mp4", MPEGTS},
		{"an MP4 by its signature", mp4, "application/octet-stream", "http://s/film", File},
		{"an MP4 served as a transport stream is still an MP4", mp4, "video/mp2t", "http://s/film.ts", File},
		{"Matroska by its signature", mkv, "", "http://s/film.mkv", File},
		{"one stray sync byte is not a transport stream", append([]byte{tsSync}, bytes.Repeat([]byte{0}, 600)...), "", "http://s/x", File},
		{"no bytes: what the server called it, a playlist", nil, "application/vnd.apple.mpegURL", "http://s/x", HLS},
		{"no bytes: what the server called it, a transport stream", nil, "video/MP2T", "http://s/x", MPEGTS},
		{"no bytes, no type: the address, .m3u8", nil, "", "http://s/live/1.m3u8?token=abc", HLS},
		{"no bytes, no type: the address, a query asking for m3u8", nil, "", "http://s/play?id=4&extension=m3u8", HLS},
		{"no bytes, no type: the address, .ts", nil, "", "http://s/live/1.ts?x=1", MPEGTS},
		{"nothing to go on is a file", []byte("hello"), "", "http://s/x", File},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			if got := Sniff(c.head, c.contentType, c.url); got != c.want {
				t.Errorf("Sniff = %q, want %q", got, c.want)
			}
		})
	}
}

func TestContainer(t *testing.T) {
	cases := map[string][]byte{
		"video/mp4":  append([]byte{0, 0, 0, 0x18}, []byte("ftypmp42")...),
		"video/webm": {0x1A, 0x45, 0xDF, 0xA3},
		"audio/mpeg": []byte("ID3\x04\x00"),
		"audio/ogg":  []byte("OggS\x00"),
		"audio/flac": []byte("fLaC\x00"),
		"audio/wav":  []byte("RIFF\x00\x00\x00\x00WAVEfmt "),
		"":           []byte("plain text"),
	}
	for want, head := range cases {
		if got := Container(head); got != want {
			t.Errorf("Container(%q) = %q, want %q", head, got, want)
		}
	}
	if got := Container([]byte{0xFF, 0xFB, 0x90}); got != "audio/mpeg" {
		t.Errorf("an MP3 frame: Container = %q", got)
	}
}
