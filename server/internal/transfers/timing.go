package transfers

import "time"

// timing is how long to wait for what. Kept in one place so that tests can
// run a day's worth of trouble in a second.
type timing struct {
	// backoff is how long to wait before try number n (from 0) of something
	// that just failed.
	backoff func(n int) time.Duration
	// sinkPatience is how long the share may fail to take a part of a file
	// before the job gives up.
	sinkPatience time.Duration
	// livePartPatience is how long a part of a recording is held on to: the
	// channel does not wait, so its bytes pile up.
	livePartPatience time.Duration
	// storingPoll is how often to ask whether a file that is all there has
	// been stored.
	storingPoll time.Duration
	// storeTries is how many times the share may fail to store a file before
	// the job gives up.
	storeTries int
	// liveFlushAfter is how long a recording's bytes wait for a part to fill
	// before they are sent anyway.
	liveFlushAfter time.Duration
	// speedEvery is how often a running job says how fast it is going; 0 for
	// never.
	speedEvery time.Duration
	// checkpointEvery is how often, at most, progress is written down.
	checkpointEvery time.Duration
	// sourceFailures is how many times in a row a file's source may fail,
	// with nothing read in between.
	sourceFailures int
	// restarts is how many times a file is begun again because the share
	// lost it.
	restarts int
	// reloadShare and reloadSoonest are how soon a live playlist is read
	// again: a share of its segment length, and the soonest.
	reloadShare   float64
	reloadSoonest time.Duration
	// slice is the longest a recording goes without looking at the clock.
	slice time.Duration
	// readIdle is how long a stream may bring nothing before it is taken to
	// have stopped. It is the network's time, not the clock's.
	readIdle time.Duration
	// discardWithin is how long the share is given to drop a cancelled
	// upload.
	discardWithin time.Duration
}

func defaultTiming() timing {
	return timing{
		backoff: func(n int) time.Duration {
			return min(30*time.Second, time.Second<<min(n, 5))
		},
		sinkPatience:     5 * time.Minute,
		livePartPatience: 20 * time.Second,
		storingPoll:      5 * time.Second,
		storeTries:       4,
		liveFlushAfter:   15 * time.Second,
		speedEvery:       time.Second,
		checkpointEvery:  time.Second,
		sourceFailures:   10,
		restarts:         3,
		reloadShare:      0.5,
		reloadSoonest:    500 * time.Millisecond,
		slice:            250 * time.Millisecond,
		readIdle:         20 * time.Second,
		discardWithin:    10 * time.Second,
	}
}
