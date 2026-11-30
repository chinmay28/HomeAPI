# HomeAPI for Android — how it is built

The app (`apps/android`) has two modes, chosen on a first screen modelled on
SAND Vault's (two cards, Continue, the version, the developer badge) and
switched with one tap afterwards:

- **Connect to a server** — HomeAPI's own web GUI in a web view, from a server
  on another machine (thin client).
- **Run on this phone** — HomeAPI as a native app: Compose screens over a Room
  database on the phone. No server process, no web view.

Using it is in the [guide](../../docs/ANDROID.md).

```
 ┌──────────────────────────── the phone ─────────────────────────────────┐
 │  SetupActivity (first run)    SwitchModeActivity (launcher shortcut)    │
 │         └────────── ModeShortcuts ── core/ModeSwitch ──┐                │
 │                                                        ▼                │
 │  MainActivity (server)                 phone/NativeActivity (on phone)  │
 │   mode bar: server · Use this phone     app bar: On this phone · ⋮      │
 │   WebView ── the server's web GUI        Dashboard · Entries · Settings │
 │     ▲ homeapi-bridge.js (Origin only)    Compose + Material 3           │
 │     │ HomeAPIAndroid ⇄ PageBridge              │ PhoneModel              │
 │     │                                          ▼                        │
 │     │                               core/HomeApi ── data/RoomEntryStore  │
 │     │                                          │       homeapi-native.db │
 │  EntryWidgetProvider ── GET /api/entries/<key> │ or HomeApi.resolve(key) │
 └─────┼──────────────────────────────────────────┼────────────────────────┘
       ▼                                          
  http(s)://server:9999  ◄── UDP 9998 HOMEAPI-DISCOVER/1 (Find on this network)
```

## Two modes, kept apart

The mode and the server's address are in `ConfigStore` (`core/AppConfig`); the
phone's data is in its own database. A switch changes only the mode, so neither
side is ever touched by the other and switching back is instant.
`core/ModeSwitch` is every decision a switch makes — the other mode, whether a
server address is known (if not, `SetupActivity.askForServer` asks, and only an
accepted address switches; Back changes nothing), what the bar and menu say —
and `ModeShortcuts` is the one place one is carried out: from the native app
bar's menu, the server mode's bar, Settings, and the dynamic launcher shortcut
("Switch to server" / "Switch to phone", relabelled on every switch).

## Run on this phone: a native HomeAPI

### Where the logic lives, and how it is kept the server's

Everything HomeAPI decides about data is ported into `:core`, plain Kotlin with
no Android in it, from the server and the web GUI:

| `:core` | ported from | held to it by |
|---|---|---|
| `HomeApi` (create/validate, default category, UNIQUE(category, key), update, id-or-key `resolve`, list paging, categories, bulk delete, import, export) | `internal/db/db.go`, `internal/api/handlers.go`, `internal/models` | `HomeApiTest`, `BulkDeleteTest`, `ExportImportTest`: the server's `db_test.go`, `bulkdelete_test.go`, `compat_test.go`s and e2e export/import tests, case for case |
| `EntryValue` (value_text verbatim; object/array vs text; readable, preview, Format JSON) | `valueToRaw`/`rawToStoredValue`, `frontend/src/api.js` | `EntryValueTest`: `TestValueEncodingContract`, `TestInputValueDecoding` and `api.test.js` |
| `ExportData`, `ImportFile` (format `"1"`) | `GET/POST /api/export`/`import`, Settings.js | `ExportImportTest`, with the server's fixtures, including `internal/db/testdata/mattn-go-sqlite3.json` read from the repository as a real server's export |
| `Json` | Go's `json.Valid` (strict RFC 8259; org.json is lenient) | `JsonTest` |
| `GoTime` | Go's `RFC3339`/`RFC3339Nano`, the server database's time cells | `GoTimeTest`, against the same fixture |
| `FeaturedStats` | `frontend/src/prefs.js`, Dashboard.js `buildStat` | `FeaturedStatsTest` |
| `LegacyImport` | the old full-stack mode's database | `LegacyImportTest` |

