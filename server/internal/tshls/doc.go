// Package tshls cuts a transport stream that goes on into the pieces of an
// HLS stream, as it arrives.
//
// Many channels come from a portal as one endless MPEG transport stream. An
// iPhone cannot play that: its browser has no Media Source Extensions for a
// page to feed. It does play HLS itself, and an HLS segment may be a piece of
// a transport stream. So the pieces are cut here: a Segmenter is written the
// stream and hands back segments, and a Live keeps the last few of them and
// writes the playlist that lists them.
//
// What it does not do: it decodes nothing and encodes nothing. A segment is a
// run of the stream's own packets, in the order they came, with a copy of the
// stream's tables put in front so that it can be read on its own. So the
// phone has to be able to decode what the channel sends: H.264 or HEVC
// pictures, and AAC, AC-3, E-AC-3 or MP3 sound. A channel in MPEG-2 video or
// MP2 sound is cut up just as well, and the phone will not play it; this
// package cannot tell the caller so, and does not try.
//
// Nor does it fetch or serve anything, start a goroutine, or look at a clock:
// what comes out depends only on the bytes that went in. The caller copies
// the stream into a Segmenter, Adds what it emits to a Live, and serves the
// Live's Playlist as application/vnd.apple.mpegurl and its Segments as
// video/mp2t:
//
//	live := tshls.NewLive(0)
//	seg := tshls.NewSegmenter(tshls.Options{}, live.Add)
//	_, err := io.Copy(seg, stream) // until the channel is closed
//	seg.Close()
//	live.End()
package tshls
