package db

import (
	"errors"
	"path/filepath"
	"testing"

	"github.com/chinmay28/homeapi/internal/models"
)

// --- helpers ---

func mustCreate(t *testing.T, s *Store, category, key, value string) *models.Entry {
	t.Helper()
	e, err := s.CreateEntry(&models.Entry{Category: category, Key: key, Value: value})
	if err != nil {
		t.Fatalf("CreateEntry(%s/%s): %v", category, key, err)
	}
	return e
}

func mustSet(t *testing.T, s *Store, category, key, value string) {
	t.Helper()
	var id int64
	if err := s.db.QueryRow(`SELECT id FROM entries WHERE category = ? AND key = ?`, category, key).Scan(&id); err != nil {
		t.Fatalf("finding %s/%s: %v", category, key, err)
	}
	if _, err := s.UpdateEntry(id, nil, nil, &value); err != nil {
		t.Fatalf("UpdateEntry(%s/%s): %v", category, key, err)
	}
}

func mustDelete(t *testing.T, s *Store, category, key string) {
	t.Helper()
	res, err := s.db.Exec(`DELETE FROM entries WHERE category = ? AND key = ?`, category, key)
	if err != nil {
		t.Fatalf("deleting %s/%s: %v", category, key, err)
	}
	if n, _ := res.RowsAffected(); n != 1 {
		t.Fatalf("deleting %s/%s removed %d rows", category, key, n)
	}
}

func instanceOf(t *testing.T, s *Store) string {
	t.Helper()
	instance, err := s.SyncInstance()
	if err != nil || instance == "" {
		t.Fatalf("SyncInstance = %q, %v", instance, err)
	}
	return instance
}

// versionOf is the entry's version, or its tombstone's where it is deleted.
func versionOf(t *testing.T, s *Store, category, key string) (vv VV, isLive bool) {
	t.Helper()
	var raw string
	err := s.db.QueryRow(`SELECT vv FROM entries WHERE category = ? AND key = ?`, category, key).Scan(&raw)
	if err == nil {
		return decodeVV(raw), true
	}
	if err := s.db.QueryRow(`SELECT vv FROM sync_tombstones WHERE category = ? AND key = ?`, category, key).Scan(&raw); err != nil {
		t.Fatalf("%s/%s is neither an entry nor a tombstone: %v", category, key, err)
	}
	return decodeVV(raw), false
}

// contents is what a person sees of a store: category/key → value.
func contents(t *testing.T, s *Store) map[string]string {
	t.Helper()
	all, err := s.ExportAll()
	if err != nil {
		t.Fatal(err)
	}
	out := map[string]string{}
	for _, e := range all {
		out[e.Category+"/"+e.Key] = e.Value
	}
	return out
}

func wantContents(t *testing.T, s *Store, want map[string]string) {
	t.Helper()
	got := contents(t, s)
	if len(got) != len(want) {
		t.Errorf("holds %v, want %v", got, want)
		return
	}
	for k, v := range want {
		if g, ok := got[k]; !ok || g != v {
			t.Errorf("holds %v, want %v", got, want)
			return
		}
	}
}

// send is half an exchange: to takes from's state.
func send(t *testing.T, from, to *Store) *SyncResult {
	t.Helper()
	state, err := from.ExportSync()
	if err != nil {
		t.Fatalf("ExportSync: %v", err)
	}
	res, err := to.ApplySync(state)
	if err != nil {
		t.Fatalf("ApplySync: %v", err)
	}
	return res
}

// exchange is what peersync does: the callee takes the caller's state, then
// the caller takes the callee's.
func exchange(t *testing.T, caller, callee *Store) {
	t.Helper()
	send(t, caller, callee)
	send(t, callee, caller)
}

func conflictsOn(t *testing.T, s *Store) []SyncConflict {
	t.Helper()
	list, err := s.ListSyncConflicts()
	if err != nil {
		t.Fatalf("ListSyncConflicts: %v", err)
	}
	return list
}

// wantSame checks that both hold the same entries and neither is asking
// anything.
func wantSame(t *testing.T, a, b *Store) {
	t.Helper()
	ca, cb := contents(t, a), contents(t, b)
	if len(ca) != len(cb) {
		t.Fatalf("the two differ:\n a %v\n b %v", ca, cb)
	}
	for k, v := range ca {
		if cb[k] != v {
			t.Fatalf("the two differ:\n a %v\n b %v", ca, cb)
		}
	}
	if n := len(conflictsOn(t, a)) + len(conflictsOn(t, b)); n != 0 {
		t.Fatalf("%d conflicts left over", n)
	}
}

// pair returns two stores that have synced once and both hold watch/AAPL.
func pair(t *testing.T) (a, b *Store) {
	t.Helper()
	a, b = newTestStore(t), newTestStore(t)
	mustCreate(t, a, "watch", "AAPL", "Apple")
	exchange(t, a, b)
	wantSame(t, a, b)
	return a, b
}

