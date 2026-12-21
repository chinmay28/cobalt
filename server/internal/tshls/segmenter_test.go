package tshls

import (
	"bytes"
	"fmt"
	"io"
	"math/rand"
	"slices"
	"testing"
	"time"
)

// lastBefore is the last packet of pid in data before the byte at end.
func lastBefore(data []byte, end int, pid uint16) []byte {
	for at := end - packetSize; at >= 0; at -= packetSize {
		if pidOf(data[at:]) == pid {
			return data[at : at+packetSize]
		}
	}
	return nil
}

// Each clip, cut for each target: the segments are the ones the clip's key
// frames and clocks call for, each begins with the tables and then an access
// point, and between them they hold the clip from its first key frame on,
// byte for byte.
func TestClips(t *testing.T) {
	for _, c := range slices.Concat(videoClips, []clip{radio}) {
		for _, target := range []time.Duration{0, 500 * time.Millisecond, time.Second, 5 * time.Second} {
			t.Run(fmt.Sprintf("%s/%v", c.name, target), func(t *testing.T) {
				data := c.read(t)
				segs := segmentAll(t, data, Options{Target: target}, 0)
				asked := target
				if asked == 0 {
					asked = 2 * time.Second
				}
				cuts := c.cuts(asked)
				if len(segs) != len(cuts) {
					t.Fatalf("%d segments %v, want %d", len(segs), durations(segs), len(cuts))
				}
				timed := c.video
				if timed == 0 {
					timed = c.audio
				}
				for i, seg := range segs {
					k := c.keys[cuts[i]]
					tables := tablesOf(seg.Data, c.pmt)
					if len(tables) != 2*packetSize || pidOf(tables) != pidPAT || pidOf(tables[packetSize:]) != c.pmt {
						t.Fatalf("segment %d begins with %d bytes of tables, not a PAT and a PMT", i, len(tables))
					}
					if !bytes.Equal(tables[:packetSize], lastBefore(data, k.pos, pidPAT)) {
						t.Errorf("segment %d: its PAT is not the last one sent before it", i)
					}
					if !bytes.Equal(tables[packetSize:], lastBefore(data, k.pos, c.pmt)) {
						t.Errorf("segment %d: its PMT is not the last one sent before it", i)
					}
					first := seg.Data[len(tables) : len(tables)+packetSize]
					if !bytes.Equal(first, data[k.pos:k.pos+packetSize]) {
						t.Errorf("segment %d does not start at the key frame at byte %d", i, k.pos)
					}
					if pidOf(first) != timed || !startsUnit(first) {
						t.Errorf("segment %d starts on PID %#x (start of a PES packet: %v)", i, pidOf(first), startsUnit(first))
					}
					if c.video != 0 && !keyPicture(c.kind, first) {
						t.Errorf("segment %d does not start with a key picture", i)
					}
					end := c.last + c.step
					if i+1 < len(cuts) {
						end = c.keys[cuts[i+1]].dts
					}
					if want := durationOf(end - k.dts); seg.Duration != want {
						t.Errorf("segment %d lasts %v, want %v", i, seg.Duration, want)
					}
					if i+1 < len(cuts) && seg.Duration < asked-10*time.Millisecond {
						t.Errorf("segment %d lasts %v: cut before the target of %v", i, seg.Duration, asked)
					}
					if seg.Discontinuity {
						t.Errorf("segment %d is marked as a discontinuity", i)
					}
				}
				if got := stream(segs, c.pmt); !bytes.Equal(got, data[c.keys[0].pos:]) {
					t.Errorf("the segments hold %d bytes of the stream, and not the %d from the first key frame on", len(got), len(data)-c.keys[0].pos)
				}
				if got, want := ticks(segs), c.length(); got != want {
					t.Errorf("the segments last %d ticks (%v) in all, want %d (%v)", got, total(segs), want, durationOf(want))
				}
			})
		}
	}
}

// The sound-only clip's last PES packet is shorter than the others, which
// nothing in the stream says: the last segment is over by less than a packet.
func TestRadioLength(t *testing.T) {
	segs := segmentAll(t, radio.read(t), Options{}, 0)
	// 6.037 s of sound by ffprobe: the last frame's time and length.
	if got, real := total(segs), durationOf(669348-126000); !near(got, real, durationOf(radio.step)) {
		t.Errorf("the segments last %v in all; the clip lasts %v", got, real)
	}
	for i, d := range durations(segs[:len(segs)-1]) {
		if d < 2*time.Second-10*time.Millisecond || d > 2*time.Second+durationOf(radio.step) {
			t.Errorf("segment %d lasts %v: not the first packet of sound after two seconds", i, d)
		}
	}
}

// However the stream is chunked, and wherever in a packet it begins, the
// segments are the same.
func TestChunking(t *testing.T) {
	for _, c := range []clip{channel, hevc, radio} {
		data := c.read(t)
		want := segmentAll(t, data, Options{Target: time.Second}, 0)
		if len(want) < 3 {
			t.Fatalf("%s: only %d segments to compare", c.name, len(want))
		}
		for _, chunk := range []int{1, 7, 187, 188, 189, 4096, 65536} {
			t.Run(fmt.Sprintf("%s/%d", c.name, chunk), func(t *testing.T) {
				sameSegments(t, segmentAll(t, data, Options{Target: time.Second}, chunk), want)
			})
		}
		// The clips begin with a packet that is no table (a service
		// description), so losing the start of it loses nothing that comes out.
		for _, chunk := range []int{1, 7, 188, 4096, 0} {
			t.Run(fmt.Sprintf("%s/from byte 100/%d", c.name, chunk), func(t *testing.T) {
				sameSegments(t, segmentAll(t, data[100:], Options{Target: time.Second}, chunk), want)
			})
			t.Run(fmt.Sprintf("%s/after 61 bytes of something else/%d", c.name, chunk), func(t *testing.T) {
				in := append(bytes.Repeat([]byte{0x47, 0x00, 0xAB}, 21)[:61], data...)
				sameSegments(t, segmentAll(t, in, Options{Target: time.Second}, chunk), want)
			})
		}
	}
}

