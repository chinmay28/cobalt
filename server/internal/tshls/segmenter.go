package tshls

import (
	"io"
	"time"
)

// Segment is one piece of the stream that can be played on its own.
type Segment struct {
	// Seq numbers the segments of a stream: 0, 1, 2 and so on, in order.
	Seq uint64
	// Data is whole 188-byte packets. It begins with a PAT and the PMT, and
	// then the stream's own packets from a random access point on. Only a
	// segment that was cut because Options.Max or Options.MaxBytes ran out
	// begins, after its tables, with whatever came next.
	//
	// The slice is the receiver's: the Segmenter does not touch it again.
	Data []byte
	// Duration is how long the segment plays, by the stream's own clocks.
	Duration time.Duration
	// Discontinuity says the clocks jumped, or the programme became another,
	// before this segment: a player must not expect it to follow on from the
	// one before.
	Discontinuity bool
}

// Options is how long the segments are to be. The zero Options are the
// defaults.
type Options struct {
	// Target is how long a segment is let grow before it is cut: at the first
	// random access point at or after this much, give or take a hundredth of
	// a second. Two seconds when zero.
	//
	// A segment is as long as the stream makes it: one whose key frames come
	// every five seconds is cut into segments of five seconds.
	Target time.Duration
	// Max is how long a segment is let grow when no access point comes: it is
	// cut anyway at the first picture at or after this much. Ten seconds when
	// zero, and never less than Target.
	Max time.Duration
	// MaxBytes is how big a segment is let grow, tables and all, whatever the
	// clocks say: 16 MiB when zero. It is also the most the Segmenter holds.
	MaxBytes int
}

const (
	defaultTarget   = 2 * time.Second
	defaultMax      = 10 * time.Second
	defaultMaxBytes = 16 << 20

	// slack is how far short of Target a cut may fall. Clocks that have been
	// through a container that counts in milliseconds are ragged by about one,
	// and key frames two seconds apart must not be taken for 1.999 s apart and
	// so make segments of four.
	slack = clockHz / 100
	// jump is the furthest a clock may move from one PES packet to the next
	// and still be the same clock. Backwards it may not move at all.
	jump = 60 * clockHz
)

// Segmenter cuts a transport stream into segments. It is an io.Writer: write
// it the stream, in chunks of any size, and it calls emit with each segment as
// soon as the segment is whole, which is when the first packets of the next
// one have been written.
//
// The contract:
//
//   - Nothing is emitted until the stream has said what is in it (a PAT, and
//     the PMT of the first programme the PAT lists) and has reached a random
//     access point. A stream joined in the middle of a group of pictures
//     starts at the next group.
//   - From then on every packet written comes out, once, in order, in one
//     segment or the next. Nothing is dropped, changed or moved; all that is
//     added is a copy of the PAT and PMT at the head of each segment.
//   - A programme with video (MPEG-1, MPEG-2, H.264, HEVC) is cut only where
//     a picture is a random access point; a programme without is cut where a
//     PES packet of its sound starts. Options says how often.
//   - A segment's Duration is measured on the clocks of the stream it is cut
//     by. When those jump, backwards or by more than a minute, or the PMT
//     changes what the programme is made of, the segment is ended at the next
//     access point however short it is, and the one after is marked
//     Discontinuity. The segment the break falls in is as long as the clocks
//     counted on either side of it.
//   - No segment is longer than Options.Max by more than a picture, unless
//     the clocks themselves skip that much; none is bigger than
//     Options.MaxBytes; and none is tables and nothing else.
//   - Input that does not begin at a packet's first byte, or loses its place,
//     is searched for the next three packets in a row; what lies between is
//     dropped.
//   - It holds no more than Options.MaxBytes of the stream, and what of a
//     Write could not yet be told to be a packet.
//
// A Segmenter starts no goroutines and reads no clock: emit is called from
// inside Write and Close, and must not call back into the Segmenter. It is not
// safe for use by more than one goroutine at a time.
type Segmenter struct {
	target, max int64 // in 90 kHz ticks
	fallback    time.Duration
	maxBytes    int
	emit        func(Segment)
	closed      bool

	// carry is the end of the last Write that was not a whole packet yet, or
	// could not yet be told to be one.
	carry  []byte
	synced bool

	pat, pmt sections
	// number and pmtPID are the first programme of the latest PAT and where
	// its PMT is; patPackets is that PAT. listening says there has been one.
	number, pmtPID uint16
	patPackets     []byte
	listening      bool
	// tables is what goes at the head of every segment: a PAT and the PMT it
	// points to, as they were last sent. nil until both have been. The PMT in
	// it is pmtPackets, which came on tablesPMT and said prog.
	tables     []byte
	pmtPackets []byte
	tablesPMT  uint16
	prog       programme

	// buf is the segment being filled, of which the first lead bytes are its
	// tables. Before the first segment has begun it holds only the PES packet
	// that may turn out to begin it.
	buf     []byte
	lead    int
	started bool
	seq     uint64
	// broken says the segment being filled follows a discontinuity; breaking,
	// that the next one will, and is to start at the first access point.
	broken, breaking bool

	// clock is the time on the last PES packet of the timed stream, step how
	// far that was from the one before, and elapsed the sum of those steps
	// since the segment being filled began.
	clock, step, elapsed int64
	hasClock             bool
	// estimated says the clock broke off somewhere in the segment being
	// filled: elapsed is then what it counted either side of the break.
	estimated bool

	// candidate is the last PES packet of the timed stream to start: the only
	// place the segment may still be cut. at is where it starts in buf, and
	// scan the start of the PES packet, kept while it has yet to show whether
	// it is an access point.
	candidate struct {
		open bool
		at   int
	}
	scan []byte
}