// --- every write path is counted ---

func TestTriggersCountEveryWritePath(t *testing.T) {
	str := func(s string) *string { return &s }

	tests := []struct {
		name string
		do   func(t *testing.T, s *Store)
		// want is the number of changes by this instance on each entry after
		// do; live says whether it should still be an entry.
		want map[string]int64
		live map[string]bool
	}{
		{
			name: "create",
			do:   func(t *testing.T, s *Store) { mustCreate(t, s, "c", "k", "v") },
			want: map[string]int64{"c/k": 1}, live: map[string]bool{"c/k": true},
		},
		{
			name: "update of the value",
			do: func(t *testing.T, s *Store) {
				e := mustCreate(t, s, "c", "k", "v")
				s.UpdateEntry(e.ID, nil, nil, str("v2"))
				s.UpdateEntry(e.ID, nil, nil, str("v3"))
			},
			want: map[string]int64{"c/k": 3}, live: map[string]bool{"c/k": true},
		},
		{
			name: "saving an entry as it already was is not a change",
			do: func(t *testing.T, s *Store) {
				e := mustCreate(t, s, "c", "k", "v")
				s.UpdateEntry(e.ID, str("c"), str("k"), str("v"))
			},
			want: map[string]int64{"c/k": 1}, live: map[string]bool{"c/k": true},
		},
		{
			name: "delete leaves a tombstone one change on",
			do: func(t *testing.T, s *Store) {
				e := mustCreate(t, s, "c", "k", "v")
				s.DeleteEntry(e.ID)
			},
			want: map[string]int64{"c/k": 2}, live: map[string]bool{"c/k": false},
		},
		{
			name: "an entry made again carries on from its deletion",
			do: func(t *testing.T, s *Store) {
				e := mustCreate(t, s, "c", "k", "v")
				s.DeleteEntry(e.ID)
				mustCreate(t, s, "c", "k", "again")
			},
			want: map[string]int64{"c/k": 3}, live: map[string]bool{"c/k": true},
		},
		{
			name: "a rename is the old key deleted and the new one made",
			do: func(t *testing.T, s *Store) {
				e := mustCreate(t, s, "c", "k", "v")
				s.UpdateEntry(e.ID, nil, str("k2"), nil)
			},
			want: map[string]int64{"c/k": 2, "c/k2": 1}, live: map[string]bool{"c/k": false, "c/k2": true},
		},
		{
			name: "a move to another category likewise",
			do: func(t *testing.T, s *Store) {
				e := mustCreate(t, s, "c", "k", "v")
				s.UpdateEntry(e.ID, str("d"), nil, str("v2"))
			},
			want: map[string]int64{"c/k": 2, "d/k": 1}, live: map[string]bool{"c/k": false, "d/k": true},
		},
		{
			name: "renaming back carries on from the tombstone left behind",
			do: func(t *testing.T, s *Store) {
				e := mustCreate(t, s, "c", "k", "v")
				s.UpdateEntry(e.ID, nil, str("k2"), nil)
				s.UpdateEntry(e.ID, nil, str("k"), nil)
			},
			want: map[string]int64{"c/k": 3, "c/k2": 2}, live: map[string]bool{"c/k": true, "c/k2": false},
		},
		{
			name: "bulk delete",
			do: func(t *testing.T, s *Store) {
				mustCreate(t, s, "c", "k", "v")
				mustCreate(t, s, "c", "k2", "v")
				mustCreate(t, s, "d", "k", "v")
				if _, err := s.BulkDeleteEntries(models.BulkDeleteParams{Category: "c"}); err != nil {
					t.Fatal(err)
				}
			},
			want: map[string]int64{"c/k": 2, "c/k2": 2, "d/k": 1},
			live: map[string]bool{"c/k": false, "c/k2": false, "d/k": true},
		},
		{
			name: "import, merge mode: new entries counted, existing ones untouched",
			do: func(t *testing.T, s *Store) {
				mustCreate(t, s, "c", "k", "v")
				if _, err := s.ImportEntries([]models.Entry{
					{Category: "c", Key: "k", Value: "ignored"}, {Category: "c", Key: "new", Value: "n"},
				}, "merge"); err != nil {
					t.Fatal(err)
				}
			},
			want: map[string]int64{"c/k": 1, "c/new": 1}, live: map[string]bool{"c/k": true, "c/new": true},
		},
		{
			name: "import, replace mode: an overwrite is a change, the same value is not",
			do: func(t *testing.T, s *Store) {
				mustCreate(t, s, "c", "k", "v")
				mustCreate(t, s, "c", "same", "v")
				if _, err := s.ImportEntries([]models.Entry{
					{Category: "c", Key: "k", Value: "v2"}, {Category: "c", Key: "same", Value: "v"},
					{Category: "c", Key: "new", Value: "n"},
				}, "replace"); err != nil {
					t.Fatal(err)
				}
			},
			want: map[string]int64{"c/k": 2, "c/same": 1, "c/new": 1},
			live: map[string]bool{"c/k": true, "c/same": true, "c/new": true},
		},
		{
			name: "a row written by hand, as sqlite3 would",
			do: func(t *testing.T, s *Store) {
				if _, err := s.db.Exec(`INSERT INTO entries (key, value) VALUES ('k', 'v')`); err != nil {
					t.Fatal(err)
				}
				if _, err := s.db.Exec(`UPDATE entries SET value = 'v2' WHERE key = 'k'`); err != nil {
					t.Fatal(err)
				}
			},
			want: map[string]int64{"default/k": 2}, live: map[string]bool{"default/k": true},
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			s := newTestStore(t)
			me := instanceOf(t, s)
			tt.do(t, s)
			for name, want := range tt.want {
				category, key, _ := cutSlash(name)
				vv, isLive := versionOf(t, s, category, key)
				if vv[me] != want || len(vv) != 1 {
					t.Errorf("%s: version %v, want {%s: %d}", name, vv, me, want)
				}
				if isLive != tt.live[name] {
					t.Errorf("%s: live = %v, want %v", name, isLive, tt.live[name])
				}
			}
			// An entry and a tombstone for the same name never coexist.
			var both int
			s.db.QueryRow(`SELECT COUNT(*) FROM entries e JOIN sync_tombstones t
				ON t.category = e.category AND t.key = e.key`).Scan(&both)
			if both != 0 {
				t.Errorf("%d names are both an entry and a tombstone", both)
			}
		})
	}
}

