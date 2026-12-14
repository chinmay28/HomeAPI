package db

import (
	"database/sql"
	"errors"
	"fmt"
	"sort"
	"time"
)

// Syncing two HomeAPI instances.
//
// Each instance keeps working by itself, and two that sync end up holding the
// same entries. Nothing here talks to a network: this file turns the database
// into a SyncState to hand to the other instance (ExportSync), and folds the
// other instance's SyncState into the database (ApplySync). Package peersync
// carries the one to the other.
//
// The contract:
//
//   - An entry is the same entry on both instances when it has the same
//     category and key. IDs are each database's own and never cross.
//   - An entry carries a version vector (VV). Whichever copy has seen
//     everything the other has is the newer one and replaces it; that is how a
//     change made while the other instance was down arrives when it is back.
//   - A deletion is a record too (a tombstone), so "removed over there" can be
//     told from "never heard of it". Renaming an entry, or moving it to
//     another category, is the old one deleted and a new one made.
//   - Where each side made a change the other has not seen, and the results
//     differ, nothing is overwritten: both keep their own copy and the pair is
//     listed by ListSyncConflicts until ResolveSyncConflict says which to keep.
//     syncdecide.go is that table written out.
//   - Applying the same state twice, or an old one, changes nothing — it does
//     not even write — so an exchange that fails half way is simply repeated.
//
// The versions are kept by triggers (see syncSchema), not by the Go code that
// writes entries: every path that changes one is counted without having to
// remember to — the API, an import, a bulk delete, a hand-run sqlite3, and the
// ones not written yet.
//
// What is shared is the entries: category, key, value, and the two timestamps.
// What stays with each instance: its IDs; the peer it calls and everything
// else in the sync_* tables, none of which is an entry or shows up as one; and
// the entries in localKeys.

// localKeys are entries that are about one instance and are not shared: the
// Minion 3 display's bookkeeping, which a frame.bin request writes on whichever
// instance the panel woke against. Sharing them would have two instances
// passing each other's device telemetry back and forth, and a panel that
// talks to both would raise a conflict at every wake.
var localKeys = map[string]bool{
	"minion3-prev-quotes": true,
	"minion3-last-seen":   true,
}

// IsLocalKey reports whether entries with this key stay on their own instance
// when two sync.
func IsLocalKey(key string) bool { return localKeys[key] }

// ErrSameInstance is returned when a state to apply came from this very
// database (or a copy of its file): there is nobody else to sync with.
var ErrSameInstance = errors.New("that state came from this database")

// ErrNoConflict is returned when asked to settle a conflict that is not there.
var ErrNoConflict = errors.New("no such conflict")

// SyncEntry is an entry as two instances share it.
type SyncEntry struct {
	Category  string    `json:"category"`
	Key       string    `json:"key"`
	Value     string    `json:"value"`
	CreatedAt time.Time `json:"created_at"`
	UpdatedAt time.Time `json:"updated_at"`
	VV        VV        `json:"vv"`

	id int64
}

// SyncTombstone records that an entry was deleted, and at what version.
type SyncTombstone struct {
	Category string `json:"category"`
	Key      string `json:"key"`
	VV       VV     `json:"vv"`
}

// SyncState is everything one instance shares with another.
type SyncState struct {
	// Instance names the database this came from in every version vector.
	Instance   string          `json:"instance"`
	Entries    []SyncEntry     `json:"entries"`
	Tombstones []SyncTombstone `json:"tombstones"`
}

// SyncResult is what applying a state changed here.
type SyncResult struct {
	Added   int `json:"added"`
	Updated int `json:"updated"`
	Removed int `json:"removed"`
	// Conflicts is how many entries are waiting to be asked about.
	Conflicts int `json:"conflicts"`
}

// Changed reports whether any entry was written.
func (r *SyncResult) Changed() bool { return r.Added+r.Updated+r.Removed > 0 }

// SyncCopy is one side's copy of an entry in a conflict.
type SyncCopy struct {
	Value     string    `json:"value"`
	UpdatedAt time.Time `json:"updated_at"`
}

