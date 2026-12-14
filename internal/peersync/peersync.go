// Package peersync keeps two HomeAPI instances holding the same entries.
//
// Each instance is whole by itself: it has its own database and goes on
// working when the other is switched off. One of the two is given the other's
// address (Pair); from then on it calls every Interval and the pair exchange
// what they hold. What to do with what arrives — which copy is newer, what was
// deleted, what both sides changed and so has to be asked about — is package
// db's (see db/sync.go and db/syncdecide.go); this package is the carrying.
//
// An exchange is one request. The caller sends its state; the other side folds
// it in and answers with its own, which by then includes what it just took;
// the caller folds that in. Either may be repeated or lost without harm, so
// an instance that was down simply catches up at the next exchange that
// succeeds.
//
// Only the calling side has anything set. The called side needs to be
// reachable and nothing else, which is why a phone running HomeAPI for itself
// alone (bound to 127.0.0.1) can still be one of a pair: it does the calling.
package peersync

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"github.com/chinmay28/homeapi/internal/db"
)

// Format is the version of what an exchange carries. Two instances that
// disagree about it do not sync until they run the same HomeAPI.
const Format = 1

// ExchangePath is where an instance takes another's state and answers with
// its own.
const ExchangePath = "/api/sync/exchange"

// DefaultInterval is how often a paired instance calls the other.
const DefaultInterval = 30 * time.Second

// DefaultPort is assumed for a peer address that names none.
const DefaultPort = "9999"

// MaxEnvelope bounds what one side of an exchange may send.
const MaxEnvelope = 64 << 20

// settingPeer holds the paired instance's address, in the sync settings.
const settingPeer = "peer"

const exchangeTimeout = 30 * time.Second

// Envelope is what crosses in each direction of an exchange.
type Envelope struct {
	Format int `json:"format"`
	// Name is what the sender calls itself, for the other's Settings to show.
	Name  string        `json:"name"`
	State *db.SyncState `json:"state"`
}

// Peer is the instance this one calls.
type Peer struct {
	// URL is the base URL to call. It may carry a user and password
	// (https://user:secret@host), for a HomeAPI kept behind a proxy that asks
	// for one; HomeAPI itself has no sign-in to pass.
	URL string `json:"url"`
}

// Status is what Settings shows about syncing.
type Status struct {
	// Peer is the address this instance calls (any password in it left out),
	// or empty where it calls nobody — which is also how the called side of a
	// pair looks.
	Peer string `json:"peer"`
	// PeerName is what the instance last exchanged with calls itself.
	PeerName string `json:"peer_name"`
	// LastSyncAt is the last exchange that worked, in either direction, since
	// this instance started.
	LastSyncAt *time.Time `json:"last_sync_at"`
	// LastError is why the last call this instance made failed; empty once
	// one has worked.
	LastError string `json:"last_error"`
	// Conflicts are entries both sides changed, waiting to be settled.
	Conflicts []db.SyncConflict `json:"conflicts"`
}

// ErrNoPeer is returned by Sync where no instance has been paired.
var ErrNoPeer = errors.New("this HomeAPI is not set to sync with another")

// ErrFormat means the two instances run versions that cannot sync.
var ErrFormat = errors.New("the two HomeAPIs are different versions and cannot sync; update both")

// ErrSelf means an instance was pointed at itself.
var ErrSelf = errors.New("that address is this HomeAPI itself, or a copy of its database")

// Store is what syncing needs of the database. *db.Store is one.
type Store interface {
	SyncInstance() (string, error)
	ExportSync() (*db.SyncState, error)
	ApplySync(*db.SyncState) (*db.SyncResult, error)
	ListSyncConflicts() ([]db.SyncConflict, error)
	ResolveSyncConflict(category, key string, keepTheirs bool) (*db.SyncResult, error)
	SyncSetting(key string) (string, error)
	SetSyncSetting(key, value string) error
}

// Service syncs this instance with one other. Fill in the exported fields
// before the first call; none may change afterwards.
type Service struct {
	Store Store
	// Name is what this instance calls itself to the other.
	Name string
	// Client makes the calls; nil is a plain one.
	Client *http.Client
	// Interval is how often Run calls the peer; zero is DefaultInterval.
	Interval time.Duration
	// Logf is where the loop says what it is doing; nil for nowhere.
	Logf func(format string, args ...any)

	mu         sync.Mutex
	peerName   string
	lastSyncAt *time.Time
	lastError  string
	kick       chan struct{}
	kickOnce   sync.Once
}

// Receive is the called side of an exchange: it folds in what the caller
// sent and returns this instance's state for the caller to fold in.
func (s *Service) Receive(in *Envelope) (*Envelope, error) {
	if in == nil || in.State == nil || in.Format != Format {
		return nil, ErrFormat
	}
	if err := s.apply(in); err != nil {
		return nil, err
	}
	return s.envelope()
}