A change to the server's data rules has to be made in `:core` too, with its
test; the ported tests are the contract, so a disagreement shows up as a
failing JUnit case rather than as a phone that answers differently.

### Storage

`data/` is Room: one `entries` table with the server's schema (AUTOINCREMENT
ids, UNIQUE(category, key), the same indexes), times as nanoseconds since the
epoch so the server's nanosecond times survive. `EntryDao` is db.go's
statements, so LIKE, the sort orders and the unique constraint are SQLite's,
exactly as on the server; `RoomEntryStore` adapts it to `core/EntryStore`.
`core/MemoryEntryStore` is the same contract in Kotlin (SQLite's LIKE and BINARY
order in `SqlLike`) for the JVM tests. The schema Room generates is checked in
under `app/schemas/`.

Data moves between phone and server as HomeAPI's export file: Settings → Export
Data writes exactly the file a browser saves from a server (`JSON.stringify(…,
null, 2)` of `/api/export`), and Import Data reads the files a server makes —
including the oldest format the server still accepts.

The old full-stack mode kept its data in the server's own SQLite file
(`files/homeapi/homeapi.db`). `data/PhoneData` copies those rows in — ids,
values and both timestamps — the first time the native mode opens on an empty
database, and leaves the file where it is.

### The screens

`phone/` mirrors the web GUI's information architecture and names: the header
(logo, "HomeAPI" over the version, the developer badge), a bottom tab bar
(Dashboard, Entries, Settings), the **+** button that opens the new-entry form
(hidden on Settings and while the form is open), Entry Detail with Edit and
Delete. `Theme.kt` is `frontend/src/index.css`'s tokens, light and dark;
monospace where the web uses it (keys, values, versions). The theme and the
featured stats are per-device preferences, kept beside the app's settings and
never in the entries, as the web GUI keeps them in `localStorage`.

Not ported, on purpose: the Minion 3 renderer (server-only), and a REST API.
The old full-stack mode's *Serve other devices* let scripts on the LAN use the
phone's API; that needed the server. Keeping it would mean an HTTP server in
Kotlin answering exactly as `internal/api` does — routing, the bulk-delete
query parsing, CORS, error codes, the `/api/displays` routes — plus a
foreground service and the INTERNET-facing surface of an unauthenticated store
on a phone. That is a second implementation of the API, not a small piece, so it
is dropped: a HomeAPI that other devices use belongs on a server. The in-app
About and the guide list this under "Not in the phone app yet".

## Connect to a server

The web GUI already does everything, so the app shows the server's page and
adds only what a web view lacks.

### Discovery

`internal/discovery` (Go, tested) answers a UDP broadcast of
`HOMEAPI-DISCOVER/1` on port 9998 with `{"service":"homeapi","name","port",
"version"}`, only to private, loopback, link-local and CGNAT senders, never on a
loopback bind, and off with `--discovery-port 0`. The app's `LanDiscovery`
broadcasts the query and `core/DiscoveryProtocol` reads the answers; its test
reads the three constants out of the Go source so the two cannot drift.

### The page bridge

`assets/homeapi-bridge.js` runs at document start on the configured origin only
(`addDocumentStartJavaScript` and `addWebMessageListener` with that origin as
the only rule) and talks to the app through `HomeAPIAndroid`:

| Page does | Bridge sends | App does |
|---|---|---|
| Settings → Export: `<a download href="blob:…">` | `begin`, `chunk`…, `end` (`save`) | writes it to *Downloads/HomeAPI* through MediaStore |
| `<a download href="/…">` on the origin | `fetch` | downloads it (redirects only within the origin) |
| `navigator.share({ files })` | `stage` each file, then `share` | the share sheet, *Save to Downloads* first |
| App settings button | `settings` | opens `SettingsActivity` |

It defines `window.homeapiApp`, which is how the web GUI knows to show its
**App settings** card (`frontend/src/nativeApp.js`, tested in
`Settings.test.js`); a browser has no such object and sees no change.
`core/Transfers.kt` holds the page to what it announced, so a half file never
lands in Downloads. Import is the web view's `<input type=file>`, answered by
`onShowFileChooser` with Android's picker (`core/AcceptTypes` maps `.json`).

