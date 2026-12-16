package db

import (
	"database/sql"
	"errors"
	"fmt"
	"math"
	"os"
	"path/filepath"
	"strings"
	"time"

	_ "modernc.org/sqlite" // pure Go: keeps the binary CGO_ENABLED=0 and static

	"github.com/chinmay28/homeapi/internal/models"
)

// driverOptions make modernc.org/sqlite read and write timestamps exactly as
// github.com/mattn/go-sqlite3 (the driver HomeAPI shipped with until 2026.11)
// did, so existing databases neither change nor sort differently:
//
//   - _time_format=sqlite writes a time.Time as "2006-01-02 15:04:05.999999999-07:00",
//     mattn's format, instead of modernc's default time.Time.String();
//   - _timezone=UTC reads zone-less text (CURRENT_TIMESTAMP's "2006-01-02 15:04:05")
//     as UTC and hands every time back in time.UTC, so the API's JSON keeps
//     its "Z" suffix.
//
// testdata/mattn-go-sqlite3.db, written by the old driver, pins this.
const driverOptions = "_time_format=sqlite&_timezone=UTC"

// Store provides database operations for entries.
type Store struct {
	db *sql.DB
}

// New creates a new Store with the given database path.
// If dbPath is empty, it defaults to ~/.homeapi/homeapi.db.
func New(dbPath string) (*Store, error) {
	if dbPath == "" {
		home, err := os.UserHomeDir()
		if err != nil {
			return nil, fmt.Errorf("getting home dir: %w", err)
		}
		dbPath = filepath.Join(home, ".homeapi", "homeapi.db")
	}

	dir := filepath.Dir(dbPath)
	if err := os.MkdirAll(dir, 0755); err != nil {
		return nil, fmt.Errorf("creating db directory: %w", err)
	}

	db, err := sql.Open("sqlite", dbPath+"?_journal_mode=WAL&_busy_timeout=5000&"+driverOptions)
	if err != nil {
		return nil, fmt.Errorf("opening database: %w", err)
	}

	if err := db.Ping(); err != nil {
		return nil, fmt.Errorf("pinging database: %w", err)
	}

	s := &Store{db: db}
	if err := s.migrate(); err != nil {
		return nil, fmt.Errorf("running migrations: %w", err)
	}

	return s, nil
}

// NewInMemory creates a Store backed by an in-memory SQLite database.
// Useful for testing.
func NewInMemory() (*Store, error) {
	db, err := sql.Open("sqlite", ":memory:?"+driverOptions)
	if err != nil {
		return nil, fmt.Errorf("opening in-memory database: %w", err)
	}
	// Every connection to ":memory:" is a database of its own; one connection
	// keeps the pool from handing a query an empty one.
	db.SetMaxOpenConns(1)

	s := &Store{db: db}
	if err := s.migrate(); err != nil {
		return nil, fmt.Errorf("running migrations: %w", err)
	}

	return s, nil
}

// Close closes the database connection.
func (s *Store) Close() error {
	return s.db.Close()
}

func (s *Store) migrate() error {
	schema := `
	CREATE TABLE IF NOT EXISTS entries (
		id         INTEGER PRIMARY KEY AUTOINCREMENT,
		category   TEXT NOT NULL DEFAULT 'default',
		key        TEXT NOT NULL,
		value      TEXT NOT NULL DEFAULT '',
		created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
		updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
		UNIQUE(category, key)
	);
	CREATE INDEX IF NOT EXISTS idx_entries_category ON entries(category);
	CREATE INDEX IF NOT EXISTS idx_entries_key ON entries(key);
	`
	if _, err := s.db.Exec(schema); err != nil {
		return err
	}
	// Additive: what syncing with another instance needs (see sync.go).
	return s.migrateSync()
}

