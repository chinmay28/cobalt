package transfers

import (
	"context"
	"net/http"
	"strings"

	"github.com/chinmay28/cobalt/server/internal/relay"
)

// Probed is what a link gives, found without taking it.
type Probed struct {
	// Bytes is how long it is if the server says; Unknown (-1) if not.
	Bytes int64 `json:"bytes"`
	// HLS says it is a playlist of segments, which is saved as the MPEG-TS
	// it is made of.
	HLS bool `json:"hls"`
	// Extension is what kind of file it is, "mkv"; "" if nothing says.
	Extension string `json:"extension,omitempty"`
}

// Probe looks at a link before anything is saved from it: for the size
// shown, and the file's name. It opens stream, reads its headers and first
// few bytes, and hangs up. It fails if the server does not answer or
// refuses, and with the context's error if ctx is done.
//
// client fetches from the stream server, and must not have a Timeout a
// stream would outlast; relay.NewClient(nil) when nil.
func Probe(ctx context.Context, client *http.Client, stream Stream) (Probed, error) {
	if client == nil {
		client = relay.NewClient(nil)
	}
	client = relay.ForOneTitle(client)
	defer client.CloseIdleConnections()
	f := &fetcher{client: client, idleFor: defaultTiming().readIdle}
	found, err := f.sniff(ctx, stream.URL, stream.Headers, 0)
	if err != nil {
		if ctx.Err() != nil {
			return Probed{}, ctx.Err()
		}
		return Probed{}, err
	}
	if found.open == nil {
		return Probed{Bytes: Unknown, HLS: true, Extension: "ts"}, nil
	}
	defer found.open.close()
	extension := extensionOf(stream.URL)
	if extension == "" {
		extension = extensionOf(found.open.url())
	}
	if extension == "" {
		kind, _, _ := strings.Cut(found.open.header("Content-Type"), ";")
		extension = extensionsByType[strings.ToLower(strings.TrimSpace(kind))]
	}
	return Probed{Bytes: found.open.total, Extension: extension}, nil
}

// extensionOf is the extension an address ends in, if it is one a film or a
// track has.
func extensionOf(address string) string {
	address, _, _ = strings.Cut(address, "?")
	address, _, _ = strings.Cut(address, "#")
	name := address[strings.LastIndexByte(address, '/')+1:]
	dot := strings.LastIndexByte(name, '.')
	if dot < 0 {
		return ""
	}
	extension := strings.ToLower(name[dot+1:])
	if strings.Contains(" "+knownExtensions+" ", " "+extension+" ") && extension != "" {
		return extension
	}
	return ""
}

const knownExtensions = "mkv mp4 m4v avi ts mov mpg mpeg wmv flv webm mp3 m4a flac"

var extensionsByType = map[string]string{
	"video/mp4":        "mp4",
	"video/x-matroska": "mkv",
	"video/mp2t":       "ts",
	"video/x-msvideo":  "avi",
	"video/quicktime":  "mov",
	"video/webm":       "webm",
	"video/mpeg":       "mpg",
	"audio/mpeg":       "mp3",
}
