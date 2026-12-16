# HomeAPI

A self-hosted REST API and web GUI for storing simple key-value text data. Compiles to a single static binary with an embedded React frontend.

**Use cases:** stock ticker watchlists, home automation configs, bookmarks, notes, and any simple text data that needs to be read/written by scripts or humans.

**On Android:** [HomeAPI for Android](docs/ANDROID.md) opens your server — or
runs the whole thing on the phone — and adds a home-screen widget. Install
[`homeapi.apk`](https://github.com/chinmay28/homeapi/releases/latest/download/homeapi.apk)
from the latest release.

## Quick Start (one line)

Deploy HomeAPI as a `systemd` service with a single command. The **same**
command installs a fresh copy or upgrades an existing one in place:

```bash
curl -fsSL https://raw.githubusercontent.com/chinmay28/homeapi/main/scripts/quickstart.sh | sudo bash
```

This installs build prerequisites, builds the binary, creates a dedicated
`homeapi` system user, and starts the service. Open http://localhost:9999.

**Upgrades are non-disruptive and lossless.** Re-running the command on an
existing install:

- keeps your data untouched — the SQLite database lives in a persistent data
  directory (`/var/lib/homeapi`) that is never overwritten by upgrades,
- takes a consistent database backup (to `/var/lib/homeapi/backups`) before
  swapping anything,
- swaps the binary atomically and **automatically rolls back** to the previous
  version if the new one fails its health check.

The same command with `--uninstall` removes it again (see below).

```bash
# Common operations after install
systemctl status homeapi          # service status
journalctl -u homeapi -f          # live logs
sudo systemctl restart homeapi    # restart
```

Override defaults with environment variables, e.g. a custom port:

```bash
curl -fsSL https://raw.githubusercontent.com/chinmay28/homeapi/main/scripts/quickstart.sh | sudo HOMEAPI_PORT=9090 bash
```

| Variable | Default | Description |
|----------|---------|-------------|
| `HOMEAPI_REF` | `main` | Git branch/tag/commit to deploy |
| `HOMEAPI_PORT` | `9999` | HTTP listen port |
| `HOMEAPI_USER` | `homeapi` | System user the service runs as |
| `HOMEAPI_PREFIX` | `/opt/homeapi` | Install dir for source + binary |
| `HOMEAPI_DATA_DIR` | `/var/lib/homeapi` | Persistent data dir (DB + backups) |

To uninstall, run the same command with `--uninstall`:

```bash
curl -fsSL https://raw.githubusercontent.com/chinmay28/homeapi/main/scripts/quickstart.sh | sudo bash -s -- --uninstall
```

This stops and disables the service and removes its unit file and the install
directory (`/opt/homeapi`: source and binaries). Your data directory
(`/var/lib/homeapi`: database and backups) and the `homeapi` user are kept; the
command prints how to delete them. If you installed with any of the variables
above, pass the same ones to the uninstall. Build prerequisites (Go, Node.js,
GCC) are left in place.

A reference unit file is available at [`deploy/homeapi.service`](deploy/homeapi.service).

## Build From Source

```bash
# Install prerequisites (Go, Node.js, make) if needed
./scripts/install-prereqs.sh

# Build
make build

# Run
./homeapi

# Open http://localhost:9999
```

## Features

- **Single binary** - frontend embedded at compile time, zero runtime dependencies
- **REST API** - simple JSON API for scripts and automation (`curl`-friendly)
- **Web GUI** - entry management, search, and filtering; mobile-first, with a
  bottom tab bar on phones
- **Customizable dashboard** - pick the stats you want on the home page
- **Light / dark theme** - follows your system, or pin it in Settings
- **JSON-friendly** - values keep the formatting you gave them, with one-click
  reindenting
- **Categories** - organize entries into groups (e.g. "watchlist", "config", "notes")
- **Search** - full-text search across keys and values
- **Import/Export** - backup and restore data as JSON
- **Sync** - keep two HomeAPIs holding the same entries; each works alone while
  the other is off, and a change made on both is asked about, never guessed
  ([Syncing two HomeAPIs](#syncing-two-homeapis))
- **SQLite storage** - reliable, single-file database
- **Android app** - thin client or the whole server on the phone, with a
  home-screen widget ([docs/ANDROID.md](docs/ANDROID.md))

## API Endpoints

| Method | Path | Description |
|--------|------|-------------|
| `GET` | `/api/entries?category=X&search=X&page=1&per_page=50` | List entries |
| `POST` | `/api/entries` | Create entry |
| `GET` | `/api/entries/:id` | Get entry |
| `PUT` | `/api/entries/:id` | Update entry |
| `DELETE` | `/api/entries/:id` | Delete entry |
| `DELETE` | `/api/entries?keys=A,B&category=X&search=X` | Bulk delete matching entries |
| `GET` | `/api/categories` | List categories with counts |
| `GET` | `/api/export` | Export all data as JSON |
| `POST` | `/api/import` | Import data (`mode`: "merge" or "replace") |
| `GET` | `/api/health` | Health check |
| `GET` | `/api/sync` | Sync status: the peer, the last sync, conflicts waiting |
| `PUT` | `/api/sync/peer` | Sync with another HomeAPI (`{"address": "pi.local"}`); answers once a first sync has worked |
| `DELETE` | `/api/sync/peer` | Stop syncing (both keep what they hold) |
| `POST` | `/api/sync/run` | Sync now |
| `POST` | `/api/sync/resolve` | Settle a conflict (`{"category", "key", "keep": "mine" \| "theirs"}`) |
| `POST` | `/api/sync/exchange` | What the other HomeAPI calls; not for scripts |
| `GET` | `/api/displays/minion3/frame.bin` | Minion 3 e-paper frame, panel-native 1-bit (see [docs/MINION3_DISPLAY.md](docs/MINION3_DISPLAY.md)) |
| `GET` | `/api/displays/minion3/frame.png?scale=3` | The same frame as a PNG preview |

## API Examples

```bash
# Create an entry
curl -X POST http://localhost:9999/api/entries \
  -H "Content-Type: application/json" \
  -d '{"category": "watchlist", "key": "AAPL", "value": "Apple Inc."}'

# List entries in a category
curl "http://localhost:9999/api/entries?category=watchlist"

# Search
curl "http://localhost:9999/api/entries?search=apple"

# Read a value. `value` is parsed JSON; `value_text` is the stored string
# exactly as written, indentation and all.
curl -s http://localhost:9999/api/entries/location | jq '.value.lat'
curl -s http://localhost:9999/api/entries/location | jq -r '.value_text'

# Update
curl -X PUT http://localhost:9999/api/entries/1 \
  -H "Content-Type: application/json" \
  -d '{"value": "Apple Inc. - Buy"}'

# Delete
curl -X DELETE http://localhost:9999/api/entries/1

# Bulk delete by key
curl -X DELETE "http://localhost:9999/api/entries?keys=AAPL,GOOGL"

# Bulk delete everything matching a query (preview first with dry_run)
curl -X DELETE "http://localhost:9999/api/entries?category=watchlist&search=apple&dry_run=true"
curl -X DELETE "http://localhost:9999/api/entries?category=watchlist&search=apple"

# Export for backup
curl http://localhost:9999/api/export -o backup.json

# Import
curl -X POST http://localhost:9999/api/import \
  -H "Content-Type: application/json" \
  -d @backup.json
```

## Configuration

| Environment Variable | Default | Description |
|---------------------|---------|-------------|
| `HOMEAPI_PORT` | `9999` | HTTP listen port |
| `HOMEAPI_DB_PATH` | `~/.homeapi/homeapi.db` | SQLite database file path |
| `HOMEAPI_LOG_LEVEL` | `info` | Log level (debug, info, warn, error) |
| `HOMEAPI_HOST` | every interface | Address to bind (`--host`), e.g. `127.0.0.1` for this machine only |
| `HOMEAPI_DISCOVERY_PORT` | `9998` | UDP port that answers network discovery (`--discovery-port`); `0` turns it off, and a loopback bind never answers |
| `HOMEAPI_NAME` | the hostname | Name announced to discovery |
| `HOMEAPI_TZ` | unset | IANA zone to use as local time (the Android app sets it; elsewhere the system zone applies) |

Flags (`--port`, `--host`, `--discovery-port`) override their variables. The
database directory and file are created automatically on first run.

**Discovery.** A server answers a UDP broadcast of `HOMEAPI-DISCOVER/1` on port
9998 with a line of JSON — `{"service":"homeapi","name":…,"port":…,"version":…}`
— so the Android app can list the servers on the network instead of having you
type an address. It reveals nothing a port scan would not, answers only private,
loopback, link-local and Tailscale addresses, and is off with
`--discovery-port 0`. See [`internal/discovery`](internal/discovery/discovery.go).

## Syncing two HomeAPIs

Two HomeAPIs — one on a Pi and one on a phone, say, or one at each end of the
house — can be kept holding the same entries. In **Settings → Sync with another
HomeAPI** on either one, give the other's address (`pi.local`,
`192.168.1.5:9999`; the port is 9999 unless you give one). That one then calls
the other every half minute; the other needs nothing set. From a script:

```bash
curl -X PUT http://localhost:9999/api/sync/peer -d '{"address": "192.168.1.5"}'
curl http://localhost:9999/api/sync        # the peer, the last sync, conflicts
```

**Each is whole by itself.** Both have their own database and neither depends on
the other being up. Add, edit or delete entries while the other is switched off
and the changes arrive there at the first sync after it is back — whichever of
the two was away, and whichever of them was changed.

**A conflict is asked about, never guessed.** Where the same entry was changed
on both before they were next in touch — or changed on one and deleted on the
other, or made separately on each with different values — neither copy is
overwritten. Both HomeAPIs show the two versions side by side, as a notice at
the top of every page and in Settings, until you pick one on either; the choice
then reaches the other by itself. (`POST /api/sync/resolve` does the same.)
Changes to different entries never conflict, and neither does making the same
change twice.

**What is shared is the entries**: category, key, value and the two timestamps.
An entry is the same entry on both when its category and key are the same —
IDs are each database's own, so address entries by key in scripts that talk to
both. Renaming an entry or moving it to another category travels as the old one
deleted and a new one made. What stays with each HomeAPI:

- the **peer setting and the sync bookkeeping**, which are not entries and never
  appear in `/api/entries`, the categories or an export;
- the Minion 3 display's own records, **`minion3-prev-quotes` and
  `minion3-last-seen`**, which describe a panel waking against one particular
  server (`minion-params`, `minion-quotes` and `minion-sum` are shared like any
  entry);
- per-device preferences (theme, dashboard stats), which live in the browser.

**Who can sync.** HomeAPI has no sign-in, and the sync endpoints are served like
the rest of the API: anything that can reach a HomeAPI's entries can pair with
it. Keep it on a network you trust, as before. If one sits behind a reverse
proxy that asks for a password, give the address as
`https://user:password@host` — the password is sent as HTTP Basic auth and is
never shown again.

Two is what this is built for. One HomeAPI that several others call also
converges, but each is only as current as its last call. Stopping the sync
(Settings, or `DELETE /api/sync/peer`) removes nothing from either. Deletions
are remembered so they can be told from entries the other has not seen yet; that
record is small and is kept. An existing database is brought up to date in
place the first time a build with syncing opens it, and is still readable by
the build before.

## Build Requirements

- **Go** 1.26 or later
- **Node.js** 24+ (LTS) and npm (for frontend build)
- No C compiler: the SQLite driver is pure Go (`modernc.org/sqlite`) and the
  binary is built with `CGO_ENABLED=0`, so it is static and cross-compiles
  to any `GOOS`/`GOARCH` (the Android app's full-stack mode relies on this)

Run `./scripts/install-prereqs.sh` to install all prerequisites automatically. Supports Ubuntu/Debian, Fedora, RHEL/CentOS, Arch Linux, and macOS (Homebrew).

```bash
# Full build (frontend + backend)
make build

# Run tests (unit + integration + e2e)
make test

# Individual test levels
make test-unit
make test-integration
make test-e2e

# Development: run backend only (use `cd frontend && npm start` for frontend dev server)
make dev

# Clean build artifacts
make clean
```

## Versioning

`vYEAR.MONTH.PATCH` — a calendar version, where the patch number is the
repository's commit count — every commit is a patch release, so `v2026.8.311` is
the 311th commit on the 2026.8 line. There is no semantic major/minor: the
leading numbers say *when* a release line opened, not what it promises about
compatibility, and HomeAPI's compatibility promise is unconditional (see the
backward-compatibility rules) rather than something a number could describe.

Nobody bumps anything. The year and month are the month of the commit being
built (its committer date, in the committer's own timezone), so the line moves
the moment a commit lands in a new month, and a rebuild of an old commit still
reports what it shipped as — never the build clock. The month is not
zero-padded (`v2026.8.311`, not `v2026.08.311`), because semver forbids a
leading zero. Both parts are stamped in at build time by `make build`
(`node scripts/version.mjs --ldflags`); `make version` prints the version the
tree builds as.

The same number appears in the GUI header, in `./homeapi --version`, in
`GET /api/health` and in the Android app, because all of them come from
`scripts/version.mjs`.

A build made without git — a source tarball, or a `--depth 1` clone — reports
patch `0` rather than guessing. Build releases from a full clone
(`--filter=blob:none` is a cheap one that still carries the commit graph).

## Project Structure

```
cmd/homeapi/           Main entrypoint and embed configuration
internal/api/          HTTP handlers and router
internal/display/      Minion 3 e-paper frame renderer (pure; no HTTP, no DB)
internal/db/           SQLite database access layer; versions, tombstones and the sync verdicts
internal/models/       Data models and validation
internal/middleware/    HTTP middleware (CORS, logging)
internal/version/      Application version (see "Versioning" below)
internal/serve/        Flags/env → bind address, discovery, graceful stop
internal/discovery/    UDP discovery responder ("Find on this network")
internal/hostenv/      HOMEAPI_TZ → local time (for the Android app)
internal/peersync/     Syncing with another HomeAPI: pairing, the exchange, the loop
cmd/homeapi-icons/     Derives the Android icons from frontend/public/icon.svg
apps/android/          The Android app (see apps/android/README.md)
frontend/src/          React application source
scripts/version.mjs    Assembles the version for both builds
docs/                  Design document and user guide
tests/integration/     Integration tests (API-level)
tests/e2e/             End-to-end tests (full workflow)
```

## Documentation

- [Design Document](docs/DESIGN.md) - architecture, data model, API design
- [User Guide](docs/USER_GUIDE.md) - detailed usage instructions and examples
- [Minion 3 display](docs/MINION3_DISPLAY.md) - the e-paper dashboard frame: device contract, `minion-params` slots, layout
- [Android app](docs/ANDROID.md) - installing and using HomeAPI on a phone; [how it is built](apps/android/README.md)
- [Changelog](CHANGELOG.md) - release notes; a `## vX.Y.Z` section is what publishes a release

## License

See [LICENSE](LICENSE).