// CreateEntry inserts a new entry into the database.
func (s *Store) CreateEntry(e *models.Entry) (*models.Entry, error) {
	if e.Category == "" {
		e.Category = "default"
	}

	now := time.Now().UTC()
	result, err := s.db.Exec(
		"INSERT INTO entries (category, key, value, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
		e.Category, e.Key, e.Value, now, now,
	)
	if err != nil {
		return nil, fmt.Errorf("inserting entry: %w", err)
	}

	id, err := result.LastInsertId()
	if err != nil {
		return nil, fmt.Errorf("getting last insert id: %w", err)
	}

	e.ID = id
	e.CreatedAt = now
	e.UpdatedAt = now
	return e, nil
}

// GetEntryByKey retrieves an entry by key (globally unique lookup).
func (s *Store) GetEntryByKey(key string) (*models.Entry, error) {
	var e models.Entry
	err := s.db.QueryRow(
		"SELECT id, category, key, value, created_at, updated_at FROM entries WHERE key = ?", key,
	).Scan(&e.ID, &e.Category, &e.Key, &e.Value, &e.CreatedAt, &e.UpdatedAt)
	if err == sql.ErrNoRows {
		return nil, nil
	}
	if err != nil {
		return nil, fmt.Errorf("querying entry by key: %w", err)
	}
	return &e, nil
}

// GetEntry retrieves an entry by ID.
func (s *Store) GetEntry(id int64) (*models.Entry, error) {
	var e models.Entry
	err := s.db.QueryRow(
		"SELECT id, category, key, value, created_at, updated_at FROM entries WHERE id = ?", id,
	).Scan(&e.ID, &e.Category, &e.Key, &e.Value, &e.CreatedAt, &e.UpdatedAt)
	if err == sql.ErrNoRows {
		return nil, nil
	}
	if err != nil {
		return nil, fmt.Errorf("querying entry: %w", err)
	}
	return &e, nil
}

// UpdateEntry updates an existing entry.
func (s *Store) UpdateEntry(id int64, category, key, value *string) (*models.Entry, error) {
	existing, err := s.GetEntry(id)
	if err != nil {
		return nil, err
	}
	if existing == nil {
		return nil, nil
	}

	if category != nil {
		existing.Category = *category
	}
	if key != nil {
		existing.Key = *key
	}
	if value != nil {
		existing.Value = *value
	}

	now := time.Now().UTC()
	_, err = s.db.Exec(
		"UPDATE entries SET category = ?, key = ?, value = ?, updated_at = ? WHERE id = ?",
		existing.Category, existing.Key, existing.Value, now, id,
	)
	if err != nil {
		return nil, fmt.Errorf("updating entry: %w", err)
	}

	existing.UpdatedAt = now
	return existing, nil
}

// DeleteEntry deletes an entry by ID. Returns true if deleted.
func (s *Store) DeleteEntry(id int64) (bool, error) {
	result, err := s.db.Exec("DELETE FROM entries WHERE id = ?", id)
	if err != nil {
		return false, fmt.Errorf("deleting entry: %w", err)
	}
	rows, err := result.RowsAffected()
	if err != nil {
		return false, fmt.Errorf("getting rows affected: %w", err)
	}
	return rows > 0, nil
}

// ErrNoBulkDeleteFilter is returned when a bulk delete is attempted without any
// selector and without explicitly opting in to deleting everything.
var ErrNoBulkDeleteFilter = errors.New("bulk delete requires at least one selector or all=true")

