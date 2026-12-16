import React from 'react';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import SyncCard, { SyncPrompt } from './SyncCard';
import * as api from '../api';

jest.mock('../api', () => ({
  ...jest.requireActual('../api'),
  getSyncStatus: jest.fn(),
  pairSync: jest.fn(),
  unpairSync: jest.fn(),
  syncNow: jest.fn(),
  resolveSyncConflict: jest.fn(),
}));

const unpaired = { peer: '', peer_name: '', last_sync_at: null, last_error: '', conflicts: [] };
const paired = {
  peer: 'http://pi.local:9999',
  peer_name: 'pi',
  last_sync_at: new Date().toISOString(),
  last_error: '',
  conflicts: [],
};
const conflict = {
  category: 'config',
  key: 'thermostat',
  mine: { value: '72', updated_at: new Date().toISOString() },
  theirs: { value: '68', updated_at: new Date().toISOString() },
};

afterEach(() => {
  jest.clearAllMocks();
  delete window.homeapiApp;
});

/** Render the card the way Settings does: what an action returns is shown. */
function renderCard(initial) {
  const seen = [];
  function Host() {
    const [status, setStatus] = React.useState(initial);
    return <SyncCard status={status} onChange={(s) => { seen.push(s); setStatus(s); }} />;
  }
  render(<Host />);
  return seen;
}

test('unpaired: offers to pair, and pairs with the address typed', async () => {
  api.pairSync.mockResolvedValue(paired);
  renderCard(unpaired);

  const button = screen.getByRole('button', { name: 'Sync with it' });
  expect(button).toBeDisabled();
  await userEvent.type(screen.getByLabelText(/address/), '  pi.local ');
  await userEvent.click(button);

  expect(api.pairSync).toHaveBeenCalledWith('pi.local');
  expect(await screen.findByText(/Last synced with pi just now/)).toBeInTheDocument();
  expect(screen.getByText('http://pi.local:9999')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Sync now' })).toBeInTheDocument();
});

test('a pairing that fails says why and stays on the form', async () => {
  api.pairSync.mockRejectedValue(new Error('could not reach the HomeAPI at http://nope:9999'));
  renderCard(unpaired);

  await userEvent.type(screen.getByLabelText(/address/), 'nope');
  await userEvent.click(screen.getByRole('button', { name: 'Sync with it' }));

  expect(await screen.findByRole('alert')).toHaveTextContent('could not reach the HomeAPI at http://nope:9999');
  expect(screen.getByLabelText(/address/)).toHaveValue('nope');
});

test('the called side has nothing to set and says who calls it', () => {
  renderCard({ ...unpaired, peer_name: 'phone', last_sync_at: new Date().toISOString() });

  expect(screen.getByText(/Last synced with phone just now\. It calls this one/)).toBeInTheDocument();
  expect(screen.queryByLabelText(/address/)).not.toBeInTheDocument();
});

test('once the calls have stopped, the called side may do the calling', () => {
  const longAgo = new Date(Date.now() - 3 * 3600 * 1000).toISOString();
  renderCard({ ...unpaired, peer_name: 'phone', last_sync_at: longAgo });

  expect(screen.getByText(/Last synced with phone 3 hours ago/)).toBeInTheDocument();
  expect(screen.getByLabelText(/address/)).toBeInTheDocument();
});

test('paired: sync now, and the last error is shown while there is one', async () => {
  api.syncNow.mockResolvedValue(paired);
  renderCard({ ...paired, last_error: 'could not reach the HomeAPI at http://pi.local:9999: connection refused' });

  expect(screen.getByText(/connection refused/)).toBeInTheDocument();
  await userEvent.click(screen.getByRole('button', { name: 'Sync now' }));

  expect(api.syncNow).toHaveBeenCalledTimes(1);
  await waitFor(() => expect(screen.queryByText(/connection refused/)).not.toBeInTheDocument());
});

test('stopping asks first', async () => {
  api.unpairSync.mockResolvedValue(unpaired);
  renderCard(paired);

  await userEvent.click(screen.getByRole('button', { name: 'Stop syncing…' }));
  expect(api.unpairSync).not.toHaveBeenCalled();
  expect(screen.getByText(/Both keep everything they hold now/)).toBeInTheDocument();

  await userEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  expect(screen.getByRole('button', { name: 'Sync now' })).toBeInTheDocument();

  await userEvent.click(screen.getByRole('button', { name: 'Stop syncing…' }));
  await userEvent.click(screen.getByRole('button', { name: 'Stop syncing' }));
  expect(api.unpairSync).toHaveBeenCalledTimes(1);
  expect(await screen.findByLabelText(/address/)).toBeInTheDocument();
});

test('a conflict shows both copies side by side and keeps the one picked', async () => {
  api.resolveSyncConflict.mockResolvedValue(paired);
  renderCard({ ...paired, conflicts: [conflict] });

  const card = screen.getByRole('group', { name: 'Conflict over thermostat' });
  expect(within(card).getByText('Which one is right?')).toBeInTheDocument();
  expect(within(card).getByText(/Changed here and on pi/)).toBeInTheDocument();
  expect(within(card).getByText('72')).toBeInTheDocument();
  expect(within(card).getByText('68')).toBeInTheDocument();
  expect(within(card).getByText('config')).toBeInTheDocument();

  await userEvent.click(within(card).getByRole('button', { name: 'Keep pi’s' }));

  expect(api.resolveSyncConflict).toHaveBeenCalledWith(conflict, 'theirs');
  await waitFor(() => expect(screen.queryByRole('group', { name: /Conflict over/ })).not.toBeInTheDocument());
});

test('keeping this one’s copy sends "mine"', async () => {
  api.resolveSyncConflict.mockResolvedValue(paired);
  renderCard({ ...paired, conflicts: [conflict] });

  await userEvent.click(screen.getByRole('button', { name: 'Keep this one’s' }));
  expect(api.resolveSyncConflict).toHaveBeenCalledWith(conflict, 'mine');
});

test.each([
  ['deleted there', { ...conflict, theirs: null }, 'Keep this one’s', 'Delete it', /deleted on pi/],
  ['deleted here', { ...conflict, mine: null }, 'Keep it deleted', 'Keep pi’s', /Deleted here/],
])('a conflict with a deletion (%s) names the choices for what they do', (_, c, mineLabel, theirsLabel, story) => {
  renderCard({ ...paired, conflicts: [c] });

  expect(screen.getByRole('button', { name: mineLabel })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: theirsLabel })).toBeInTheDocument();
  expect(screen.getByText(story)).toBeInTheDocument();
  expect(screen.getByText('Deleted')).toBeInTheDocument();
});

