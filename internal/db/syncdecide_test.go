package db

import "testing"

func (a action) String() string {
	return [...]string{"none", "insert", "update", "delete", "tombstone", "join", "conflict"}[a]
}

// TestDecide is the verdict table of a sync, one case per line: what this
// instance holds, what the other sent, and what is done about it here.
func TestDecide(t *testing.T) {
	has := func(vv VV, value string) syncCopy { return syncCopy{state: live, vv: vv, value: value} }
	gone := func(vv VV) syncCopy { return syncCopy{state: deleted, vv: vv} }
	none := syncCopy{}

	base := VV{"a": 1}             // what both held when they last agreed
	mineOn := VV{"a": 2}           // then changed here ("a")
	theirsOn := VV{"a": 1, "b": 1} // or changed there ("b")

	tests := []struct {
		name         string
		mine, theirs syncCopy
		want         action
	}{
		// Never heard of it here.
		{"new entry from the other side", none, has(base, "x"), actInsert},
		{"a deletion of something never held is remembered", none, gone(mineOn), actTombstone},
		{"nothing sent, nothing done", has(base, "x"), none, actNone},

		// In step.
		{"same version, same value", has(base, "x"), has(base, "x"), actNone},
		{"both hold the same tombstone", gone(mineOn), gone(mineOn), actNone},

		// One side moved on.
		{"changed there", has(base, "x"), has(theirsOn, "y"), actUpdate},
		{"changed here", has(mineOn, "y"), has(base, "x"), actNone},
		{"deleted there", has(base, "x"), gone(theirsOn), actDelete},
		{"deleted here, they still have the old copy", gone(mineOn), has(base, "x"), actNone},
		{"deleted here, made again there afterwards", gone(mineOn), has(VV{"a": 2, "b": 1}, "z"), actInsert},
		{"made again here after their deletion", has(VV{"a": 1, "b": 2}, "z"), gone(theirsOn), actNone},
		{"their tombstone is the newer of two", gone(mineOn), gone(VV{"a": 2, "b": 1}), actTombstone},
		{"their tombstone is the older of two", gone(VV{"a": 2, "b": 1}), gone(mineOn), actNone},

		// Both moved on while apart.
		{"changed on both, differently", has(mineOn, "y"), has(theirsOn, "z"), actConflict},
		{"changed on both, to the same value", has(mineOn, "y"), has(theirsOn, "y"), actJoin},
		{"changed here, deleted there", has(mineOn, "y"), gone(theirsOn), actConflict},
		{"deleted here, changed there", gone(mineOn), has(theirsOn, "z"), actConflict},
		{"deleted on both", gone(mineOn), gone(theirsOn), actJoin},

		// Made separately on each, never having been in touch.
		{"same key made on both with different values", has(VV{"a": 1}, "x"), has(VV{"b": 1}, "y"), actConflict},
		{"same key made on both with the same value", has(VV{"a": 1}, "x"), has(VV{"b": 1}, "x"), actJoin},
		{"same key made on both, empty values", has(VV{"a": 1}, ""), has(VV{"b": 1}, ""), actJoin},

		// Versions that agree over contents that do not.
		{"equal versions, different values", has(base, "x"), has(base, "y"), actConflict},
		{"equal versions, one deleted", has(base, "x"), gone(base), actConflict},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := decide(tt.mine, tt.theirs); got != tt.want {
				t.Errorf("decide = %v, want %v", got, tt.want)
			}
		})
	}
}

// TestDecideIsSymmetric: whatever one side is told to do, the other side's
// verdict on the mirrored pair must lead to the same place — or both must be
// told to ask.
func TestDecideIsSymmetric(t *testing.T) {
	versions := []VV{{"a": 1}, {"a": 2}, {"a": 1, "b": 1}, {"b": 1}, {"a": 2, "b": 1}}
	var copies []syncCopy
	for _, vv := range versions {
		copies = append(copies,
			syncCopy{state: live, vv: vv, value: "x"},
			syncCopy{state: live, vv: vv, value: "y"},
			syncCopy{state: deleted, vv: vv})
	}
	takes := func(a action) bool {
		return a == actInsert || a == actUpdate || a == actDelete || a == actTombstone
	}
	for _, l := range copies {
		for _, r := range copies {
			here, there := decide(l, r), decide(r, l)
			switch {
			case here == actConflict || there == actConflict:
				if here != there {
					t.Errorf("%+v / %+v: one side asks (%v) and the other does not (%v)", l, r, here, there)
				}
			case here == actJoin || there == actJoin:
				if here != there {
					t.Errorf("%+v / %+v: %v here but %v there", l, r, here, there)
				}
			case takes(here) && takes(there):
				t.Errorf("%+v / %+v: each side would take the other's copy (%v, %v)", l, r, here, there)
			}
		}
	}
}