// BulkDeleteEntries deletes every entry matching the given selectors and
// returns what was removed. Keys and IDs are OR'd together; category and
// search narrow the match further. When params.DryRun is set, the matching
// entries are reported but nothing is deleted.
func (s *Store) BulkDeleteEntries(params models.BulkDeleteParams) (*models.BulkDeleteResult, error) {
	if !params.HasSelector() && !params.All {
		return nil, ErrNoBulkDeleteFilter
	}

	where := "1=1"
	args := []interface{}{}

	if params.Category != "" {
		where += " AND category = ?"
		args = append(args, params.Category)
	}
	if params.Search != "" {
		where += " AND (key LIKE ? OR value LIKE ?)"
		searchTerm := "%" + params.Search + "%"
		args = append(args, searchTerm, searchTerm)
	}
	if len(params.Keys) > 0 || len(params.IDs) > 0 {
		clauses := []string{}
		if len(params.Keys) > 0 {
			clauses = append(clauses, "key IN ("+placeholders(len(params.Keys))+")")
			for _, k := range params.Keys {
				args = append(args, k)
			}
		}
		if len(params.IDs) > 0 {
			clauses = append(clauses, "id IN ("+placeholders(len(params.IDs))+")")
			for _, id := range params.IDs {
				args = append(args, id)
			}
		}
		where += " AND (" + strings.Join(clauses, " OR ") + ")"
	}

	tx, err := s.db.Begin()
	if err != nil {
		return nil, fmt.Errorf("beginning transaction: %w", err)
	}
	defer tx.Rollback()

	rows, err := tx.Query("SELECT id, category, key FROM entries WHERE "+where+" ORDER BY id", args...)
	if err != nil {
		return nil, fmt.Errorf("selecting entries to delete: %w", err)
	}
	matched := []models.DeletedEntry{}
	for rows.Next() {
		var d models.DeletedEntry
		if err := rows.Scan(&d.ID, &d.Category, &d.Key); err != nil {
			rows.Close()
			return nil, fmt.Errorf("scanning entry to delete: %w", err)
		}
		matched = append(matched, d)
	}
	if err := rows.Err(); err != nil {
		rows.Close()
		return nil, fmt.Errorf("iterating entries to delete: %w", err)
	}
	rows.Close()

	result := &models.BulkDeleteResult{
		Matched: len(matched),
		DryRun:  params.DryRun,
		Entries: matched,
	}

	if params.DryRun || len(matched) == 0 {
		if err := tx.Commit(); err != nil {
			return nil, fmt.Errorf("committing transaction: %w", err)
		}
		return result, nil
	}

	// Delete by the exact IDs matched above so the two statements cannot drift.
	ids := make([]interface{}, len(matched))
	for i, d := range matched {
		ids[i] = d.ID
	}
	res, err := tx.Exec("DELETE FROM entries WHERE id IN ("+placeholders(len(ids))+")", ids...)
	if err != nil {
		return nil, fmt.Errorf("bulk deleting entries: %w", err)
	}
	affected, err := res.RowsAffected()
	if err != nil {
		return nil, fmt.Errorf("getting rows affected: %w", err)
	}

	if err := tx.Commit(); err != nil {
		return nil, fmt.Errorf("committing transaction: %w", err)
	}

	result.Deleted = int(affected)
	return result, nil
}

// placeholders returns a comma-separated list of n SQL placeholders.
func placeholders(n int) string {
	return strings.TrimSuffix(strings.Repeat("?,", n), ",")
}

// ListEntries returns a paginated list of entries, optionally filtered.
func (s *Store) ListEntries(params models.ListParams) (*models.PaginatedEntries, error) {
	if params.Page < 1 {
		params.Page = 1
	}
	if params.PerPage < 1 || params.PerPage > 200 {
		params.PerPage = 50
	}

	where := "1=1"
	args := []interface{}{}

	if params.Category != "" {
		where += " AND category = ?"
		args = append(args, params.Category)
	}
	if params.Search != "" {
		where += " AND (key LIKE ? OR value LIKE ?)"
		searchTerm := "%" + params.Search + "%"
		args = append(args, searchTerm, searchTerm)
	}

	// Count total
	var total int
	countArgs := make([]interface{}, len(args))
	copy(countArgs, args)
	err := s.db.QueryRow("SELECT COUNT(*) FROM entries WHERE "+where, countArgs...).Scan(&total)
	if err != nil {
		return nil, fmt.Errorf("counting entries: %w", err)
	}

	// Fetch page
	offset := (params.Page - 1) * params.PerPage
	args = append(args, params.PerPage, offset)
	rows, err := s.db.Query(
		"SELECT id, category, key, value, created_at, updated_at FROM entries WHERE "+where+" ORDER BY updated_at DESC LIMIT ? OFFSET ?",
		args...,
	)
	if err != nil {
		return nil, fmt.Errorf("querying entries: %w", err)
	}
	defer rows.Close()

	entries := []models.Entry{}
	for rows.Next() {
		var e models.Entry
		if err := rows.Scan(&e.ID, &e.Category, &e.Key, &e.Value, &e.CreatedAt, &e.UpdatedAt); err != nil {
			return nil, fmt.Errorf("scanning entry: %w", err)
		}
		entries = append(entries, e)
	}

	totalPages := int(math.Ceil(float64(total) / float64(params.PerPage)))

	return &models.PaginatedEntries{
		Entries:    entries,
		Total:      total,
		Page:       params.Page,
		PerPage:    params.PerPage,
		TotalPages: totalPages,
	}, nil
}