test('an empty value is shown as such, not as nothing', () => {
  renderCard({ ...paired, conflicts: [{ ...conflict, mine: { value: '', updated_at: conflict.mine.updated_at } }] });
  expect(screen.getByText('(empty)')).toBeInTheDocument();
});

test('a conflict is listed on the called side too, which has no peer set', () => {
  renderCard({ ...unpaired, peer_name: 'phone', last_sync_at: new Date().toISOString(), conflicts: [conflict] });
  expect(screen.getByRole('button', { name: 'Keep phone’s' })).toBeInTheDocument();
});

test('the phone hint appears only in the Android app running its own server', () => {
  const { unmount } = render(<SyncCard status={unpaired} onChange={() => {}} />);
  expect(screen.queryByText(/Serve other devices/)).not.toBeInTheDocument();
  unmount();

  window.homeapiApp = { platform: 'android', mode: 'on_phone', openSettings: () => Promise.resolve() };
  render(<SyncCard status={unpaired} onChange={() => {}} />);
  expect(screen.getByText(/Serve other devices/)).toBeInTheDocument();
});

describe('SyncPrompt', () => {
  const renderPrompt = () => render(<MemoryRouter><SyncPrompt /></MemoryRouter>);

  test('shows nothing while nothing is waiting', async () => {
    api.getSyncStatus.mockResolvedValue(paired);
    const { container } = renderPrompt();
    await waitFor(() => expect(api.getSyncStatus).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
  });

  test('shows nothing where the status cannot be read', async () => {
    api.getSyncStatus.mockRejectedValue(new Error('API endpoint not found'));
    const { container } = renderPrompt();
    await waitFor(() => expect(api.getSyncStatus).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
  });

  test('links to Settings while a conflict waits', async () => {
    api.getSyncStatus.mockResolvedValue({ ...paired, conflicts: [conflict, { ...conflict, key: 'other' }] });
    renderPrompt();
    const link = await screen.findByRole('link', { name: /2 entries were changed here and on pi/ });
    expect(link).toHaveAttribute('href', '/settings');
  });
});