// SyncConflict is one entry both instances changed while out of touch. A nil
// side means that side deleted the entry.
type SyncConflict struct {
	Category string    `json:"category"`
	Key      string    `json:"key"`
	Mine     *SyncCopy `json:"mine"`
	Theirs   *SyncCopy `json:"theirs"`
}

// --- schema ---

// bump is the SQL for "vv with one more change by this instance". A vv that
// is somehow not JSON counts as empty rather than failing the write.
func bump(vv string) string {
	clean := "CASE WHEN json_valid(" + vv + ") THEN " + vv + " ELSE '{}' END"
	path := `'$."' || (SELECT instance FROM sync_local) || '"'`
	return "json_set(" + clean + ", " + path + ", COALESCE(json_extract(" + clean + ", " + path + "), 0) + 1)"
}

const tombOfNew = `(SELECT vv FROM sync_tombstones WHERE category = NEW.category AND key = NEW.key)`

// syncSchema is everything syncing adds to a database. Every statement is
// additive and safe to run again: an existing database gains the tables, the
// column and the triggers the first time a build with syncing opens it, and a
// build without syncing can still open the result (the triggers go on
// counting, which is what lets the newer build pick up where it left off).
var syncSchema = []string{
	// This database's own name in every version vector, and whether a sync is
	// being applied right now: the triggers count changes made here, and what
	// a sync writes is somebody else's change, already counted.
	`CREATE TABLE IF NOT EXISTS sync_local (
		id       INTEGER PRIMARY KEY CHECK (id = 1),
		instance TEXT NOT NULL,
		applying INTEGER NOT NULL DEFAULT 0
	)`,
	`INSERT OR IGNORE INTO sync_local (id, instance) VALUES (1, lower(hex(randomblob(8))))`,
	// What has been deleted, and the version it was deleted at.
	`CREATE TABLE IF NOT EXISTS sync_tombstones (
		category   TEXT NOT NULL,
		key        TEXT NOT NULL,
		vv         TEXT NOT NULL,
		deleted_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
		PRIMARY KEY (category, key)
	)`,
	// Entries both instances changed while out of touch, as of the last sync
	// with that peer: the other side's copy is kept here until somebody says
	// which to keep.
	`CREATE TABLE IF NOT EXISTS sync_conflicts (
		category         TEXT NOT NULL,
		key              TEXT NOT NULL,
		peer             TEXT NOT NULL,
		their_live       INTEGER NOT NULL,
		their_value      TEXT NOT NULL DEFAULT '',
		their_updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
		their_vv         TEXT NOT NULL,
		PRIMARY KEY (category, key)
	)`,
	// Settings of the sync itself (the peer to call). A table of its own:
	// the entries table is the user's data, and nothing of ours goes in it.
	`CREATE TABLE IF NOT EXISTS sync_settings (
		key   TEXT PRIMARY KEY,
		value TEXT NOT NULL
	)`,
}

// syncTriggers are created after the vv column exists and is backfilled.
var syncTriggers = []string{
	// A new entry starts at one change by this instance — or, where the same
	// category and key were deleted before, carries on from the version they
	// were deleted at, or the deletion would look like the newer news.
	`CREATE TRIGGER IF NOT EXISTS entries_sync_insert AFTER INSERT ON entries
	WHEN NEW.vv = '{}' AND (SELECT applying FROM sync_local) = 0 BEGIN
		UPDATE entries SET vv = ` + bump("COALESCE("+tombOfNew+", '{}')") + ` WHERE id = NEW.id;
		DELETE FROM sync_tombstones WHERE category = NEW.category AND key = NEW.key;
	END`,
	// A value that actually changed is one more change. Saving an entry as it
	// already was is not.
	`CREATE TRIGGER IF NOT EXISTS entries_sync_update AFTER UPDATE OF category, key, value ON entries
	WHEN (SELECT applying FROM sync_local) = 0
		AND OLD.category IS NEW.category AND OLD.key IS NEW.key AND OLD.value IS NOT NEW.value BEGIN
		UPDATE entries SET vv = ` + bump("vv") + ` WHERE id = NEW.id;
	END`,
	// A rename or a move to another category: the entry under the old name is
	// deleted, and one under the new name is made.
	`CREATE TRIGGER IF NOT EXISTS entries_sync_rename AFTER UPDATE OF category, key, value ON entries
	WHEN (SELECT applying FROM sync_local) = 0
		AND (OLD.category IS NOT NEW.category OR OLD.key IS NOT NEW.key) BEGIN
		INSERT OR REPLACE INTO sync_tombstones (category, key, vv) VALUES (OLD.category, OLD.key, ` + bump("OLD.vv") + `);
		UPDATE entries SET vv = ` + bump("COALESCE("+tombOfNew+", '{}')") + ` WHERE id = NEW.id;
		DELETE FROM sync_tombstones WHERE category = NEW.category AND key = NEW.key;
	END`,
	`CREATE TRIGGER IF NOT EXISTS entries_sync_delete AFTER DELETE ON entries
	WHEN (SELECT applying FROM sync_local) = 0 BEGIN
		INSERT OR REPLACE INTO sync_tombstones (category, key, vv) VALUES (OLD.category, OLD.key, ` + bump("OLD.vv") + `);
	END`,
}