// ListCategories returns all categories with entry counts.
func (s *Store) ListCategories() ([]models.CategoryInfo, error) {
	rows, err := s.db.Query("SELECT category, COUNT(*) as count FROM entries GROUP BY category ORDER BY category")
	if err != nil {
		return nil, fmt.Errorf("querying categories: %w", err)
	}
	defer rows.Close()

	var categories []models.CategoryInfo
	for rows.Next() {
		var c models.CategoryInfo
		if err := rows.Scan(&c.Name, &c.Count); err != nil {
			return nil, fmt.Errorf("scanning category: %w", err)
		}
		categories = append(categories, c)
	}
	return categories, nil
}

// ExportAll returns all entries for export.
func (s *Store) ExportAll() ([]models.Entry, error) {
	rows, err := s.db.Query("SELECT id, category, key, value, created_at, updated_at FROM entries ORDER BY category, key")
	if err != nil {
		return nil, fmt.Errorf("exporting entries: %w", err)
	}
	defer rows.Close()

	var entries []models.Entry
	for rows.Next() {
		var e models.Entry
		if err := rows.Scan(&e.ID, &e.Category, &e.Key, &e.Value, &e.CreatedAt, &e.UpdatedAt); err != nil {
			return nil, fmt.Errorf("scanning entry: %w", err)
		}
		entries = append(entries, e)
	}
	return entries, nil
}

// ImportEntries imports entries with merge or replace semantics.
func (s *Store) ImportEntries(entries []models.Entry, mode string) (*models.ImportResult, error) {
	result := &models.ImportResult{}

	tx, err := s.db.Begin()
	if err != nil {
		return nil, fmt.Errorf("beginning transaction: %w", err)
	}
	defer tx.Rollback()

	for _, e := range entries {
		if e.Key == "" {
			result.Errors++
			continue
		}
		if e.Category == "" {
			e.Category = "default"
		}

		now := time.Now().UTC()

		if mode == "replace" {
			_, err := tx.Exec(
				`INSERT INTO entries (category, key, value, created_at, updated_at)
				 VALUES (?, ?, ?, ?, ?)
				 ON CONFLICT(category, key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at`,
				e.Category, e.Key, e.Value, now, now,
			)
			if err != nil {
				result.Errors++
				continue
			}
			result.Imported++
		} else {
			// merge: skip if exists
			var exists int
			err := tx.QueryRow("SELECT COUNT(*) FROM entries WHERE category = ? AND key = ?", e.Category, e.Key).Scan(&exists)
			if err != nil {
				result.Errors++
				continue
			}
			if exists > 0 {
				result.Skipped++
				continue
			}
			_, err = tx.Exec(
				"INSERT INTO entries (category, key, value, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
				e.Category, e.Key, e.Value, now, now,
			)
			if err != nil {
				result.Errors++
				continue
			}
			result.Imported++
		}
	}

	if err := tx.Commit(); err != nil {
		return nil, fmt.Errorf("committing transaction: %w", err)
	}

	return result, nil
}