// Sync calls the paired instance once. ErrNoPeer where there is none.
func (s *Service) Sync(ctx context.Context) error {
	peer, err := s.peer()
	if err != nil {
		return err
	}
	if peer == nil {
		return ErrNoPeer
	}
	err = s.exchange(ctx, *peer)
	s.mu.Lock()
	if err != nil {
		s.lastError = err.Error()
	} else {
		s.lastError = ""
	}
	s.mu.Unlock()
	return err
}

// Pair sets the instance to sync with, by address ("pi.local",
// "192.168.1.5:9999", a full URL). The pairing is kept only if a first
// exchange works, so a wrong address is heard about now rather than found in
// a log.
func (s *Service) Pair(ctx context.Context, address string) error {
	u, err := NormalizeURL(address)
	if err != nil {
		return err
	}
	peer := Peer{URL: u}
	if err := s.exchange(ctx, peer); err != nil {
		return err
	}
	encoded, err := json.Marshal(peer)
	if err != nil {
		return err
	}
	if err := s.Store.SetSyncSetting(settingPeer, string(encoded)); err != nil {
		return err
	}
	s.mu.Lock()
	s.lastError = ""
	s.mu.Unlock()
	return nil
}

// Unpair stops this instance calling the other. Nothing either holds is
// removed, and the other may still call this one.
func (s *Service) Unpair() error {
	// What is known of the other is forgotten with it; if it goes on calling
	// this one, the next call says so again.
	s.mu.Lock()
	s.lastError, s.peerName, s.lastSyncAt = "", "", nil
	s.mu.Unlock()
	return s.Store.SetSyncSetting(settingPeer, "")
}

// Resolve settles a conflict by keeping this instance's copy or the other's,
// and calls the peer soon after so that it hears.
func (s *Service) Resolve(category, key string, keepTheirs bool) error {
	if _, err := s.Store.ResolveSyncConflict(category, key, keepTheirs); err != nil {
		return err
	}
	s.Kick()
	return nil
}