// migrateSync brings a database of any age up to syncing; see syncSchema.
func (s *Store) migrateSync() error {
	for _, stmt := range syncSchema {
		if _, err := s.db.Exec(stmt); err != nil {
			return fmt.Errorf("sync schema: %w", err)
		}
	}
	var hasVV int
	if err := s.db.QueryRow(`SELECT COUNT(*) FROM pragma_table_info('entries') WHERE name = 'vv'`).Scan(&hasVV); err != nil {
		return fmt.Errorf("sync schema: %w", err)
	}
	if hasVV == 0 {
		if _, err := s.db.Exec(`ALTER TABLE entries ADD COLUMN vv TEXT NOT NULL DEFAULT '{}'`); err != nil {
			return fmt.Errorf("sync schema: %w", err)
		}
	}
	// Entries from before syncing start at one change by this instance, like
	// any entry made here. Nothing else about them is touched.
	if _, err := s.db.Exec(`UPDATE entries SET vv = json_object((SELECT instance FROM sync_local), 1) WHERE vv = '{}'`); err != nil {
		return fmt.Errorf("sync schema: %w", err)
	}
	// A crash in the middle of applying a sync rolls the flag back with the
	// rest of the transaction; this is for a database edited by hand.
	if _, err := s.db.Exec(`UPDATE sync_local SET applying = 0 WHERE applying != 0`); err != nil {
		return fmt.Errorf("sync schema: %w", err)
	}
	for _, stmt := range syncTriggers {
		if _, err := s.db.Exec(stmt); err != nil {
			return fmt.Errorf("sync schema: %w", err)
		}
	}
	return nil
}

// --- reading ---

// ident is what makes an entry the same entry on two instances.
type ident struct{ category, key string }

// queryer is the reading half of *sql.DB and *sql.Tx.
type queryer interface {
	Query(query string, args ...any) (*sql.Rows, error)
	QueryRow(query string, args ...any) *sql.Row
}

// snapshot is everything this instance shares, as one read saw it.
type snapshot struct {
	instance string
	entries  map[ident]SyncEntry
	tombs    map[ident]SyncTombstone
}

func (sn *snapshot) copyOf(id ident) syncCopy {
	if e, ok := sn.entries[id]; ok {
		return syncCopy{state: live, vv: e.VV, value: e.Value}
	}
	if t, ok := sn.tombs[id]; ok {
		return syncCopy{state: deleted, vv: t.VV}
	}
	return syncCopy{}
}

