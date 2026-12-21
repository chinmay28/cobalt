package transfers

// How much of a file to send at a time.
//
// A part is what is lost and sent again when the link drops, and what is held
// in memory, so it should be small; each part is also a request, so not too
// small. About eight seconds of what the link carries is the balance: on slow
// Wi-Fi an interruption costs seconds, on a fast one a film is not ten
// thousand requests.
const (
	mib = 1 << 20
	// partSeconds is how much of the link's throughput one part is.
	partSeconds = 8
	// unmeasuredPart is a part before there is a measurement.
	unmeasuredPart = 4 * mib
	// LargestPart is the most a part ever holds, whatever the share takes.
	LargestPart = 16 * mib
	// mostParts is how many parts a file is cut into at most, while the
	// limit allows.
	mostParts = 2000
)

// PartSize is the size for the next part of a file of total bytes (0 or less
// if unknown) over a link last measured at bytesPerSecond (0 or less before
// any measure), for a share that takes at most max in one part.
//
// It is between 1 MiB and 16 MiB, never over max or the file itself, and
// never so small that the file would take more than 2000 parts.
func PartSize(total, bytesPerSecond, max int64) int {
	ceiling := min(max, LargestPart)
	if ceiling < 1 {
		ceiling = 1
	}
	floor := min(mib, ceiling)
	size := int64(unmeasuredPart)
	if bytesPerSecond > 0 {
		size = bytesPerSecond * partSeconds
	}
	if total > 0 {
		size = max64(size, (total+mostParts-1)/mostParts)
	}
	size = min(max64(size, floor), ceiling)
	if total > 0 {
		size = min(size, total)
	}
	return int(size)
}

func max64(a, b int64) int64 {
	if a > b {
		return a
	}
	return b
}
