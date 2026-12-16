package peersync

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/chinmay28/homeapi/internal/db"
	"github.com/chinmay28/homeapi/internal/models"
)

// node is one HomeAPI as far as syncing goes: a database, the service, and a
// server answering the exchange the way internal/api does.
type node struct {
	store *db.Store
	svc   *Service
	ts    *httptest.Server
	// down makes the server refuse every call, as a machine that is off does.
	down atomic.Bool
}

func newNode(t *testing.T, name string) *node {
	t.Helper()
	store, err := db.NewInMemory()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { store.Close() })
	n := &node{store: store, svc: &Service{Store: store, Name: name}}
	n.ts = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if n.down.Load() {
			// Drop the connection without an answer.
			if hj, ok := w.(http.Hijacker); ok {
				conn, _, _ := hj.Hijack()
				conn.Close()
			}
			return
		}
		if r.URL.Path != ExchangePath || r.Method != http.MethodPost {
			http.NotFound(w, r)
			return
		}
		var in Envelope
		if err := json.NewDecoder(r.Body).Decode(&in); err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		out, err := n.svc.Receive(&in)
		if err != nil {
			w.WriteHeader(http.StatusConflict)
			json.NewEncoder(w).Encode(map[string]string{"error": err.Error()})
			return
		}
		json.NewEncoder(w).Encode(out)
	}))
	t.Cleanup(n.ts.Close)
	return n
}

func (n *node) put(t *testing.T, key, value string) {
	t.Helper()
	e, err := n.store.GetEntryByKey(key)
	if err != nil {
		t.Fatal(err)
	}
	if e == nil {
		_, err = n.store.CreateEntry(&models.Entry{Category: "c", Key: key, Value: value})
	} else {
		_, err = n.store.UpdateEntry(e.ID, nil, nil, &value)
	}
	if err != nil {
		t.Fatal(err)
	}
}

func (n *node) get(t *testing.T, key string) string {
	t.Helper()
	e, err := n.store.GetEntryByKey(key)
	if err != nil {
		t.Fatal(err)
	}
	if e == nil {
		return "(none)"
	}
	return e.Value
}

func (n *node) status(t *testing.T) *Status {
	t.Helper()
	st, err := n.svc.Status()
	if err != nil {
		t.Fatal(err)
	}
	return st
}

var ctx = context.Background()

func TestPairExchangesBothWaysAndOnlyTheCallerIsSet(t *testing.T) {
	a, b := newNode(t, "pi"), newNode(t, "phone")
	a.put(t, "from-a", "1")
	b.put(t, "from-b", "2")

	if err := a.svc.Pair(ctx, b.ts.URL); err != nil {
		t.Fatalf("Pair: %v", err)
	}
	if a.get(t, "from-b") != "2" || b.get(t, "from-a") != "1" {
		t.Errorf("after pairing: a has from-b=%s, b has from-a=%s", a.get(t, "from-b"), b.get(t, "from-a"))
	}

	sa, sb := a.status(t), b.status(t)
	if sa.Peer != b.ts.URL || sa.PeerName != "phone" || sa.LastSyncAt == nil || sa.LastError != "" {
		t.Errorf("caller's status = %+v", sa)
	}
	// The called side has nothing set, and knows who called.
	if sb.Peer != "" || sb.PeerName != "pi" || sb.LastSyncAt == nil {
		t.Errorf("called side's status = %+v", sb)
	}
	if err := b.svc.Sync(ctx); !errors.Is(err, ErrNoPeer) {
		t.Errorf("the called side's Sync = %v, want ErrNoPeer", err)
	}

	// Changes on either side travel on the caller's next call.
	a.put(t, "from-a", "1b")
	b.put(t, "later", "3")
	if err := a.svc.Sync(ctx); err != nil {
		t.Fatal(err)
	}
	if b.get(t, "from-a") != "1b" || a.get(t, "later") != "3" {
		t.Errorf("after a sync: b has from-a=%s, a has later=%s", b.get(t, "from-a"), a.get(t, "later"))
	}
}