func loadSnapshot(q queryer) (*snapshot, error) {
	sn := &snapshot{entries: map[ident]SyncEntry{}, tombs: map[ident]SyncTombstone{}}
	if err := q.QueryRow(`SELECT instance FROM sync_local`).Scan(&sn.instance); err != nil {
		return nil, fmt.Errorf("reading sync identity: %w", err)
	}

	rows, err := q.Query(`SELECT id, category, key, value, created_at, updated_at, vv FROM entries`)
	if err != nil {
		return nil, fmt.Errorf("reading entries to sync: %w", err)
	}
	for rows.Next() {
		var e SyncEntry
		var vv string
		if err := rows.Scan(&e.id, &e.Category, &e.Key, &e.Value, &e.CreatedAt, &e.UpdatedAt, &vv); err != nil {
			rows.Close()
			return nil, fmt.Errorf("reading entries to sync: %w", err)
		}
		if IsLocalKey(e.Key) {
			continue
		}
		e.VV = decodeVV(vv)
		sn.entries[ident{e.Category, e.Key}] = e
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("reading entries to sync: %w", err)
	}

	rows, err = q.Query(`SELECT category, key, vv FROM sync_tombstones`)
	if err != nil {
		return nil, fmt.Errorf("reading deletions to sync: %w", err)
	}
	defer rows.Close()
	for rows.Next() {
		var t SyncTombstone
		var vv string
		if err := rows.Scan(&t.Category, &t.Key, &vv); err != nil {
			return nil, fmt.Errorf("reading deletions to sync: %w", err)
		}
		if IsLocalKey(t.Key) {
			continue
		}
		t.VV = decodeVV(vv)
		sn.tombs[ident{t.Category, t.Key}] = t
	}
	return sn, rows.Err()
}

// SyncInstance returns the name this database goes by in version vectors.
func (s *Store) SyncInstance() (string, error) {
	var instance string
	err := s.db.QueryRow(`SELECT instance FROM sync_local`).Scan(&instance)
	return instance, err
}

// ExportSync returns what this instance shares, in a stable order.
func (s *Store) ExportSync() (*SyncState, error) {
	sn, err := loadSnapshot(s.db)
	if err != nil {
		return nil, err
	}
	state := &SyncState{Instance: sn.instance, Entries: []SyncEntry{}, Tombstones: []SyncTombstone{}}
	for _, e := range sn.entries {
		state.Entries = append(state.Entries, e)
	}
	for _, t := range sn.tombs {
		state.Tombstones = append(state.Tombstones, t)
	}
	sort.Slice(state.Entries, func(i, j int) bool {
		a, b := state.Entries[i], state.Entries[j]
		return a.Category < b.Category || (a.Category == b.Category && a.Key < b.Key)
	})
	sort.Slice(state.Tombstones, func(i, j int) bool {
		a, b := state.Tombstones[i], state.Tombstones[j]
		return a.Category < b.Category || (a.Category == b.Category && a.Key < b.Key)
	})
	return state, nil
}

// --- planning ---

// step is one thing applying a state does here.
type step struct {
	id     ident
	action action
	// mine is this instance's copy as the plan saw it; theirs is the other's.
	mine   syncCopy
	theirs SyncEntry // Category, Key, VV always; the rest where they have it live
	live   bool      // whether theirs is an entry rather than a tombstone
	// localID is the row to update or delete, where mine is live.
	localID int64
}

// planSync decides, entry by entry, what folding remote into local would do.
// It reads nothing but its arguments. Steps with actNone are left out.
func planSync(local *snapshot, remote *SyncState) []step {
	var steps []step
	seen := map[ident]bool{}
	consider := func(theirs SyncEntry, isLive bool) {
		id := ident{theirs.Category, theirs.Key}
		// An entry with no key could not exist here; one in localKeys is the
		// other instance's own business; and a state naming the same entry
		// twice is taken at its first word.
		if theirs.Key == "" || IsLocalKey(theirs.Key) || seen[id] {
			return
		}
		seen[id] = true
		if theirs.VV == nil {
			theirs.VV = VV{}
		}
		mine := local.copyOf(id)
		their := syncCopy{state: deleted, vv: theirs.VV}
		if isLive {
			their = syncCopy{state: live, vv: theirs.VV, value: theirs.Value}
		}
		act := decide(mine, their)
		if act == actNone {
			return
		}
		steps = append(steps, step{
			id: id, action: act, mine: mine, theirs: theirs, live: isLive,
			localID: local.entries[id].id,
		})
	}
	for _, e := range remote.Entries {
		consider(e, true)
	}
	for _, t := range remote.Tombstones {
		consider(SyncEntry{Category: t.Category, Key: t.Key, VV: t.VV}, false)
	}
	return steps
}

// conflictRow is a conflict as the table holds it.
type conflictRow struct {
	live      bool
	value     string
	updatedAt time.Time
	vv        string
}

