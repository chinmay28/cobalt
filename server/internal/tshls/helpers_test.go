package tshls

import (
	"bytes"
	"encoding/binary"
	"os"
	"testing"
	"time"
)

// What the tests know about the clips comes from ffprobe, not from this
// package: where each key frame's first packet lies in the file and what DTS
// it has (ffprobe -select_streams v -show_entries packet=dts,flags,pos), and
// the DTS of the first and last picture.
//
// Where pictures are sent out of the order they are shown in, the key frames'
// DTS need not be as evenly spaced as the key frames are shown: an encoder
// may send the first of them less far ahead of its time than the rest. The
// clips in HEVC and MPEG-2 are like that, so their keys are written out.

type key struct {
	pos int   // byte offset in the file of the packet the picture starts in
	dts int64 // 90 kHz
}

type clip struct {
	name string
	path string
	// pmt, video and audio are PIDs; kind is the video's stream type. A clip
	// without video has video 0.
	pmt, video, audio uint16
	kind              byte
	// keys are the places a segment may start: the key frames of a clip with
	// video, the PES packets of one without.
	keys []key
	// last is the DTS of the last picture (or PES packet), and step how long
	// each lasts.
	last, step int64
}

// length is how long the clip plays, in ticks: first picture to the end of
// the last.
func (c clip) length() int64 { return c.last - c.keys[0].dts + c.step }

func every(first int64, step int64, pos ...int) []key {
	keys := make([]key, len(pos))
	for i, p := range pos {
		keys[i] = key{p, first + int64(i)*step}
	}
	return keys
}

var (
	// H.264 Main and AAC, 25 pictures a second, no B-frames, a key frame every
	// 1.6 s, 6.4 s long.
	channel = clip{
		name: "channel", path: "../fakeportal/media/channel.ts",
		pmt: 0x1000, video: 0x100, audio: 0x101, kind: kindH264,
		keys: every(127920, 144000, 564, 28576, 56400, 85728),
		last: 700320, step: 3600,
	}
	// HEVC with B-frames and AAC, a key frame every 1.2 s, 4.8 s long. By DTS
	// the second key frame is 1.12 s after the first, and the last group that
	// much longer.
	hevc = clip{
		name: "hevc", path: "testdata/hevc.ts",
		pmt: 0x1000, video: 0x100, audio: 0x101, kind: kindHEVC,
		keys: []key{{564, 126000}, {22372, 226800}, {50948, 334800}, {78772, 442800}},
		last: 554400, step: 3600,
	}
	// MPEG-2 video with B-frames and MP2 sound, on PIDs of its own, 3.6 s
	// long. A key frame every 0.6 s, but by DTS the second is 0.52 s after the
	// first; the seventh is the last picture but one.
	mpeg2 = clip{
		name: "mpeg2", path: "testdata/mpeg2.ts",
		pmt: 0x800, video: 0x200, audio: 0x201, kind: kindMPEG2Video,
		keys: []key{{564, 126000}, {26508, 172800}, {53768, 226800}, {73508, 280800}, {94376, 334800}, {115244, 388800}, {132540, 442800}},
		last: 446400, step: 3600,
	}
	// H.264 with B-frames, so that pictures are sent out of the order they
	// are shown in; a key frame every second, 5 s long.
	bframes = clip{
		name: "bframes", path: "testdata/bframes.ts",
		pmt: 0x1000, video: 0x100, audio: 0x101, kind: kindH264,
		keys: every(126000, 90000, 564, 18236, 38916, 57904, 80088),
		last: 572400, step: 3600,
	}
	// H.264 at 5 pictures a second with one key frame, the first, in 13 s.
	longgop = clip{
		name: "longgop", path: "testdata/longgop.ts",
		pmt: 0x1000, video: 0x100, audio: 0x101, kind: kindH264,
		keys: every(126000, 0, 564),
		last: 1278000, step: 18000,
	}
	// AAC alone: 18 PES packets of 15 frames each, about a third of a second,
	// but the last, which is shorter.
	radio = clip{
		name: "radio", path: "testdata/audio.ts",
		pmt: 0x1000, audio: 0x100,
		keys: []key{
			{564, 126000}, {3948, 155257}, {7708, 186604}, {11092, 217951}, {14664, 247208}, {18048, 278555},
			{21620, 309902}, {25192, 341249}, {28764, 372596}, {32148, 403943}, {35720, 435290}, {39104, 466637},
			{42676, 497984}, {46060, 529331}, {49632, 560678}, {53016, 592025}, {56588, 623372}, {59972, 654719},
		},
		last: 654719, step: 31347,
	}
	videoClips = []clip{channel, hevc, mpeg2, bframes}
)