// Status reports where syncing stands.
func (s *Service) Status() (*Status, error) {
	peer, err := s.peer()
	if err != nil {
		return nil, err
	}
	conflicts, err := s.Store.ListSyncConflicts()
	if err != nil {
		return nil, err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	st := &Status{PeerName: s.peerName, LastSyncAt: s.lastSyncAt, LastError: s.lastError, Conflicts: conflicts}
	if peer != nil {
		st.Peer = Redact(peer.URL)
	}
	return st, nil
}

// Kick asks Run to call the peer now rather than at the next interval.
func (s *Service) Kick() {
	select {
	case s.kicks() <- struct{}{}:
	default:
	}
}

// Run calls the paired instance every Interval until ctx ends. An instance
// with no peer costs a settings read each time and nothing else.
func (s *Service) Run(ctx context.Context) {
	interval := s.Interval
	if interval <= 0 {
		interval = DefaultInterval
	}
	ticker := time.NewTicker(interval)
	defer ticker.Stop()
	var said string
	for {
		err := s.Sync(ctx)
		// The other instance being off is the ordinary case this exists for:
		// say so once, not every half minute.
		switch {
		case ctx.Err() != nil:
			return
		case err == nil || errors.Is(err, ErrNoPeer):
			if said != "" {
				s.logf("sync: back in touch with the other HomeAPI")
			}
			said = ""
		case err.Error() != said:
			said = err.Error()
			s.logf("sync: %v", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		case <-s.kicks():
		}
	}
}

// --- the insides ---

func (s *Service) kicks() chan struct{} {
	s.kickOnce.Do(func() { s.kick = make(chan struct{}, 1) })
	return s.kick
}

func (s *Service) logf(format string, args ...any) {
	if s.Logf != nil {
		s.Logf(format, args...)
	}
}

func (s *Service) peer() (*Peer, error) {
	raw, err := s.Store.SyncSetting(settingPeer)
	if err != nil || raw == "" {
		return nil, err
	}
	var p Peer
	if err := json.Unmarshal([]byte(raw), &p); err != nil || p.URL == "" {
		return nil, nil
	}
	return &p, nil
}

func (s *Service) envelope() (*Envelope, error) {
	state, err := s.Store.ExportSync()
	if err != nil {
		return nil, err
	}
	return &Envelope{Format: Format, Name: s.Name, State: state}, nil
}

// apply folds the other side's envelope in and notes that it was heard from.
func (s *Service) apply(in *Envelope) error {
	res, err := s.Store.ApplySync(in.State)
	if errors.Is(err, db.ErrSameInstance) {
		return ErrSelf
	}
	if err != nil {
		return err
	}
	now := time.Now().UTC()
	s.mu.Lock()
	s.peerName, s.lastSyncAt = in.Name, &now
	s.mu.Unlock()
	if res.Changed() {
		s.logf("sync: took changes from %s: %d added, %d updated, %d removed, %d to be settled",
			label(in.Name), res.Added, res.Updated, res.Removed, res.Conflicts)
	}
	return nil
}

// exchange is the calling side: send, then fold in the answer.
func (s *Service) exchange(ctx context.Context, peer Peer) error {
	ctx, cancel := context.WithTimeout(ctx, exchangeTimeout)
	defer cancel()

	out, err := s.envelope()
	if err != nil {
		return err
	}
	body, err := json.Marshal(out)
	if err != nil {
		return err
	}
	in, err := s.post(ctx, peer, body)
	if err != nil {
		return err
	}
	if in.State == nil || in.Format != Format {
		return ErrFormat
	}
	return s.apply(in)
}

func (s *Service) post(ctx context.Context, peer Peer, body []byte) (*Envelope, error) {
	shown := Redact(peer.URL)
	// A user and password in the address go as a header, not in the URL
	// line: net/http would do the same, but only this way is it certain they
	// never appear in an error.
	target, err := url.Parse(peer.URL)
	if err != nil {
		return nil, fmt.Errorf("could not reach the HomeAPI at %s: the address cannot be read", shown)
	}
	user := target.User
	target.User = nil
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, target.String()+ExchangePath, bytes.NewReader(body))
	if err != nil {
		return nil, fmt.Errorf("could not reach the HomeAPI at %s: the address cannot be read", shown)
	}
	req.Header.Set("Content-Type", "application/json")
	if user != nil {
		password, _ := user.Password()
		req.SetBasicAuth(user.Username(), password)
	}

	client := s.Client
	if client == nil {
		client = http.DefaultClient
	}
	resp, err := client.Do(req)
	if err != nil {
		return nil, unreachable(shown, err)
	}
	data, err := io.ReadAll(io.LimitReader(resp.Body, MaxEnvelope))
	resp.Body.Close()
	if err != nil {
		return nil, unreachable(shown, err)
	}
	switch {
	case resp.StatusCode == http.StatusUnauthorized, resp.StatusCode == http.StatusForbidden:
		return nil, fmt.Errorf("%s asked for a sign-in; if it is behind a proxy with a password, give the address as https://user:password@host", shown)
	case resp.StatusCode == http.StatusNotFound, resp.StatusCode == http.StatusMethodNotAllowed:
		return nil, fmt.Errorf("the HomeAPI at %s is too old to sync with; update it", shown)
	case resp.StatusCode != http.StatusOK:
		var apiErr struct {
			Error string `json:"error"`
		}
		if json.Unmarshal(data, &apiErr) == nil && apiErr.Error != "" {
			switch apiErr.Error {
			case ErrSelf.Error():
				return nil, ErrSelf
			case ErrFormat.Error():
				return nil, ErrFormat
			}
			return nil, fmt.Errorf("the other HomeAPI said: %s", apiErr.Error)
		}
		return nil, fmt.Errorf("the other HomeAPI answered %s", resp.Status)
	}
	var in Envelope
	if err := json.Unmarshal(data, &in); err != nil {
		return nil, fmt.Errorf("%s did not answer like a HomeAPI", shown)
	}
	return &in, nil
}

func unreachable(shown string, err error) error {
	var urlErr *url.Error
	if errors.As(err, &urlErr) {
		err = urlErr.Err
	}
	return fmt.Errorf("could not reach the HomeAPI at %s: %v", shown, err)
}

func label(name string) string {
	if strings.TrimSpace(name) == "" {
		return "the other HomeAPI"
	}
	return name
}

// NormalizeURL turns what a person types for another HomeAPI — a name, an
// address, with or without a port or a scheme — into the base URL to call.
func NormalizeURL(address string) (string, error) {
	address = strings.TrimSpace(address)
	if address == "" {
		return "", errors.New("the other HomeAPI's address is needed")
	}
	if !strings.Contains(address, "://") {
		address = "http://" + address
	}
	u, err := url.Parse(address)
	if err != nil || u.Hostname() == "" || (u.Scheme != "http" && u.Scheme != "https") {
		return "", errors.New("that is not an address HomeAPI can call: try pi.local or 192.168.1.5:9999")
	}
	host := u.Host
	if u.Port() == "" && u.Scheme == "http" {
		host = net.JoinHostPort(u.Hostname(), DefaultPort)
	}
	out := url.URL{Scheme: u.Scheme, Host: host, User: u.User}
	return out.String(), nil
}

// Redact is a peer URL as it may be shown: without the password, if it has
// one.
func Redact(raw string) string {
	u, err := url.Parse(raw)
	if err != nil {
		return ""
	}
	if _, has := u.User.Password(); has {
		u.User = url.User(u.User.Username())
	}
	return u.String()
}