func conflictsOf(steps []step) map[ident]conflictRow {
	out := map[ident]conflictRow{}
	for _, st := range steps {
		if st.action == actConflict {
			out[st.id] = conflictRow{
				live: st.live, value: st.theirs.Value,
				updatedAt: st.theirs.UpdatedAt.UTC(), vv: st.theirs.VV.encode(),
			}
		}
	}
	return out
}

func loadConflicts(q queryer, peer string) (map[ident]conflictRow, error) {
	rows, err := q.Query(`SELECT category, key, their_live, their_value, their_updated_at, their_vv
		FROM sync_conflicts WHERE peer = ?`, peer)
	if err != nil {
		return nil, fmt.Errorf("reading sync conflicts: %w", err)
	}
	defer rows.Close()
	out := map[ident]conflictRow{}
	for rows.Next() {
		var id ident
		var c conflictRow
		if err := rows.Scan(&id.category, &id.key, &c.live, &c.value, &c.updatedAt, &c.vv); err != nil {
			return nil, fmt.Errorf("reading sync conflicts: %w", err)
		}
		c.updatedAt = c.updatedAt.UTC()
		out[id] = c
	}
	return out, rows.Err()
}

func sameConflicts(a, b map[ident]conflictRow) bool {
	if len(a) != len(b) {
		return false
	}
	for id, x := range a {
		y, ok := b[id]
		if !ok || x.live != y.live || x.value != y.value || x.vv != y.vv || !x.updatedAt.Equal(y.updatedAt) {
			return false
		}
	}
	return true
}

// --- applying ---

// ApplySync folds another instance's state into this one; see the contract at
// the top of this file. The whole of it is applied or none of it. A state that
// changes nothing here writes nothing.
func (s *Store) ApplySync(remote *SyncState) (*SyncResult, error) {
	if remote == nil || remote.Instance == "" {
		return nil, errors.New("a sync state must say which instance it came from")
	}

	// A look first, with nothing locked: most exchanges find nothing to do,
	// and should cost a read, not a write every half minute.
	local, err := loadSnapshot(s.db)
	if err != nil {
		return nil, err
	}
	if remote.Instance == local.instance {
		return nil, ErrSameInstance
	}
	steps := planSync(local, remote)
	wanted := conflictsOf(steps)
	held, err := loadConflicts(s.db, remote.Instance)
	if err != nil {
		return nil, err
	}
	if len(steps) == len(wanted) && sameConflicts(wanted, held) {
		return &SyncResult{Conflicts: len(wanted)}, nil
	}

	tx, err := s.db.Begin()
	if err != nil {
		return nil, fmt.Errorf("beginning sync: %w", err)
	}
	defer tx.Rollback()
	// The flag is the first write, so the transaction holds the write lock
	// from here on and plans against what nobody else can change under it.
	// It never leaves the transaction: no other writer sees it set.
	if _, err := tx.Exec(`UPDATE sync_local SET applying = 1`); err != nil {
		return nil, fmt.Errorf("beginning sync: %w", err)
	}
	if local, err = loadSnapshot(tx); err != nil {
		return nil, err
	}
	steps = planSync(local, remote)

	result := &SyncResult{}
	for _, st := range steps {
		if err := applyStep(tx, st, result); err != nil {
			return nil, fmt.Errorf("syncing %s/%s: %w", st.id.category, st.id.key, err)
		}
	}

	// The conflicts with this peer are whatever this state disagrees about;
	// the last list was about its last state.
	if _, err := tx.Exec(`DELETE FROM sync_conflicts WHERE peer = ?`, remote.Instance); err != nil {
		return nil, fmt.Errorf("recording sync conflicts: %w", err)
	}
	for id, c := range conflictsOf(steps) {
		if _, err := tx.Exec(`INSERT OR REPLACE INTO sync_conflicts
			(category, key, peer, their_live, their_value, their_updated_at, their_vv) VALUES (?, ?, ?, ?, ?, ?, ?)`,
			id.category, id.key, remote.Instance, c.live, c.value, c.updatedAt, c.vv); err != nil {
			return nil, fmt.Errorf("recording sync conflicts: %w", err)
		}
		result.Conflicts++
	}

	if _, err := tx.Exec(`UPDATE sync_local SET applying = 0`); err != nil {
		return nil, fmt.Errorf("finishing sync: %w", err)
	}
	if err := tx.Commit(); err != nil {
		return nil, fmt.Errorf("finishing sync: %w", err)
	}
	return result, nil
}