func (c clip) read(t testing.TB) []byte {
	t.Helper()
	b, err := os.ReadFile(c.path)
	if err != nil {
		t.Fatal(err)
	}
	if len(b)%packetSize != 0 {
		t.Fatalf("%s is not whole packets", c.path)
	}
	return b
}

// cuts is where the clip is to be cut for a target: at the first key at or
// after target from the last cut. It returns indexes into keys.
func (c clip) cuts(target time.Duration) []int {
	cuts := []int{0}
	for i, k := range c.keys {
		if k.dts-c.keys[cuts[len(cuts)-1]].dts >= ticksOf(target)-slack {
			cuts = append(cuts, i)
		}
	}
	return cuts
}

// segmentAll writes data to a new Segmenter chunk bytes at a time (all at
// once when chunk is 0), closes it, and returns what it emitted.
func segmentAll(t testing.TB, data []byte, o Options, chunk int) []Segment {
	t.Helper()
	var out []Segment
	s := NewSegmenter(o, func(seg Segment) {
		if seg.Seq != uint64(len(out)) {
			t.Errorf("segment %d emitted as number %d", len(out), seg.Seq)
		}
		if len(seg.Data) == 0 || len(seg.Data)%packetSize != 0 {
			t.Errorf("segment %d is %d bytes: not whole packets", seg.Seq, len(seg.Data))
		}
		for at := 0; at < len(seg.Data); at += packetSize {
			if seg.Data[at] != syncByte {
				t.Errorf("segment %d: no sync byte at %d", seg.Seq, at)
				break
			}
		}
		out = append(out, seg)
	})
	if chunk <= 0 {
		chunk = len(data)
	}
	for at := 0; at < len(data); at += chunk {
		piece := data[at:min(at+chunk, len(data))]
		if n, err := s.Write(piece); n != len(piece) || err != nil {
			t.Fatalf("Write = %d, %v; want %d, nil", n, err, len(piece))
		}
	}
	if err := s.Close(); err != nil {
		t.Fatalf("Close: %v", err)
	}
	return out
}

// tablesOf is the run of table packets a segment begins with: those on PID 0
// and on the PMT PIDs given.
func tablesOf(data []byte, pmt ...uint16) []byte {
	at := 0
packets:
	for ; at < len(data); at += packetSize {
		pid := pidOf(data[at:])
		if pid == pidPAT {
			continue
		}
		for _, p := range pmt {
			if pid == p {
				continue packets
			}
		}
		break
	}
	return data[:at]
}

// stream is the segments on end with the tables at their heads taken off:
// what of the input came out.
func stream(segs []Segment, pmt ...uint16) []byte {
	var out []byte
	for _, s := range segs {
		out = append(out, s.Data[len(tablesOf(s.Data, pmt...)):]...)
	}
	return out
}

func total(segs []Segment) time.Duration {
	var sum time.Duration
	for _, s := range segs {
		sum += s.Duration
	}
	return sum
}

// ticks is how long the segments last in all, in the 90 kHz ticks the stream
// counts in. A tick is not a whole number of nanoseconds, so each Duration is
// rounded down to one, and their sum may be short of the whole's by one for
// each: counted in ticks, it is exact.
func ticks(segs []Segment) int64 {
	var sum int64
	for _, s := range segs {
		sum += (int64(s.Duration)*9 + 50000) / 100000
	}
	return sum
}

func durations(segs []Segment) []time.Duration {
	out := make([]time.Duration, len(segs))
	for i, s := range segs {
		out[i] = s.Duration
	}
	return out
}

func sameSegments(t *testing.T, got, want []Segment) {
	t.Helper()
	if len(got) != len(want) {
		t.Fatalf("%d segments, want %d", len(got), len(want))
	}
	for i := range want {
		g, w := got[i], want[i]
		if g.Seq != w.Seq || g.Duration != w.Duration || g.Discontinuity != w.Discontinuity || !bytes.Equal(g.Data, w.Data) {
			t.Errorf("segment %d: seq %d, %v, discontinuity %v, %d bytes; want seq %d, %v, discontinuity %v, %d bytes (same bytes: %v)",
				i, g.Seq, g.Duration, g.Discontinuity, len(g.Data), w.Seq, w.Duration, w.Discontinuity, len(w.Data), bytes.Equal(g.Data, w.Data))
		}
	}
}

// near says two lengths of time are within tolerance of each other.
func near(a, b, tolerance time.Duration) bool { return a-b <= tolerance && b-a <= tolerance }