func cutSlash(s string) (string, string, bool) {
	for i := range s {
		if s[i] == '/' {
			return s[:i], s[i+1:], true
		}
	}
	return s, "", false
}

// --- one side changes, the other catches up ---

func TestSyncCarriesChangesBothWays(t *testing.T) {
	a, b := pair(t)

	// Each makes changes the other does not see: "the other was down".
	mustCreate(t, a, "watch", "MSFT", "Microsoft")
	mustSet(t, a, "watch", "AAPL", "Apple Inc.")
	mustCreate(t, b, "notes", "todo", "milk")
	mustCreate(t, b, "config", "temp", "72")
	mustDelete(t, b, "config", "temp")

	exchange(t, b, a) // whichever of the two calls
	wantSame(t, a, b)
	wantContents(t, a, map[string]string{
		"watch/AAPL": "Apple Inc.", "watch/MSFT": "Microsoft", "notes/todo": "milk",
	})

	// A deletion arrives as a deletion.
	mustDelete(t, a, "notes", "todo")
	exchange(t, a, b)
	wantSame(t, a, b)
	if _, ok := contents(t, b)["notes/todo"]; ok {
		t.Error("the deletion did not reach the other side")
	}
}

func TestSyncCarriesTimestamps(t *testing.T) {
	a, b := pair(t)
	ea, _ := a.GetEntryByKey("AAPL")
	eb, _ := b.GetEntryByKey("AAPL")
	if !ea.UpdatedAt.Equal(eb.UpdatedAt) || !ea.CreatedAt.Equal(eb.CreatedAt) {
		t.Errorf("timestamps differ: %v/%v here, %v/%v there", ea.CreatedAt, ea.UpdatedAt, eb.CreatedAt, eb.UpdatedAt)
	}
	// Stored in the same text format as every other row (see driver_compat_test.go).
	var raw string
	b.db.QueryRow(`SELECT CAST(updated_at AS TEXT) FROM entries WHERE key = 'AAPL'`).Scan(&raw)
	if want := ea.UpdatedAt.Format("2006-01-02 15:04:05.999999999-07:00"); raw != want {
		t.Errorf("a synced row is stored as %q, want %q", raw, want)
	}
}

func TestSyncIsIdempotentAndWritesNothingWhenInStep(t *testing.T) {
	a, b := pair(t)
	mustSet(t, a, "watch", "AAPL", "changed")
	state, _ := a.ExportSync()

	first, err := b.ApplySync(state)
	if err != nil || first.Updated != 1 {
		t.Fatalf("first apply = %+v, %v", first, err)
	}
	var before, after int64
	b.db.QueryRow(`SELECT total_changes()`).Scan(&before)
	for i := 0; i < 3; i++ {
		again, err := b.ApplySync(state)
		if err != nil || again.Changed() || again.Conflicts != 0 {
			t.Fatalf("applying the same state again = %+v, %v", again, err)
		}
	}
	b.db.QueryRow(`SELECT total_changes()`).Scan(&after)
	if after != before {
		t.Errorf("re-applying a state wrote %d rows; an idle pair must not write", after-before)
	}

	// An old state arriving late changes nothing either.
	mustSet(t, b, "watch", "AAPL", "newer still")
	if res, err := b.ApplySync(state); err != nil || res.Changed() || res.Conflicts != 0 {
		t.Fatalf("applying a stale state = %+v, %v", res, err)
	}
	wantContents(t, b, map[string]string{"watch/AAPL": "newer still"})
}