// NewSegmenter makes a Segmenter that calls emit for every finished segment,
// in order, from the goroutine that calls Write or Close.
func NewSegmenter(o Options, emit func(Segment)) *Segmenter {
	if o.Target <= 0 {
		o.Target = defaultTarget
	}
	if o.Max <= 0 {
		o.Max = defaultMax
	}
	if o.Max < o.Target {
		o.Max = o.Target
	}
	if o.MaxBytes <= 0 {
		o.MaxBytes = defaultMaxBytes
	}
	if emit == nil {
		emit = func(Segment) {}
	}
	return &Segmenter{
		target:   ticksOf(o.Target),
		max:      ticksOf(o.Max),
		fallback: o.Target,
		maxBytes: o.MaxBytes,
		emit:     emit,
		scan:     make([]byte, 0, scanLimit),
	}
}

// Write takes the next bytes of the stream. It always takes them all, and
// fails only after Close.
func (s *Segmenter) Write(p []byte) (int, error) {
	if s.closed {
		return 0, io.ErrClosedPipe
	}
	written := len(p)
	// What the last Write left over is made whole with the start of this one.
	// Three packets' worth is always enough to get somewhere.
	for len(s.carry) > 0 && len(p) > 0 {
		left := len(s.carry)
		n := min(len(p), 3*packetSize)
		s.carry = append(s.carry, p[:n]...)
		used := s.read(s.carry, false)
		if used >= left {
			// The leftover is dealt with: go on in p itself.
			p = p[used-left:]
			s.carry = s.carry[:0]
			break
		}
		p = p[n:]
		s.carry = s.carry[:copy(s.carry, s.carry[used:])]
	}
	if len(p) > 0 {
		// Nothing is left over: read the packets where they lie.
		s.carry = append(s.carry, p[s.read(p, false):]...)
	}
	return written, nil
}

// Close ends the stream: what is left is emitted as a last segment, however
// short. Closing twice is fine.
func (s *Segmenter) Close() error {
	if s.closed {
		return nil
	}
	s.closed = true
	s.read(s.carry, true)
	s.carry = nil
	if s.started && len(s.buf) > s.lead {
		// The last picture has no next one to be measured against: it is taken
		// to last as long as the one before it.
		if s.hasClock {
			s.elapsed += s.step
		}
		last := s.finish(len(s.buf))
		s.buf = nil
		s.emit(last)
	}
	s.buf = nil
	return nil
}

// read takes the whole packets at the front of b and returns how much of b
// that was; the rest is to be given again with more behind it. last says no
// more is coming, so what is there must do to judge by.
func (s *Segmenter) read(b []byte, last bool) int {
	at := 0
	for {
		if !s.synced {
			var ok bool
			if at, ok = findSync(b, at, last); !ok {
				return at
			}
			s.synced = true
		}
		if len(b)-at < packetSize {
			return at
		}
		if b[at] != syncByte {
			s.synced = false
			continue
		}
		s.packet(b[at : at+packetSize])
		at += packetSize
	}
}

// findSync looks from b[at] on for where packets begin: a sync byte with
// another one packet on and a third two packets on, as a transport stream is
// known by anywhere. It returns the place and true, or how much of b can be
// thrown away and false. The answer for any byte depends only on that byte
// and the two after it, so it does not depend on how the stream was chunked;
// at the stream's end, where those two may not exist, the ones that do are
// enough.
func findSync(b []byte, at int, last bool) (int, bool) {
	for ; at < len(b); at++ {
		if b[at] != syncByte {
			continue
		}
		second, third := at+packetSize, at+2*packetSize
		switch {
		case second < len(b) && b[second] != syncByte, third < len(b) && b[third] != syncByte:
			continue
		case third < len(b):
			return at, true
		case last:
			if second > len(b) {
				// Not even one whole packet.
				return len(b), false
			}
			return at, true
		}
		// It may be one; more of the stream will tell.
		return at, false
	}
	return at, false
}

