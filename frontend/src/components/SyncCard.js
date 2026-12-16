import React, { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { getSyncStatus, pairSync, resolveSyncConflict, syncNow, unpairSync } from '../api';
import { nativeApp } from '../nativeApp';
import { ago, conflictId, conflictStory, isBeingCalled, peerLabel, promptText } from '../sync';

/**
 * Poll the sync status. Resolves to null until the first answer, and stays
 * null where the status cannot be read at all (a server from before syncing,
 * or one that is unreachable) — everything built on it then shows nothing.
 */
export function useSyncStatus(everyMs) {
  const [status, setStatus] = useState(null);
  useEffect(() => {
    let live = true;
    const load = () => {
      getSyncStatus()
        .then(s => { if (live) setStatus(s); })
        .catch(() => {});
    };
    load();
    const timer = setInterval(load, everyMs);
    return () => {
      live = false;
      clearInterval(timer);
    };
  }, [everyMs]);
  return [status, setStatus];
}

/**
 * SyncCard is where one HomeAPI is pointed at another, and where it says how
 * that is going. Either of the two is given the other's address; the one that
 * was not shows who has been calling it. Conflicts waiting to be settled are
 * listed above it.
 */
function SyncCard({ status, onChange }) {
  const [address, setAddress] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const [confirmStop, setConfirmStop] = useState(false);

  const run = async (action) => {
    setBusy(true);
    setError(null);
    try {
      onChange(await action());
    } catch (err) {
      setError(err.message || String(err));
    } finally {
      setBusy(false);
    }
  };

  const other = peerLabel(status.peer_name);
  const conflicts = status.conflicts || [];
  const last = status.last_sync_at ? `Last synced with ${other} ${ago(status.last_sync_at)}.` : null;
  const app = nativeApp();

  return (
    <>
      {conflicts.map(conflict => (
        <ConflictCard
          key={conflictId(conflict)}
          conflict={conflict}
          other={other}
          busy={busy}
          onKeep={keep => run(() => resolveSyncConflict(conflict, keep))}
        />
      ))}

      <div className="card">
        <h2 className="card__title">Sync with another HomeAPI</h2>
        {error && <p className="banner banner--bad" role="alert">{error}</p>}

        {status.peer ? (
          <>
            <p className="card__hint">
              Syncing with <strong>{other}</strong> at <code>{status.peer}</code>.{' '}
              {last || 'Not synced yet.'} Entries are kept the same on both. Each carries on by
              itself while the other is off, and they catch up when it is back.
            </p>
            {status.last_error && <p className="banner banner--warn">{status.last_error}</p>}
            {confirmStop ? (
              <>
                <p className="card__hint">
                  Stop syncing? Both keep everything they hold now; changes made from here on stay
                  where they are made.
                </p>
                <div className="form-actions">
                  <button type="button" className="btn" onClick={() => setConfirmStop(false)}>Cancel</button>
                  <button
                    type="button"
                    className="btn btn--danger"
                    onClick={() => {
                      setConfirmStop(false);
                      run(unpairSync);
                    }}
                  >
                    Stop syncing
                  </button>
                </div>
              </>
            ) : (
              <div className="form-actions">
                <button type="button" className="btn btn--primary" onClick={() => run(syncNow)} disabled={busy}>
                  {busy ? 'Syncing…' : 'Sync now'}
                </button>
                <button type="button" className="btn" onClick={() => setConfirmStop(true)} disabled={busy}>
                  Stop syncing…
                </button>
              </div>
            )}
          </>
        ) : isBeingCalled(status) ? (
          <p className="card__hint">
            {last} It calls this one, so there is nothing to set here.
          </p>
        ) : (
          <form
            onSubmit={(e) => {
              e.preventDefault();
              run(() => pairSync(address.trim()));
            }}
          >
            <p className="card__hint">
              Keep this HomeAPI and another holding the same entries. Each works by itself while the
              other is off, and they catch up when it is back. If the same entry was changed on
              both in the meantime, you are asked which to keep. Set it on either one — the other
              needs nothing set.{last ? ` ${last}` : ''}
            </p>
            {/* Only inside the Android app, when the server is the phone's own. */}
            {app && app.mode === 'on_phone' && (
              <p className="card__hint">
                This phone can call another HomeAPI as it is: give its IP address, since names
                like pi.local are not looked up on the phone. For another HomeAPI to call this
                phone instead, turn on “Serve other devices on this network” in the app settings.
              </p>
            )}
            <div className="form-group">
              <label htmlFor="sync-address">The other HomeAPI’s address</label>
              <input
                id="sync-address"
                value={address}
                onChange={e => setAddress(e.target.value)}
                placeholder="pi.local or 192.168.1.5:9999"
                autoCapitalize="none"
                autoCorrect="off"
                spellCheck={false}
              />
            </div>
            <div className="form-actions">
              <button type="submit" className="btn btn--primary" disabled={busy || address.trim() === ''}>
                {busy ? 'Syncing…' : 'Sync with it'}
              </button>
            </div>
          </form>
        )}
      </div>
    </>
  );
}

/**
 * ConflictCard is the question a conflict asks: this entry was changed on both
 * HomeAPIs while they were apart — which one is right? The two copies are
 * shown side by side, and nothing is touched until one is picked.
 */
export function ConflictCard({ conflict, other, busy, onKeep }) {
  return (
    <div className="card sync-conflict" role="group" aria-label={`Conflict over ${conflict.key}`}>
      <p className="banner banner--warn">Which one is right?</p>
      <h2 className="card__title sync-conflict__title">
        <span className="badge">{conflict.category}</span> {conflict.key}
      </h2>
      <p className="card__hint">{conflictStory(conflict, other)} Nothing has been overwritten.</p>
      <div className="sync-conflict__sides">
        <ConflictSide label="Here" copy={conflict.mine} />
        <ConflictSide label={`On ${other}`} copy={conflict.theirs} />
      </div>
      <div className="form-actions">
        <button type="button" className="btn btn--primary" onClick={() => onKeep('mine')} disabled={busy}>
          {conflict.mine ? 'Keep this one’s' : 'Keep it deleted'}
        </button>
        <button type="button" className="btn" onClick={() => onKeep('theirs')} disabled={busy}>
          {conflict.theirs ? `Keep ${other}’s` : 'Delete it'}
        </button>
      </div>
    </div>
  );
}

function ConflictSide({ label, copy }) {
  return (
    <div className="sync-conflict__side">
      <div className="detail-field__label">
        {label}
        {copy && copy.updated_at ? ` · changed ${ago(copy.updated_at)}` : ''}
      </div>
      {copy
        ? <pre className="value-display sync-conflict__value">{copy.value === '' ? '(empty)' : copy.value}</pre>
        : <p className="muted">Deleted</p>}
    </div>
  );
}

/**
 * SyncPrompt sits at the top of the other pages while a conflict is waiting,
 * because the question is asked of whoever opens HomeAPI next, not of whoever
 * happens to look in Settings. It shows nothing otherwise — including where
 * the status cannot be read at all.
 */
export function SyncPrompt() {
  const [status] = useSyncStatus(15000);
  const count = status && status.conflicts ? status.conflicts.length : 0;
  if (count === 0) return null;
  return (
    <Link to="/settings" className="banner banner--warn banner--link">
      {promptText(count, peerLabel(status.peer_name))} ›
    </Link>
  );
}

export default SyncCard;