func TestSyncedChangesAreNotCountedAsLocalOnes(t *testing.T) {
	a, b := pair(t)
	va, _ := versionOf(t, a, "watch", "AAPL")
	vb, _ := versionOf(t, b, "watch", "AAPL")
	if va.Compare(vb) != Equal || len(vb) != 1 {
		t.Errorf("after a sync the versions are %v and %v; the receiver must not add a change of its own", va, vb)
	}
	mustDelete(t, a, "watch", "AAPL")
	exchange(t, a, b)
	va, _ = versionOf(t, a, "watch", "AAPL")
	vb, live := versionOf(t, b, "watch", "AAPL")
	if live || va.Compare(vb) != Equal {
		t.Errorf("tombstones differ after a synced deletion: %v and %v (live %v)", va, vb, live)
	}
}

// Deleting an entry and making it again under the same key — what a script
// that rewrites its data does — must arrive as the new value, not be mistaken
// for the old entry.
func TestSyncDeleteAndRecreate(t *testing.T) {
	a, b := pair(t)
	mustDelete(t, a, "watch", "AAPL")
	mustCreate(t, a, "watch", "AAPL", "made again")
	exchange(t, a, b)
	wantSame(t, a, b)
	wantContents(t, b, map[string]string{"watch/AAPL": "made again"})

	// And the same when the deletion was synced before the entry came back.
	mustDelete(t, b, "watch", "AAPL")
	exchange(t, a, b)
	wantContents(t, a, map[string]string{})
	mustCreate(t, a, "watch", "AAPL", "third time")
	exchange(t, b, a)
	wantSame(t, a, b)
	wantContents(t, b, map[string]string{"watch/AAPL": "third time"})
}

func TestSyncRename(t *testing.T) {
	a, b := pair(t)
	e, _ := a.GetEntryByKey("AAPL")
	newKey, newCat := "APPLE", "stocks"
	if _, err := a.UpdateEntry(e.ID, &newCat, &newKey, nil); err != nil {
		t.Fatal(err)
	}
	exchange(t, a, b)
	wantSame(t, a, b)
	wantContents(t, b, map[string]string{"stocks/APPLE": "Apple"})
}

// --- made separately on each ---

func TestSameKeyMadeOnBoth(t *testing.T) {
	tests := []struct {
		name         string
		mine, theirs string
		conflict     bool
	}{
		{"same value is not a conflict", "72", "72", false},
		{"different values are asked about", "72", "68", true},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			a, b := newTestStore(t), newTestStore(t)
			mustCreate(t, a, "config", "temp", tt.mine)
			mustCreate(t, b, "config", "temp", tt.theirs)
			mustCreate(t, b, "config", "other", "x")
			exchange(t, a, b)

			if !tt.conflict {
				wantSame(t, a, b)
				exchange(t, a, b)
				wantSame(t, a, b)
				return
			}
			ca, cb := conflictsOn(t, a), conflictsOn(t, b)
			if len(ca) != 1 || len(cb) != 1 {
				t.Fatalf("conflicts: %d here, %d there, want one each", len(ca), len(cb))
			}
			if ca[0].Mine.Value != tt.mine || ca[0].Theirs.Value != tt.theirs ||
				cb[0].Mine.Value != tt.theirs || cb[0].Theirs.Value != tt.mine {
				t.Errorf("conflict sides wrong: %+v / %+v and %+v / %+v", ca[0].Mine, ca[0].Theirs, cb[0].Mine, cb[0].Theirs)
			}
			// Neither value was overwritten, and no second entry appeared.
			if got := contents(t, a)["config/temp"]; got != tt.mine {
				t.Errorf("here it now reads %q", got)
			}
			if got := contents(t, b)["config/temp"]; got != tt.theirs {
				t.Errorf("there it now reads %q", got)
			}
			if len(contents(t, a)) != 2 || len(contents(t, b)) != 2 {
				t.Errorf("duplicates: %v / %v", contents(t, a), contents(t, b))
			}
		})
	}
}

// --- conflicts ---