// packet takes the stream's next packet.
func (s *Segmenter) packet(p []byte) {
	if !s.started && s.candidate.open && len(s.buf)+packetSize > s.maxBytes {
		// More than a segment may hold, and still no telling whether it could
		// begin one: it does not.
		s.candidate.open = false
		s.buf = s.buf[:0]
	}
	if damaged(p) {
		// Not to be believed, PID included; carried all the same, for a
		// decoder to make of it what it can.
		s.keep(p)
		return
	}
	pid := pidOf(p)
	switch {
	case pid == pidPAT:
		s.pat.feed(p, s.gotPAT)
	case s.listening && pid == s.pmtPID:
		s.pmt.feed(p, s.gotPMT)
	}
	if s.tables == nil {
		return
	}
	if s.prog.hasTimed && pid == s.prog.timed {
		s.timed(p)
		return
	}
	s.keep(p)
}

// keep puts a packet in the segment being filled, if there is one.
func (s *Segmenter) keep(p []byte) {
	if !s.started && !s.candidate.open {
		return
	}
	s.fit()
	if len(s.buf)+packetSize > cap(s.buf) {
		s.buf = append(make([]byte, 0, s.room(2*cap(s.buf))), s.buf...)
	}
	s.buf = append(s.buf, p...)
}

// fit makes sure the segment being filled can take one more packet: if it is
// as big as a segment may be, it is cut where it ends, whatever comes next.
func (s *Segmenter) fit() {
	if s.started && len(s.buf) >= s.most() {
		s.cut(len(s.buf))
	}
}

// room is how much to make room for when about n bytes are expected: never
// more than a segment may hold, which is MaxBytes, or its tables and one
// packet where MaxBytes is less than that.
func (s *Segmenter) room(n int) int {
	return min(max(n, 64<<10), max(s.maxBytes, len(s.tables)+2*packetSize))
}

func (s *Segmenter) gotPAT(section, packets []byte) {
	number, pid, ok := parsePAT(section)
	if !ok {
		return
	}
	if !s.listening || pid != s.pmtPID {
		s.pmt = sections{}
	}
	s.number, s.pmtPID, s.listening = number, pid, true
	s.patPackets = append(s.patPackets[:0], packets...)
	if s.tables != nil && pid == s.tablesPMT {
		s.setTables()
	}
	// A PAT that points somewhere new goes to the head of the segments only
	// when the PMT it points to has come: until then the old pair stands,
	// which at least agree with each other.
}

func (s *Segmenter) gotPMT(section, packets []byte) {
	if tableProgramme(section) != s.number {
		return
	}
	prog, ok := parsePMT(section)
	if !ok {
		return
	}
	first := s.tables == nil
	changed := !first && string(prog.streams) != string(s.prog.streams)
	if changed && s.candidate.open {
		// What was being waited on is on a PID that may now mean anything.
		s.settle(false)
	}
	s.pmtPackets = append(s.pmtPackets[:0], packets...)
	s.tablesPMT = s.pmtPID
	s.setTables()
	if changed {
		// The programme is made of other streams now, with clocks of their
		// own.
		s.interrupt()
		s.hasClock, s.step = false, 0
	}
	if first || changed {
		s.prog = prog
	}
}

// setTables makes the head of the segments to come: the latest PAT, and then
// the PMT.
//
// The copies are the packets as they were sent, continuity counters and all,
// and not renumbered. A copy has the counter of the table packet before it in
// the stream, which is the packet it is a copy of: a decoder reading the
// segments on end takes it for that packet sent twice, which a stream may do,
// and one reading a segment alone finds that the next real table packet
// follows on from it by one. To renumber instead would mean renumbering every
// table packet in the stream after it too, and the stream's own packets are
// not this package's to change. Only a PMT too long for one packet comes out
// with a break in its count where the segments join, and the worst a decoder
// does about that is wait for the next copy, which is the same table.
func (s *Segmenter) setTables() {
	s.tables = append(append(s.tables[:0], s.patPackets...), s.pmtPackets...)
}