// With no access point to cut at, a segment is cut at a picture once Max has
// passed, and still begins with the tables.
func TestMax(t *testing.T) {
	data := longgop.read(t)
	pictures := unitStarts(data, longgop.video)

	t.Run("three seconds", func(t *testing.T) {
		segs := segmentAll(t, data, Options{Target: time.Second, Max: 3 * time.Second}, 0)
		// Five pictures a second: a cut every fifteenth.
		want := []time.Duration{3 * time.Second, 3 * time.Second, 3 * time.Second, 3 * time.Second, time.Second}
		if !slices.Equal(durations(segs), want) {
			t.Fatalf("segments last %v, want %v", durations(segs), want)
		}
		for i, seg := range segs {
			tables := tablesOf(seg.Data, longgop.pmt)
			if len(tables) != 2*packetSize || pidOf(tables) != pidPAT || pidOf(tables[packetSize:]) != longgop.pmt {
				t.Fatalf("segment %d begins with %d bytes of tables, not a PAT and a PMT", i, len(tables))
			}
			at := pictures[15*i]
			if first := seg.Data[len(tables):]; !bytes.Equal(first[:packetSize], data[at:at+packetSize]) {
				t.Errorf("segment %d does not start at picture %d", i, 15*i)
			}
			if seg.Discontinuity {
				t.Errorf("segment %d is marked as a discontinuity", i)
			}
		}
		if !bytes.Equal(stream(segs, longgop.pmt), data[longgop.keys[0].pos:]) {
			t.Error("the segments do not hold the stream byte for byte")
		}
	})

	t.Run("default", func(t *testing.T) {
		segs := segmentAll(t, data, Options{}, 0)
		if want := []time.Duration{10 * time.Second, 3 * time.Second}; !slices.Equal(durations(segs), want) {
			t.Errorf("segments last %v, want %v", durations(segs), want)
		}
	})

	t.Run("less than Target", func(t *testing.T) {
		// Max cannot be less than Target: it is Target then.
		segs := segmentAll(t, data, Options{Target: 4 * time.Second, Max: time.Second}, 0)
		if want := []time.Duration{4 * time.Second, 4 * time.Second, 4 * time.Second, time.Second}; !slices.Equal(durations(segs), want) {
			t.Errorf("segments last %v, want %v", durations(segs), want)
		}
	})
}

// No segment is bigger than MaxBytes, whatever the clocks say, and nothing is
// lost by cutting for size.
func TestMaxBytes(t *testing.T) {
	data := channel.read(t)
	for _, limit := range []int{20000, 10 * packetSize, 3 * packetSize, 1} {
		t.Run(fmt.Sprint(limit), func(t *testing.T) {
			segs := segmentAll(t, data, Options{Target: time.Second, MaxBytes: limit}, 0)
			// A segment holds its tables and at least one packet, even when
			// MaxBytes is less than that.
			most := max(limit/packetSize*packetSize, 3*packetSize)
			full := 0
			// A segment cut for size may begin, after its own tables, with
			// tables that were in the stream, so the copies cannot be told
			// from those by looking. The clip's PAT and PMT are a packet
			// each: the copies are the first two packets, and no more.
			var out []byte
			for i, seg := range segs {
				if len(seg.Data) > most {
					t.Errorf("segment %d is %d bytes", i, len(seg.Data))
				}
				if len(seg.Data) == most {
					full++
				}
				if len(seg.Data) < 3*packetSize || pidOf(seg.Data) != pidPAT || pidOf(seg.Data[packetSize:]) != channel.pmt {
					t.Fatalf("segment %d is not a PAT, a PMT and at least a packet of the stream", i)
				}
				out = append(out, seg.Data[2*packetSize:]...)
			}
			if full == 0 {
				t.Errorf("no segment of %d was filled to %d bytes", len(segs), most)
			}
			if !bytes.Equal(out, data[channel.keys[0].pos:]) {
				t.Errorf("the segments hold %d bytes of the stream, and not the %d from the first key frame on, byte for byte", len(out), len(data)-channel.keys[0].pos)
			}
			if got, want := total(segs), durationOf(channel.length()); got != want {
				t.Errorf("the segments last %v in all, want %v", got, want)
			}
		})
	}
}