// keyPicture is the test's own, cruder idea of an access point: the packet
// has, somewhere in it, a start code followed by what the codec begins a key
// picture with.
func keyPicture(kind byte, packet []byte) bool {
	for i := 4; i+3 < len(packet); i++ {
		if packet[i] != 0 || packet[i+1] != 0 || packet[i+2] != 1 {
			continue
		}
		switch b := packet[i+3]; kind {
		case kindH264:
			if b == 0x67 || b == 0x65 || b == 0x27 || b == 0x25 {
				return true
			}
		case kindHEVC:
			if b == 0x40 || b == 0x42 || b>>1 >= 16 && b>>1 <= 21 {
				return true
			}
		case kindMPEG2Video:
			if b == 0xB3 {
				return true
			}
		}
	}
	return false
}

// unitStarts is where in a stream the packets lie in which a PES packet of
// pid starts.
func unitStarts(data []byte, pid uint16) []int {
	var at []int
	for i := 0; i+packetSize <= len(data); i += packetSize {
		if pidOf(data[i:]) == pid && startsUnit(data[i:]) {
			at = append(at, i)
		}
	}
	return at
}

// afPCR, among the flags of an adaptation field, says it carries a programme
// clock reference; pcrOf is that, in 90 kHz ticks: the finer part, which
// counts 27 MHz, is left off.
const afPCR = 0x10

func pcrOf(p []byte) (int64, bool) {
	if adaptation(p)&afPCR == 0 || p[4] < 7 {
		return 0, false
	}
	return int64(p[6])<<25 | int64(p[7])<<17 | int64(p[8])<<9 | int64(p[9])<<1 | int64(p[10]>>7), true
}

// shifted is a stream with every clock in it (PCR, PTS, DTS) moved on by
// shift ticks, wrapping where they wrap.
func shifted(data []byte, shift int64) []byte {
	out := bytes.Clone(data)
	for at := 0; at+packetSize <= len(out); at += packetSize {
		p := out[at : at+packetSize]
		if pcr, ok := pcrOf(p); ok {
			pcr = (pcr + shift) & (clockWrap - 1)
			binary.BigEndian.PutUint32(p[6:], uint32(pcr>>1))
			p[10] = p[10]&0x7F | byte(pcr&1)<<7
		}
		payload := payloadOf(p)
		if !startsUnit(p) || len(payload) < 14 || payload[0] != 0 || payload[1] != 0 || payload[2] != 1 {
			continue
		}
		switch payload[7] >> 6 {
		case 3:
			writeClock(payload[14:], (readClock(payload[14:])+shift)&(clockWrap-1))
			fallthrough
		case 2:
			writeClock(payload[9:], (readClock(payload[9:])+shift)&(clockWrap-1))
		}
	}
	return out
}

// writeClock writes a PTS or DTS over one, leaving the marker bits alone.
func writeClock(b []byte, v int64) {
	b[0] = b[0]&0xF1 | byte(v>>30&0x07)<<1
	b[1] = byte(v >> 22)
	b[2] = b[2]&0x01 | byte(v>>15&0x7F)<<1
	b[3] = byte(v >> 7)
	b[4] = b[4]&0x01 | byte(v&0x7F)<<1
}

// builder makes a transport stream by hand, for the cases no clip has.
type builder struct {
	out      []byte
	counters map[uint16]byte
}

// packet adds one packet of pid: a header, an adaptation field if flags or a
// PCR (when pcr >= 0) or padding call for one, and as much of payload as then
// fits. It returns the rest of payload.
func (b *builder) packet(pid uint16, start bool, flags byte, pcr int64, payload []byte) []byte {
	if b.counters == nil {
		b.counters = map[uint16]byte{}
	}
	p := make([]byte, 0, packetSize)
	p = append(p, syncByte, byte(pid>>8), byte(pid), 0x10|b.counters[pid])
	b.counters[pid] = (b.counters[pid] + 1) & 0x0F
	if start {
		p[1] |= 0x40
	}
	var field []byte
	if flags != 0 || pcr >= 0 {
		field = []byte{flags}
		if pcr >= 0 {
			field[0] |= afPCR
			field = append(field, byte(pcr>>25), byte(pcr>>17), byte(pcr>>9), byte(pcr>>1), byte(pcr&1)<<7|0x7E, 0)
		}
	}
	room := packetSize - 4
	if field != nil {
		room -= 1 + len(field)
	}
	n := min(room, len(payload))
	if pad := room - n; pad > 0 {
		if field == nil {
			// The length byte itself is one byte of padding; a flags byte, if
			// there is room for one, is another.
			pad--
			if pad > 0 {
				field = []byte{0}
				pad--
			} else {
				field = []byte{}
			}
		}
		field = append(field, bytes.Repeat([]byte{0xFF}, pad)...)
	}
	if field != nil {
		p[3] |= 0x20
		p = append(p, byte(len(field)))
		p = append(p, field...)
	}
	p = append(p, payload[:n]...)
	if len(p) != packetSize {
		panic("builder: a packet of the wrong size")
	}
	b.out = append(b.out, p...)
	return payload[n:]
}

