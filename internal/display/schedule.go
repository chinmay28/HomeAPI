package display

import (
	"fmt"
	"math"
	"time"
)

// Sleep bounds and the fallback when no wake times are configured, in
// seconds. The device clamps nothing itself; what the header says is what it
// sleeps.
const (
	MinSleepSeconds     = 60
	MaxSleepSeconds     = 86400
	DefaultSleepSeconds = 43200

	// EarlyWakeTolerance is how early a device may wake and still count as
	// waking for that slot. The ESP32-C6's RC slow clock runs fast (measured
	// ~0.7% on the Minion 3, about 5 min over a 12 h sleep), so the 19:15
	// wake arrives at ~19:10. Without the tolerance, "the first wake time
	// after now" is that same 19:15: the device sleeps five more minutes and
	// wakes a second time, which redraws the panel twice and advances the
	// wake counter by two per slot. It is capped at half the shortest gap
	// between wake times, so closely spaced slots are never skipped.
	EarlyWakeTolerance = 30 * time.Minute
)

// NextWake computes when the device should wake next: the first of
// s.WakeTimes after now, as a wall-clock time in s.TZ. Building each candidate
// with time.Date in the loaded location makes DST transitions correct by
// construction — a 07:15 that does not exist on the spring-forward morning
// normalises forward, and the sleep is the real elapsed time either way.
//
// sleep is the whole seconds until next, clamped to [MinSleepSeconds,
// MaxSleepSeconds]; when the clamp bites, next is moved to agree with it so
// the two headers never disagree. An empty wake list sleeps
// DefaultSleepSeconds. A wake time less than earlyWakeTolerance(s) ahead of
// now is the slot this wake is serving (the device's clock ran fast), so it
// is skipped. No jitter is added: the device's RC clock drifts and the server
// re-anchors it every wake.
func NextWake(s Schedule, now time.Time) (next time.Time, sleep int, err error) {
	loc, err := time.LoadLocation(s.TZ)
	if err != nil {
		return time.Time{}, 0, fmt.Errorf("schedule.tz: %w", err)
	}
	if len(s.WakeTimes) == 0 {
		return now.Add(DefaultSleepSeconds * time.Second).In(loc), DefaultSleepSeconds, nil
	}

	tol, err := earlyWakeTolerance(s.WakeTimes)
	if err != nil {
		return time.Time{}, 0, err
	}
	local := now.In(loc)
	var best time.Time
	for dayOffset := 0; dayOffset <= 2 && best.IsZero(); dayOffset++ {
		day := local.AddDate(0, 0, dayOffset)
		for _, wt := range s.WakeTimes {
			h, m, err := parseHHMM(wt)
			if err != nil {
				return time.Time{}, 0, fmt.Errorf("schedule.wake_times: %w", err)
			}
			cand := time.Date(day.Year(), day.Month(), day.Day(), h, m, 0, 0, loc)
			if cand.Sub(now) < tol || !cand.After(now) {
				continue
			}
			if best.IsZero() || cand.Before(best) {
				best = cand
			}
		}
	}
	if best.IsZero() {
		// Unreachable with a non-empty list: tomorrow always has a candidate.
		return now.Add(DefaultSleepSeconds * time.Second).In(loc), DefaultSleepSeconds, nil
	}

	sleep = int(math.Ceil(best.Sub(now).Seconds()))
	switch {
	case sleep < MinSleepSeconds:
		sleep = MinSleepSeconds
		best = now.Add(MinSleepSeconds * time.Second)
	case sleep > MaxSleepSeconds:
		sleep = MaxSleepSeconds
		best = now.Add(MaxSleepSeconds * time.Second)
	}
	return best.In(loc), sleep, nil
}

// earlyWakeTolerance is EarlyWakeTolerance, capped at half the shortest gap
// between two distinct wake times on the 24 h clock, so a wake that is early
// for one slot can never be mistaken for having served the next.
func earlyWakeTolerance(wakeTimes []string) (time.Duration, error) {
	mins := make(map[int]bool, len(wakeTimes))
	for _, wt := range wakeTimes {
		h, m, err := parseHHMM(wt)
		if err != nil {
			return 0, fmt.Errorf("schedule.wake_times: %w", err)
		}
		mins[h*60+m] = true
	}
	tol := EarlyWakeTolerance
	for a := range mins {
		for b := range mins {
			if a == b {
				continue
			}
			gap := (b - a + 24*60) % (24 * 60)
			if half := time.Duration(gap) * time.Minute / 2; half < tol {
				tol = half
			}
		}
	}
	return tol, nil
}
