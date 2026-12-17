import { announceAppSettings, nativeApp } from './nativeApp';

afterEach(() => {
  delete window.homeapiApp;
});

test('a browser is not the app, and announcing does nothing', () => {
  expect(nativeApp()).toBeNull();
  expect(() => announceAppSettings()).not.toThrow();
});

test('inside the app the page says it has its own settings button', () => {
  const settingsShown = jest.fn().mockResolvedValue({});
  window.homeapiApp = { platform: 'android', mode: 'remote', openSettings: jest.fn(), settingsShown };

  announceAppSettings();

  expect(settingsShown).toHaveBeenCalledTimes(1);
});

test('an older app without settingsShown is left alone', () => {
  window.homeapiApp = { platform: 'android', mode: 'remote', openSettings: jest.fn() };

  expect(() => announceAppSettings()).not.toThrow();
});

test('an app that refuses the announcement is not an error on the page', async () => {
  const settingsShown = jest.fn().mockRejectedValue(new Error('no'));
  window.homeapiApp = { platform: 'android', mode: 'remote', openSettings: jest.fn(), settingsShown };

  expect(() => announceAppSettings()).not.toThrow();
  await Promise.resolve();
  expect(settingsShown).toHaveBeenCalledTimes(1);
});