func TestDownThenBack(t *testing.T) {
	a, b := newNode(t, "a"), newNode(t, "b")
	a.put(t, "k", "v")
	if err := a.svc.Pair(ctx, b.ts.URL); err != nil {
		t.Fatal(err)
	}

	b.down.Store(true)
	a.put(t, "k", "changed while b was down")
	a.put(t, "new", "made while b was down")
	err := a.svc.Sync(ctx)
	if err == nil || !strings.Contains(err.Error(), "could not reach the HomeAPI at "+b.ts.URL) {
		t.Fatalf("Sync with the peer down = %v", err)
	}
	if st := a.status(t); st.LastError == "" || st.Peer == "" {
		t.Errorf("status with the peer down = %+v", st)
	}
	// It goes on working by itself.
	a.put(t, "new", "and changed again")

	b.down.Store(false)
	if err := a.svc.Sync(ctx); err != nil {
		t.Fatalf("Sync with the peer back: %v", err)
	}
	if st := a.status(t); st.LastError != "" {
		t.Errorf("the error outlived the outage: %q", st.LastError)
	}
	if b.get(t, "k") != "changed while b was down" || b.get(t, "new") != "and changed again" {
		t.Errorf("b caught up to k=%s new=%s", b.get(t, "k"), b.get(t, "new"))
	}
}

func TestConflictIsListedOnBothAndSettledFromEither(t *testing.T) {
	for _, settleOn := range []string{"caller", "called"} {
		t.Run("settled on the "+settleOn, func(t *testing.T) {
			a, b := newNode(t, "a"), newNode(t, "b")
			a.put(t, "k", "v")
			if err := a.svc.Pair(ctx, b.ts.URL); err != nil {
				t.Fatal(err)
			}
			a.put(t, "k", "a's")
			b.put(t, "k", "b's")
			if err := a.svc.Sync(ctx); err != nil {
				t.Fatal(err)
			}
			if len(a.status(t).Conflicts) != 1 || len(b.status(t).Conflicts) != 1 {
				t.Fatalf("conflicts: %d on a, %d on b", len(a.status(t).Conflicts), len(b.status(t).Conflicts))
			}
			if a.get(t, "k") != "a's" || b.get(t, "k") != "b's" {
				t.Fatal("a copy was overwritten")
			}

			where := a
			if settleOn == "called" {
				where = b
			}
			if err := where.svc.Resolve("c", "k", false); err != nil {
				t.Fatal(err)
			}
			if err := a.svc.Sync(ctx); err != nil {
				t.Fatal(err)
			}
			want := where.get(t, "k")
			if a.get(t, "k") != want || b.get(t, "k") != want {
				t.Errorf("after settling: a=%s b=%s, want both %s", a.get(t, "k"), b.get(t, "k"), want)
			}
			if len(a.status(t).Conflicts)+len(b.status(t).Conflicts) != 0 {
				t.Error("still listed after settling")
			}
		})
	}
}

func TestPairingThatCannotWorkIsNotKept(t *testing.T) {
	notHomeAPI := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Write([]byte("<html>hello</html>"))
	}))
	defer notHomeAPI.Close()
	tooOld := httptest.NewServer(http.NotFoundHandler())
	defer tooOld.Close()
	otherFormat := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		json.NewEncoder(w).Encode(Envelope{Format: Format + 1, State: &db.SyncState{Instance: "x"}})
	}))
	defer otherFormat.Close()
	wantsSignIn := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusUnauthorized)
	}))
	defer wantsSignIn.Close()
	gone := httptest.NewServer(http.NotFoundHandler())
	gone.Close()

	a := newNode(t, "a")
	tests := []struct {
		name, address string
		wantErr       error
		wantText      string
	}{
		{"nothing typed", "  ", nil, "address is needed"},
		{"not an address", "ftp://x", nil, "not an address HomeAPI can call"},
		{"nobody there", gone.URL, nil, "could not reach the HomeAPI at " + gone.URL},
		{"something else answers", notHomeAPI.URL, nil, "did not answer like a HomeAPI"},
		{"a HomeAPI from before syncing", tooOld.URL, nil, "too old to sync with"},
		{"a HomeAPI with another format", otherFormat.URL, ErrFormat, ""},
		{"a proxy wanting a password", wantsSignIn.URL, nil, "asked for a sign-in"},
		{"itself", a.ts.URL, ErrSelf, ""},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			err := a.svc.Pair(ctx, tt.address)
			if err == nil {
				t.Fatal("pairing worked")
			}
			if tt.wantErr != nil && !errors.Is(err, tt.wantErr) {
				t.Errorf("err = %v, want %v", err, tt.wantErr)
			}
			if tt.wantText != "" && !strings.Contains(err.Error(), tt.wantText) {
				t.Errorf("err = %q, want it to say %q", err, tt.wantText)
			}
			if st := a.status(t); st.Peer != "" {
				t.Errorf("a pairing that failed was kept: %+v", st)
			}
		})
	}
}

