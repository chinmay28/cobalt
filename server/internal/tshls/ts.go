package tshls

import "time"

// A transport stream is packets of packetSize bytes. Each starts with
// syncByte and says in its header which of the streams it carries a piece of:
// that stream's PID.
const (
	packetSize = 188
	syncByte   = 0x47

	// pidPAT carries the programme association table: which PID each
	// programme's map is on.
	pidPAT = 0x0000
	// pidNone is the PID of padding, and the PID a programme map names when it
	// has no clock.
	pidNone = 0x1FFF

	// clockHz is what a PTS and a DTS count in, and clockWrap is where their
	// 33 bits wrap: every 26 and a half hours.
	clockHz   = 90000
	clockWrap = 1 << 33
)

func pidOf(p []byte) uint16 { return uint16(p[1]&0x1F)<<8 | uint16(p[2]) }

// damaged says the packet was marked, on its way here, as not to be trusted.
func damaged(p []byte) bool { return p[1]&0x80 != 0 }

// startsUnit says a PES packet or a table section starts in p.
func startsUnit(p []byte) bool { return p[1]&0x40 != 0 }

// payloadOf is the part of a packet after its header and adaptation field;
// nil if it has none, or has one that is scrambled and so says nothing.
func payloadOf(p []byte) []byte {
	if p[3]&0x10 == 0 || p[3]&0xC0 != 0 {
		return nil
	}
	at := 4
	if p[3]&0x20 != 0 {
		at += 1 + int(p[4])
	}
	if at >= packetSize {
		return nil
	}
	return p[at:]
}

// adaptation is the flags of a packet's adaptation field; 0 if it has none.
func adaptation(p []byte) byte {
	if p[3]&0x20 == 0 || p[4] == 0 {
		return 0
	}
	return p[5]
}

// afRandomAccess, among the flags of an adaptation field, says a decoder may
// start at this packet.
const afRandomAccess = 0x40

// pesClock is when the PES packet that starts in this payload is to be
// decoded: its DTS, or its PTS when it has no other, which is the same thing.
// False when the payload does not start a PES packet with a time on it.
func pesClock(payload []byte) (int64, bool) {
	if len(payload) < 14 || payload[0] != 0 || payload[1] != 0 || payload[2] != 1 {
		return 0, false
	}
	// Only streams with the optional PES header: video, audio, private 1 and
	// the extended ids.
	if id := payload[3]; !(id >= 0xC0 && id <= 0xEF) && id != 0xBD && id != 0xFD {
		return 0, false
	}
	if payload[6]&0xC0 != 0x80 {
		return 0, false
	}
	switch payload[7] >> 6 {
	case 2:
		return readClock(payload[9:]), true
	case 3:
		if len(payload) < 19 {
			return 0, false
		}
		return readClock(payload[14:]), true
	}
	return 0, false
}

// readClock reads the 33 bits of a PTS or DTS from its five bytes.
func readClock(b []byte) int64 {
	return int64(b[0]>>1&0x07)<<30 | int64(b[1])<<22 | int64(b[2]>>1)<<15 | int64(b[3])<<7 | int64(b[4]>>1)
}

// clockDiff is how far it is from one clock reading to a later one, the short
// way round the wrap: negative when "to" is the earlier.
func clockDiff(to, from int64) int64 {
	d := (to - from) & (clockWrap - 1)
	if d >= clockWrap/2 {
		d -= clockWrap
	}
	return d
}

// ticksOf is a length of time in 90 kHz ticks, and durationOf a number of
// ticks as a length of time.
func ticksOf(d time.Duration) int64 { return int64(d) * 9 / 100000 }

func durationOf(ticks int64) time.Duration {
	return time.Duration(ticks/clockHz)*time.Second + time.Duration(ticks%clockHz)*time.Second/clockHz
}
