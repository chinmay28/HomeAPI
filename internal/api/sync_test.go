package api

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/chinmay28/homeapi/internal/db"
	"github.com/chinmay28/homeapi/internal/display"
	"github.com/chinmay28/homeapi/internal/models"
	"github.com/chinmay28/homeapi/internal/peersync"
)

// syncServer is a whole HomeAPI over HTTP, router and all, with syncing on.
type syncServer struct {
	store *db.Store
	ts    *httptest.Server
}

func newSyncServer(t *testing.T, name string) *syncServer {
	t.Helper()
	store, err := db.NewInMemory()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { store.Close() })
	h := NewHandler(store)
	h.Sync = &peersync.Service{Store: store, Name: name}
	ts := httptest.NewServer(NewRouter(h, nil))
	t.Cleanup(ts.Close)
	return &syncServer{store: store, ts: ts}
}

// call makes a request and decodes the answer into out (if not nil).
func (s *syncServer) call(t *testing.T, method, path string, body any, out any) int {
	t.Helper()
	var payload []byte
	switch b := body.(type) {
	case nil:
	case string:
		payload = []byte(b)
	default:
		payload, _ = json.Marshal(b)
	}
	req, err := http.NewRequest(method, s.ts.URL+path, bytes.NewReader(payload))
	if err != nil {
		t.Fatal(err)
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := s.ts.Client().Do(req)
	if err != nil {
		t.Fatalf("%s %s: %v", method, path, err)
	}
	defer resp.Body.Close()
	if out != nil {
		if err := json.NewDecoder(resp.Body).Decode(out); err != nil {
			t.Fatalf("%s %s: decoding the answer: %v", method, path, err)
		}
	}
	return resp.StatusCode
}

func (s *syncServer) put(t *testing.T, category, key, value string) {
	t.Helper()
	code := s.call(t, "POST", "/api/entries", map[string]string{"category": category, "key": key, "value": value}, nil)
	if code == http.StatusConflict {
		code = s.call(t, "PUT", "/api/entries/"+key, map[string]string{"value": value}, nil)
	}
	if code != http.StatusCreated && code != http.StatusOK {
		t.Fatalf("writing %s: status %d", key, code)
	}
}

func (s *syncServer) status(t *testing.T) peersync.Status {
	t.Helper()
	var st peersync.Status
	if code := s.call(t, "GET", "/api/sync", nil, &st); code != http.StatusOK {
		t.Fatalf("GET /api/sync: status %d", code)
	}
	return st
}

func TestSyncEndpoints(t *testing.T) {
	a, b := newSyncServer(t, "pi"), newSyncServer(t, "phone")
	a.put(t, "watch", "AAPL", "Apple")

	// Unpaired: the shape the page relies on, arrays not nulls.
	var raw map[string]json.RawMessage
	a.call(t, "GET", "/api/sync", nil, &raw)
	for field, want := range map[string]string{
		"peer": `""`, "peer_name": `""`, "last_sync_at": `null`, "last_error": `""`, "conflicts": `[]`,
	} {
		if got := string(raw[field]); got != want {
			t.Errorf("unpaired status: %s = %s, want %s", field, got, want)
		}
	}

	// Pair: answers with the status once a first exchange has worked.
	var st peersync.Status
	if code := a.call(t, "PUT", "/api/sync/peer", map[string]string{"address": b.ts.URL}, &st); code != http.StatusOK {
		t.Fatalf("pair: status %d", code)
	}
	if st.Peer != b.ts.URL || st.PeerName != "phone" || st.LastSyncAt == nil {
		t.Errorf("status after pairing = %+v", st)
	}
	if e, _ := b.store.GetEntryByKey("AAPL"); e == nil || e.Value != "Apple" {
		t.Errorf("the entry did not arrive with the pairing: %+v", e)
	}
	if got := b.status(t); got.Peer != "" || got.PeerName != "pi" {
		t.Errorf("called side's status = %+v", got)
	}

	// Both change it; "sync now" finds the conflict, on both.
	a.put(t, "watch", "AAPL", "Apple (pi)")
	b.put(t, "watch", "AAPL", "Apple (phone)")
	if code := a.call(t, "POST", "/api/sync/run", nil, &st); code != http.StatusOK {
		t.Fatalf("run: status %d", code)
	}
	if len(st.Conflicts) != 1 || len(b.status(t).Conflicts) != 1 {
		t.Fatalf("conflicts: %d on a, %d on b", len(st.Conflicts), len(b.status(t).Conflicts))
	}
	c := st.Conflicts[0]
	if c.Category != "watch" || c.Key != "AAPL" || c.Mine.Value != "Apple (pi)" || c.Theirs.Value != "Apple (phone)" {
		t.Errorf("conflict = %+v", c)
	}
	// The wire shape of a conflict.
	a.call(t, "GET", "/api/sync", nil, &raw)
	var conflicts []map[string]json.RawMessage
	json.Unmarshal(raw["conflicts"], &conflicts)
	var mine map[string]json.RawMessage
	json.Unmarshal(conflicts[0]["mine"], &mine)
	if string(mine["value"]) != `"Apple (pi)"` || mine["updated_at"] == nil {
		t.Errorf("conflict.mine on the wire = %s", conflicts[0]["mine"])
	}

	// Settle it on the called side; the answer no longer lists it.
	if code := b.call(t, "POST", "/api/sync/resolve",
		map[string]string{"category": "watch", "key": "AAPL", "keep": "theirs"}, &st); code != http.StatusOK {
		t.Fatalf("resolve: status %d", code)
	}
	if len(st.Conflicts) != 0 {
		t.Errorf("still listed where it was settled: %+v", st.Conflicts)
	}
	a.call(t, "POST", "/api/sync/run", nil, &st)
	if len(st.Conflicts) != 0 {
		t.Errorf("still listed on the other side after a sync: %+v", st.Conflicts)
	}
	for _, s := range []*syncServer{a, b} {
		if e, _ := s.store.GetEntryByKey("AAPL"); e == nil || e.Value != "Apple (pi)" {
			t.Errorf("after settling: %+v", e)
		}
	}

	// Unpair.
	if code := a.call(t, "DELETE", "/api/sync/peer", nil, &st); code != http.StatusOK || st.Peer != "" {
		t.Errorf("unpair: status %d, %+v", code, st)
	}
}

func TestSyncEndpointErrors(t *testing.T) {
	a := newSyncServer(t, "pi")
	gone := httptest.NewServer(http.NotFoundHandler())
	gone.Close()
	own, _ := a.store.ExportSync()

	tests := []struct {
		name, method, path string
		body               any
		wantStatus         int
		wantCode           string
	}{
		{"pair: not JSON", "PUT", "/api/sync/peer", "{", 400, "VALIDATION_ERROR"},
		{"pair: no address", "PUT", "/api/sync/peer", map[string]string{"address": ""}, 400, "VALIDATION_ERROR"},
		{"pair: not an address", "PUT", "/api/sync/peer", map[string]string{"address": "ftp://x"}, 400, "VALIDATION_ERROR"},
		{"pair: nobody there", "PUT", "/api/sync/peer", map[string]string{"address": gone.URL}, 502, "SYNC_FAILED"},
		{"pair: with itself", "PUT", "/api/sync/peer", map[string]string{"address": a.ts.URL}, 409, "SYNC_SELF"},
		{"run: not paired", "POST", "/api/sync/run", nil, 409, "SYNC_NO_PEER"},
		{"resolve: not JSON", "POST", "/api/sync/resolve", "nope", 400, "VALIDATION_ERROR"},
		{"resolve: keep neither", "POST", "/api/sync/resolve", map[string]string{"category": "c", "key": "k", "keep": "both"}, 400, "VALIDATION_ERROR"},
		{"resolve: no such conflict", "POST", "/api/sync/resolve", map[string]string{"category": "c", "key": "k", "keep": "mine"}, 404, "NOT_FOUND"},
		{"exchange: not JSON", "POST", "/api/sync/exchange", "[", 400, "VALIDATION_ERROR"},
		{"exchange: no state", "POST", "/api/sync/exchange", map[string]any{"format": peersync.Format}, 409, "SYNC_FORMAT"},
		{"exchange: another format", "POST", "/api/sync/exchange",
			peersync.Envelope{Format: peersync.Format + 1, State: &db.SyncState{Instance: "x"}}, 409, "SYNC_FORMAT"},
		{"exchange: its own state", "POST", "/api/sync/exchange",
			peersync.Envelope{Format: peersync.Format, State: own}, 409, "SYNC_SELF"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			var got models.ErrorResponse
			code := a.call(t, tt.method, tt.path, tt.body, &got)
			if code != tt.wantStatus || got.Code != tt.wantCode || got.Error == "" {
				t.Errorf("status %d, body %+v; want %d %s", code, got, tt.wantStatus, tt.wantCode)
			}
		})
	}

	t.Run("wrong methods", func(t *testing.T) {
		for path, method := range map[string]string{
			"/api/sync": "POST", "/api/sync/peer": "GET", "/api/sync/run": "GET",
			"/api/sync/resolve": "GET", "/api/sync/exchange": "GET",
		} {
			if code := a.call(t, method, path, nil, nil); code != http.StatusMethodNotAllowed {
				t.Errorf("%s %s: status %d, want 405", method, path, code)
			}
		}
	})

	// The peer answering with an error passes the reason on.
	t.Run("the pairing error says what the other side said", func(t *testing.T) {
		b := newSyncServer(t, "copy")
		// b answers "that is this HomeAPI itself" only to its own state; a
		// newer-format reply is the realistic refusal.
		odd := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			writeError(w, http.StatusConflict, peersync.ErrFormat.Error(), "SYNC_FORMAT")
		}))
		defer odd.Close()
		var got models.ErrorResponse
		if code := b.call(t, "PUT", "/api/sync/peer", map[string]string{"address": odd.URL}, &got); code != 409 || got.Code != "SYNC_FORMAT" {
			t.Errorf("status %d, body %+v", code, got)
		}
	})
}