func TestReceiveRefusesWhatItCannotRead(t *testing.T) {
	a := newNode(t, "a")
	own, _ := a.store.ExportSync()
	tests := []struct {
		name string
		in   *Envelope
		want error
	}{
		{"nothing", nil, ErrFormat},
		{"no state", &Envelope{Format: Format}, ErrFormat},
		{"a newer format", &Envelope{Format: Format + 1, State: &db.SyncState{Instance: "x"}}, ErrFormat},
		{"its own state", &Envelope{Format: Format, State: own}, ErrSelf},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if _, err := a.svc.Receive(tt.in); !errors.Is(err, tt.want) {
				t.Errorf("err = %v, want %v", err, tt.want)
			}
		})
	}
}

func TestUnpairStopsCallingAndKeepsEverything(t *testing.T) {
	a, b := newNode(t, "a"), newNode(t, "b")
	a.put(t, "k", "v")
	if err := a.svc.Pair(ctx, b.ts.URL); err != nil {
		t.Fatal(err)
	}
	if err := a.svc.Unpair(); err != nil {
		t.Fatal(err)
	}
	if st := a.status(t); st.Peer != "" || st.PeerName != "" || st.LastSyncAt != nil {
		t.Errorf("still paired, or still showing the peer it left: %+v", st)
	}
	if err := a.svc.Sync(ctx); !errors.Is(err, ErrNoPeer) {
		t.Errorf("Sync after unpairing = %v", err)
	}
	if a.get(t, "k") != "v" || b.get(t, "k") != "v" {
		t.Error("unpairing removed something")
	}
	// The other may still call this one.
	b.put(t, "k", "from b")
	if err := b.svc.Pair(ctx, a.ts.URL); err != nil {
		t.Fatal(err)
	}
	if a.get(t, "k") != "from b" {
		t.Errorf("a has k=%s", a.get(t, "k"))
	}
}

// A HomeAPI kept behind a proxy that asks for a password: the address carries
// it, the call presents it, and nothing that is shown repeats it.
func TestPasswordInTheAddressIsSentAndNeverShown(t *testing.T) {
	b := newNode(t, "b")
	var sawUser, sawPass string
	proxy := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		user, pass, ok := r.BasicAuth()
		if !ok || pass != "s3cret" {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		sawUser, sawPass = user, pass
		b.ts.Config.Handler.ServeHTTP(w, r)
	}))
	defer proxy.Close()
	withPassword := strings.Replace(proxy.URL, "http://", "http://home:s3cret@", 1)
	wrongPassword := strings.Replace(proxy.URL, "http://", "http://home:wrong@", 1)

	a := newNode(t, "a")
	a.put(t, "k", "v")
	err := a.svc.Pair(ctx, wrongPassword)
	if err == nil || strings.Contains(err.Error(), "wrong") {
		t.Fatalf("pairing with the wrong password = %v (must fail, and not repeat it)", err)
	}
	if err := a.svc.Pair(ctx, withPassword); err != nil {
		t.Fatalf("Pair: %v", err)
	}
	if sawUser != "home" || sawPass != "s3cret" || b.get(t, "k") != "v" {
		t.Errorf("proxy saw %q/%q; b has k=%s", sawUser, sawPass, b.get(t, "k"))
	}
	if st := a.status(t); strings.Contains(st.Peer, "s3cret") || !strings.Contains(st.Peer, "home@") {
		t.Errorf("status shows the peer as %q", st.Peer)
	}
	proxy.Close()
	err = a.svc.Sync(ctx)
	if err == nil || strings.Contains(err.Error(), "s3cret") {
		t.Errorf("error with the peer gone = %v (must fail, and not repeat the password)", err)
	}
	if st := a.status(t); strings.Contains(st.LastError, "s3cret") {
		t.Errorf("status repeats the password: %q", st.LastError)
	}
}