// The Segmenter holds no more than MaxBytes of the stream, and of a Write no
// more than the end of it that is not a whole packet yet.
func TestBoundedMemory(t *testing.T) {
	const limit = 100 * packetSize
	check := func(t *testing.T, s *Segmenter) {
		t.Helper()
		if len(s.buf) > limit || cap(s.buf) > limit {
			t.Fatalf("holding %d bytes with room for %d, limit %d", len(s.buf), cap(s.buf), limit)
		}
		if len(s.carry) >= 3*packetSize {
			t.Fatalf("carrying %d bytes over from a Write", len(s.carry))
		}
	}

	t.Run("a picture that never ends", func(t *testing.T) {
		var b builder
		b.tables()
		b.picture(90000, true)
		emitted := 0
		s := NewSegmenter(Options{MaxBytes: limit}, func(seg Segment) {
			emitted++
			if len(seg.Data) > limit {
				t.Errorf("a segment of %d bytes", len(seg.Data))
			}
		})
		s.Write(b.out)
		// No PES packet starts in what follows, so nothing says where to cut.
		var more builder
		for range 50 {
			more.packet(madeVideo, false, 0, -1, bytes.Repeat([]byte{0xA5}, 184))
		}
		for range 20 {
			s.Write(more.out)
			check(t, s)
		}
		if emitted < 9 {
			t.Errorf("%d segments from 1000 packets with a limit of 100", emitted)
		}
	})

	t.Run("waiting for an access point that never comes", func(t *testing.T) {
		var b builder
		b.tables()
		// The picture starts, and may yet be a key picture: nothing more of
		// it comes, only everything else.
		b.packet(madeVideo, true, 0, -1, []byte{0, 0, 1, 0xE0, 0, 0, 0x80, 0, 0, 0, 0, 1, 0x09, 0xF0})
		s := NewSegmenter(Options{MaxBytes: limit}, func(Segment) { t.Error("a segment, with no access point") })
		s.Write(b.out)
		var more builder
		for range 50 {
			more.sound(90000)
			more.null()
		}
		for range 20 {
			s.Write(more.out[:len(more.out)-77])
			check(t, s)
			s.Write(more.out[len(more.out)-77:])
			check(t, s)
		}
	})

	t.Run("no packets at all", func(t *testing.T) {
		s := NewSegmenter(Options{MaxBytes: limit}, func(Segment) { t.Error("a segment, from no stream") })
		for range 20 {
			s.Write(bytes.Repeat([]byte{syncByte, 1, 2, 3, 4}, 2000))
			check(t, s)
		}
	})
}

// A stream joined part-way through a group of pictures starts at the next
// group, and one joined after the last starts nowhere.
func TestJoinedMidway(t *testing.T) {
	data := channel.read(t)
	for _, tt := range []struct {
		name string
		from int
		// first is the key frame the first segment starts at; -1 for no
		// segments at all.
		first int
	}{
		{"in the first group", 40 * packetSize, 1},
		{"in the middle of a packet of the first group", 40*packetSize + 91, 1},
		// The tables that came before it are gone, so it cannot be read.
		{"at the first key frame itself", channel.keys[0].pos, 1},
		{"in the third group", channel.keys[2].pos + 10*packetSize, 3},
		{"in the last group", channel.keys[3].pos + 10*packetSize, -1},
	} {
		t.Run(tt.name, func(t *testing.T) {
			segs := segmentAll(t, data[tt.from:], Options{Target: time.Second}, 0)
			if tt.first < 0 {
				if len(segs) != 0 {
					t.Errorf("%d segments, want none", len(segs))
				}
				return
			}
			if len(segs) != len(channel.keys)-tt.first {
				t.Fatalf("%d segments, want %d", len(segs), len(channel.keys)-tt.first)
			}
			pos := channel.keys[tt.first].pos
			tables := tablesOf(segs[0].Data, channel.pmt)
			if len(tables) != 2*packetSize {
				t.Fatalf("the first segment begins with %d bytes of tables", len(tables))
			}
			if !bytes.Equal(segs[0].Data[len(tables):][:packetSize], data[pos:pos+packetSize]) {
				t.Errorf("the first segment does not start at key frame %d", tt.first)
			}
			if !bytes.Equal(stream(segs, channel.pmt), data[pos:]) {
				t.Error("the segments do not hold the stream from that key frame on, byte for byte")
			}
			if got, want := total(segs), durationOf(channel.last+channel.step-channel.keys[tt.first].dts); got != want {
				t.Errorf("the segments last %v in all, want %v", got, want)
			}
		})
	}
}

// Bytes that are no packets, wherever they turn up, are dropped, and the
// packets after them are found again.
func TestLostSync(t *testing.T) {
	data := channel.read(t)
	want := segmentAll(t, data, Options{Target: time.Second}, 0)
	// Noise with no sync byte in it, so that none of it can pass for a packet.
	noise := make([]byte, 300)
	for i := range noise {
		noise[i] = byte(i*7 + 3)
		if noise[i] == syncByte {
			noise[i] = 0
		}
	}
	// Packet 160 is the middle of a picture, in the second group, and so is
	// the packet after it: neither is missed by anything but a decoder.
	const k = 160 * packetSize
	if k < channel.keys[1].pos || k >= channel.keys[2].pos {
		t.Fatal("packet 160 is not in the second group")
	}
	for _, p := range [][]byte{data[k:], data[k+packetSize:]} {
		if pidOf(p) != channel.video || startsUnit(p) {
			t.Fatal("packets 160 and 161 are not what this test takes them for")
		}
	}
	insert := func(at int, what []byte) []byte {
		return slices.Concat(data[:at], what, data[at:])
	}

	for _, chunk := range []int{0, 1, 7, 188, 4096} {
		t.Run(fmt.Sprintf("between packets/%d", chunk), func(t *testing.T) {
			sameSegments(t, segmentAll(t, insert(k, noise), Options{Target: time.Second}, chunk), want)
		})
		t.Run(fmt.Sprintf("between packets, twice/%d", chunk), func(t *testing.T) {
			in := slices.Concat(data[:k], noise[:5], data[k:2*k], noise, data[2*k:])
			sameSegments(t, segmentAll(t, in, Options{Target: time.Second}, chunk), want)
		})
		t.Run(fmt.Sprintf("in a packet/%d", chunk), func(t *testing.T) {
			// The packet that is broken into comes out as its first 50 bytes
			// and 138 of noise: nothing says it is not one. The rest of it
			// goes with the rest of the noise.
			segs := segmentAll(t, insert(k+50, noise), Options{Target: time.Second}, chunk)
			mangled := slices.Concat(data[k:k+50], noise[:packetSize-50])
			wantStream := slices.Concat(data[channel.keys[0].pos:k], mangled, data[k+packetSize:])
			if !bytes.Equal(stream(segs, channel.pmt), wantStream) {
				t.Error("the segments do not hold every packet but the broken one")
			}
			if len(segs) != len(want) {
				t.Fatalf("%d segments, want %d", len(segs), len(want))
			}
			for i := range want {
				if i != 1 && !bytes.Equal(segs[i].Data, want[i].Data) {
					t.Errorf("segment %d is not what it is without the noise", i)
				}
				if segs[i].Duration != want[i].Duration {
					t.Errorf("segment %d lasts %v, want %v", i, segs[i].Duration, want[i].Duration)
				}
			}
		})
		t.Run(fmt.Sprintf("bytes missing/%d", chunk), func(t *testing.T) {
			// Sixty bytes gone from a packet: it comes out filled up with the
			// start of the next, which is lost with it.
			in := slices.Concat(data[:k+100], data[k+160:])
			segs := segmentAll(t, in, Options{Target: time.Second}, chunk)
			mangled := slices.Concat(data[k:k+100], data[k+160:k+packetSize+60])
			wantStream := slices.Concat(data[channel.keys[0].pos:k], mangled, data[k+2*packetSize:])
			if !bytes.Equal(stream(segs, channel.pmt), wantStream) {
				t.Error("the segments do not hold every packet but the two broken ones")
			}
			if len(segs) != len(want) {
				t.Fatalf("%d segments, want %d", len(segs), len(want))
			}
		})
	}

	t.Run("nothing but noise", func(t *testing.T) {
		if segs := segmentAll(t, bytes.Repeat(noise, 20), Options{}, 0); len(segs) != 0 {
			t.Errorf("%d segments", len(segs))
		}
	})
}

