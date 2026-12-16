package api

import (
	"context"
	"encoding/json"
	"errors"
	"log"
	"net/http"
	"time"

	"github.com/chinmay28/homeapi/internal/db"
	"github.com/chinmay28/homeapi/internal/peersync"
)

// Syncing with another HomeAPI. Pairing, the state of it and settling
// conflicts are for the Settings page; the exchange is what the other instance
// calls. They are served exactly as the rest of the API is — HomeAPI has no
// sign-in, so whoever can reach the entries can reach these, and nobody else.

// pairTimeout bounds the first exchange a pairing waits for.
const pairTimeout = 40 * time.Second

// syncService answers 503 where this server was built without syncing.
func (h *Handler) syncService(w http.ResponseWriter) *peersync.Service {
	if h.Sync == nil {
		writeError(w, http.StatusServiceUnavailable, "Syncing is not available on this HomeAPI", "SYNC_UNAVAILABLE")
	}
	return h.Sync
}

func (h *Handler) writeSyncStatus(w http.ResponseWriter) {
	status, err := h.Sync.Status()
	if err != nil {
		log.Printf("sync: status: %v", err)
		writeError(w, http.StatusInternalServerError, "Failed to read the sync status", "INTERNAL_ERROR")
		return
	}
	writeJSON(w, http.StatusOK, status)
}

// SyncStatus reports the peer, the last sync and the conflicts waiting.
func (h *Handler) SyncStatus(w http.ResponseWriter, r *http.Request) {
	if h.syncService(w) == nil {
		return
	}
	h.writeSyncStatus(w)
}

// SyncPeer is PUT (pair) and DELETE (unpair) on /api/sync/peer.
func (h *Handler) SyncPeer(w http.ResponseWriter, r *http.Request) {
	if h.syncService(w) == nil {
		return
	}
	if r.Method == http.MethodDelete {
		if err := h.Sync.Unpair(); err != nil {
			log.Printf("sync: stop syncing: %v", err)
			writeError(w, http.StatusInternalServerError, "Failed to stop syncing", "INTERNAL_ERROR")
			return
		}
		h.writeSyncStatus(w)
		return
	}

	// Pairing answers only once a first exchange has worked, and with why
	// not when it has not.
	var body struct {
		Address string `json:"address"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		writeError(w, http.StatusBadRequest, "Invalid JSON body", "VALIDATION_ERROR")
		return
	}
	if _, err := peersync.NormalizeURL(body.Address); err != nil {
		writeError(w, http.StatusBadRequest, err.Error(), "VALIDATION_ERROR")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), pairTimeout)
	defer cancel()
	if err := h.Sync.Pair(ctx, body.Address); err != nil {
		writeSyncError(w, err)
		return
	}
	h.writeSyncStatus(w)
}

// SyncRun syncs now instead of at the next interval.
func (h *Handler) SyncRun(w http.ResponseWriter, r *http.Request) {
	if h.syncService(w) == nil {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), pairTimeout)
	defer cancel()
	if err := h.Sync.Sync(ctx); err != nil {
		writeSyncError(w, err)
		return
	}
	h.writeSyncStatus(w)
}

// SyncResolve settles one conflict: keep "mine" or "theirs".
func (h *Handler) SyncResolve(w http.ResponseWriter, r *http.Request) {
	if h.syncService(w) == nil {
		return
	}
	var body struct {
		Category string `json:"category"`
		Key      string `json:"key"`
		Keep     string `json:"keep"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		writeError(w, http.StatusBadRequest, "Invalid JSON body", "VALIDATION_ERROR")
		return
	}
	if body.Keep != "mine" && body.Keep != "theirs" {
		writeError(w, http.StatusBadRequest, `keep must be "mine" or "theirs"`, "VALIDATION_ERROR")
		return
	}
	err := h.Sync.Resolve(body.Category, body.Key, body.Keep == "theirs")
	switch {
	case errors.Is(err, db.ErrNoConflict):
		writeError(w, http.StatusNotFound, "That conflict is already settled", "NOT_FOUND")
		return
	case err != nil:
		log.Printf("sync: settle conflict: %v", err)
		writeError(w, http.StatusInternalServerError, "Failed to settle the conflict", "INTERNAL_ERROR")
		return
	}
	h.writeSyncStatus(w)
}

// SyncExchange is the other HomeAPI calling: it takes that one's state and
// answers with this one's.
func (h *Handler) SyncExchange(w http.ResponseWriter, r *http.Request) {
	if h.syncService(w) == nil {
		return
	}
	// Unknown fields are let through: a newer HomeAPI may send some, and the
	// format number is what says whether that matters.
	var in peersync.Envelope
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, peersync.MaxEnvelope)).Decode(&in); err != nil {
		writeError(w, http.StatusBadRequest, "Invalid JSON body", "VALIDATION_ERROR")
		return
	}
	out, err := h.Sync.Receive(&in)
	if err != nil {
		writeSyncError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, out)
}

// writeSyncError maps what went wrong between two instances onto a status:
// 409 where the two cannot sync as they are, 502 where the other one could
// not be reached or would not answer.
func writeSyncError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, peersync.ErrNoPeer):
		writeError(w, http.StatusConflict, err.Error(), "SYNC_NO_PEER")
	case errors.Is(err, peersync.ErrSelf):
		writeError(w, http.StatusConflict, err.Error(), "SYNC_SELF")
	case errors.Is(err, peersync.ErrFormat):
		writeError(w, http.StatusConflict, err.Error(), "SYNC_FORMAT")
	default:
		writeError(w, http.StatusBadGateway, err.Error(), "SYNC_FAILED")
	}
}
