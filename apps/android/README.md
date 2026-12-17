# HomeAPI for Android — how it is built

The app (`apps/android`) is HomeAPI's own web GUI in a web view, in front of one
of two servers: a server on another machine (thin client), or the real
`homeapi` binary running on the phone (full stack). It is modelled file for file
on SAND Vault for Android. Using it is in the [guide](../../docs/ANDROID.md).

```
 ┌──────────────────────── the phone ──────────────────────────────┐
 │  MainActivity                                                    │
 │   WebView ── HomeAPI's web GUI, from Origin only                 │
 │     ▲  homeapi-bridge.js (document start, Origin only)           │
 │     │  HomeAPIAndroid ⇄ PageBridge: save, share, settings        │
 │     │                                                            │
 │     │ thin client            full stack                          │
 │     │     │               http://127.0.0.1:9999                  │
 │     │     │                     ▲                                │
 │     │     │  ServerService ── ServerSupervisor ── libhomeapi.so   │
 │     │     │  (foreground)       restart, log    --host 127.0.0.1 │
 │     │     │                                     HOMEAPI_TZ, _DB_PATH
 │  EntryWidgetProvider ── GET /api/entries/<key> ──┘ (either server)│
 └─────┼─────┼──────────────────────────────────────────────────────┘
       │     ▼
       │  http(s)://server:9999   ◄── UDP 9998 HOMEAPI-DISCOVER/1 (Find on this network)
```

## One interface, two servers

The web GUI already does everything, so the app does not reimplement it; it
shows the server's page and adds only what a web view lacks. The two modes
differ in one thing, the origin the web view opens: the configured server, or
`http://127.0.0.1:<port>`. The bridge, downloads, navigation rules and the
widget are the same code keyed on that origin.

## A list of servers, and failover

"Connect to a server" holds an ordered list, not one address
(`core/ServerList`: add, edit, remove, move, use; addresses read by
`Origin.parse` as the single address always was; the same origin twice is
refused; the last entry stays while in server mode). It is kept in the
preferences as JSON (`ConfigStore.KEY_SERVERS`, with the index of the server
in use); before the first save it is restored from the old single
`server_address`, which `ConfigStore` still writes — as the server in use —
so an older build reading the same preferences finds a server. The phone's
own server is never an entry. Everything keyed on "the origin" — the web
view's lock, the bridge, downloads, the widget — is the active entry's, and a
change of active entry reopens the page (`recreate()`), re-locking it.

Failover is `core/Failover`, a state machine with no threads or I/O, fed probe
outcomes by `FailoverMonitor` (a main-thread `Handler` tick every 15 s and one
probe thread, started in `onResume`, stopped in `onPause`, only in server mode
with at least one entry). The probe is `core/HealthProbe`: `GET /api/health`
with plain `HttpURLConnection` (5 s connect, 5 s read, no redirects) read by
`core/Health`, its failures named in plain words (`ProbeFailure`); its test
runs it against real local HTTP servers — healthy, another app, 503, a
redirect, a closed port, one that never answers. The rules, each a test case:
two failed probes in a row give the server in use up (a main-frame load error
in the web view counts as one and asks for a re-probe at once); the others are
probed in list order and the first healthy one is opened at its start page
(ids are each server's own) and made active, the list never reordered; when
none answers that is announced once and every tick then probes all entries;
the server in use answering again just reopens it, unjournalled; no automatic
fail-back (`Failover.FAIL_BACK`, one line to change). With one server the
monitor still runs but the policy only acts after a failed page load: no
announcement, no journal, the usual *Cannot reach*, and the page reopened at
the first tick whose probe it answers. A switch made by the person is not
a failover and is not journalled.

Every automatic switch is announced in a Snackbar (with *Failover history* as
its action; carried across the `recreate()` in the saved state) and a
notification on the *Server failover* channel (`FailoverNotice`; the
POST_NOTIFICATIONS question is asked when a second server is saved).
`core/FailoverJournal` keeps the last 20 events, newest first, as JSON in the
preferences, and reads a corrupt one as empty; `FailoverHistoryActivity`
shows it with Clear. The list is `ServersActivity`, opened from Settings.

## Switching in one tap

Nothing is drawn above the page: it fills the screen below the status bar.
Which HomeAPI is open and the switch to the other one are the first section of
`SettingsActivity` (*Connection*): the current mode — *On this phone* or
*Server: host* — with the server's address, the one-tap switch labelled for
where it goes (*Switch to this phone*, *Switch to pi.local*, *Connect to a
server*; absent when there is nowhere to go), and *Servers* beside them. A
dynamic launcher shortcut (`ModeShortcut`) offers the same switch beside the
static Settings one, labelled for the mode it leads to and carrying that mode,
so a stale shortcut never flips the app back. Both are the same intent
(`ModeShortcut.switchIntent`): Settings sends it to `MainActivity` (a
`singleTask`, so Settings closes) and the new mode is what opens. Where one tap
goes from each state, and the labels' server name, are `core/ModeSwitch`
(`target`, `request`, `serverName`), tested. A switch saves the mode and goes
through the same path as any change (`MainActivity.applyChanges`: the phone's
server started or stopped, the page reopened); neither mode's settings or data
are touched — the server list and its server in use are kept while on the
phone. With no server remembered (an empty list), the switch opens
`SetupActivity` with only the server card (`EXTRA_FOR_SERVER`): Continue adds
the address (or picks the entry that has it) and switches, Back leaves the
phone mode unchanged.

## Reaching Settings, whatever the server

Settings is reached three ways: the page's own *App settings* button (via the
bridge's `openSettings`), the static launcher shortcut (`shortcuts.xml`), and
— over a page that has no such button — a small button of the app's own. The
page says it has one: its shell calls `window.homeapiApp.settingsShown()` once
as it mounts (`announceAppSettings` in `frontend/src/nativeApp.js`), sending
`settings-shown`. A page that finished loading and has not said so within
`SettingsButton.GRACE_MS` — an older server, or a web view too old for the
bridge — gets a 36dp translucent gear at the top centre of the page, which on
a phone is the empty middle of HomeAPI's header (brand at the start, the
developer mark at the end; the bottom belongs to its tab bar and new-entry
button). The decision is `core/SettingsButton.showFallback(pageLoaded,
pageAnnounced)`, tested; `MainActivity` only draws it, never over the status
panel (which has its own Settings button) or a full-screen video, and forgets
the announcement whenever a new document starts loading.