func applyStep(tx *sql.Tx, st step, result *SyncResult) error {
	switch st.action {
	case actInsert:
		if err := putEntry(tx, 0, st.theirs, st.theirs.VV); err != nil {
			return err
		}
		result.Added++
		return dropTomb(tx, st.id)
	case actUpdate:
		if err := putEntry(tx, st.localID, st.theirs, st.theirs.VV); err != nil {
			return err
		}
		result.Updated++
	case actDelete:
		if _, err := tx.Exec(`DELETE FROM entries WHERE id = ?`, st.localID); err != nil {
			return err
		}
		result.Removed++
		return putTomb(tx, st.id, st.theirs.VV)
	case actTombstone:
		return putTomb(tx, st.id, st.theirs.VV)
	case actJoin:
		vv := st.mine.vv.Merge(st.theirs.VV)
		if st.mine.state == live {
			_, err := tx.Exec(`UPDATE entries SET vv = ? WHERE id = ?`, vv.encode(), st.localID)
			return err
		}
		return putTomb(tx, st.id, vv)
	}
	return nil
}

// putEntry writes e's value at version vv: over the row id, or as a new entry
// where id is 0. Called only while the applying flag is up, so the triggers
// leave the version alone.
func putEntry(tx *sql.Tx, id int64, e SyncEntry, vv VV) error {
	now := time.Now().UTC()
	if e.UpdatedAt.IsZero() {
		e.UpdatedAt = now
	}
	if e.CreatedAt.IsZero() {
		e.CreatedAt = e.UpdatedAt
	}
	if id != 0 {
		_, err := tx.Exec(`UPDATE entries SET value = ?, updated_at = ?, vv = ? WHERE id = ?`,
			e.Value, e.UpdatedAt.UTC(), vv.encode(), id)
		return err
	}
	_, err := tx.Exec(`INSERT INTO entries (category, key, value, created_at, updated_at, vv) VALUES (?, ?, ?, ?, ?, ?)`,
		e.Category, e.Key, e.Value, e.CreatedAt.UTC(), e.UpdatedAt.UTC(), vv.encode())
	return err
}

func putTomb(tx *sql.Tx, id ident, vv VV) error {
	_, err := tx.Exec(`INSERT OR REPLACE INTO sync_tombstones (category, key, vv) VALUES (?, ?, ?)`,
		id.category, id.key, vv.encode())
	return err
}

func dropTomb(tx *sql.Tx, id ident) error {
	_, err := tx.Exec(`DELETE FROM sync_tombstones WHERE category = ? AND key = ?`, id.category, id.key)
	return err
}

// --- conflicts ---

// ListSyncConflicts returns the entries waiting to be asked about, each with
// this instance's copy as it is now and the other's as it last sent it.
func (s *Store) ListSyncConflicts() ([]SyncConflict, error) {
	rows, err := s.db.Query(`
		SELECT c.category, c.key, c.their_live, c.their_value, c.their_updated_at,
			e.value, e.updated_at
		FROM sync_conflicts c LEFT JOIN entries e ON e.category = c.category AND e.key = c.key
		ORDER BY c.category, c.key`)
	if err != nil {
		return nil, fmt.Errorf("listing sync conflicts: %w", err)
	}
	defer rows.Close()
	out := []SyncConflict{}
	for rows.Next() {
		var c SyncConflict
		var theirs SyncCopy
		var theirLive bool
		var mineValue sql.NullString
		var mineUpdated sql.NullTime
		if err := rows.Scan(&c.Category, &c.Key, &theirLive, &theirs.Value, &theirs.UpdatedAt,
			&mineValue, &mineUpdated); err != nil {
			return nil, fmt.Errorf("listing sync conflicts: %w", err)
		}
		if theirLive {
			c.Theirs = &theirs
		}
		if mineValue.Valid {
			c.Mine = &SyncCopy{Value: mineValue.String, UpdatedAt: mineUpdated.Time}
		}
		out = append(out, c)
	}
	return out, rows.Err()
}

