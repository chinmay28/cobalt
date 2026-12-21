package fakeportal

import "encoding/binary"

// A broadcast never ends, and the clip a test channel shows is a few seconds
// long. Sent again and again as it stands, its clocks would jump back at every
// repeat and its packet counters would skip, and a player would stall. tsLoop
// sends it as one stream that goes on: each time round, every clock in it
// (PCR, PTS, DTS) is moved on by the clip's length, and every packet counter
// carries on from where the last round left it.

const (
	tsPacket = 188
	tsSync   = 0x47
	// clockWrap is where a 33-bit, 90 kHz transport stream clock wraps.
	clockWrap = 1 << 33
)

type tsLoop struct {
	clip []byte
	// span is the clip's length in 90 kHz ticks.
	span int64
	// payloads is how many packets with a payload each PID has in the clip:
	// how far its counter moves in one round.
	payloads map[uint16]int
}

func newTSLoop(clip []byte) *tsLoop {
	l := &tsLoop{clip: clip[:len(clip)/tsPacket*tsPacket], payloads: map[uint16]int{}}
	type seen struct {
		first, second, last int64
		n                   int
	}
	clocks := map[uint16]*seen{}
	for at := 0; at < len(l.clip); at += tsPacket {
		p := l.clip[at : at+tsPacket]
		pid := pidOf(p)
		if p[3]&0x10 != 0 {
			l.payloads[pid]++
		}
		_, dts := pesClocks(p)
		if dts < 0 {
			continue
		}
		s := clocks[pid]
		if s == nil {
			s = &seen{first: readClock(p[dts:])}
			clocks[pid] = s
		}
		s.last = readClock(p[dts:])
		if s.n == 1 {
			s.second = s.last
		}
		s.n++
	}
	// The clip is as long as its picture: from the first frame to the end of
	// the last, which is as long as the first. The picture is the stream with
	// a clock on every frame; sound packs a dozen frames behind one clock, so
	// its last packet's length is anybody's guess.
	most := 0
	for _, s := range clocks {
		if s.n > most && s.n > 1 {
			most = s.n
			l.span = s.last - s.first + (s.second - s.first)
		}
	}
	return l
}

// round is the clip as it is sent the n-th time, counting from 0.
func (l *tsLoop) round(n int) []byte {
	out := append([]byte(nil), l.clip...)
	if n == 0 {
		return out
	}
	shift := int64(n) * l.span
	for at := 0; at < len(out); at += tsPacket {
		p := out[at : at+tsPacket]
		if p[3]&0x10 != 0 {
			counter := int(p[3]&0x0F) + n*l.payloads[pidOf(p)]
			p[3] = p[3]&0xF0 | byte(counter&0x0F)
		}
		if pcr := pcrAt(p); pcr >= 0 {
			base := int64(binary.BigEndian.Uint32(p[pcr:]))<<1 | int64(p[pcr+4]>>7)
			base = (base + shift) % clockWrap
			binary.BigEndian.PutUint32(p[pcr:], uint32(base>>1))
			p[pcr+4] = p[pcr+4]&0x7F | byte(base&1)<<7
		}
		pts, dts := pesClocks(p)
		if pts >= 0 {
			writeClock(p[pts:], (readClock(p[pts:])+shift)%clockWrap)
		}
		if dts >= 0 && dts != pts {
			writeClock(p[dts:], (readClock(p[dts:])+shift)%clockWrap)
		}
	}
	return out
}

func pidOf(p []byte) uint16 { return uint16(p[1]&0x1F)<<8 | uint16(p[2]) }

// payloadAt is where a packet's payload begins; -1 if it has none.
func payloadAt(p []byte) int {
	if p[3]&0x10 == 0 {
		return -1
	}
	at := 4
	if p[3]&0x20 != 0 {
		at += 1 + int(p[4])
	}
	if at >= tsPacket {
		return -1
	}
	return at
}

// pcrAt is where a packet's programme clock reference is; -1 if it has none.
func pcrAt(p []byte) int {
	if p[3]&0x20 == 0 || p[4] < 7 || p[5]&0x10 == 0 {
		return -1
	}
	return 6
}

// pesClocks is where the PTS and DTS of the PES packet starting in p are; -1
// for one it does not have. A packet with a PTS alone decodes when it shows:
// its DTS is its PTS.
func pesClocks(p []byte) (pts, dts int) {
	at := payloadAt(p)
	if p[1]&0x40 == 0 || at < 0 || at+14 > tsPacket {
		return -1, -1
	}
	if p[at] != 0 || p[at+1] != 0 || p[at+2] != 1 {
		return -1, -1
	}
	// Only streams with the optional PES header: video, audio, private 1.
	if id := p[at+3]; !(id >= 0xC0 && id <= 0xEF) && id != 0xBD {
		return -1, -1
	}
	switch p[at+7] >> 6 {
	case 2:
		return at + 9, at + 9
	case 3:
		if at+19 > tsPacket {
			return -1, -1
		}
		return at + 9, at + 14
	}
	return -1, -1
}

// readClock reads the 33 bits of a PTS or DTS from its five bytes.
func readClock(b []byte) int64 {
	return int64(b[0]>>1&0x07)<<30 | int64(b[1])<<22 | int64(b[2]>>1)<<15 | int64(b[3])<<7 | int64(b[4]>>1)
}

// writeClock writes them back, leaving the marker bits and the prefix alone.
func writeClock(b []byte, v int64) {
	b[0] = b[0]&0xF1 | byte(v>>30&0x07)<<1
	b[1] = byte(v >> 22)
	b[2] = b[2]&0x01 | byte(v>>15&0x7F)<<1
	b[3] = byte(v >> 7)
	b[4] = b[4]&0x01 | byte(v&0x7F)<<1
}