// section adds a table section on pid, over as many packets as it takes.
func (b *builder) section(pid uint16, section []byte) {
	payload := append([]byte{0}, section...)
	for start := true; len(payload) > 0; start = false {
		n := min(len(payload), packetSize-4)
		piece := append(bytes.Clone(payload[:n]), bytes.Repeat([]byte{0xFF}, packetSize-4-n)...)
		payload = payload[n:]
		b.packet(pid, start, 0, -1, piece)
	}
}

// pes adds a PES packet on pid, over as many packets as it takes. dts < 0
// means it has a PTS only. flags and pcr go on its first packet.
func (b *builder) pes(pid uint16, id byte, pts, dts int64, flags byte, pcr int64, es []byte) {
	header := []byte{0, 0, 1, id, 0, 0, 0x80, 0x80, 5, 0x21, 0, 1, 0, 1}
	if dts >= 0 {
		header[7], header[8], header[9] = 0xC0, 10, 0x31
		header = append(header, 0x11, 0, 1, 0, 1)
		writeClock(header[14:], dts)
	}
	writeClock(header[9:], pts)
	rest := b.packet(pid, true, flags, pcr, append(header, es...))
	for len(rest) > 0 {
		rest = b.packet(pid, false, 0, -1, rest)
	}
}

// null adds a padding packet.
func (b *builder) null() {
	b.packet(pidNone, false, 0, -1, bytes.Repeat([]byte{0xFF}, packetSize-4))
}

// withCRC finishes a section: its length, which is of everything after the
// length and so counts the checksum, and then the checksum.
func withCRC(section []byte) []byte {
	n := len(section) - 3 + 4
	section[1] = section[1]&0xF0 | byte(n>>8)
	section[2] = byte(n)
	return binary.BigEndian.AppendUint32(section, crc32MPEG(section))
}

// patSection is a PAT listing programmes: each a number and the PID of its
// PMT.
func patSection(version byte, programmes ...[2]uint16) []byte {
	s := []byte{tablePAT, 0xB0, 0, 0, 1, 0xC1 | version<<1, 0, 0}
	for _, p := range programmes {
		s = append(s, byte(p[0]>>8), byte(p[0]), 0xE0|byte(p[1]>>8), byte(p[1]))
	}
	return withCRC(s)
}

type elementary struct {
	kind        byte
	pid         uint16
	descriptors []byte
}

// pmtSection is the PMT of programme number.
func pmtSection(number uint16, version byte, pcr uint16, streams ...elementary) []byte {
	s := []byte{tablePMT, 0xB0, 0, byte(number >> 8), byte(number), 0xC1 | version<<1, 0, 0, 0xE0 | byte(pcr>>8), byte(pcr), 0xF0, 0}
	for _, e := range streams {
		s = append(s, e.kind, 0xE0|byte(e.pid>>8), byte(e.pid), 0xF0|byte(len(e.descriptors)>>8), byte(len(e.descriptors)))
		s = append(s, e.descriptors...)
	}
	return withCRC(s)
}

// Elementary stream bytes that look enough like pictures: an access unit
// delimiter and then, for a key picture, parameter sets and an IDR slice,
// and for any other, a plain slice.
var (
	h264Key   = append([]byte{0, 0, 0, 1, 0x09, 0xF0, 0, 0, 0, 1, 0x67, 0x4D, 0x40, 0x1E, 0, 0, 0, 1, 0x68, 0xEE, 0x3C, 0x80, 0, 0, 1, 0x65, 0x88}, bytes.Repeat([]byte{0xA5}, 300)...)
	h264Delta = append([]byte{0, 0, 0, 1, 0x09, 0xF0, 0, 0, 1, 0x41, 0x9A}, bytes.Repeat([]byte{0x5A}, 200)...)
)

// The PIDs of the builder's programmes.
const (
	madePMT   = 0x0100
	madeVideo = 0x0101
	madeAudio = 0x0102
)

// tables adds a PAT and the PMT of a programme of H.264 and AAC.
func (b *builder) tables() {
	b.section(pidPAT, patSection(0, [2]uint16{1, madePMT}))
	b.section(madePMT, pmtSection(1, 0, madeVideo, elementary{kind: kindH264, pid: madeVideo}, elementary{kind: 0x0F, pid: madeAudio}))
}

// picture adds a picture at time t, a key picture or not, with a PCR on it.
func (b *builder) picture(t int64, isKey bool) {
	es := h264Delta
	if isKey {
		es = h264Key
	}
	b.pes(madeVideo, 0xE0, t, -1, 0, t, es)
}

// sound adds a PES packet of sound at time t.
func (b *builder) sound(t int64) {
	b.pes(madeAudio, 0xC0, t, -1, 0, -1, bytes.Repeat([]byte{0x33}, 150))
}
