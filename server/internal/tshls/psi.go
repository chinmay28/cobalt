package tshls

import "bytes"

// A stream says what is in it with two tables. The PAT, on PID 0, lists the
// programmes and the PID each one's PMT is on; a PMT lists the programme's
// elementary streams: a kind and a PID for each. A table is sent as a
// section, which starts in a packet marked as starting one and, when it is
// longer than a packet, runs on through the next packets of that PID.

// sections puts the sections sent on one PID back together.
type sections struct {
	// open says a section has begun and is not yet whole.
	open bool
	// counter is the continuity counter of the last packet looked at.
	counter byte
	buf     []byte
	// packets is the packets that have carried the section in buf.
	packets []byte
}

// feed takes the PID's next packet, and calls got with every section that it
// completes and the packets that section came in. Neither slice is got's to
// keep.
func (r *sections) feed(p []byte, got func(section, packets []byte)) {
	payload := payloadOf(p)
	if len(payload) == 0 {
		return
	}
	counter := p[3] & 0x0F
	if !startsUnit(p) && r.open && counter == r.counter {
		// The same packet sent twice, as it may be.
		return
	}
	follows := r.open && counter == (r.counter+1)&0x0F
	r.counter = counter
	if !startsUnit(p) {
		if !follows {
			// A packet was lost, and part of the section with it.
			r.open = false
			return
		}
		r.packets = append(r.packets, p...)
		r.take(payload, got)
		return
	}
	// The first byte says how much of this payload still belongs to the
	// section before.
	before := int(payload[0])
	payload = payload[1:]
	if before > len(payload) {
		r.open = false
		return
	}
	if follows {
		r.packets = append(r.packets, p...)
		r.take(payload[:before], got)
	}
	payload = payload[before:]
	// Sections may follow one another in a packet; 0xFF is the padding after
	// the last.
	for r.open = false; len(payload) > 0 && payload[0] != 0xFF; {
		r.open = true
		r.buf = r.buf[:0]
		r.packets = append(r.packets[:0], p...)
		payload = r.take(payload, got)
	}
}

// take adds b to the section being read, hands the section over if that
// completes it, and returns what of b is left.
func (r *sections) take(b []byte, got func(section, packets []byte)) []byte {
	// A section's first three bytes say how long it is.
	if n := min(3-len(r.buf), len(b)); n > 0 {
		r.buf = append(r.buf, b[:n]...)
		b = b[n:]
	}
	if len(r.buf) < 3 {
		return nil
	}
	whole := 3 + (int(r.buf[1]&0x0F)<<8 | int(r.buf[2]))
	n := min(whole-len(r.buf), len(b))
	r.buf = append(r.buf, b[:n]...)
	if len(r.buf) == whole {
		r.open = false
		got(r.buf, r.packets)
	}
	return b[n:]
}

const (
	tablePAT = 0x00
	tablePMT = 0x02
)

// table checks that a section is the table asked for, whole, unharmed (its
// last four bytes are a checksum of the rest) and in force rather than
// announced for later, and returns what lies between its header and its
// checksum.
func table(section []byte, id byte) ([]byte, bool) {
	if len(section) < 12 || section[0] != id || section[1]&0x80 == 0 || section[5]&0x01 == 0 {
		return nil, false
	}
	if crc32MPEG(section) != 0 {
		return nil, false
	}
	return section[8 : len(section)-4], true
}

// tableProgramme is the programme a PMT section is the map of.
func tableProgramme(section []byte) uint16 { return uint16(section[3])<<8 | uint16(section[4]) }

// parsePAT reads the first programme out of a PAT: its number and the PID its
// PMT is on. Programme 0 is not one: it names the network's own table.
func parsePAT(section []byte) (number, pmt uint16, ok bool) {
	body, ok := table(section, tablePAT)
	if !ok || section[6] != 0 {
		return 0, 0, false
	}
	for ; len(body) >= 4; body = body[4:] {
		if number = uint16(body[0])<<8 | uint16(body[1]); number != 0 {
			return number, uint16(body[2]&0x1F)<<8 | uint16(body[3]), true
		}
	}
	return 0, 0, false
}

