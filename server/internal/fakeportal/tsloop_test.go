package fakeportal

import (
	"bytes"
	"testing"
)

func TestClocksAreReadAsWritten(t *testing.T) {
	for _, v := range []int64{0, 1, 127920, 1<<33 - 1, 0x1_2345_6789} {
		b := []byte{0x21, 0x00, 0x01, 0x00, 0x01} // a PTS of 0, markers set
		writeClock(b, v)
		if got := readClock(b); got != v {
			t.Errorf("wrote %d, read %d", v, got)
		}
		if b[0]&0xF1 != 0x21 || b[2]&1 != 1 || b[4]&1 != 1 {
			t.Errorf("writing %d disturbed the marker bits: % x", v, b)
		}
	}
}

// The clip, three times round, is one stream: each stream's clock only ever
// moves on, by a frame at a time, and no packet counter skips.
func TestTheClipGoesOnAsOneStream(t *testing.T) {
	loop := newTSLoop(channelClip)
	if loop.span < 6*90000 || loop.span > 7*90000 {
		t.Fatalf("the clip is %d ticks long; it was made about 6.4 s", loop.span)
	}
	if !bytes.Equal(loop.round(0), loop.clip) {
		t.Fatal("the first time round is not the clip as it stands")
	}
	var stream []byte
	for n := 0; n < 3; n++ {
		stream = append(stream, loop.round(n)...)
	}

	const picture = 256 // ffmpeg's first elementary stream
	lastDTS := map[uint16]int64{}
	lastCounter := map[uint16]int{}
	frames := map[uint16]int{}
	var lastPCR int64 = -1
	for at := 0; at < len(stream); at += tsPacket {
		p := stream[at : at+tsPacket]
		if p[0] != tsSync {
			t.Fatalf("packet at %d does not start with a sync byte", at)
		}
		pid := pidOf(p)
		if p[3]&0x10 != 0 {
			counter := int(p[3] & 0x0F)
			if last, ok := lastCounter[pid]; ok && counter != (last+1)&0x0F {
				t.Fatalf("PID %d: counter %d follows %d at byte %d", pid, counter, last, at)
			}
			lastCounter[pid] = counter
		}
		if pcr := pcrAt(p); pcr >= 0 {
			base := int64(p[pcr])<<25 | int64(p[pcr+1])<<17 | int64(p[pcr+2])<<9 | int64(p[pcr+3])<<1 | int64(p[pcr+4]>>7)
			if base <= lastPCR {
				t.Fatalf("the programme clock went back, from %d to %d, at byte %d", lastPCR, base, at)
			}
			lastPCR = base
		}
		if _, dts := pesClocks(p); dts >= 0 {
			v := readClock(p[dts:])
			if last, ok := lastDTS[pid]; ok {
				if v <= last {
					t.Fatalf("PID %d: clock went back, from %d to %d, at byte %d", pid, last, v, at)
				}
				// Sound has a clock every dozen frames or so; the picture
				// has one a frame, 3600 ticks apart, round after round.
				if v-last > 90000/2 {
					t.Fatalf("PID %d: a gap of %d ticks at byte %d", pid, v-last, at)
				}
				if pid == picture && v-last != 3600 {
					t.Fatalf("picture: a frame %d ticks after the last, at byte %d", v-last, at)
				}
			}
			lastDTS[pid] = v
			frames[pid]++
		}
	}
	if len(frames) != 2 {
		t.Fatalf("found %d streams with clocks, want picture and sound", len(frames))
	}
	if frames[picture] != 3*160 {
		t.Errorf("%d pictures in three rounds, want 480", frames[picture])
	}
}
