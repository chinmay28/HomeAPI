import React from 'react';
import { render } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import App from './App';

// The shell is what is under test; the pages and the sync prompt each have
// their own tests and would only reach for the network here.
jest.mock('./pages/Dashboard', () => () => null);
jest.mock('./pages/Entries', () => () => null);
jest.mock('./pages/EntryDetail', () => () => null);
jest.mock('./pages/Settings', () => () => null);
jest.mock('./components/SyncCard', () => ({ SyncPrompt: () => null }));

afterEach(() => {
  delete window.homeapiApp;
});

function renderApp() {
  return render(
    <MemoryRouter initialEntries={['/']}>
      <App />
    </MemoryRouter>
  );
}

test('in a browser the shell renders as ever', () => {
  const { getAllByText } = renderApp();

  expect(getAllByText('Settings').length).toBeGreaterThan(0);
});

test('inside the app the shell announces its settings button once, as it mounts', () => {
  const settingsShown = jest.fn().mockResolvedValue({});
  window.homeapiApp = { platform: 'android', mode: 'remote', openSettings: jest.fn(), settingsShown };

  renderApp();

  expect(settingsShown).toHaveBeenCalledTimes(1);
});
