package fakeportal

import (
	_ "embed"
)

// What the fake portal's stream server sends: a few seconds of a test card
// with a tone, made once with ffmpeg and kept here, so a channel and a film
// really play. H.264 Main and AAC, which every browser reads.
//
//	testsrc 426x240 at 25 pictures a second, a 330 Hz tone, 6.4 s:
//	  channel.ts     as one transport stream (no B-frames, a key frame every 1.6 s)
//	  segment0-3.ts  the same as four HLS segments of 1.6 s
//	testsrc at 12.5 pictures a second, a 330 Hz tone, two minutes (long
//	enough to be left part-way and picked up again):
//	  film.mp4       an MP4 with its index at the front

//go:embed media/channel.ts
var channelClip []byte

//go:embed media/segment0.ts
var segment0 []byte

//go:embed media/segment1.ts
var segment1 []byte

//go:embed media/segment2.ts
var segment2 []byte

//go:embed media/segment3.ts
var segment3 []byte

//go:embed media/film.mp4
var filmClip []byte

var segments = [][]byte{segment0, segment1, segment2, segment3}

// segmentSeconds is how long each HLS segment lasts.
const segmentSeconds = 1.6