func TestSyncEndpointsWithoutSyncing(t *testing.T) {
	h := newTestHandler(t) // no Sync service
	ts := httptest.NewServer(NewRouter(h, nil))
	defer ts.Close()
	for _, path := range []string{"/api/sync", "/api/sync/peer", "/api/sync/run", "/api/sync/resolve", "/api/sync/exchange"} {
		method := "POST"
		switch path {
		case "/api/sync":
			method = "GET"
		case "/api/sync/peer":
			method = "PUT"
		}
		req, _ := http.NewRequest(method, ts.URL+path, strings.NewReader("{}"))
		resp, err := ts.Client().Do(req)
		if err != nil {
			t.Fatal(err)
		}
		var got models.ErrorResponse
		json.NewDecoder(resp.Body).Decode(&got)
		resp.Body.Close()
		if resp.StatusCode != http.StatusServiceUnavailable || got.Code != "SYNC_UNAVAILABLE" {
			t.Errorf("%s %s: status %d, body %+v", method, path, resp.StatusCode, got)
		}
	}
}

// What syncing keeps for itself never shows up as the user's data: not in the
// entries, the categories or an export, whose format stays as it was.
func TestSyncLeavesNoTraceInTheEntries(t *testing.T) {
	a, b := newSyncServer(t, "pi"), newSyncServer(t, "phone")
	a.put(t, "watch", "AAPL", "Apple")
	a.put(t, "tmp", "gone", "x")
	a.call(t, "DELETE", "/api/entries/gone", nil, nil)
	a.call(t, "PUT", "/api/sync/peer", map[string]string{"address": b.ts.URL}, nil)
	a.put(t, "watch", "AAPL", "one")
	b.put(t, "watch", "AAPL", "two")
	a.call(t, "POST", "/api/sync/run", nil, nil) // a peer, a tombstone and a conflict now exist

	for _, s := range []*syncServer{a, b} {
		var list struct {
			Total   int                          `json:"total"`
			Entries []map[string]json.RawMessage `json:"entries"`
		}
		s.call(t, "GET", "/api/entries", nil, &list)
		if list.Total != 1 || len(list.Entries) != 1 {
			t.Fatalf("entries: %+v", list)
		}
		wantFields := []string{"id", "category", "key", "value", "value_text", "created_at", "updated_at"}
		if len(list.Entries[0]) != len(wantFields) {
			t.Errorf("an entry now has fields %v, want exactly %v", keysOf(list.Entries[0]), wantFields)
		}
		var cats []models.CategoryInfo
		s.call(t, "GET", "/api/categories", nil, &cats)
		if len(cats) != 1 || cats[0].Name != "watch" {
			t.Errorf("categories: %+v", cats)
		}
		var export struct {
			Version string                       `json:"version"`
			Entries []map[string]json.RawMessage `json:"entries"`
		}
		s.call(t, "GET", "/api/export", nil, &export)
		if export.Version != "1" || len(export.Entries) != 1 {
			t.Fatalf("export: %+v", export)
		}
		exportFields := []string{"id", "category", "key", "value", "created_at", "updated_at"}
		if len(export.Entries[0]) != len(exportFields) {
			t.Errorf("an exported entry now has fields %v, want exactly %v", keysOf(export.Entries[0]), exportFields)
		}
	}
}

func keysOf(m map[string]json.RawMessage) []string {
	var out []string
	for k := range m {
		out = append(out, k)
	}
	return out
}

// The display's bookkeeping entries are the ones the database keeps out of a
// sync; the two packages name them separately, and must agree.
func TestDisplayBookkeepingIsPerInstance(t *testing.T) {
	for _, key := range []string{display.PrevQuotesKey, display.LastSeenKey} {
		if !db.IsLocalKey(key) {
			t.Errorf("%s is written by frame.bin on whichever instance the panel wakes against, but would be synced", key)
		}
	}
	for _, key := range []string{"minion-params", "minion-quotes", "minion-sum", "AAPL"} {
		if db.IsLocalKey(key) {
			t.Errorf("%s is the user's data and must sync", key)
		}
	}
}
