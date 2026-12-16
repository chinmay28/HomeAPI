package db

// Deciding what to do about one entry, given this instance's copy of it and
// the other's. Nothing here reads or writes anything: it is the whole verdict
// table of a sync, kept apart so every case can be tested by itself.

// copyState is what an instance holds for an entry.
type copyState int

const (
	// absent: never heard of it.
	absent copyState = iota
	// live: has the entry.
	live
	// deleted: has a tombstone, the record that it was deleted.
	deleted
)

// syncCopy is one instance's copy of an entry: whether it has it, the version
// of that, and the value where there is one.
type syncCopy struct {
	state copyState
	vv    VV
	value string
}

// action is what applying the other instance's copy does here.
type action int

const (
	// actNone: theirs is the same or older; mine stands.
	actNone action = iota
	// actInsert: create the entry here as they have it, at their version.
	actInsert
	// actUpdate: overwrite the value here with theirs, at their version.
	actUpdate
	// actDelete: delete the entry here and keep their tombstone.
	actDelete
	// actTombstone: nothing to delete here, but keep their tombstone, so a
	// stale copy of the entry arriving later is known to be stale.
	actTombstone
	// actJoin: both sides made the same change separately. Nothing differs
	// but the versions, which become one that has seen both.
	actJoin
	// actConflict: each side made a change the other has not seen, and the
	// results differ. Nothing is overwritten; a person is asked.
	actConflict
)

// decide compares the two copies of one entry and says what to do here. The
// rules:
//
//   - a copy that has seen everything the other has, and more, wins;
//   - where each has seen something the other has not, the same outcome on
//     both (the same value, or deleted on both) is simply agreed, and a
//     different outcome is a conflict;
//   - versions that claim to be equal over different contents are a conflict
//     too. That cannot come from ordinary use, and guessing would hide it.
func decide(mine, theirs syncCopy) action {
	if theirs.state == absent {
		return actNone
	}
	if mine.state == absent {
		if theirs.state == live {
			return actInsert
		}
		return actTombstone
	}

	same := mine.state == theirs.state && (mine.state == deleted || mine.value == theirs.value)
	switch theirs.vv.Compare(mine.vv) {
	case Newer:
		switch {
		case theirs.state == deleted && mine.state == live:
			return actDelete
		case theirs.state == deleted:
			return actTombstone
		case mine.state == live:
			return actUpdate
		}
		return actInsert
	case Concurrent:
		if same {
			return actJoin
		}
		return actConflict
	case Equal:
		if !same {
			return actConflict
		}
	}
	return actNone
}