func TestConflictIsParkedThenSettled(t *testing.T) {
	type side int
	const (
		onA side = iota
		onB
	)
	tests := []struct {
		name string
		// diverge makes the two disagree about watch/AAPL.
		diverge func(t *testing.T, a, b *Store)
		// The conflict as A sees it: nil is "deleted".
		mine, theirs *string
		where        side
		keepTheirs   bool
		// want is watch/AAPL on both afterwards; nil is "gone".
		want *string
	}{
		{
			name: "both changed it; settled on A keeping A's",
			diverge: func(t *testing.T, a, b *Store) {
				mustSet(t, a, "watch", "AAPL", "from A")
				mustSet(t, b, "watch", "AAPL", "from B")
			},
			mine: strp("from A"), theirs: strp("from B"), where: onA, keepTheirs: false, want: strp("from A"),
		},
		{
			name: "both changed it; settled on A keeping B's",
			diverge: func(t *testing.T, a, b *Store) {
				mustSet(t, a, "watch", "AAPL", "from A")
				mustSet(t, b, "watch", "AAPL", "from B")
			},
			mine: strp("from A"), theirs: strp("from B"), where: onA, keepTheirs: true, want: strp("from B"),
		},
		{
			name: "both changed it; settled on B keeping B's",
			diverge: func(t *testing.T, a, b *Store) {
				mustSet(t, a, "watch", "AAPL", "from A")
				mustSet(t, b, "watch", "AAPL", "from B")
			},
			mine: strp("from A"), theirs: strp("from B"), where: onB, keepTheirs: false, want: strp("from B"),
		},
		{
			name: "both changed it; settled on B keeping A's",
			diverge: func(t *testing.T, a, b *Store) {
				mustSet(t, a, "watch", "AAPL", "from A")
				mustSet(t, b, "watch", "AAPL", "from B")
			},
			mine: strp("from A"), theirs: strp("from B"), where: onB, keepTheirs: true, want: strp("from A"),
		},
		{
			name: "changed on A, deleted on B; the change is kept",
			diverge: func(t *testing.T, a, b *Store) {
				mustSet(t, a, "watch", "AAPL", "from A")
				mustDelete(t, b, "watch", "AAPL")
			},
			mine: strp("from A"), theirs: nil, where: onA, keepTheirs: false, want: strp("from A"),
		},
		{
			name: "changed on A, deleted on B; the deletion is kept",
			diverge: func(t *testing.T, a, b *Store) {
				mustSet(t, a, "watch", "AAPL", "from A")
				mustDelete(t, b, "watch", "AAPL")
			},
			mine: strp("from A"), theirs: nil, where: onA, keepTheirs: true, want: nil,
		},
		{
			name: "deleted on A, changed on B; the change is brought back, from A",
			diverge: func(t *testing.T, a, b *Store) {
				mustDelete(t, a, "watch", "AAPL")
				mustSet(t, b, "watch", "AAPL", "from B")
			},
			mine: nil, theirs: strp("from B"), where: onA, keepTheirs: true, want: strp("from B"),
		},
		{
			name: "deleted on A, changed on B; it stays deleted, from B",
			diverge: func(t *testing.T, a, b *Store) {
				mustDelete(t, a, "watch", "AAPL")
				mustSet(t, b, "watch", "AAPL", "from B")
			},
			mine: nil, theirs: strp("from B"), where: onB, keepTheirs: true, want: nil,
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			a, b := pair(t)
			mustCreate(t, a, "watch", "bystander", "untouched")
			exchange(t, a, b)

			tt.diverge(t, a, b)
			// Something unrelated changes too, and must sync regardless.
			mustCreate(t, b, "notes", "unrelated", "syncs anyway")
			before := map[*Store]string{a: contents(t, a)["watch/AAPL"], b: contents(t, b)["watch/AAPL"]}

			exchange(t, a, b)
			// Parked: both list it, neither copy was touched, the rest synced.
			ca, cb := conflictsOn(t, a), conflictsOn(t, b)
			if len(ca) != 1 || len(cb) != 1 {
				t.Fatalf("conflicts: %d on A, %d on B, want one each", len(ca), len(cb))
			}
			if !sameCopy(ca[0].Mine, tt.mine) || !sameCopy(ca[0].Theirs, tt.theirs) {
				t.Errorf("A sees %s / %s", show(ca[0].Mine), show(ca[0].Theirs))
			}
			if !sameCopy(cb[0].Mine, tt.theirs) || !sameCopy(cb[0].Theirs, tt.mine) {
				t.Errorf("B sees %s / %s", show(cb[0].Mine), show(cb[0].Theirs))
			}
			for s, was := range before {
				if got := contents(t, s)["watch/AAPL"]; got != was {
					t.Errorf("a parked conflict overwrote %q with %q", was, got)
				}
			}
			if contents(t, a)["notes/unrelated"] != "syncs anyway" {
				t.Error("an unrelated change was held up by the conflict")
			}
			// Still parked however often they sync, and waiting costs no writes.
			var before2, after2 int64
			a.db.QueryRow(`SELECT total_changes()`).Scan(&before2)
			exchange(t, b, a)
			exchange(t, a, b)
			a.db.QueryRow(`SELECT total_changes()`).Scan(&after2)
			if after2 != before2 {
				t.Errorf("a parked conflict wrote %d rows per round of syncs", after2-before2)
			}
			if len(conflictsOn(t, a)) != 1 || len(conflictsOn(t, b)) != 1 {
				t.Fatal("the conflict did not survive further syncs")
			}

			where := a
			if tt.where == onB {
				where = b
			}
			if _, err := where.ResolveSyncConflict("watch", "AAPL", tt.keepTheirs); err != nil {
				t.Fatalf("ResolveSyncConflict: %v", err)
			}
			if len(conflictsOn(t, where)) != 0 {
				t.Error("still listed where it was settled")
			}
			exchange(t, a, b)
			wantSame(t, a, b)
			got, ok := contents(t, a)["watch/AAPL"]
			switch {
			case tt.want == nil && ok:
				t.Errorf("still there, reading %q; want it gone", got)
			case tt.want != nil && (!ok || got != *tt.want):
				t.Errorf("reads %q (present %v), want %q", got, ok, *tt.want)
			}
			// And it stays settled.
			exchange(t, b, a)
			wantSame(t, a, b)
		})
	}
}

