package e2e

import (
	"bytes"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"

	"github.com/chinmay28/homeapi/internal/api"
	"github.com/chinmay28/homeapi/internal/db"
	"github.com/chinmay28/homeapi/internal/peersync"
)

// instance is one whole HomeAPI — a database file and a server on a fixed
// address — that can be switched off and on again like the machine it runs on.
type instance struct {
	t      *testing.T
	name   string
	dbPath string
	addr   string
	store  *db.Store
	ts     *httptest.Server
}

func newInstance(t *testing.T, name string) *instance {
	t.Helper()
	in := &instance{t: t, name: name, dbPath: filepath.Join(t.TempDir(), name+".db")}
	in.start()
	t.Cleanup(in.stop)
	return in
}

func (in *instance) start() {
	in.t.Helper()
	store, err := db.New(in.dbPath)
	if err != nil {
		in.t.Fatalf("%s: opening the database: %v", in.name, err)
	}
	h := api.NewHandler(store)
	h.Sync = &peersync.Service{Store: store, Name: in.name}
	ts := httptest.NewUnstartedServer(api.NewRouter(h, nil))
	if in.addr != "" {
		// Back on the address it had: that is where its peer calls it.
		ln, err := net.Listen("tcp", in.addr)
		if err != nil {
			in.t.Fatalf("%s: listening on %s again: %v", in.name, in.addr, err)
		}
		ts.Listener.Close()
		ts.Listener = ln
	}
	ts.Start()
	in.addr = ts.Listener.Addr().String()
	in.store, in.ts = store, ts
}

func (in *instance) stop() {
	if in.ts == nil {
		return
	}
	in.ts.Close()
	in.store.Close()
	in.ts, in.store = nil, nil
}

func (in *instance) url() string { return "http://" + in.addr }

func (in *instance) call(method, path string, body any, out any) int {
	in.t.Helper()
	var payload []byte
	if body != nil {
		payload, _ = json.Marshal(body)
	}
	req, _ := http.NewRequest(method, in.url()+path, bytes.NewReader(payload))
	req.Header.Set("Content-Type", "application/json")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		in.t.Fatalf("%s: %s %s: %v", in.name, method, path, err)
	}
	defer resp.Body.Close()
	if out != nil {
		if err := json.NewDecoder(resp.Body).Decode(out); err != nil {
			in.t.Fatalf("%s: %s %s: decoding: %v", in.name, method, path, err)
		}
	}
	return resp.StatusCode
}

func (in *instance) create(category, key, value string) {
	in.t.Helper()
	if code := in.call("POST", "/api/entries", map[string]string{"category": category, "key": key, "value": value}, nil); code != 201 {
		in.t.Fatalf("%s: creating %s: status %d", in.name, key, code)
	}
}

func (in *instance) set(key, value string) {
	in.t.Helper()
	if code := in.call("PUT", "/api/entries/"+key, map[string]string{"value": value}, nil); code != 200 {
		in.t.Fatalf("%s: updating %s: status %d", in.name, key, code)
	}
}

func (in *instance) remove(key string) {
	in.t.Helper()
	if code := in.call("DELETE", "/api/entries/"+key, nil, nil); code != 204 && code != 200 {
		in.t.Fatalf("%s: deleting %s: status %d", in.name, key, code)
	}
}

// entries is what the instance serves: "category/key" → stored text.
func (in *instance) entries() map[string]string {
	in.t.Helper()
	var list struct {
		Entries []struct {
			Category  string `json:"category"`
			Key       string `json:"key"`
			ValueText string `json:"value_text"`
		} `json:"entries"`
	}
	if code := in.call("GET", "/api/entries?per_page=200", nil, &list); code != 200 {
		in.t.Fatalf("%s: listing: status %d", in.name, code)
	}
	out := map[string]string{}
	for _, e := range list.Entries {
		out[e.Category+"/"+e.Key] = e.ValueText
	}
	return out
}

func (in *instance) syncStatus() peersync.Status {
	in.t.Helper()
	var st peersync.Status
	if code := in.call("GET", "/api/sync", nil, &st); code != 200 {
		in.t.Fatalf("%s: GET /api/sync: status %d", in.name, code)
	}
	return st
}

func (in *instance) syncNow() {
	in.t.Helper()
	var body json.RawMessage
	if code := in.call("POST", "/api/sync/run", nil, &body); code != 200 {
		in.t.Fatalf("%s: sync now: status %d: %s", in.name, code, body)
	}
}

func wantEntries(t *testing.T, in *instance, want map[string]string) {
	t.Helper()
	got := in.entries()
	if fmt.Sprint(got) != fmt.Sprint(want) {
		t.Errorf("%s holds\n  %v\nwant\n  %v", in.name, got, want)
	}
}

