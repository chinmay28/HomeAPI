import { ago, conflictId, conflictStory, isBeingCalled, peerLabel, promptText } from './sync';

test('peerLabel falls back when the other side has not said its name', () => {
  expect(peerLabel('pi')).toBe('pi');
  expect(peerLabel('  ')).toBe('the other HomeAPI');
  expect(peerLabel(undefined)).toBe('the other HomeAPI');
});

test.each([
  [{ mine: { value: 'a' }, theirs: { value: 'b' } }, 'Changed here and on pi before the two were next in touch.'],
  [{ mine: null, theirs: { value: 'b' } }, 'Deleted here, and changed on pi before the two were next in touch.'],
  [{ mine: { value: 'a' }, theirs: null }, 'Changed here, and deleted on pi before the two were next in touch.'],
])('conflictStory says which side did what', (conflict, want) => {
  expect(conflictStory(conflict, 'pi')).toBe(want);
});

test('promptText counts', () => {
  expect(promptText(1, 'pi')).toMatch(/^An entry was changed here and on pi/);
  expect(promptText(3, 'pi')).toMatch(/^3 entries were changed here and on pi/);
});

test.each([
  [5, 'just now'],
  [60, '1 minute ago'],
  [59 * 60, '59 minutes ago'],
  [3600, '1 hour ago'],
  [5 * 3600, '5 hours ago'],
  [86400, '1 day ago'],
  [3 * 86400, '3 days ago'],
  [-30, 'just now'], // the two clocks need not agree
])('ago(%i seconds)', (seconds, want) => {
  const now = Date.parse('2026-12-14T12:00:00Z');
  expect(ago(new Date(now - seconds * 1000).toISOString(), now)).toBe(want);
});

test('ago of nonsense is empty', () => {
  expect(ago('not a date')).toBe('');
});

test('conflictId tells category and key apart', () => {
  expect(conflictId({ category: 'a', key: 'b c' })).not.toBe(conflictId({ category: 'a b', key: 'c' }));
});

test.each([
  ['calls the other itself', { peer: 'http://pi:9999', last_sync_at: '2026-12-14T11:59:50Z' }, false],
  ['never synced', { peer: '', last_sync_at: null }, false],
  ['called a moment ago', { peer: '', last_sync_at: '2026-12-14T11:59:50Z' }, true],
  ['called a while ago, and not since', { peer: '', last_sync_at: '2026-12-14T11:50:00Z' }, false],
  ['a date that is not one', { peer: '', last_sync_at: 'soon' }, false],
])('isBeingCalled: %s', (_, status, want) => {
  expect(isBeingCalled(status, Date.parse('2026-12-14T12:00:00Z'))).toBe(want);
});
