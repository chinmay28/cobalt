package transfers

import (
	"math"
	"sync"
)

// meter says how fast a job is going, now.
//
// A job moves bytes in two turns: a part is read from the portal, then sent
// to the share. Each turn has its own speed, measured only while it is that
// turn's go and smoothed over the last few seconds. What a job manages end to
// end is what the two allow between them: a part takes its size over one
// speed and then its size over the other, so the whole goes at
// read × send / (read + send). Said that way the number holds steady from one
// turn to the next, and drops when either side stalls.
//
// Until something has been sent, the reading speed stands for the whole: that
// is all there is to go by, and with the share on the same network it is
// nearly the truth.
//
// It is safe for use by many goroutines at once: bytes are counted where they
// are read and written.
type meter struct {
	// clock is a clock that only goes forward, in milliseconds.
	clock func() int64

	mu    sync.Mutex
	reads lane
	sends lane
}

func newMeter(clock func() int64) *meter { return &meter{clock: clock} }

// reading: a part is being read from the portal, from now.
func (m *meter) reading() {
	m.mu.Lock()
	defer m.mu.Unlock()
	now := m.clock()
	m.sends.rest(now)
	m.reads.goes(now)
}

// sending: a part is being sent to the share, from now.
func (m *meter) sending() {
	m.mu.Lock()
	defer m.mu.Unlock()
	now := m.clock()
	m.reads.rest(now)
	m.sends.goes(now)
}

// idle: neither, from now: time that passes is not held against either speed.
func (m *meter) idle() {
	m.mu.Lock()
	defer m.mu.Unlock()
	now := m.clock()
	m.reads.rest(now)
	m.sends.rest(now)
}

// read: n bytes arrived from the portal.
func (m *meter) read(n int) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.reads.add(n, m.clock())
}

// sent: n bytes went to the share.
func (m *meter) sent(n int) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.sends.add(n, m.clock())
}

// rate is bytes a second, end to end; 0 before anything has moved.
func (m *meter) rate() int64 {
	m.mu.Lock()
	defer m.mu.Unlock()
	now := m.clock()
	read, reading := m.reads.rate(now)
	sent, sending := m.sends.rate(now)
	switch {
	case !reading && !sending:
		return 0
	case !reading:
		return int64(sent)
	case !sending:
		return int64(read)
	case read+sent <= 0:
		return 0
	}
	return int64(read * sent / (read + sent))
}

const (
	// stretch is how much time makes one measure, in milliseconds.
	stretch = 500
	// memory is how far back the speed remembers: it is mostly the last
	// second or two.
	memory = 1000.0
	// soon is the least time worth a first guess.
	soon = 100
)

// lane is one turn's speed: bytes over the time it was that turn's go,
// lately.
type lane struct {
	speed    float64
	measured bool
	bytes    int64
	millis   int64
	since    int64
	going    bool
}

func (l *lane) goes(now int64) {
	if !l.going {
		l.going, l.since = true, now
	}
}

func (l *lane) rest(now int64) {
	l.settle(now)
	l.going = false
}

func (l *lane) add(count int, now int64) {
	l.bytes += int64(count)
	l.settle(now)
}

// rate is the lane's speed, and whether there is one to say yet.
func (l *lane) rate(now int64) (float64, bool) {
	l.settle(now)
	if l.measured {
		return l.speed, true
	}
	// Before the first stretch is up, what there is so far is better than
	// nothing.
	if l.millis >= soon && l.bytes > 0 {
		return float64(l.bytes) * 1000 / float64(l.millis), true
	}
	return 0, false
}

// settle counts the time gone by, and folds each full stretch into the
// speed: recent ones count for more.
func (l *lane) settle(now int64) {
	if l.going {
		if now > l.since {
			l.millis += now - l.since
		}
		l.since = now
	}
	if l.millis < stretch {
		return
	}
	latest := float64(l.bytes) * 1000 / float64(l.millis)
	// The longer the stretch, the more of the old speed it replaces.
	weight := 1 - math.Exp(-float64(l.millis)/memory)
	if l.measured {
		l.speed = l.speed*(1-weight) + latest*weight
	} else {
		l.speed, l.measured = latest, true
	}
	l.bytes, l.millis = 0, 0
}