// timed takes a packet of the stream the programme is cut by.
func (s *Segmenter) timed(p []byte) {
	payload := payloadOf(p)
	if !startsUnit(p) {
		s.keep(p)
		if s.candidate.open && len(payload) > 0 {
			s.look(payload)
		}
		return
	}
	// A PES packet starts here, and the one before is over: if it has not
	// shown itself to be an access point by now, it was none.
	if s.candidate.open {
		s.settle(false)
	}
	if t, ok := pesClock(payload); ok {
		if s.hasClock {
			switch d := clockDiff(t, s.clock); {
			case d < 0 || d > jump:
				s.interrupt()
			default:
				s.elapsed += d
				if d > 0 {
					s.step = d
				}
			}
		}
		s.clock, s.hasClock = t, true
	}
	if !s.started {
		s.buf = s.buf[:0]
	}
	// A segment that is full is cut here, now that the clock has been read:
	// the time up to this PES packet is that segment's.
	s.fit()
	s.candidate.open = true
	s.candidate.at = len(s.buf)
	s.keep(p)
	switch {
	case !s.prog.hasVideo:
		// Sound may be joined at any packet of it.
		s.settle(true)
	case adaptation(p)&afRandomAccess != 0:
		s.settle(true)
	default:
		s.scan = s.scan[:0]
		s.look(payload)
	}
}

// look reads on through the PES packet the candidate begins, to see whether
// it is an access point.
func (s *Segmenter) look(payload []byte) {
	s.scan = append(s.scan, payload[:min(len(payload), scanLimit-len(s.scan))]...)
	switch judge(s.prog.kind, s.scan) {
	case accessPoint:
		s.settle(true)
	case notAccessPoint:
		s.settle(false)
	default:
		if len(s.scan) >= scanLimit {
			s.settle(false)
		}
	}
}

// interrupt notes that the timed stream's clock has stopped meaning what it
// did: it jumped, or the stream is another. The picture before the break is
// taken to have lasted as long as the one before it, so that the segment being
// filled is as long as the clock counted on either side of the break; and the
// next segment starts at the first access point there is, marked as not
// following on.
func (s *Segmenter) interrupt() {
	if s.hasClock {
		s.elapsed += s.step
	}
	s.estimated = true
	s.breaking = true
}

// settle is told whether the candidate is an access point, and cuts there if
// it is time to.
func (s *Segmenter) settle(access bool) {
	s.candidate.open = false
	late := s.elapsed >= s.max
	if !s.started {
		// The first segment starts at the first access point, or, in a stream
		// that has gone on for Max without one, at a picture that is none:
		// that is no worse than never starting.
		if !access && !late {
			s.buf = s.buf[:0]
			return
		}
		s.started = true
		s.begin(s.buf)
		s.broken, s.estimated = false, false
		s.trim()
		return
	}
	if s.candidate.at == s.lead {
		// The segment being filled begins with this very picture, having been
		// cut for size just before it: there is nothing in front of it to cut
		// off.
		return
	}
	if access && (s.breaking || s.elapsed+slack >= s.target) || late {
		s.cut(s.candidate.at)
	}
}

// most is how big the segment being filled may get: MaxBytes in whole
// packets, or its tables and one packet where MaxBytes is less than that.
func (s *Segmenter) most() int {
	return max(s.maxBytes/packetSize*packetSize, s.lead+packetSize)
}

// cut ends the segment being filled at buf[at], begins the next with what was
// after, and emits the one that is done.
func (s *Segmenter) cut(at int) {
	done := s.finish(at)
	s.seq++
	s.broken = s.breaking
	s.begin(s.buf[at:])
	s.emit(done)
	s.trim()
}

// trim cuts again where the segment just begun is, with its tables, already
// more than a segment may hold.
func (s *Segmenter) trim() {
	if most := s.most(); len(s.buf) > most {
		s.cut(most)
	}
}

// begin starts a segment: the tables, and then the packets it starts with.
func (s *Segmenter) begin(first []byte) {
	// Room for as much again as the last one took, and a little over.
	room := s.room(len(s.tables) + len(s.buf) + len(s.buf)/8)
	s.buf = append(append(make([]byte, 0, room), s.tables...), first...)
	s.lead = len(s.tables)
	s.breaking, s.estimated = false, false
	s.elapsed = 0
	s.candidate.open = false
}

// finish is the segment being filled, as far as buf[at], as it is emitted.
func (s *Segmenter) finish(at int) Segment {
	done := Segment{Seq: s.seq, Data: s.buf[:at:at], Duration: durationOf(s.elapsed), Discontinuity: s.broken}
	if s.estimated && s.elapsed == 0 {
		// The clock broke off in this segment before it had counted anything:
		// one picture, of a length nothing says. Target is the best guess.
		done.Duration = s.fallback
	}
	return done
}