// ResolveSyncConflict settles a conflict by keeping one side's copy. The
// result is one more change made here on top of both, so the other instance
// takes it at the next sync without asking again — and if the other side was
// settled differently in the meantime, that is a new conflict rather than a
// silent disagreement. ErrNoConflict where there is no such conflict.
func (s *Store) ResolveSyncConflict(category, key string, keepTheirs bool) (*SyncResult, error) {
	tx, err := s.db.Begin()
	if err != nil {
		return nil, fmt.Errorf("settling conflict: %w", err)
	}
	defer tx.Rollback()
	if _, err := tx.Exec(`UPDATE sync_local SET applying = 1`); err != nil {
		return nil, fmt.Errorf("settling conflict: %w", err)
	}

	var c conflictRow
	err = tx.QueryRow(`SELECT their_live, their_value, their_updated_at, their_vv FROM sync_conflicts
		WHERE category = ? AND key = ?`, category, key).Scan(&c.live, &c.value, &c.updatedAt, &c.vv)
	if err == sql.ErrNoRows {
		return nil, ErrNoConflict
	}
	if err != nil {
		return nil, fmt.Errorf("settling conflict: %w", err)
	}
	local, err := loadSnapshot(tx)
	if err != nil {
		return nil, err
	}
	id := ident{category, key}
	mine := local.copyOf(id)
	vv := mine.vv.Merge(decodeVV(c.vv)).Bump(local.instance)
	result := &SyncResult{}

	switch {
	case !keepTheirs && mine.state == live:
		_, err = tx.Exec(`UPDATE entries SET vv = ? WHERE id = ?`, vv.encode(), local.entries[id].id)
	case !keepTheirs:
		err = putTomb(tx, id, vv)
	case c.live:
		theirs := SyncEntry{Category: category, Key: key, Value: c.value, UpdatedAt: c.updatedAt}
		if err = putEntry(tx, local.entries[id].id, theirs, vv); err == nil {
			if mine.state == live {
				result.Updated++
			} else {
				result.Added++
				err = dropTomb(tx, id)
			}
		}
	default:
		if mine.state == live {
			_, err = tx.Exec(`DELETE FROM entries WHERE id = ?`, local.entries[id].id)
			result.Removed++
		}
		if err == nil {
			err = putTomb(tx, id, vv)
		}
	}
	if err != nil {
		return nil, fmt.Errorf("settling conflict: %w", err)
	}

	if _, err := tx.Exec(`DELETE FROM sync_conflicts WHERE category = ? AND key = ?`, category, key); err != nil {
		return nil, fmt.Errorf("settling conflict: %w", err)
	}
	if _, err := tx.Exec(`UPDATE sync_local SET applying = 0`); err != nil {
		return nil, fmt.Errorf("settling conflict: %w", err)
	}
	if err := tx.Commit(); err != nil {
		return nil, fmt.Errorf("settling conflict: %w", err)
	}
	return result, nil
}

// --- settings ---

// SyncSetting returns a setting of the sync itself, "" where it is not set.
func (s *Store) SyncSetting(key string) (string, error) {
	var value string
	err := s.db.QueryRow(`SELECT value FROM sync_settings WHERE key = ?`, key).Scan(&value)
	if err == sql.ErrNoRows {
		return "", nil
	}
	if err != nil {
		return "", fmt.Errorf("reading sync setting: %w", err)
	}
	return value, nil
}

// SetSyncSetting stores a setting of the sync itself; "" removes it.
func (s *Store) SetSyncSetting(key, value string) error {
	var err error
	if value == "" {
		_, err = s.db.Exec(`DELETE FROM sync_settings WHERE key = ?`, key)
	} else {
		_, err = s.db.Exec(`INSERT INTO sync_settings (key, value) VALUES (?, ?)
			ON CONFLICT(key) DO UPDATE SET value = excluded.value`, key, value)
	}
	if err != nil {
		return fmt.Errorf("saving sync setting: %w", err)
	}
	return nil
}
