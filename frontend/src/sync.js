// Words for the sync card: what the other HomeAPI is called, what a conflict
// is about, how long ago the two last spoke. Pure functions of the status the
// server sends (GET /api/sync), kept apart from the components so each can be
// tested by itself.

/** What the other HomeAPI is called on screen. */
export function peerLabel(peerName) {
  return (peerName || '').trim() || 'the other HomeAPI';
}

/** What happened to a conflicted entry, in a sentence. A null side means that
 *  side deleted the entry. */
export function conflictStory(conflict, other) {
  if (!conflict.mine) {
    return `Deleted here, and changed on ${other} before the two were next in touch.`;
  }
  if (!conflict.theirs) {
    return `Changed here, and deleted on ${other} before the two were next in touch.`;
  }
  return `Changed here and on ${other} before the two were next in touch.`;
}

/** The notice shown on the other tabs while conflicts wait. */
export function promptText(count, other) {
  const what = count === 1 ? 'An entry was' : `${count} entries were`;
  return `${what} changed here and on ${other} while they were apart. Choose which to keep`;
}

/** "just now", "5 minutes ago", "3 hours ago", "2 days ago". */
export function ago(iso, now = Date.now()) {
  const then = new Date(iso).getTime();
  if (Number.isNaN(then)) return '';
  const seconds = Math.max(0, Math.round((now - then) / 1000));
  if (seconds < 60) return 'just now';
  const plural = (n, unit) => `${n} ${unit}${n === 1 ? '' : 's'} ago`;
  if (seconds < 3600) return plural(Math.floor(seconds / 60), 'minute');
  if (seconds < 86400) return plural(Math.floor(seconds / 3600), 'hour');
  return plural(Math.floor(seconds / 86400), 'day');
}

/** A stable identity for a conflict, for React keys. */
export function conflictId(conflict) {
  return `${conflict.category}\u0000${conflict.key}`;
}

/** How recent a call from the other HomeAPI has to be for this one to count as
 *  "being called" — a few of the caller's half-minute intervals. */
export const CALLED_WITHIN_MS = 2 * 60 * 1000;

/**
 * True where this HomeAPI calls nobody but another has called it lately: the
 * called side of a working pair, which has nothing to set. Once the calls
 * stop — the other one was unpaired, or is off — it is offered the choice of
 * doing the calling again.
 */
export function isBeingCalled(status, now = Date.now()) {
  if (status.peer || !status.last_sync_at) return false;
  const then = new Date(status.last_sync_at).getTime();
  return !Number.isNaN(then) && now - then < CALLED_WITHIN_MS;
}
