package relay

import (
	"net/url"
	"strings"
	"testing"
)

func TestRewritePlaylist(t *testing.T) {
	base, _ := url.Parse("http://cdn.example:8080/live/ch7/index.m3u8?token=abc")
	rewrite := func(abs string) string { return "/r?" + abs }

	in := strings.Join([]string{
		"#EXTM3U",
		"#EXT-X-VERSION:6",
		`#EXT-X-KEY:METHOD=AES-128,URI="key.bin?k=1",IV=0x1234`,
		`#EXT-X-MAP:URI="/init/ch7.mp4"`,
		`#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English",URI="https://other.example/audio/en.m3u8"`,
		"#EXT-X-STREAM-INF:BANDWIDTH=800000",
		"low/index.m3u8",
		"#EXTINF:4.0,",
		"seg-100.ts?token=abc",
		"#EXTINF:4.0,",
		"http://edge.example/seg-101.ts",
		"# a comment with URI=\"left-alone\"",
		"",
		"#EXT-X-ENDLIST",
	}, "\r\n")

	want := strings.Join([]string{
		"#EXTM3U",
		"#EXT-X-VERSION:6",
		`#EXT-X-KEY:METHOD=AES-128,URI="/r?http://cdn.example:8080/live/ch7/key.bin?k=1",IV=0x1234`,
		`#EXT-X-MAP:URI="/r?http://cdn.example:8080/init/ch7.mp4"`,
		`#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English",URI="/r?https://other.example/audio/en.m3u8"`,
		"#EXT-X-STREAM-INF:BANDWIDTH=800000",
		"/r?http://cdn.example:8080/live/ch7/low/index.m3u8",
		"#EXTINF:4.0,",
		"/r?http://cdn.example:8080/live/ch7/seg-100.ts?token=abc",
		"#EXTINF:4.0,",
		"/r?http://edge.example/seg-101.ts",
		"# a comment with URI=\"left-alone\"",
		"",
		"#EXT-X-ENDLIST",
		"",
	}, "\n")

	if got := string(RewritePlaylist([]byte(in), base, rewrite)); got != want {
		t.Errorf("rewritten playlist:\n%s\nwant:\n%s", got, want)
	}
}

func TestRewritePlaylistLeavesWhatIsNoWebAddress(t *testing.T) {
	base, _ := url.Parse("http://cdn.example/a/index.m3u8")
	in := "#EXTM3U\n" + `#EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://key-id"` + "\nfile:///etc/passwd\n"
	got := string(RewritePlaylist([]byte(in), base, func(string) string { return "REWRITTEN" }))
	if got != in {
		t.Errorf("got %q, want it as it was", got)
	}
}

func TestIsPlaylist(t *testing.T) {
	if !isPlaylist([]byte("#EXTM3U\n#EXT"), "video/mp2t") {
		t.Error("a playlist by its bytes was not taken for one")
	}
	if isPlaylist(ts(0, 3), "application/vnd.apple.mpegurl") {
		t.Error("a segment was taken for a playlist because of what it was called")
	}
	if !isPlaylist(nil, "application/x-mpegURL") {
		t.Error("an empty answer called a playlist was not taken for one")
	}
}
