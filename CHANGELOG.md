# Changelog

Releases are `vYEAR.MONTH.PATCH` — a calendar version, where YEAR.MONTH is the
month of the release's commit and the patch number is the repository's commit
count, so `v2026.11.42` is the 42nd commit, made in November 2026. See
[`internal/version/version.go`](./internal/version/version.go).

Each section below is the body of the corresponding GitHub release, and is what
publishes it: a push to `main` whose commit builds a version named by a
`## vX.Y.Z` heading here is released, any other push is not, and a tag (or a
manual run) whose version has no section fails. A heading must name the tag
exactly. Work not yet released goes under `## Unreleased`, which never matches a
version; rename it to the version when cutting the release.

## Unreleased

### Minion 3 display

- **One wake per slot.** The device's clock runs fast and woke a few minutes
  before each scheduled time; the server then scheduled that same time again,
  so the display woke twice, refreshed twice, and its wake counter went up by 2
  per slot. A wake up to 30 min early (less with closely spaced wake times) now
  counts as that slot, and the next sleep runs to the following one
  (docs/MINION3_DISPLAY.md §3.3).

## v2026.12.31

### Android app

- **No strip above the page.** HomeAPI's page now fills the screen in both
  modes. What the strip said and did moved to the top of *App settings*, under
  **Connection**: which HomeAPI is open (*On this phone*, or *Server:* and its
  name and address), the one-tap **Switch to this phone** / **Switch to
  pi.local** (Settings closes and the other one opens), and *Servers*. The
  launcher's switch shortcut stays, and switching still saves the mode and
  nothing else.
- **Settings is reachable against any server.** Besides the page's *App
  settings* button and the launcher's **Settings** shortcut, a page that has
  no button of its own — an older server's — gets a small, translucent gear
  of the app's at the top of the page. A page that has one says so through the
  app bridge (`settingsShown()`), and then the app draws nothing over it.

### Web GUI

- Inside the Android app, the page tells the app it has its own way into the
  app's settings. Nothing changes in a browser.

## v2026.12.30

### Android app

- **More than one server.** *App settings › Servers* holds a list instead of
  one address: add, name, edit, reorder and remove servers, and pick the one
  to use. An address saved by an earlier version becomes the list's only
  entry.
- **Automatic failover.** With two servers or more, the app checks the one in
  use every 15 seconds while it is open; after two failed checks in a row it
  opens the next server in the list that answers, and says so on screen and in
  a notification (*Server failover* channel). If none answers it says so once
  and keeps trying all of them. It never switches back by itself: pick the
  server in the list to go back. With a single server nothing is announced,
  but the app now reopens it by itself once it answers again after a failed
  load.
- **Failover history** keeps the last 20 automatic switches — when, from
  where, to where and why — with a Clear action.
- The home-screen widget reads from the server in use, so it follows a
  failover.

## v2026.12.29

### Sync

- **Two HomeAPIs can be kept the same.** Settings has a new *Sync with another
  HomeAPI*: give either one the other's address and both end up with the same
  entries, and stay that way. Each keeps working by itself while the other is
  off and catches up when it is back — edits, new entries and deletions, in
  both directions.
- **A change made on both is asked about.** If the same entry was changed on
  both before they next spoke — or changed on one and deleted on the other, or
  created on each with different values — nothing is overwritten: both show the
  two versions side by side, in Settings and as a notice on every other page,
  until you choose one, on either. Everything else syncs in the meantime.
- It works the same in the browser and in the Android app, with the server
  elsewhere or on the phone. A phone running HomeAPI for itself alone can be
  one of a pair (it does the calling; give it the other's IP address).
- From scripts: `GET /api/sync`, `PUT`/`DELETE /api/sync/peer`,
  `POST /api/sync/run`, `POST /api/sync/resolve`.
- Entries are matched by category and key; numeric IDs stay each server's own.
  The peer setting and the sync's own records are not entries and never appear
  in `/api/entries` or an export, and the Minion 3 display's
  `minion3-prev-quotes` / `minion3-last-seen` stay with the server the panel
  talks to. Existing databases are upgraded in place the first time they are
  opened; nothing about existing entries, the API or the export format
  changes. See *Syncing two HomeAPIs* in the README.

## v2026.12.28

- **Android: switch modes in one tap.** A slim strip above the page shows
  which HomeAPI is open (on this phone, or the server's name) with a
  **Switch** button, and a long press on the app's icon offers the same
  switch. Both modes keep their settings and data; with no server set yet,
  Switch asks for one first.

## v2026.11.25

**Downloads:** **`homeapi.apk`** (new: HomeAPI for Android — on the phone, open
`https://github.com/chinmay28/homeapi/releases/latest/download/homeapi.apk`
and install it; see [`docs/ANDROID.md`](./docs/ANDROID.md)),
`homeapi-linux-arm64` and `homeapi-linux-amd64` (the server: static, with the
web GUI built in). All are in `SHA256SUMS`.

### HomeAPI for Android

HomeAPI now has a phone app, which works one of two ways:

- **Connect to a server** — the app opens your HomeAPI, wherever it runs.
  **Find on this network** lists the servers on your Wi-Fi, so there is no
  address to type.
- **Run HomeAPI on this phone** — the whole server runs on the phone, with its
  database in the app's private storage. Turn on **Serve other devices on this
  network** and scripts, browsers and Minion displays on your Wi-Fi can use the
  phone's API at `http://<phone>:9999`.

It is HomeAPI's own web GUI, so everything works as in a browser. Export saves to
*Downloads/HomeAPI*, import opens Android's file picker, and links that leave
the server open in your browser. A **home-screen widget** shows one entry's value
by key — a watchlist, a note a script keeps current — and reads it again when you
tap it. The app follows the phone's light or dark theme, and its first screen
carries its version and the developer badge.

### The server

- **Find on this network.** A server answers the app's discovery broadcast (UDP
  port 9998) with its port, name and version — only on a private network, never
  when bound to loopback. Turn it off with `--discovery-port 0`.
- **`--host`** (or `HOMEAPI_HOST`) binds one address, e.g. `127.0.0.1`. The
  default is still every interface.
- **A clean stop.** On SIGTERM or Ctrl-C the server finishes the requests it is
  serving and closes the database before exiting.
- **No C compiler needed.** The SQLite driver is now pure Go, so the binary is
  built static (`CGO_ENABLED=0`) for any platform. Existing databases are read
  and written exactly as before.
- **Versions take their month from the commit**, so there is nothing to bump;
  `make version` prints what a tree builds as.