// programme is what a PMT says of a programme, as far as cutting it needs.
type programme struct {
	// streams is the PCR's PID and then each stream's kind and PID, as bytes:
	// two programmes are made of the same streams when these are equal.
	streams []byte
	// video is the PID of the first video stream of a kind this package can
	// find the access points of, and kind is which; hasVideo says there is one.
	video    uint16
	kind     byte
	hasVideo bool
	// timed is the PID whose PES packets the programme is cut and timed by:
	// video if there is one, else the first audio stream, else the first
	// stream of any kind. hasTimed says there is one.
	timed    uint16
	hasTimed bool
}

// Stream kinds, as a PMT names them.
const (
	kindMPEG1Video = 0x01
	kindMPEG2Video = 0x02
	kindH264       = 0x1B
	kindHEVC       = 0x24
)

func isVideo(kind byte) bool {
	switch kind {
	case kindMPEG1Video, kindMPEG2Video, kindH264, kindHEVC:
		return true
	}
	return false
}

// isAudio tells sound by its kind, or, for the kind that only says "private
// data", by the descriptors that say what the data is: DVB's way of carrying
// AC-3, E-AC-3, DTS and AAC.
func isAudio(kind byte, descriptors []byte) bool {
	switch kind {
	case 0x03, 0x04, 0x0F, 0x11, 0x81, 0x87:
		return true
	case 0x06:
		for d := descriptors; len(d) >= 2 && 2+int(d[1]) <= len(d); d = d[2+int(d[1]):] {
			switch body := d[2 : 2+int(d[1])]; d[0] {
			case 0x6A, 0x7A, 0x7B, 0x7C:
				return true
			case 0x05:
				if bytes.HasPrefix(body, []byte("AC-3")) || bytes.HasPrefix(body, []byte("EAC3")) {
					return true
				}
			}
		}
	}
	return false
}

// parsePMT reads a PMT section.
func parsePMT(section []byte) (programme, bool) {
	body, ok := table(section, tablePMT)
	if !ok || len(body) < 4 {
		return programme{}, false
	}
	g := programme{streams: []byte{body[0] & 0x1F, body[1]}}
	body = body[min(4+(int(body[2]&0x0F)<<8|int(body[3])), len(body)):]
	var audio, first uint16
	var hasAudio, hasFirst bool
	for len(body) >= 5 {
		kind, pid := body[0], uint16(body[1]&0x1F)<<8|uint16(body[2])
		end := min(5+(int(body[3]&0x0F)<<8|int(body[4])), len(body))
		g.streams = append(g.streams, kind, body[1]&0x1F, body[2])
		switch {
		case isVideo(kind) && !g.hasVideo:
			g.video, g.kind, g.hasVideo = pid, kind, true
		case isAudio(kind, body[5:end]) && !hasAudio:
			audio, hasAudio = pid, true
		}
		if !hasFirst {
			first, hasFirst = pid, true
		}
		body = body[end:]
	}
	switch {
	case g.hasVideo:
		g.timed, g.hasTimed = g.video, true
	case hasAudio:
		g.timed, g.hasTimed = audio, true
	case hasFirst:
		g.timed, g.hasTimed = first, true
	}
	return g, true
}

// crc32MPEG is the checksum a table ends with: CRC-32 with the polynomial
// 0x04C11DB7, most significant bit first, starting from all ones and not
// inverted at the end. Over a table and its checksum together it comes to 0.
func crc32MPEG(b []byte) uint32 {
	crc := uint32(0xFFFFFFFF)
	for _, c := range b {
		crc = crc<<8 ^ crcTable[byte(crc>>24)^c]
	}
	return crc
}

var crcTable = func() (t [256]uint32) {
	for i := range t {
		c := uint32(i) << 24
		for range 8 {
			if c&0x80000000 != 0 {
				c = c<<1 ^ 0x04C11DB7
			} else {
				c <<= 1
			}
		}
		t[i] = c
	}
	return t
}()