### Navigation

`core/NavigationPolicy.kt` decides every navigation and `window.open`: the
origin's own pages and `blob:`/`data:` stay in the app; other `http(s)` goes to
the phone's browser; `intent:` is launched only after dropping any component or
selector and limiting it to browsable apps; `javascript:`, `file:`,
`content:` and the like are refused.

## The home-screen widget

`EntryWidgetProvider` shows one entry's value by key, in either mode: against a
server it asks `GET /api/entries/<key>`; on the phone it asks `HomeApi.resolve`,
the same id-or-key lookup, of the phone's database. `core/EntryWidget` is what
it asks and how it reads the answer (`value_text` first, as the web GUI does),
tested for both. Refreshed on tap, by Android every 30 minutes, on a mode
switch, and when an entry is saved on the phone; no WorkManager.

## Icons

Every launcher icon is derived from `frontend/public/icon.svg`, the mark the web
GUI already shows, by `cmd/homeapi-icons` (`make icons`): the 48dp
`mipmap-*/ic_launcher.png`, the adaptive icon's 108dp foreground with the
artwork in the 72dp safe zone over `ic_launcher_background` (the SVG's plate
colour), and `drawable-nodpi/homeapi_logo.png`. It reads the SVG's small subset
(rounded rects, round-capped lines and polylines) and renders it by signed
distance, supersampled; anything outside that subset is an error, not a guess.
`go test ./cmd/homeapi-icons` (part of `make test`) fails when a committed copy
has drifted, or a `@drawable`/`R.drawable` reference names nothing. Two drawables
are hand-drawn, not generated: `ic_stat_homeapi.xml`, the notification
silhouette, and `ic_launcher_monochrome.xml`, Android 13's themed icon. If the
artwork changes shape, redraw them. The developer badge PNGs are copies of
`frontend/public/dev-badge*.png`; `core/DevFlash` is its full-screen flash,
matching `frontend/src/App.css`'s keyframes.

## Code layout and checks

```
apps/android/
├── core/   plain Kotlin, JVM-tested, no Android:
│           the phone's HomeAPI: HomeApi + EntryStore, MemoryEntryStore
│           (+ SqlLike), EntryValue, Json, GoTime, ExportData/ImportFile,
│           FeaturedStats, LegacyImport;
│           the app: AppConfig, ModeSwitch, Origin, NavigationPolicy, Bridge,
│           Transfers, FileNames, AcceptTypes, DiscoveryProtocol, EntryWidget,
│           DevFlash
└── app/    the Android side:
            phone/  NativeActivity, the screens, Theme (Compose, Material 3)
            data/   Room: EntryRow, EntryDao, HomeApiDatabase, RoomEntryStore,
                    PhoneData (+ the old database's carry-over)
            MainActivity, PageBridge + assets/homeapi-bridge.js, Downloads,
            Sharing, SaveToDownloadsActivity, SetupActivity, SettingsActivity,
            SwitchModeActivity + ModeShortcuts, LanDiscovery,
            EntryWidgetProvider + EntryWidgetConfigActivity, DevBadge,
            ConfigStore
```

```bash
cd apps/android
./gradlew --no-daemon -PcoreOnly :core:test          # no Android SDK needed
./gradlew --no-daemon :core:test :app:lintDebug :app:assembleRelease
```

The build needs only a JDK 17+ and the Android SDK: no Go and no Node, since
nothing from the rest of the repository is built into the APK. Version:
`-PappVersionName` and `-PappVersionCode` (the commit count), from
`scripts/version.mjs`, as the release workflow passes them; without them the
app is `dev`. CI is `.github/workflows/android.yml`; the release attaches the
APK as `homeapi.apk`.

## Signing

Releases are signed with one fixed key, read from the `ANDROID_KEYSTORE_BASE64`
and `ANDROID_KEYSTORE_PASSWORD` repository secrets (a PKCS12 keystore, alias
`harbor`, shared by every Harbor app), so each release installs over the last.
A build without them, any local build included, falls back to the debug key.