func TestFindSync(t *testing.T) {
	packet := append([]byte{syncByte}, make([]byte, packetSize-1)...)
	junk := []byte{1, 2, 3, 4, 5}
	for _, tt := range []struct {
		name string
		in   []byte
		last bool
		at   int
		ok   bool
	}{
		// Three sync bytes, each a packet on from the last, are what is looked
		// for: the third packet need not be there whole.
		{"two packets", bytes.Repeat(packet, 2), false, 0, false},
		{"two packets and a byte", append(bytes.Repeat(packet, 2), syncByte), false, 0, true},
		{"two packets and a byte that is no sync byte", append(bytes.Repeat(packet, 2), 0), false, 377, false},
		{"three packets", bytes.Repeat(packet, 3), false, 0, true},
		{"three packets and a byte", append(bytes.Repeat(packet, 3), syncByte), false, 0, true},
		{"two packets, and no more to come", bytes.Repeat(packet, 2), true, 0, true},
		{"three packets, and no more to come", bytes.Repeat(packet, 3), true, 0, true},
		{"one packet, and no more to come", packet, true, 0, true},
		{"one packet", packet, false, 0, false},
		{"less than a packet, and no more to come", packet[:100], true, 100, false},
		{"junk first", slices.Concat(junk, bytes.Repeat(packet, 3), packet[:1]), false, 5, true},
		{"junk first, and then too little to tell", slices.Concat(junk, packet, packet[:10]), false, 5, false},
		{"junk first, and no more to come", slices.Concat(junk, packet, packet[:10]), true, 5, true},
		{"a sync byte that is not followed by one", slices.Concat([]byte{syncByte}, junk, bytes.Repeat(packet, 3), packet[:1]), false, 6, true},
		{"a sync byte whose second is right and third wrong", slices.Concat([]byte{syncByte}, make([]byte, 187), []byte{syncByte}, make([]byte, 187), []byte{0}, bytes.Repeat(packet, 3), packet[:1]), false, 377, true},
		{"nothing", nil, false, 0, false},
		{"no sync byte", junk, false, 5, false},
	} {
		t.Run(tt.name, func(t *testing.T) {
			if at, ok := findSync(tt.in, 0, tt.last); at != tt.at || ok != tt.ok {
				t.Errorf("findSync = %d, %v; want %d, %v", at, ok, tt.at, tt.ok)
			}
		})
	}
}

// Close emits what is left, once; a closed Segmenter takes no more.
func TestClose(t *testing.T) {
	data := channel.read(t)

	t.Run("flushes", func(t *testing.T) {
		var segs []Segment
		s := NewSegmenter(Options{}, func(seg Segment) { segs = append(segs, seg) })
		s.Write(data)
		if len(segs) != 1 {
			t.Fatalf("%d segments before Close, want 1", len(segs))
		}
		if err := s.Close(); err != nil {
			t.Fatal(err)
		}
		if len(segs) != 2 || segs[1].Seq != 1 {
			t.Fatalf("%d segments after Close, want 2", len(segs))
		}
		if !bytes.HasSuffix(data, segs[1].Data[2*packetSize:]) {
			t.Error("the last segment is not the end of the stream")
		}
		if err := s.Close(); err != nil || len(segs) != 2 {
			t.Errorf("a second Close: %v, and %d segments", err, len(segs))
		}
		if n, err := s.Write(data); n != 0 || err != io.ErrClosedPipe {
			t.Errorf("Write after Close = %d, %v", n, err)
		}
		if len(segs) != 2 {
			t.Errorf("%d segments after a Write after Close", len(segs))
		}
	})

	t.Run("drops a packet that is not whole", func(t *testing.T) {
		whole := segmentAll(t, data, Options{}, 0)
		cut := segmentAll(t, data[:len(data)-1], Options{}, 0)
		if len(cut) != len(whole) || len(cut[1].Data) != len(whole[1].Data)-packetSize {
			t.Errorf("the last segment is %d bytes, want one packet less than %d", len(cut[1].Data), len(whole[1].Data))
		}
	})

	t.Run("takes the last packets on trust", func(t *testing.T) {
		// Two packets after a loss of sync are too few to be sure of, until
		// it is known that no more are coming.
		in := slices.Concat(data[:len(data)-2*packetSize], []byte{1, 2, 3}, data[len(data)-2*packetSize:])
		sameSegments(t, segmentAll(t, in, Options{}, 0), segmentAll(t, data, Options{}, 0))
	})

	t.Run("nothing written", func(t *testing.T) {
		if segs := segmentAll(t, nil, Options{}, 0); len(segs) != 0 {
			t.Errorf("%d segments", len(segs))
		}
	})

	t.Run("no emit", func(t *testing.T) {
		s := NewSegmenter(Options{}, nil)
		s.Write(data)
		s.Close()
	})
}