func strp(s string) *string { return &s }

func sameCopy(c *SyncCopy, want *string) bool {
	if c == nil || want == nil {
		return c == nil && want == nil
	}
	return c.Value == *want
}

func show(c *SyncCopy) string {
	if c == nil {
		return "(deleted)"
	}
	return c.Value
}

func TestResolveUnknownConflict(t *testing.T) {
	a, _ := pair(t)
	if _, err := a.ResolveSyncConflict("watch", "AAPL", true); !errors.Is(err, ErrNoConflict) {
		t.Errorf("err = %v, want ErrNoConflict", err)
	}
	// And asking left nothing behind.
	if v, _ := versionOf(t, a, "watch", "AAPL"); len(v) != 1 {
		t.Errorf("version changed to %v", v)
	}
	var applying int
	a.db.QueryRow(`SELECT applying FROM sync_local`).Scan(&applying)
	if applying != 0 {
		t.Error("the applying flag was left up")
	}
}

// A conflict settled on both sides before they next speak: the same choice is
// simply agreed, opposite choices are asked about again rather than each side
// silently keeping its own.
func TestConflictSettledOnBothSides(t *testing.T) {
	diverge := func(t *testing.T) (a, b *Store) {
		a, b = pair(t)
		mustSet(t, a, "watch", "AAPL", "from A")
		mustSet(t, b, "watch", "AAPL", "from B")
		exchange(t, a, b)
		return a, b
	}

	t.Run("the same choice", func(t *testing.T) {
		a, b := diverge(t)
		a.ResolveSyncConflict("watch", "AAPL", false) // A's
		b.ResolveSyncConflict("watch", "AAPL", true)  // A's
		exchange(t, a, b)
		wantSame(t, a, b)
		wantContents(t, a, map[string]string{"watch/AAPL": "from A"})
	})

	t.Run("opposite choices", func(t *testing.T) {
		a, b := diverge(t)
		a.ResolveSyncConflict("watch", "AAPL", false) // A's
		b.ResolveSyncConflict("watch", "AAPL", false) // B's
		exchange(t, a, b)
		if len(conflictsOn(t, a)) != 1 || len(conflictsOn(t, b)) != 1 {
			t.Fatalf("each kept its own without asking: %v / %v", contents(t, a), contents(t, b))
		}
		b.ResolveSyncConflict("watch", "AAPL", true)
		exchange(t, a, b)
		wantSame(t, a, b)
		wantContents(t, b, map[string]string{"watch/AAPL": "from A"})
	})
}

// A conflict goes away by itself when the two come to agree some other way.
func TestConflictClearsWhenTheSidesAgree(t *testing.T) {
	a, b := pair(t)
	mustSet(t, a, "watch", "AAPL", "from A")
	mustSet(t, b, "watch", "AAPL", "from B")
	exchange(t, a, b)
	if len(conflictsOn(t, a)) != 1 {
		t.Fatal("no conflict to begin with")
	}
	mustSet(t, b, "watch", "AAPL", "from A") // typed in by hand on B
	exchange(t, a, b)
	wantSame(t, a, b)
}

// --- what is not shared ---

func TestLocalKeysStayOnTheirInstance(t *testing.T) {
	a, b := pair(t)
	mustCreate(t, a, "minion3", "minion3-last-seen", `{"wake":1}`)
	mustCreate(t, a, "minion3", "minion3-prev-quotes", "old quotes")
	mustCreate(t, b, "minion3", "minion3-last-seen", `{"wake":9}`)
	mustCreate(t, a, "minion3", "minion-params", "shared")
	exchange(t, a, b)
	exchange(t, a, b)

	if got := contents(t, b); got["minion3/minion3-last-seen"] != `{"wake":9}` || got["minion3/minion-params"] != "shared" {
		t.Errorf("B holds %v", got)
	}
	if _, ok := contents(t, b)["minion3/minion3-prev-quotes"]; ok {
		t.Error("display bookkeeping crossed to the other instance")
	}
	if n := len(conflictsOn(t, a)) + len(conflictsOn(t, b)); n != 0 {
		t.Errorf("%d conflicts over per-instance entries", n)
	}
	// Deleting one does not travel either.
	mustDelete(t, a, "minion3", "minion3-last-seen")
	exchange(t, a, b)
	if _, ok := contents(t, b)["minion3/minion3-last-seen"]; !ok {
		t.Error("deleting a per-instance entry here deleted the other instance's")
	}
	// A peer that sends one anyway is not believed.
	state, _ := a.ExportSync()
	state.Entries = append(state.Entries, SyncEntry{Category: "minion3", Key: "minion3-last-seen", Value: "forced", VV: VV{"zz": 99}})
	state.Entries = append(state.Entries, SyncEntry{Category: "x", Key: "", Value: "no key", VV: VV{"zz": 1}})
	if _, err := b.ApplySync(state); err != nil {
		t.Fatal(err)
	}
	if got := contents(t, b); got["minion3/minion3-last-seen"] != `{"wake":9}` || len(got) != 3 {
		t.Errorf("B holds %v", got)
	}
}