## The server on the phone

- **The binary.** Gradle's `buildHomeapiServer-arm64-v8a` (before `preBuild`)
  runs `go build` with `CGO_ENABLED=0 GOOS=linux GOARCH=arm64 -tags timetzdata`,
  stamped with the version, into `lib/arm64-v8a/libhomeapi.so`. Android executes
  files only from an app's native library directory, and only when they are
  installed as files (`useLegacyPackaging`), hence the name. A static *linux*
  binary rather than `GOOS=android`: HomeAPI's SQLite is the pure-Go
  `modernc.org/sqlite`, whose C-to-Go libc targets linux, and a static linux
  binary runs on Android as it stands (CountRoster's MOBILE.md §2.1 has the
  same finding). The binary embeds the web GUI, so the build first runs
  `make frontend` when `cmd/homeapi/frontend_build` has no real build, and
  fails if there still is none. `-PappServer=false` builds a thin client
  without Go or Node; `-PappServerAbis=arm64-v8a,x86_64` adds an emulator build.
- **What Android lacks.** Go on Android starts in UTC, so the app passes the
  phone's zone in `HOMEAPI_TZ`, which `internal/hostenv` installs as
  `time.Local` (the Minion display draws local time); the zone database is
  linked in. Unlike SAND Vault there is no DNS shim: the one outbound
  connection is to a HomeAPI the phone syncs with (`internal/peersync`, set in
  the page's Settings), which therefore has to be given by IP address. `HOME`, `TMPDIR` and `HOMEAPI_DB_PATH` point into the app's
  private files; `HOMEAPI_NAME` is the name discovery announces (every Android
  app sees the hostname `localhost`). All of these are documented server
  settings, inert when unset. `core/ServerLaunch.kt` is the whole command line
  and environment, tested on its own.
- **Keeping it running.** `ServerService` is a foreground service
  (`specialUse`) owning one `core/ServerSupervisor`: it starts the process,
  waits for `/api/health`, restarts it with backoff if it exits, leaves it down
  after five exits in two minutes (with the log's tail), and stops it with
  SIGTERM — which `homeapi` answers by draining requests and closing the
  database — before SIGKILL. A server an earlier run left behind is found in
  `/proc` by its program path and ended first.
- **Binding.** `--host 127.0.0.1 --discovery-port 0` by default: only this
  phone's apps can reach it. *Serve other devices* passes `--host 0.0.0.0
  --discovery-port 9998`, which is what lets scripts on the LAN use the phone's
  API and other HomeAPI apps find it.
- **Syncing** needs nothing from the app: no flag, no variable. The same
  binary runs the same loop, the peer is kept in the phone's database, and the
  page's sync card works in the web view as it does in a browser. A phone on
  the default loopback bind can only be the calling side of a pair; *Serve
  other devices* lets it be the called side too. The card's one phone-specific
  sentence is gated on `window.homeapiApp`.

## Discovery

`internal/discovery` (Go, tested) answers a UDP broadcast of
`HOMEAPI-DISCOVER/1` on port 9998 with `{"service":"homeapi","name","port",
"version"}`, only to private, loopback, link-local and CGNAT senders, never on a
loopback bind, and off with `--discovery-port 0`. The app's `LanDiscovery`
broadcasts the query and `core/DiscoveryProtocol` reads the answers; its test
reads the three constants out of the Go source so the two cannot drift.

## The page bridge

`assets/homeapi-bridge.js` runs at document start on the configured origin only
(`addDocumentStartJavaScript` and `addWebMessageListener` with that origin as
the only rule) and talks to the app through `HomeAPIAndroid`:

| Page does | Bridge sends | App does |
|---|---|---|
| Settings → Export: `<a download href="blob:…">` | `begin`, `chunk`…, `end` (`save`) | writes it to *Downloads/HomeAPI* through MediaStore |
| `<a download href="/…">` on the origin | `fetch` | downloads it (redirects only within the origin) |
| `navigator.share({ files })` | `stage` each file, then `share` | the share sheet, *Save to Downloads* first |
| App settings button | `settings` | opens `SettingsActivity` |
| The shell mounting (`settingsShown()`) | `settings-shown` | draws no settings button of its own over the page |

It defines `window.homeapiApp`, which is how the web GUI knows to show its
**App settings** card (`frontend/src/nativeApp.js`, tested in
`Settings.test.js`); a browser has no such object and sees no change.
`BridgeTest` reads the script and checks every message it sends is one the
app reads. `core/Transfers.kt` holds the page to what it announced, so a half file never
lands in Downloads. Import is the web view's `<input type=file>`, answered by
`onShowFileChooser` with Android's picker (`core/AcceptTypes` maps `.json`).

## Native where it pays

- **Discovery** instead of typing an address (above).
- **Downloads and the share sheet** for export (above).
- **A home-screen widget** (`EntryWidgetProvider`): one entry's value by key,
  read with `GET /api/entries/<key>` from the app's current origin — a
  watchlist or a value a script keeps current, glanceable without opening
  anything. Refreshed on tap, by Android every 30 minutes, and when the server
  on the phone comes up; no WorkManager, no extra dependency. What it asks and
  how it reads the answer (`value_text` first, as the web GUI does) is
  `core/EntryWidget`, tested.
- **The developer badge** on the setup screen and in settings, with the web
  GUI's full-screen flash (`core/DevFlash` is the timeline, matching
  `frontend/src/App.css`'s keyframes).

Not built, on purpose: a native entry editor (the web GUI is the interface), a
share target that imports a JSON file sent from another app (it would need a
page-side hook for little gain over the picker), and full stack on 32-bit ARM.

## Navigation

`core/NavigationPolicy.kt` decides every navigation and `window.open`: the
origin's own pages and `blob:`/`data:` stay in the app; other `http(s)` goes to
the phone's browser; `intent:` is launched only after dropping any component or
selector and limiting it to browsable apps; `javascript:`, `file:`,
`content:` and the like are refused.

## Icons

Every launcher icon is derived from `frontend/public/icon.svg`, the mark the web
GUI already shows, by `cmd/homeapi-icons` (`make icons`): the 48dp
`mipmap-*/ic_launcher.png`, the adaptive icon's 108dp foreground with the
artwork in the 72dp safe zone over `ic_launcher_background` (the SVG's plate
colour), and `drawable-nodpi/homeapi_logo.png`. It reads the SVG's small subset
(rounded rects, round-capped lines and polylines) and renders it by signed
distance, supersampled; anything outside that subset is an error, not a guess.
`go test ./cmd/homeapi-icons` (part of `make test`) fails when a committed copy
has drifted, or a `@drawable`/`@mipmap` reference names nothing. Two drawables
are hand-drawn, not generated: `ic_stat_homeapi.xml`, the notification
silhouette (the roof, and the card with its rows cut out), and
`ic_launcher_monochrome.xml`, the same silhouette as Android 13's themed icon.
If the artwork changes shape, redraw them. The developer badge PNGs are copies
of `frontend/public/dev-badge*.png`.

## Code layout and checks

```
apps/android/
├── core/   plain Kotlin, JVM-tested, no Android:
│           Origin, NavigationPolicy, AppConfig, ModeSwitch (+ the one-tap
│           switch's target), SettingsButton, ServerList, Failover, FailoverJournal,
│           HealthProbe, ServerLaunch
│           (+ MachineName), ServerSupervisor (+ RestartPolicy, StaleServers),
│           Health, Bridge, Transfers, FileNames, AcceptTypes,
│           DiscoveryProtocol, EntryWidget, DevFlash
└── app/    the Android shell: MainActivity, PageBridge + assets/homeapi-bridge.js,
            ServerService + LocalServer, Downloads, Sharing,
            SaveToDownloadsActivity, SetupActivity, SettingsActivity, ModeShortcut,
            ServersActivity, FailoverHistoryActivity, FailoverMonitor, FailoverNotice,
            LanDiscovery, EntryWidgetProvider + EntryWidgetConfigActivity,
            DevBadge, ConfigStore
```

```bash
cd apps/android
./gradlew --no-daemon -PcoreOnly :core:test          # no Android SDK needed
./gradlew --no-daemon :core:test :app:lintDebug :app:assembleRelease
```

Version: `-PappVersionName`, `-PappVersionCode` (the commit count) and
`-PappVersionDate`, from `scripts/version.mjs`, as the release workflow passes
them; without them the app is `dev`. The release build is signed with the debug
key so it sideloads as it stands. CI is `.github/workflows/android.yml`; the
release attaches the APK as `homeapi.apk`.

## Signing

Releases are signed with one fixed key, read from the `ANDROID_KEYSTORE_BASE64`
and `ANDROID_KEYSTORE_PASSWORD` repository secrets (a PKCS12 keystore, alias
`harbor`, shared by every Harbor app), so each release installs over the last.
A build without them, any local build included, falls back to the debug key.
