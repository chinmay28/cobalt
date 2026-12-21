// Package relay carries a portal's streams to a browser.
//
// A browser cannot fetch them itself: the stream server wants a MAG box's
// User-Agent and cookie, which a page may not set; it sends no CORS headers,
// which a player reading bytes needs; and it speaks http, which a page served
// over https may not. So the server fetches, and the browser plays from the
// server, same origin.
package relay

import (
	"bytes"
	"regexp"
	"strings"
)

// Kind is how a browser has to play a stream.
type Kind string

const (
	// HLS is a playlist of segments: played natively where the browser can
	// (Safari), through Media Source Extensions elsewhere.
	HLS Kind = "hls"
	// MPEGTS is a transport stream that goes on: no browser plays one as it
	// stands, so the page repackages it as it arrives.
	MPEGTS Kind = "mpegts"
	// File is anything else: a film in a container the browser may read
	// itself, from any byte.
	File Kind = "file"
)

// tsPacket is the length of a transport stream packet, each of which starts
// with tsSync.
const (
	tsPacket = 188
	tsSync   = 0x47
)

// sniffLength is how much of a stream Sniff wants: enough to find three
// transport stream packets wherever the first begins, and any container's
// signature.
const sniffLength = 1024

var hlsQuery = regexp.MustCompile(`(^|&)(extension|type|format)=m3u8?(&|$)`)

// Sniff tells what a stream is from its first bytes, falling back on what the
// server called it and then on its address. A transport stream is known by its
// bytes, not its name: portals serve them as application/octet-stream from
// addresses that end in nothing in particular.
func Sniff(head []byte, contentType, url string) Kind {
	trimmed := bytes.TrimLeft(bytes.TrimPrefix(head, []byte("\xEF\xBB\xBF")), " \t\r\n")
	if bytes.HasPrefix(trimmed, []byte("#EXTM3U")) {
		return HLS
	}
	if isTransportStream(head) {
		return MPEGTS
	}
	if Container(head) != "" {
		return File
	}
	ct := strings.ToLower(contentType)
	switch {
	case strings.Contains(ct, "mpegurl"):
		return HLS
	case strings.Contains(ct, "mp2t"):
		return MPEGTS
	}
	// The bytes said nothing (too few of them, perhaps): the address may.
	path, query := url, ""
	if i := strings.IndexByte(path, '#'); i >= 0 {
		path = path[:i]
	}
	if i := strings.IndexByte(path, '?'); i >= 0 {
		path, query = path[:i], strings.ToLower(path[i+1:])
	}
	path = strings.ToLower(path)
	switch {
	case strings.HasSuffix(path, ".m3u8"), strings.HasSuffix(path, ".m3u"), hlsQuery.MatchString(query):
		return HLS
	case strings.HasSuffix(path, ".ts") && len(head) <= 2*tsPacket:
		return MPEGTS
	}
	return File
}

// isTransportStream: three packets in a row, each starting with a sync byte.
// A stream joined part-way through a packet is one all the same, so the first
// may begin anywhere in the first packet's length.
func isTransportStream(head []byte) bool {
	for at := 0; at < tsPacket && at+2*tsPacket < len(head); at++ {
		if head[at] == tsSync && head[at+tsPacket] == tsSync && head[at+2*tsPacket] == tsSync {
			return true
		}
	}
	return false
}

// Container is the media type of a file known by its signature: "video/mp4",
// "video/webm" (Matroska too: one family, and what a browser that reads it
// calls it), "audio/mpeg", and so on. "" if the bytes are none it knows.
func Container(head []byte) string {
	switch {
	case len(head) >= 8 && bytes.Equal(head[4:8], []byte("ftyp")):
		return "video/mp4"
	case bytes.HasPrefix(head, []byte{0x1A, 0x45, 0xDF, 0xA3}):
		return "video/webm"
	case bytes.HasPrefix(head, []byte("ID3")), len(head) >= 2 && head[0] == 0xFF && head[1]&0xE0 == 0xE0:
		return "audio/mpeg"
	case bytes.HasPrefix(head, []byte("OggS")):
		return "audio/ogg"
	case bytes.HasPrefix(head, []byte("fLaC")):
		return "audio/flac"
	case len(head) >= 12 && bytes.HasPrefix(head, []byte("RIFF")) && bytes.Equal(head[8:12], []byte("WAVE")):
		return "audio/wav"
	}
	return ""
}