// A clock that wraps is the same clock: nothing about the segments changes.
func TestClockWrap(t *testing.T) {
	for _, c := range []clip{channel, bframes, radio} {
		for _, into := range []int64{1, 90000, 250000} {
			t.Run(fmt.Sprintf("%s/%d", c.name, into), func(t *testing.T) {
				data := c.read(t)
				want := segmentAll(t, data, Options{Target: time.Second}, 0)
				// The clock wraps `into` ticks after the first key frame.
				wrapped := shifted(data, clockWrap-c.keys[0].dts-into)
				segs := segmentAll(t, wrapped, Options{Target: time.Second}, 0)
				if len(segs) != len(want) {
					t.Fatalf("%d segments, want %d", len(segs), len(want))
				}
				for i := range want {
					if segs[i].Duration != want[i].Duration || segs[i].Discontinuity || len(segs[i].Data) != len(want[i].Data) {
						t.Errorf("segment %d: %v, discontinuity %v, %d bytes; want %v, false, %d bytes",
							i, segs[i].Duration, segs[i].Discontinuity, len(segs[i].Data), want[i].Duration, len(want[i].Data))
					}
				}
				if !bytes.Equal(stream(segs, c.pmt), wrapped[c.keys[0].pos:]) {
					t.Error("the segments do not hold the stream byte for byte")
				}
			})
		}
	}
}

// A clock that jumps ends the segment at the next access point, however
// short, and marks the one after.
func TestClockJump(t *testing.T) {
	data := channel.read(t)
	from := channel.keys[0].pos
	// A segment in which the clock jumped is as long as the clock counted on
	// either side of the jump, with the last picture before it taken to last
	// as long as the one before that: in this clip, where every picture lasts
	// the same, that is to the tick.
	const gop = 1600 * time.Millisecond

	discontinuities := func(segs []Segment) []int {
		var at []int
		for i, s := range segs {
			if s.Discontinuity {
				at = append(at, i)
			}
		}
		return at
	}

	t.Run("back: the clip sent twice", func(t *testing.T) {
		in := slices.Concat(data, data)
		segs := segmentAll(t, in, Options{Target: time.Second}, 0)
		if len(segs) != 8 {
			t.Fatalf("%d segments %v, want 8", len(segs), durations(segs))
		}
		if got := discontinuities(segs); !slices.Equal(got, []int{4}) {
			t.Errorf("discontinuities at %v, want at 4", got)
		}
		for i, seg := range segs {
			// Segment 3 is the one the jump ended. In the file it runs on to
			// the tables at the start of the second round.
			if seg.Duration != gop {
				t.Errorf("segment %d lasts %v, want %v", i, seg.Duration, gop)
			}
		}
		pos := channel.keys[0].pos
		if first := segs[4].Data[2*packetSize:]; !bytes.Equal(first[:packetSize], data[pos:pos+packetSize]) {
			t.Error("segment 4 does not start at the first key frame of the second round")
		}
		if !bytes.Equal(stream(segs, channel.pmt), in[from:]) {
			t.Error("the segments do not hold the stream byte for byte")
		}
	})

	t.Run("back: short of the target", func(t *testing.T) {
		// With a target no group of this clip reaches, only the jump cuts.
		segs := segmentAll(t, slices.Concat(data, data), Options{Target: 8 * time.Second}, 0)
		if len(segs) != 2 || segs[0].Discontinuity || !segs[1].Discontinuity {
			t.Fatalf("%d segments, discontinuities at %v; want 2, the second marked", len(segs), discontinuities(segs))
		}
		if segs[0].Duration != 4*gop || segs[1].Duration != 4*gop {
			t.Errorf("segments last %v, want %v and %v", durations(segs), 4*gop, 4*gop)
		}
	})

	t.Run("forward by more than a minute", func(t *testing.T) {
		in := slices.Concat(data, shifted(data, ticksOf(100*time.Second)))
		segs := segmentAll(t, in, Options{Target: time.Second}, 0)
		if len(segs) != 8 {
			t.Fatalf("%d segments %v, want 8", len(segs), durations(segs))
		}
		if got := discontinuities(segs); !slices.Equal(got, []int{4}) {
			t.Errorf("discontinuities at %v, want at 4", got)
		}
		for i, seg := range segs {
			if seg.Duration != gop {
				t.Errorf("segment %d lasts %v, want %v", i, seg.Duration, gop)
			}
		}
		if !bytes.Equal(stream(segs, channel.pmt), in[from:]) {
			t.Error("the segments do not hold the stream byte for byte")
		}
	})

	t.Run("forward by less than a minute", func(t *testing.T) {
		// Not a jump: time in which nothing was sent. The segment it falls in
		// is that much longer.
		in := slices.Concat(data, shifted(data, channel.length()+ticksOf(30*time.Second)))
		segs := segmentAll(t, in, Options{Target: time.Second}, 0)
		if len(segs) != 8 || len(discontinuities(segs)) != 0 {
			t.Fatalf("%d segments, discontinuities at %v; want 8 and none", len(segs), discontinuities(segs))
		}
		if segs[3].Duration != gop+30*time.Second {
			t.Errorf("segment 3 lasts %v, want %v", segs[3].Duration, gop+30*time.Second)
		}
	})

	t.Run("back, in the middle of a group of pictures", func(t *testing.T) {
		// Pictures 0 to 69, and then on from picture 50: the clock jumps back
		// at a picture that cannot be started from. The next that can is
		// picture 80, and the target is far off.
		pictures := unitStarts(data, channel.video)
		in := slices.Concat(data[:pictures[70]], data[pictures[50]:])
		segs := segmentAll(t, in, Options{Target: 8 * time.Second}, 0)
		if len(segs) != 2 || segs[0].Discontinuity || !segs[1].Discontinuity {
			t.Fatalf("%d segments, discontinuities at %v; want 2, the second marked", len(segs), discontinuities(segs))
		}
		pos := channel.keys[2].pos
		if first := segs[1].Data[2*packetSize:]; !bytes.Equal(first[:packetSize], data[pos:pos+packetSize]) {
			t.Error("the second segment does not start at picture 80")
		}
		// 70 pictures and 30 more before it; 80 after.
		if want := 100 * 40 * time.Millisecond; segs[0].Duration != want {
			t.Errorf("the first segment lasts %v, want %v", segs[0].Duration, want)
		}
		if want := 80 * 40 * time.Millisecond; segs[1].Duration != want {
			t.Errorf("the second segment lasts %v, want %v", segs[1].Duration, want)
		}
		if !bytes.Equal(stream(segs, channel.pmt), in[from:]) {
			t.Error("the segments do not hold the stream byte for byte")
		}
	})

	t.Run("sound alone", func(t *testing.T) {
		in := radio.read(t)
		segs := segmentAll(t, slices.Concat(in, in), Options{}, 0)
		whole := segmentAll(t, in, Options{}, 0)
		if got := discontinuities(segs); !slices.Equal(got, []int{len(whole)}) {
			t.Errorf("discontinuities at %v, want at %d", got, len(whole))
		}
		if len(segs) != 2*len(whole) {
			t.Errorf("%d segments, want %d", len(segs), 2*len(whole))
		}
	})
}