// TestTwoInstancesSync is the whole story over HTTP with two real servers:
// pair, change, go down, diverge, come back, be asked, settle, converge.
func TestTwoInstancesSync(t *testing.T) {
	tests := []struct {
		name     string
		settleOn string // which instance the person answers on
		keep     string // "mine" or "theirs", from that instance's point of view
		want     string // the value both end up with
	}{
		{"settled on the caller, keeping its own", "pi", "mine", "72 (pi)"},
		{"settled on the caller, keeping the other's", "pi", "theirs", "68 (phone)"},
		{"settled on the called side, keeping its own", "phone", "mine", "68 (phone)"},
		{"settled on the called side, keeping the other's", "phone", "theirs", "72 (pi)"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			pi, phone := newInstance(t, "pi"), newInstance(t, "phone")

			// Each already has data of its own before they ever meet.
			pi.create("config", "thermostat", "70")
			pi.create("watchlist", "AAPL", "Apple")
			pi.create("notes", "old", "to be deleted")
			phone.create("notes", "groceries", "milk")

			// Pair: only the pi is told anything.
			var st peersync.Status
			if code := pi.call("PUT", "/api/sync/peer", map[string]string{"address": phone.addr}, &st); code != 200 {
				t.Fatalf("pairing: status %d", code)
			}
			both := map[string]string{
				"config/thermostat": "70", "watchlist/AAPL": "Apple", "notes/old": "to be deleted", "notes/groceries": "milk",
			}
			wantEntries(t, pi, both)
			wantEntries(t, phone, both)

			// A change on one shows up on the other.
			pi.set("AAPL", "Apple Inc.")
			pi.syncNow()
			if got := phone.entries()["watchlist/AAPL"]; got != "Apple Inc." {
				t.Fatalf("phone has AAPL = %q", got)
			}

			// The phone goes away. The pi carries on by itself.
			phone.stop()
			pi.set("thermostat", "72 (pi)")
			pi.create("watchlist", "MSFT", "Microsoft")
			pi.remove("old")
			var failure struct {
				Error string `json:"error"`
				Code  string `json:"code"`
			}
			if code := pi.call("POST", "/api/sync/run", nil, &failure); code != 502 || failure.Code != "SYNC_FAILED" {
				t.Fatalf("sync with the phone off: status %d, %+v", code, failure)
			}
			if st := pi.syncStatus(); st.LastError == "" || st.Peer == "" {
				t.Errorf("pi's status with the phone off: %+v", st)
			}
			if got := pi.entries()["config/thermostat"]; got != "72 (pi)" {
				t.Fatalf("the pi stopped working by itself: thermostat = %q", got)
			}

			// Now the pi is off and the phone is on, and is changed too: the
			// same entry differently, and other entries besides.
			pi.stop()
			phone.start()
			phone.set("thermostat", "68 (phone)")
			phone.create("notes", "todo", "call mum")
			phone.set("groceries", "milk, eggs")

			// Both back. The pi still knows its peer, and catches up.
			pi.start()
			if st := pi.syncStatus(); st.Peer != phone.url() {
				t.Fatalf("the pairing did not survive a restart: %+v", st)
			}
			pi.syncNow()

			// Everything that did not collide has crossed, in both directions.
			merged := map[string]string{
				"watchlist/AAPL": "Apple Inc.", "watchlist/MSFT": "Microsoft",
				"notes/groceries": "milk, eggs", "notes/todo": "call mum",
			}
			wantOn := func(in *instance, thermostat string) {
				t.Helper()
				want := map[string]string{"config/thermostat": thermostat}
				for k, v := range merged {
					want[k] = v
				}
				wantEntries(t, in, want)
			}
			// The one that did is on both, untouched, waiting to be asked about.
			wantOn(pi, "72 (pi)")
			wantOn(phone, "68 (phone)")
			for _, in := range []*instance{pi, phone} {
				st := in.syncStatus()
				if len(st.Conflicts) != 1 {
					t.Fatalf("%s lists %d conflicts, want 1", in.name, len(st.Conflicts))
				}
				c := st.Conflicts[0]
				mine, theirs := "72 (pi)", "68 (phone)"
				if in == phone {
					mine, theirs = theirs, mine
				}
				if c.Category != "config" || c.Key != "thermostat" || c.Mine == nil || c.Theirs == nil ||
					c.Mine.Value != mine || c.Theirs.Value != theirs {
					t.Errorf("%s sees the conflict as %+v", in.name, c)
				}
			}

			// The question outlives a restart and any number of syncs.
			phone.stop()
			phone.start()
			pi.syncNow()
			if n := len(phone.syncStatus().Conflicts); n != 1 {
				t.Fatalf("the phone lists %d conflicts after a restart", n)
			}

			// Someone answers, on one of them.
			where := pi
			if tt.settleOn == "phone" {
				where = phone
			}
			if code := where.call("POST", "/api/sync/resolve",
				map[string]string{"category": "config", "key": "thermostat", "keep": tt.keep}, &st); code != 200 {
				t.Fatalf("settling: status %d", code)
			}
			if len(st.Conflicts) != 0 {
				t.Errorf("still listed where it was settled")
			}
			pi.syncNow()

			wantOn(pi, tt.want)
			wantOn(phone, tt.want)
			for _, in := range []*instance{pi, phone} {
				if st := in.syncStatus(); len(st.Conflicts) != 0 {
					t.Errorf("%s still lists %d conflicts", in.name, len(st.Conflicts))
				}
			}

			// And it stays that way.
			pi.syncNow()
			wantOn(pi, tt.want)
			wantOn(phone, tt.want)
		})
	}
}