func TestSyncBookkeepingIsNotAnEntry(t *testing.T) {
	a, b := pair(t)
	if err := a.SetSyncSetting("peer", `{"url":"http://example:9999"}`); err != nil {
		t.Fatal(err)
	}
	mustSet(t, a, "watch", "AAPL", "A")
	mustSet(t, b, "watch", "AAPL", "B")
	mustCreate(t, a, "tmp", "gone", "x")
	mustDelete(t, a, "tmp", "gone")
	exchange(t, a, b) // a conflict, a tombstone and a setting now exist

	wantContents(t, a, map[string]string{"watch/AAPL": "A"})
	list, _ := a.ListEntries(models.ListParams{})
	cats, _ := a.ListCategories()
	if list.Total != 1 || len(cats) != 1 || cats[0].Name != "watch" {
		t.Errorf("list total %d, categories %+v", list.Total, cats)
	}

	if v, _ := a.SyncSetting("peer"); v != `{"url":"http://example:9999"}` {
		t.Errorf("setting = %q", v)
	}
	a.SetSyncSetting("peer", "replaced")
	if v, _ := a.SyncSetting("peer"); v != "replaced" {
		t.Errorf("setting = %q", v)
	}
	a.SetSyncSetting("peer", "")
	if v, err := a.SyncSetting("peer"); v != "" || err != nil {
		t.Errorf("cleared setting = %q, %v", v, err)
	}
}

func TestApplySyncRefusesItsOwnState(t *testing.T) {
	a := newTestStore(t)
	mustCreate(t, a, "c", "k", "v")
	state, _ := a.ExportSync()
	if _, err := a.ApplySync(state); !errors.Is(err, ErrSameInstance) {
		t.Errorf("err = %v, want ErrSameInstance", err)
	}
	if _, err := a.ApplySync(&SyncState{}); err == nil {
		t.Error("a state from nobody was accepted")
	}
	if _, err := a.ApplySync(nil); err == nil {
		t.Error("nil was accepted")
	}
}

// One instance that two others call: what any of them changes reaches all, and
// a conflict found with one caller is not forgotten when the other calls.
func TestThreeInstancesThroughOne(t *testing.T) {
	hub, x, y := newTestStore(t), newTestStore(t), newTestStore(t)
	mustCreate(t, x, "c", "from-x", "1")
	mustCreate(t, y, "c", "from-y", "2")
	exchange(t, x, hub)
	exchange(t, y, hub)
	exchange(t, x, hub)
	wantSame(t, x, hub)
	wantSame(t, y, hub)

	mustSet(t, x, "c", "from-x", "x says")
	mustSet(t, hub, "c", "from-x", "hub says")
	exchange(t, x, hub)
	exchange(t, y, hub)
	if n := len(conflictsOn(t, hub)); n != 1 {
		t.Fatalf("hub lists %d conflicts after the uninvolved instance called, want 1", n)
	}
	if _, err := hub.ResolveSyncConflict("c", "from-x", true); err != nil {
		t.Fatal(err)
	}
	exchange(t, x, hub)
	exchange(t, y, hub)
	wantSame(t, x, hub)
	wantSame(t, y, hub)
	wantContents(t, y, map[string]string{"c/from-x": "x says", "c/from-y": "2"})
}

// --- upgrading ---