// A segment in which the clock jumped is as long as the clock counted either
// side of the jump; and with nothing counted at all, as long as Target. The
// programme's clock reference has no say in it: these streams have none.
func TestClockJumpCounted(t *testing.T) {
	const frame = 3600
	plain := func(b *builder, t int64, isKey bool) {
		es := h264Delta
		if isKey {
			es = h264Key
		}
		b.pes(madeVideo, 0xE0, t, -1, 0, -1, es)
	}

	t.Run("counted", func(t *testing.T) {
		var b builder
		b.tables()
		for i := range int64(30) {
			plain(&b, 900000+i*frame, i == 0)
		}
		for i := range int64(10) {
			plain(&b, 90000+i*frame, i == 0)
		}
		segs := segmentAll(t, b.out, Options{}, 0)
		if len(segs) != 2 || segs[0].Discontinuity || !segs[1].Discontinuity {
			t.Fatalf("%d segments; want 2, the second marked", len(segs))
		}
		if want := []time.Duration{1200 * time.Millisecond, 400 * time.Millisecond}; !slices.Equal(durations(segs), want) {
			t.Errorf("segments last %v, want %v", durations(segs), want)
		}
	})

	t.Run("nothing counted", func(t *testing.T) {
		var b builder
		b.tables()
		plain(&b, 900000, true)
		plain(&b, 90000, true)
		plain(&b, 90000+frame, false)
		segs := segmentAll(t, b.out, Options{Target: 3 * time.Second}, 0)
		if len(segs) != 2 || segs[0].Discontinuity || !segs[1].Discontinuity {
			t.Fatalf("%d segments; want 2, the second marked", len(segs))
		}
		if want := []time.Duration{3 * time.Second, 80 * time.Millisecond}; !slices.Equal(durations(segs), want) {
			t.Errorf("segments last %v, want %v", durations(segs), want)
		}
	})
}

