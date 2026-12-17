/**
 * The Android app, when this page is running inside it.
 *
 * The app's page bridge (apps/android/app/src/main/assets/homeapi-bridge.js)
 * defines `window.homeapiApp` before any of the page's own scripts run, on the
 * server's origin only. In a browser there is no such object and this returns
 * null, so everything that depends on it is simply not shown.
 *
 * @returns {{platform: string, mode: string, openSettings: () => Promise<unknown>, settingsShown?: () => Promise<unknown>} | null}
 */
export function nativeApp() {
  const app = typeof window === 'undefined' ? undefined : window.homeapiApp;
  return app && typeof app.openSettings === 'function' ? app : null;
}

/**
 * Tells the app that this page carries its own way into the app's settings
 * (the *App settings* card on the Settings page, a tab away from every page),
 * so the app draws no settings button of its own over the page. A page from
 * an older server never says so and gets the app's button instead.
 *
 * Called once per page load, by the shell. Does nothing in a browser, or in
 * an older app whose bridge has no `settingsShown`.
 */
export function announceAppSettings() {
  const app = nativeApp();
  if (!app || typeof app.settingsShown !== 'function') return;
  try {
    Promise.resolve(app.settingsShown()).catch(() => {});
  } catch (e) {
    // The app could not take it; its own button stays, which is harmless.
  }
}