// TestUpgradeFromBeforeSync: a database written before syncing existed (the
// fixture is one — see driver_compat_test.go, which also checks its rows read
// back byte for byte after this same migration) gains versions for the entries
// it already holds, keeps them across restarts, and then syncs like any other.
func TestUpgradeFromBeforeSync(t *testing.T) {
	old, want := openMattnFixture(t)
	me := instanceOf(t, old)

	var n int
	old.db.QueryRow(`SELECT COUNT(*) FROM entries`).Scan(&n)
	if n != len(want.Export) || n == 0 {
		t.Fatalf("%d entries after the upgrade, want %d", n, len(want.Export))
	}
	rows, err := old.db.Query(`SELECT key, vv FROM entries`)
	if err != nil {
		t.Fatal(err)
	}
	for rows.Next() {
		var key, vv string
		rows.Scan(&key, &vv)
		if v := decodeVV(vv); len(v) != 1 || v[me] != 1 {
			t.Errorf("%s: version %s after the upgrade, want one change by this instance", key, vv)
		}
	}
	rows.Close()
	var tombs int
	old.db.QueryRow(`SELECT COUNT(*) FROM sync_tombstones`).Scan(&tombs)
	if tombs != 0 {
		t.Errorf("the upgrade invented %d deletions", tombs)
	}

	// It syncs: everything it held reaches a new instance, timestamps and all.
	fresh := newTestStore(t)
	mustCreate(t, fresh, "new", "from-fresh", "hello")
	exchange(t, fresh, old)
	wantSame(t, fresh, old)
	for _, e := range want.Export {
		got, err := fresh.GetEntryByKey(e.Key)
		if err != nil || got == nil {
			t.Fatalf("%s did not arrive: %v", e.Key, err)
		}
		if got.Value != e.Value || !got.UpdatedAt.Equal(e.UpdatedAt) || !got.CreatedAt.Equal(e.CreatedAt) {
			t.Errorf("%s arrived as %+v, want %+v", e.Key, got, e)
		}
	}
	// Syncing did not rewrite the old rows' own timestamps.
	for _, r := range want.Raw {
		var c, u string
		old.db.QueryRow(`SELECT CAST(created_at AS TEXT), CAST(updated_at AS TEXT) FROM entries WHERE id = ?`, r.ID).Scan(&c, &u)
		if c != r.Created || u != r.Updated {
			t.Errorf("row %d now stored as %q/%q, want %q/%q", r.ID, c, u, r.Created, r.Updated)
		}
	}
}

// TestMigrationIsRepeatable: opening a database again changes nothing about
// what syncing knows — the instance keeps its name, versions stay as they
// were, tombstones and the peer setting survive.
func TestMigrationIsRepeatable(t *testing.T) {
	path := filepath.Join(t.TempDir(), "homeapi.db")
	s, err := New(path)
	if err != nil {
		t.Fatal(err)
	}
	me := instanceOf(t, s)
	e := mustCreate(t, s, "c", "k", "v")
	v2 := "v2"
	s.UpdateEntry(e.ID, nil, nil, &v2)
	mustCreate(t, s, "c", "gone", "x")
	mustDelete(t, s, "c", "gone")
	s.SetSyncSetting("peer", "kept")
	s.Close()

	for i := 0; i < 2; i++ {
		s, err = New(path)
		if err != nil {
			t.Fatalf("reopening: %v", err)
		}
		if got := instanceOf(t, s); got != me {
			t.Errorf("instance changed from %s to %s", me, got)
		}
		if vv, live := versionOf(t, s, "c", "k"); !live || vv[me] != 2 {
			t.Errorf("c/k is %v (live %v) after reopening", vv, live)
		}
		if vv, live := versionOf(t, s, "c", "gone"); live || vv[me] != 2 {
			t.Errorf("c/gone is %v (live %v) after reopening", vv, live)
		}
		if v, _ := s.SyncSetting("peer"); v != "kept" {
			t.Errorf("peer setting = %q", v)
		}
		s.Close()
	}
}

// TestOldSchemaByHand: the schema exactly as every release before syncing
// created it, with rows in it, is brought up to date in place.
func TestOldSchemaByHand(t *testing.T) {
	path := filepath.Join(t.TempDir(), "homeapi.db")
	s, err := New(path)
	if err != nil {
		t.Fatal(err)
	}
	// Undo everything syncing added, leaving what an old build leaves.
	for _, stmt := range []string{
		`DROP TRIGGER entries_sync_insert`, `DROP TRIGGER entries_sync_update`,
		`DROP TRIGGER entries_sync_rename`, `DROP TRIGGER entries_sync_delete`,
		`DROP TABLE sync_local`, `DROP TABLE sync_tombstones`, `DROP TABLE sync_conflicts`, `DROP TABLE sync_settings`,
		`ALTER TABLE entries DROP COLUMN vv`,
		`INSERT INTO entries (category, key, value) VALUES ('watch', 'AAPL', 'Apple'), ('default', 'city', 'San Jose')`,
	} {
		if _, err := s.db.Exec(stmt); err != nil {
			t.Fatalf("%s: %v", stmt, err)
		}
	}
	s.Close()

	s, err = New(path)
	if err != nil {
		t.Fatalf("opening an old database: %v", err)
	}
	defer s.Close()
	me := instanceOf(t, s)
	for _, key := range []string{"AAPL", "city"} {
		e, err := s.GetEntryByKey(key)
		if err != nil || e == nil {
			t.Fatalf("%s lost in the upgrade: %v", key, err)
		}
		if vv, _ := versionOf(t, s, e.Category, key); vv[me] != 1 {
			t.Errorf("%s: version %v", key, vv)
		}
	}
	// And writes are counted from here on.
	mustSet(t, s, "watch", "AAPL", "Apple Inc.")
	if vv, _ := versionOf(t, s, "watch", "AAPL"); vv[me] != 2 {
		t.Errorf("version after an edit: %v", vv)
	}
}