// When the PMT says the programme is made of other streams, the segmenter
// follows it: the next segment starts at the first access point of the new
// video, with the new tables, marked as a discontinuity.
func TestPMTChange(t *testing.T) {
	first, second := channel.read(t), mpeg2.read(t)
	in := slices.Concat(first, second)
	segs := segmentAll(t, in, Options{Target: time.Second}, 0)
	// Four of the first clip, and the second cut as it is when it comes
	// alone: at every other key frame, which by its DTS makes four.
	alone := segmentAll(t, second, Options{Target: time.Second}, 0)
	if len(alone) != len(mpeg2.cuts(time.Second)) {
		t.Fatalf("the second clip alone makes %d segments, want %d", len(alone), len(mpeg2.cuts(time.Second)))
	}
	if len(segs) != 4+len(alone) {
		t.Fatalf("%d segments %v, want %d", len(segs), durations(segs), 4+len(alone))
	}
	for i, seg := range segs {
		c, data := channel, first
		if i >= 4 {
			c, data = mpeg2, second
		}
		tables := tablesOf(seg.Data, c.pmt)
		if len(tables) != 2*packetSize || pidOf(tables) != pidPAT || pidOf(tables[packetSize:]) != c.pmt {
			t.Fatalf("segment %d begins with %d bytes of tables, not the PAT and PMT of %s", i, len(tables), c.name)
		}
		if !bytes.Contains(data, tables[:packetSize]) || !bytes.Contains(data, tables[packetSize:]) {
			t.Errorf("segment %d: its tables are not those of %s", i, c.name)
		}
		if start := seg.Data[len(tables):][:packetSize]; pidOf(start) != c.video || !startsUnit(start) || !keyPicture(c.kind, start) {
			t.Errorf("segment %d does not start with a key picture of %s", i, c.name)
		}
		if seg.Discontinuity != (i == 4) {
			t.Errorf("segment %d: discontinuity %v", i, seg.Discontinuity)
		}
	}
	if pos := mpeg2.keys[0].pos; !bytes.Equal(segs[4].Data[2*packetSize:][:packetSize], second[pos:pos+packetSize]) {
		t.Error("segment 4 does not start at the first key frame of the second clip")
	}
	// The last picture of the first clip has none after it to be measured
	// against, and is taken to last as long as the one before it.
	if segs[3].Duration != 1600*time.Millisecond {
		t.Errorf("segment 3 lasts %v, want 1.6s", segs[3].Duration)
	}
	if want := []time.Duration{1120 * time.Millisecond, 1200 * time.Millisecond, 1200 * time.Millisecond, 80 * time.Millisecond}; !slices.Equal(durations(segs[4:]), want) {
		t.Errorf("the segments of the second clip last %v, want %v", durations(segs[4:]), want)
	}
	for i, seg := range alone {
		if !bytes.Equal(seg.Data, segs[4+i].Data) {
			t.Errorf("segment %d is not segment %d of the second clip alone", 4+i, i)
		}
	}
	if !bytes.Equal(stream(segs, channel.pmt, mpeg2.pmt), in[channel.keys[0].pos:]) {
		t.Error("the segments do not hold the stream byte for byte")
	}

	t.Run("chunked", func(t *testing.T) {
		sameSegments(t, segmentAll(t, in, Options{Target: time.Second}, 13), segs)
	})

	t.Run("short of the target", func(t *testing.T) {
		segs := segmentAll(t, in, Options{Target: 8 * time.Second}, 0)
		if len(segs) != 2 || segs[0].Discontinuity || !segs[1].Discontinuity {
			t.Fatalf("%d segments; want 2, the second marked", len(segs))
		}
		if pidOf(segs[1].Data[packetSize:]) != mpeg2.pmt {
			t.Error("the second segment does not begin with the second clip's tables")
		}
	})

	t.Run("to sound alone and back", func(t *testing.T) {
		sound := radio.read(t)
		in := slices.Concat(first, sound, first)
		segs := segmentAll(t, in, Options{}, 0)
		var marked []int
		for i, seg := range segs {
			if seg.Discontinuity {
				marked = append(marked, i)
			}
		}
		// Two of the clip, three of the sound, two of the clip.
		if len(segs) != 7 || !slices.Equal(marked, []int{2, 5}) {
			t.Fatalf("%d segments %v, discontinuities at %v; want 7, at 2 and 5", len(segs), durations(segs), marked)
		}
		if start := segs[2].Data[2*packetSize:]; pidOf(start) != radio.audio || !startsUnit(start) {
			t.Error("segment 2 does not start with a PES packet of sound")
		}
		if !bytes.Equal(stream(segs, channel.pmt), in[channel.keys[0].pos:]) {
			t.Error("the segments do not hold the stream byte for byte")
		}
	})
}

// A segment that is full when a picture starts is cut there, for size, and the
// picture begins the next one. Whatever else would have cut at that picture
// has then nothing left to cut off: no segment is tables and nothing more.
func TestMaxBytesAtAPicture(t *testing.T) {
	const frame = 3600
	check := func(t *testing.T, in []byte, segs []Segment, pictures int) {
		t.Helper()
		// The builder's PAT and PMT are a packet each, and its pictures two.
		if len(in) != (2+2*pictures)*packetSize {
			t.Fatalf("the stream is %d packets, want %d", len(in)/packetSize, 2+2*pictures)
		}
		var out []byte
		for i, seg := range segs {
			if len(seg.Data) <= 2*packetSize {
				t.Fatalf("segment %d is %d packets: tables and nothing more", i, len(seg.Data)/packetSize)
			}
			if pidOf(seg.Data) != pidPAT || pidOf(seg.Data[packetSize:]) != madePMT {
				t.Errorf("segment %d does not begin with a PAT and a PMT", i)
			}
			if first := seg.Data[2*packetSize:]; pidOf(first) != madeVideo || !startsUnit(first) || !keyPicture(kindH264, first[:packetSize]) {
				t.Errorf("segment %d does not start with a key picture", i)
			}
			out = append(out, seg.Data[2*packetSize:]...)
		}
		if !bytes.Equal(out, in[2*packetSize:]) {
			t.Error("the segments do not hold the stream byte for byte")
		}
	}

	t.Run("where the clock jumps", func(t *testing.T) {
		var b builder
		b.tables()
		b.picture(90000, true)
		b.picture(90000+frame, false)
		b.picture(9000, true)
		b.picture(9000+frame, false)
		// Room for the tables and two pictures.
		segs := segmentAll(t, b.out, Options{MaxBytes: 6 * packetSize}, 0)
		check(t, b.out, segs, 4)
		if len(segs) != 2 || segs[0].Discontinuity || !segs[1].Discontinuity {
			t.Fatalf("%d segments; want 2, the second marked", len(segs))
		}
		if want := []time.Duration{80 * time.Millisecond, 80 * time.Millisecond}; !slices.Equal(durations(segs), want) {
			t.Errorf("segments last %v, want %v", durations(segs), want)
		}
	})

	t.Run("where the target is reached", func(t *testing.T) {
		var b builder
		b.tables()
		for i := range int64(4) {
			b.picture(90000+i*frame, true)
		}
		// Room for the tables and one picture, and a target any picture
		// reaches.
		segs := segmentAll(t, b.out, Options{Target: time.Millisecond, MaxBytes: 4 * packetSize}, 0)
		check(t, b.out, segs, 4)
		if want := []time.Duration{40 * time.Millisecond, 40 * time.Millisecond, 40 * time.Millisecond, 40 * time.Millisecond}; !slices.Equal(durations(segs), want) {
			t.Errorf("segments last %v, want %v", durations(segs), want)
		}
		for i, seg := range segs {
			if seg.Discontinuity {
				t.Errorf("segment %d is marked as a discontinuity", i)
			}
		}
	})

	t.Run("in the middle of one", func(t *testing.T) {
		// Cut for size anywhere else, the time of the picture that was cut in
		// two goes to the segment its end is in; none is lost.
		var b builder
		b.tables()
		for i := range int64(6) {
			b.picture(90000+i*frame, i == 0)
		}
		segs := segmentAll(t, b.out, Options{MaxBytes: 5 * packetSize}, 0)
		if len(segs) != 4 {
			t.Fatalf("%d segments, want 4", len(segs))
		}
		if got, want := total(segs), 6*40*time.Millisecond; got != want {
			t.Errorf("the segments last %v in all, want %v", got, want)
		}
	})
}

