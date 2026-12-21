package tshls

// verdict is what the start of a picture says about whether a decoder may
// begin there.
type verdict int

const (
	// undecided: nothing in the bytes so far says either way.
	undecided verdict = iota
	accessPoint
	notAccessPoint
)

// scanLimit is how much of a picture's PES packet is looked through for the
// signs of an access point: eight packets' worth. The signs come first in a
// picture, before the picture's own data, with at most a few notes to the
// decoder in front of them.
const scanLimit = 8 * (packetSize - 4)

// judge looks at the beginning of a video PES packet, header and all, for the
// signs that a decoder may start at the picture in it:
//
//   - H.264: an IDR slice (NAL unit type 5) or a sequence parameter set (7),
//     which an encoder sends in front of every picture that may be joined at;
//   - HEVC: an IRAP slice (16 to 23), or a video or sequence parameter set
//     (32, 33);
//   - MPEG-1 and MPEG-2: a sequence header (start code 00 00 01 B3).
//
// Each of these follows a start code, 00 00 01, which the codecs keep from
// turning up anywhere else; a fourth leading zero, where there is one, is
// only padding in front of that. The first slice of a picture that is none of
// the above settles it the other way: what is looked for comes before the
// slices. Until one or the other is seen the answer is undecided, and more of
// the packet may be asked for.
func judge(kind byte, pes []byte) verdict {
	if len(pes) < 9 {
		return undecided
	}
	if pes[0] != 0 || pes[1] != 0 || pes[2] != 1 {
		return notAccessPoint
	}
	// The PES header says how long it is itself; the picture follows it.
	es := 9 + int(pes[8])
	if es > len(pes) {
		return undecided
	}
	zeros := 0
	for i := es; i < len(pes)-1; i++ {
		switch b := pes[i]; {
		case b == 0:
			zeros++
			continue
		case b == 1 && zeros >= 2:
			if v := judgeUnit(kind, pes[i+1]); v != undecided {
				return v
			}
		}
		zeros = 0
	}
	return undecided
}

// judgeUnit is what the byte after a start code says.
func judgeUnit(kind, b byte) verdict {
	switch kind {
	case kindH264:
		if b&0x80 != 0 {
			return undecided
		}
		switch t := b & 0x1F; {
		case t == 5 || t == 7:
			return accessPoint
		case t >= 1 && t <= 4:
			return notAccessPoint
		}
	case kindHEVC:
		if b&0x80 != 0 {
			return undecided
		}
		switch t := b >> 1 & 0x3F; {
		case t >= 16 && t <= 23, t == 32, t == 33:
			return accessPoint
		case t <= 15:
			return notAccessPoint
		}
	case kindMPEG1Video, kindMPEG2Video:
		switch {
		case b == 0xB3:
			return accessPoint
		case b <= 0xAF:
			// A picture header, or a slice of one.
			return notAccessPoint
		}
	}
	return undecided
}