func TestRunCallsOnItsIntervalAndWhenKicked(t *testing.T) {
	a, b := newNode(t, "a"), newNode(t, "b")
	a.put(t, "k", "v")
	if err := a.svc.Pair(ctx, b.ts.URL); err != nil {
		t.Fatal(err)
	}
	var logged atomic.Int32
	a.svc.Logf = func(format string, args ...any) {
		if strings.Contains(fmt.Sprintf(format, args...), "could not reach") {
			logged.Add(1)
		}
	}
	a.svc.Interval = 20 * time.Millisecond

	runCtx, cancel := context.WithCancel(ctx)
	done := make(chan struct{})
	go func() { defer close(done); a.svc.Run(runCtx) }()
	defer func() { cancel(); <-done }()

	eventually := func(what string, ok func() bool) {
		t.Helper()
		deadline := time.Now().Add(5 * time.Second)
		for !ok() {
			if time.Now().After(deadline) {
				t.Fatalf("never happened: %s", what)
			}
			time.Sleep(5 * time.Millisecond)
		}
	}

	b.put(t, "from-b", "1")
	eventually("a change on the called side reaches the caller", func() bool { return a.get(t, "from-b") == "1" })

	// Down for a while: said once, not at every tick.
	b.down.Store(true)
	a.put(t, "k", "while down")
	eventually("the outage is noticed", func() bool { return a.status(t).LastError != "" })
	time.Sleep(150 * time.Millisecond)
	// (Twice is let through: the same outage can read as two different
	// network errors. Seven ticks went by.)
	if n := logged.Load(); n < 1 || n > 2 {
		t.Errorf("logged %d times during one outage, want once", n)
	}
	b.down.Store(false)
	eventually("it catches up when the peer is back", func() bool { return b.get(t, "k") == "while down" })
	eventually("the error clears", func() bool { return a.status(t).LastError == "" })

	// A kick does not wait for the interval.
	cancel()
	<-done
	a.svc.Interval = time.Hour
	again, stop := context.WithCancel(ctx)
	stopped := make(chan struct{})
	go func() { defer close(stopped); a.svc.Run(again) }()
	defer func() { stop(); <-stopped }()
	eventually("the first call at start", func() bool { return a.status(t).LastSyncAt != nil })
	b.put(t, "kicked", "yes")
	time.Sleep(50 * time.Millisecond)
	a.svc.Kick()
	eventually("a kick calls now", func() bool { return a.get(t, "kicked") == "yes" })
}

func TestNormalizeURL(t *testing.T) {
	tests := []struct {
		in, want string
		ok       bool
	}{
		{"pi.local", "http://pi.local:9999", true},
		{"  192.168.1.5  ", "http://192.168.1.5:9999", true},
		{"192.168.1.5:8080", "http://192.168.1.5:8080", true},
		{"http://pi.local", "http://pi.local:9999", true},
		{"http://pi.local:9999/", "http://pi.local:9999", true},
		{"http://pi.local:9999/entries?x=1", "http://pi.local:9999", true},
		{"https://home.example.com", "https://home.example.com", true},
		{"https://home.example.com:8443", "https://home.example.com:8443", true},
		{"https://me:pw@home.example.com", "https://me:pw@home.example.com", true},
		{"[fe80::1]", "http://[fe80::1]:9999", true},
		{"[fe80::1]:7000", "http://[fe80::1]:7000", true},
		{"", "", false},
		{"   ", "", false},
		{"ftp://pi.local", "", false},
		{"http://", "", false},
		{"http://:9999", "", false},
	}
	for _, tt := range tests {
		t.Run(tt.in, func(t *testing.T) {
			got, err := NormalizeURL(tt.in)
			if (err == nil) != tt.ok || got != tt.want {
				t.Errorf("NormalizeURL(%q) = %q, %v; want %q, ok %v", tt.in, got, err, tt.want, tt.ok)
			}
		})
	}
}

func TestRedact(t *testing.T) {
	tests := []struct{ in, want string }{
		{"http://pi.local:9999", "http://pi.local:9999"},
		{"https://me:pw@home.example.com", "https://me@home.example.com"},
		{"https://me@home.example.com", "https://me@home.example.com"},
	}
	for _, tt := range tests {
		if got := Redact(tt.in); got != tt.want {
			t.Errorf("Redact(%q) = %q, want %q", tt.in, got, tt.want)
		}
	}
}