// What was held while waiting to see whether a picture is an access point may
// be nearly MaxBytes, and the tables come on top: the first segment is cut
// for size at once rather than be more than MaxBytes.
func TestMaxBytesBeforeTheFirstSegment(t *testing.T) {
	const limit = 20 * packetSize
	var b builder
	b.tables()
	// A picture starts with nothing to say what it is...
	b.pes(madeVideo, 0xE0, 90000, -1, 0, -1, []byte{0, 0, 0, 1, 0x09, 0xF0})
	start := len(b.out) - packetSize
	// ...and while everything else goes by...
	for range 17 {
		b.null()
	}
	// ...turns out to be a key picture.
	b.packet(madeVideo, false, 0, -1, append([]byte{0, 0, 1, 0x65, 0x88}, bytes.Repeat([]byte{0xA5}, 179)...))
	for range 5 {
		b.null()
	}
	for _, chunk := range []int{0, 1, 188, 1000} {
		segs := segmentAll(t, b.out, Options{MaxBytes: limit}, chunk)
		var out []byte
		for i, seg := range segs {
			if len(seg.Data) > limit {
				t.Errorf("chunks of %d: segment %d is %d bytes, limit %d", chunk, i, len(seg.Data), limit)
			}
			if len(seg.Data) <= 2*packetSize || pidOf(seg.Data) != pidPAT || pidOf(seg.Data[packetSize:]) != madePMT {
				t.Fatalf("chunks of %d: segment %d is not a PAT, a PMT and some of the stream", chunk, i)
			}
			out = append(out, seg.Data[2*packetSize:]...)
		}
		if len(segs) != 2 || len(segs[0].Data) != limit {
			t.Errorf("chunks of %d: %d segments, the first of %d bytes; want 2, the first of %d", chunk, len(segs), len(segs[0].Data), limit)
		}
		if !bytes.Equal(out, b.out[start:]) {
			t.Errorf("chunks of %d: the segments do not hold the stream from the picture on, byte for byte", chunk)
		}
	}
}

// Whatever is written, and however it is chunked, the same segments come out
// as when it is written at once; none is empty or over MaxBytes; and nothing
// is held that should not be. The streams are clips on end, damaged at
// random: bytes changed, put in and left out, and the start cut off.
func TestChunkingAtRandom(t *testing.T) {
	clips := [][]byte{channel.read(t), hevc.read(t), mpeg2.read(t), bframes.read(t), longgop.read(t), radio.read(t)}
	seeds := int64(150)
	if testing.Short() {
		seeds = 20
	}
	for seed := range seeds {
		r := rand.New(rand.NewSource(seed))
		var in []byte
		for range 1 + r.Intn(3) {
			in = append(in, clips[r.Intn(len(clips))]...)
		}
		for range r.Intn(6) {
			at := r.Intn(len(in))
			switch r.Intn(4) {
			case 0:
				in[at] ^= byte(1 + r.Intn(255))
			case 1:
				junk := make([]byte, 1+r.Intn(600))
				r.Read(junk)
				in = slices.Concat(in[:at], junk, in[at:])
			case 2:
				in = slices.Concat(in[:at], in[min(len(in), at+1+r.Intn(600)):])
			case 3:
				in = in[at/2:]
			}
		}
		o := Options{Target: time.Duration(r.Intn(3000)) * time.Millisecond, Max: time.Duration(r.Intn(6000)) * time.Millisecond}
		limit := defaultMaxBytes
		if r.Intn(2) == 0 {
			o.MaxBytes = packetSize * (4 + r.Intn(300))
			limit = o.MaxBytes
		}
		want := segmentAll(t, in, o, 0)
		for i, seg := range want {
			if len(seg.Data) > limit || len(seg.Data) < 3*packetSize || seg.Duration < 0 {
				t.Errorf("seed %d: segment %d is %d bytes (limit %d) and lasts %v", seed, i, len(seg.Data), limit, seg.Duration)
			}
		}

		var got []Segment
		s := NewSegmenter(o, func(seg Segment) { got = append(got, seg) })
		sizes := []int{3, 200, 1000, 20000}[r.Intn(4)]
		for rest := in; len(rest) > 0; {
			n := min(len(rest), 1+r.Intn(sizes))
			s.Write(rest[:n])
			rest = rest[n:]
			if len(s.buf) > limit || len(s.carry) >= 3*packetSize {
				t.Fatalf("seed %d: holding %d bytes of segment (limit %d) and %d of a Write", seed, len(s.buf), limit, len(s.carry))
			}
		}
		s.Close()
		if len(got) != len(want) {
			t.Fatalf("seed %d: %d segments in chunks of up to %d, %d at once", seed, len(got), sizes, len(want))
		}
		for i := range want {
			g, w := got[i], want[i]
			if g.Seq != w.Seq || g.Duration != w.Duration || g.Discontinuity != w.Discontinuity || !bytes.Equal(g.Data, w.Data) {
				t.Fatalf("seed %d: segment %d in chunks of up to %d is not what it is at once", seed, i, sizes)
			}
		}
	}
}
