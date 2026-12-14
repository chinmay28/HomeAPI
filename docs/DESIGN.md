# HomeAPI - Detailed Design Document

## 1. Overview

HomeAPI is a lightweight, self-hosted application for storing and retrieving simple text-based key-value data. It serves two primary audiences:

1. **Automated scripts** that store/retrieve data via REST API calls
2. **Humans** who interact through a web-based GUI

### 1.1 Goals
- Single static binary deployment (zero external dependencies at runtime)
- Simple REST API suitable for curl/scripts
- Clean web GUI for human users
- Import/export for backup and migration
- Categorized storage for organizing different types of data
- Minimal resource usage suitable for running on a Raspberry Pi or NAS

### 1.2 Non-Goals
- Multi-user authentication (single-user system)
- Real-time collaboration
- Distributed storage (two instances can be kept the same — §10 — but each is a
  whole HomeAPI with its own database, not a shard of one)

## 2. Architecture

```
┌─────────────────────────────────────────────┐
│              Single Go Binary               │
│                                             │
│  ┌──────────────┐    ┌───────────────────┐  │
│  │  Embedded     │    │   REST API        │  │
│  │  React SPA    │◄──►│   Handlers        │  │
│  │  (embed.FS)   │    │   (net/http)      │  │
│  └──────────────┘    └───────┬───────────┘  │
│                              │              │
│                       ┌──────▼───────────┐  │
│                       │  Database Layer   │  │
│                       │  (SQLite)         │  │
│                       └──────┬───────────┘  │
│                              │              │
│                       ┌──────▼───────────┐  │
│                       │  ~/.homeapi/     │  │
│                       │  homeapi.db      │  │
│                       └──────────────────┘  │
└─────────────────────────────────────────────┘
```

### 2.1 Technology Choices

| Component | Choice | Rationale |
|-----------|--------|-----------|
| Language | Go | Static compilation, excellent HTTP stdlib, embed support |
| Database | SQLite (modernc.org/sqlite) | Pure Go driver, no CGO needed, single file DB |
| HTTP | net/http (stdlib) | No external dependency, sufficient for this use case |
| Router | Custom mux | Simple pattern matching, avoids dependency |
| Frontend | React | Well-known, component-based, good tooling |
| Embedding | go:embed | Built-in Go feature for static assets |

### 2.2 Why No CGO
Using `modernc.org/sqlite` (a pure Go translation of SQLite) means the binary can be cross-compiled for any platform without a C compiler. This makes deployment trivial.

## 3. Data Model

### 3.1 Database Schema

```sql
CREATE TABLE IF NOT EXISTS entries (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    category   TEXT NOT NULL DEFAULT 'default',
    key        TEXT NOT NULL,
    value      TEXT NOT NULL DEFAULT '',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(category, key)
);

CREATE INDEX idx_entries_category ON entries(category);
CREATE INDEX idx_entries_key ON entries(key);
```

Values are always stored as plain text strings in SQLite, regardless of whether
they represent JSON or plain strings. The API layer handles presentation.

### 3.2 Entry Model (internal)

```go
type Entry struct {
    ID        int64     `json:"id"`
    Category  string    `json:"category"`
    Key       string    `json:"key"`
    Value     string    `json:"value"`   // plain text as stored in DB
    CreatedAt time.Time `json:"created_at"`
    UpdatedAt time.Time `json:"updated_at"`
}
```

### 3.3 Entry Response (API)

The API response uses `entryResponse` (in `internal/api/handlers.go`), which
renders the `value` field as a JSON value rather than a raw string:

```json
{
  "id": 1,
  "category": "default",
  "key": "city",
  "value": {"data": "San Jose"},
  "created_at": "...",
  "updated_at": "..."
}
```

If the stored value is a valid JSON object or array it is embedded as-is:
```json
{
  "key": "location",
  "value": {"lat": 37.3, "lon": -121.9}
}
```

Syncing (§10) adds one column to `entries` and four tables of its own, all
additive (`internal/db/sync.go`, `syncSchema`):

```sql
ALTER TABLE entries ADD COLUMN vv TEXT NOT NULL DEFAULT '{}';  -- version vector, JSON

CREATE TABLE sync_local      (id INTEGER PRIMARY KEY CHECK (id = 1),
                              instance TEXT NOT NULL,          -- this database's name in every vv
                              applying INTEGER NOT NULL DEFAULT 0);
CREATE TABLE sync_tombstones (category, key, vv, deleted_at, PRIMARY KEY (category, key));
CREATE TABLE sync_conflicts  (category, key, peer, their_live, their_value,
                              their_updated_at, their_vv, PRIMARY KEY (category, key));
CREATE TABLE sync_settings   (key TEXT PRIMARY KEY, value TEXT NOT NULL);
```

`vv` is not part of any API response or of the export. Four triggers on
`entries` keep it and the tombstones; no Go code that writes entries knows
about either.

### 3.4 Constraints
- `category + key` must be unique (upsert semantics available via import)
- `category` defaults to "default" if not specified
- `key` is required and cannot be empty
- `value` can be empty string
- Keys are treated as globally unique identifiers for lookup purposes

## 4. API Design

### 4.1 RESTful Endpoints

All API endpoints are prefixed with `/api/`.

#### List Entries
```
GET /api/entries?category=watchlist&search=AAPL&page=1&per_page=50
```
- Query parameters are all optional
- `category`: filter by category
- `search`: search in key and value fields
- `page` / `per_page`: pagination (defaults: page=1, per_page=50)
- Response includes pagination metadata

#### Create Entry
```
POST /api/entries
Content-Type: application/json

{"category": "watchlist", "key": "AAPL", "value": "Apple Inc."}
```
- `value` accepts any JSON type: a JSON string is unwrapped for storage;
  a JSON object or array is stored as its JSON string representation.
- Returns 201 Created with the created entry
- Returns 409 Conflict if category+key already exists

#### Get Entry
```
GET /api/entries/42          # by numeric ID
GET /api/entries/city        # by key (non-numeric path segment)
```
- Returns 200 with the entry
- Returns 404 if not found
- Numeric path segments are resolved as IDs; all others as keys

#### Update Entry
```
PUT /api/entries/42
PUT /api/entries/city
Content-Type: application/json

{"value": "San Francisco"}
```
- Partial updates allowed (only specified fields are changed)
- `value` accepts any JSON type (same rules as Create)
- Returns 200 with the updated entry
- `updated_at` is automatically set

#### Delete Entry
```
DELETE /api/entries/42
DELETE /api/entries/city
```
- Returns 204 No Content on success
- Returns 404 if not found

#### Bulk Delete Entries
```
DELETE /api/entries?keys=AAPL,GOOGL
DELETE /api/entries?category=watchlist&search=apple
DELETE /api/entries?all=true
```
- Selectors may be given as query parameters, as a JSON body, or both.
  Body fields override the equivalent query parameter; `keys`/`ids` are additive.
- `key`/`keys` and `id`/`ids` accept repeated parameters and comma-separated
  lists; they are OR'd together. `category` and `search` narrow the match.
- At least one selector is required. Without one the request returns 400
  unless `all=true` is passed explicitly, so an unfiltered call cannot empty
  the database by accident.
- `dry_run=true` reports the matches without deleting anything.
- Returns 200 with `{"deleted": N, "matched": N, "dry_run": false, "entries": [{"id","category","key"}]}`.
  On a dry run, `matched` is populated and `deleted` is 0.
- Matching nothing is not an error: returns 200 with `deleted: 0`.
- The select and the delete run in one transaction against the same IDs, so the
  reported entries are exactly the rows removed.
- Per-entry routes are unaffected: `DELETE /api/entries/42` and
  `DELETE /api/entries/city` keep their existing behavior.

#### List Categories
```
GET /api/categories
```
- Returns list of category names with entry counts
- Response: `[{"name": "watchlist", "count": 15}, ...]`

#### Export Data
```
GET /api/export
```
- Returns all entries as a JSON array
- Content-Disposition header set for file download
- Filename: `homeapi-export-YYYY-MM-DD.json`
- Values in the export are the raw stored strings (not JSON-wrapped)

#### Import Data
```
POST /api/import
Content-Type: application/json

{"entries": [...], "mode": "merge"}
```
- `mode`: "merge" (skip existing) or "replace" (overwrite existing)
- Returns summary: `{"imported": 42, "skipped": 3, "errors": 0}`

#### Health Check
```
GET /api/health
```
- Returns 200 with `{"status": "ok", "version": "v2026.8.311"}`
- `version` is the application version, `vYEAR.MONTH.PATCH` where the patch
  number is the repository's commit count (see §6.3). It is unrelated to the
  export/import format `version`, which is its own field and stays at `"1"`.

### 4.2 Value Field Encoding

The `value` field is always a JSON value in API responses:

| Stored text | API response `value` |
|---|---|
| `San Jose` | `{"data": "San Jose"}` |
| `72` | `{"data": "72"}` |
| `{"lat": 37.3, "lon": -121.9}` | `{"lat": 37.3, "lon": -121.9}` |
| `["a", "b"]` | `["a", "b"]` |

On input, the rules are symmetric:

| Request `value` | Stored text |
|---|---|
| `"San Jose"` (JSON string) | `San Jose` |
| `{"lat": 37.3}` (JSON object) | `{"lat": 37.3}` |
| `["a","b"]` (JSON array) | `["a","b"]` |

Responses also carry `value_text`: the stored string byte-for-byte, whitespace
and key order included. `value` cannot serve that purpose — it is parsed JSON,
and any client that decodes it (every browser does) has already lost the
formatting the author typed. The GUI reads and edits from `value_text`, which is
what keeps a hand-indented config from being reflowed by someone opening it and
pressing Save. Additive field; `value` keeps its meaning and its shape.

### 4.3 Error Responses

All errors follow a consistent format:
```json
{
    "error": "Human-readable error message",
    "code": "VALIDATION_ERROR"
}
```

Error codes: `NOT_FOUND`, `VALIDATION_ERROR`, `CONFLICT`, `INTERNAL_ERROR`

### 4.4 CORS
CORS is enabled for all origins in development. In production, the frontend is served from the same origin so CORS is not needed.

### 4.5 Display frames

`GET /api/displays/{name}/frame.bin` and `frame.png` serve a server-rendered
e-paper dashboard. One display exists, `minion3` (250×122, 1-bit); the name is in
the URL so a second panel is additive. Rendering is a separate package,
`internal/display`, with no HTTP and no database: `Render(cfg, inputs, now)` is a
pure function pinned by a golden PBM, and the handler's only job is to assemble
inputs from ordinary entries (`minion-params`, `minion-quotes`, `minion-sum`,
`minion3-prev-quotes`) and to write the device's bookkeeping back
(`minion3-prev-quotes`, `minion3-last-seen`) as ordinary entries. Nothing new
in the schema, no change to existing endpoints. The device contract — bit
packing, the `X-Minion-*` headers that carry the sleep time, the ETag/304 path —
is specified in [MINION3_DISPLAY.md](MINION3_DISPLAY.md).

### 4.6 Sync

| Method | Path | |
|--------|------|-|
| `GET` | `/api/sync` | status: `peer`, `peer_name`, `last_sync_at`, `last_error`, `conflicts[]` |
| `PUT` | `/api/sync/peer` | pair; body `{"address"}`; answers the status once a first exchange worked |
| `DELETE` | `/api/sync/peer` | unpair |
| `POST` | `/api/sync/run` | exchange now |
| `POST` | `/api/sync/resolve` | body `{"category","key","keep":"mine"\|"theirs"}` |
| `POST` | `/api/sync/exchange` | the other instance's call: `{format, name, state}` in, the same out |

Every one but the last answers with the status, so the page shows the result
of an action without a second request. A conflict is
`{category, key, mine, theirs}` with each side `{value, updated_at}` or `null`
where that side deleted the entry. Errors use the usual `{error, code}` body:
400 for a request that cannot be read, 404 for a conflict already settled, 409
where the two cannot sync as they are (`SYNC_NO_PEER`, `SYNC_SELF`,
`SYNC_FORMAT`), 502 where the other could not be reached or refused
(`SYNC_FAILED`), 503 on a server built without the service. See §10.

## 5. Frontend Design

### 5.1 Pages

1. **Dashboard** (`/`): user-selected featured stats over the category list
2. **Entries List** (`/entries`): Filterable, searchable table of entries
3. **Entry Detail** (`/entries/:id`): View/edit a single entry
4. **Settings** (`/settings`): appearance, sync, import and export

Sync has one card in Settings (`components/SyncCard.js`): the pairing form, or
who this instance is paired with and how the last call went, with a card above
it for each conflict showing the two copies side by side. While any conflict
waits, `SyncPrompt` puts a notice linking there at the top of every other page —
the question is for whoever opens HomeAPI next. Both poll `GET /api/sync` and
render nothing when it cannot be read, so the page is unchanged against a server
from before syncing. The words live in `src/sync.js` as pure functions.

The dashboard's featured stats are ids in `localStorage`: the four data-free
ones (`total`, `categories`, `server`, `largest`), `category:<name>` for a
per-category count, and `entry:<key>` for one entry's value shown as a card.
Ids that can't be rendered — a category since emptied, an entry since deleted,
an id from a newer build — are skipped rather than pruned, so a category or key
that comes back brings its card back with it.

Pinned entries are fetched per key rather than off the entries list, since no
page size is both cheap and sure to include a given key. `getEntryByKey` tries
`/api/entries/<key>` and falls back to a search when the path can't address the
key — a numeric key resolves as an id there, and a key with a slash not at all.

### 5.2 App shell

`App.js` owns the chrome around the routed pages:

- **Header** (sticky): the brand lockup — app icon, wordmark, and the running
  build number underneath it — on the left; navigation, the primary "New entry"
  action, and the developer mark on the right.
- **Tab bar** (phones only): the same destinations as a bottom bar, with a
  floating action button for "New entry". Both are dismissed while the
  on-screen keyboard is up (`useKeyboardOpen`) so they never float over it.
- **Developer badge**: tapping the header mark throws the badge up full screen
  for three seconds. It is rendered outside the header because the header's
  `backdrop-filter` makes it a containing block, which would trap a fixed
  overlay inside the header strip.

Navigation collapses at 720px: the header nav hides, the tab bar appears, and
the shell becomes a fixed-height app frame with the main pane scrolling inside
it.

### 5.3 Look and feel

Design tokens (colours, radius, shadows) are CSS custom properties declared
once in `index.css`. The palette, radius, and header/tab-bar structure are
shared with [CountRoster](https://github.com/chinmay28/CountRoster) so the two
self-hosted tools read as one family.

**Theming.** `<html data-theme>` is always `light` or `dark`, resolved from the
saved preference (`homeapi.theme`, default `system`) or, for `system`, from
`prefers-color-scheme`. Because the attribute is always present, the dark
palette is declared once rather than duplicated across a media query and an
override. An inline script in `index.html` stamps it before the first paint so
a dark machine never flashes white while the bundle loads; `src/theme.js` owns
it afterwards and follows OS changes live while the preference is `system`. The
preference is a module-level store, not component state — the control lives on
the Settings page but every surface has to change with it, and a stale second
copy would clobber the choice on the next OS flip.

**Per-device preferences** (theme, featured dashboard stats) live in
`localStorage`, never in the entries table: they are view settings for one
browser, and storing them as entries would leak them into `/api/entries`, the
category list, and every export.

Mobile specifics: 44px minimum tap targets, 16px inputs (below that, iOS Safari
zooms on focus), `env(safe-area-inset-*)` padding for notched devices, and
tables that reflow into stacked, labelled cards rather than scrolling
sideways.

### 5.4 State Management
React hooks (`useState`, `useEffect`) with a simple API client module. No Redux needed for this scope.

The create-entry form's open state lives in the URL (`/entries?new=1`) so the
floating action button can open it from any page.

### 5.5 Static serving

Requests that name a real file in the embedded build get that file; everything
else gets `index.html` so client-side routes survive deep links and refreshes.
The shell is written out directly rather than by rewriting the path and
delegating to `http.FileServer` — that redirects any request ending in
`index.html` to `./`, which the browser resolves against the URL it asked for,
turning `/entries/9` into a redirect loop. The shell is served `no-cache`; the
bundles it points at carry content hashes and can be cached freely.

## 6. Build & Deployment

### 6.1 Build Process

```
1. cd frontend && npm run build     # Build React app
2. go build -o homeapi ./cmd/homeapi  # Build Go binary (embeds frontend)
```

The Makefile orchestrates this into a single `make build` command.

### 6.3 Versioning

The scheme is `vYEAR.MONTH.PATCH`, a calendar version where the patch number is
the repository's commit count — every commit is a patch release, so `v2026.8.311`
is the 311th commit on the 2026.8 line. The leading numbers say *when* a release
line opened, not what it promises about compatibility; that promise is
unconditional here (§ backward compatibility), and the export/import format has
its own `version` field for the one change a number would have to describe.

- `YEAR`/`MONTH` are the month of the commit being built — HEAD's committer
  date, in the committer's own timezone (`git log -1 --format=%cI`). Nobody
  bumps them; a commit's date never changes, so a rebuild of an old tree still
  reports what it shipped as. They are deliberately not read from the build
  clock, which would move the version without a commit (an unstamped
  `go build` is the one exception: it has no commit to ask, so it names the
  build month under patch 0).
- The month is not zero-padded (`v2026.8.311`, not `v2026.08.311`): semver
  forbids a leading zero, so an unpadded month keeps the string parseable.
- `PATCH` only exists at build time (`git rev-list --count HEAD`). The Go
  binary gets it and the month stamped in via `-ldflags -X` (`version.Patch`,
  `version.Date`); the web bundle gets the string inlined by Create React App
  from `REACT_APP_VERSION`; the Android app gets it as `versionName`, with the
  count as `versionCode`.

Both sides call `scripts/version.mjs`, so the header, `homeapi --version`, and
`/api/health` can never disagree. A build made without git — a tarball, or a
shallow clone — reports patch `0`, which is deliberately a visible
non-release rather than a plausible-looking lie. Anything building a release
needs the full commit graph (`fetch-depth: 0`, or `--filter=blob:none` rather
than `--depth 1`).

### 6.2 Configuration

| Environment Variable | Default | Description |
|---------------------|---------|-------------|
| `HOMEAPI_PORT` | `9999` | HTTP listen port |
| `HOMEAPI_DB_PATH` | `~/.homeapi/homeapi.db` | Database file path |
| `HOMEAPI_LOG_LEVEL` | `info` | Log level (debug, info, warn, error) |
| `HOMEAPI_HOST` | every interface | Address to bind (`--host`), e.g. `127.0.0.1` for this machine only |
| `HOMEAPI_DISCOVERY_PORT` | `9998` | UDP port that answers network discovery (`--discovery-port`); `0` turns it off, and a loopback bind never answers |
| `HOMEAPI_NAME` | the hostname | Name announced to discovery |
| `HOMEAPI_TZ` | unset | IANA zone to use as local time (the Android app sets it; elsewhere the system zone applies) |

Resolved flag > variable > default in `internal/serve`; every default is the
server's original behaviour, plus the discovery responder (`internal/discovery`).
SIGTERM and Ctrl-C drain in-flight requests (5 s) and close the database.

### 6.3 Deployment
1. Copy binary to target machine
2. Run: `./homeapi`
3. Access: `http://localhost:9999`

Database is created automatically on first run.

## 7. Testing Strategy

### 7.1 Unit Tests
- **Database layer**: Test CRUD operations using in-memory SQLite
- **API handlers**: Test with `httptest.NewRecorder()` and mock DB
- **Models**: Test validation logic
- **Display renderer**: golden-frame test (`testdata/golden.pbm`, `-update` to regenerate), slot-by-slot region tests, DST schedule table, native bit packing
- Location: `*_test.go` files alongside source

### 7.2 Integration Tests
- **API integration**: Start real HTTP server with in-memory DB, test full request/response cycle
- **Import/Export**: Test round-trip of export then import
- Location: `tests/integration/`

### 7.3 End-to-End Tests
- **Full workflow**: Start server, create entries via API, verify via API, test export/import
- **Category management**: Create entries in multiple categories, verify filtering
- Location: `tests/e2e/`

### 7.4 Sync
- **The verdicts** (`internal/db/syncdecide_test.go`): every combination of
  what this side holds and what the other sent, as a table, with no database —
  plus a symmetry check that two sides never both take the other's copy and
  never disagree about whether to ask.
- **The store** (`internal/db/sync_test.go`): every write path counted by the
  triggers; two and three in-memory stores exchanging states through
  divergence, conflict, each resolution from each side, and convergence; that
  an idle or conflicted pair writes nothing; upgrades from a database written
  before syncing.
- **The carrying** (`internal/peersync`): pairing, a peer that is down and
  comes back, the loop and the kick, every way a pairing can fail.
- **Two real servers** (`tests/e2e/sync_test.go`): file databases and HTTP
  servers that are stopped and restarted on the same address, driven only
  through the public API.

## 8. Security Considerations

- The sync endpoints are part of the same unauthenticated API: whoever can
  reach an instance can pair with it and so read and change its entries — which
  they could already do through `/api/entries`. Syncing adds one outbound
  connection, to the address a person entered in Settings, and no listener.

- No authentication by default (designed for local/trusted network use)
- SQL injection prevented by parameterized queries
- Input validation on all API inputs
- CORS restricted in production mode
- No sensitive data stored (text key-value pairs only)

## 9. Backward Compatibility

Backward compatibility with existing data and clients is a hard requirement.

### 9.1 Database
- Schema changes must be **additive only** (new columns with defaults, new indexes).
- Existing rows must never be transformed or migrated automatically.
- The `migrate()` function uses `CREATE TABLE IF NOT EXISTS` / `CREATE INDEX IF NOT EXISTS`
  and must remain safe to run against any existing database version.

### 9.2 API
- Existing response fields must not be removed or renamed.
- Numeric ID lookups (`/api/entries/1`) must continue to work forever.
- The export/import JSON format (field names, nesting) must remain stable.
  If a breaking format change is ever needed, increment `version` and support
  reading old versions.

### 9.3 Value encoding
- The `{"data": "..."}` wrapper for plain-text values is part of the public API
  contract. Scripts that parse `response.value.data` must not break.
- JSON object/array values embedded directly are also part of the contract.

### 9.4 Sync
- The sync schema is added in place by `migrateSync`, every statement of which
  can be run again. Existing rows are given a first version and are otherwise
  untouched — timestamps included, which `driver_compat_test.go` keeps pinning.
- A database that has been opened by a build with syncing still works with the
  build before it: the old build ignores the new column and tables, and the
  triggers (which live in the database) go on counting its writes.
- Entry responses, the export and the import are unchanged; nothing of the
  sync's is an entry.
- The exchange carries `format`. Two instances that disagree refuse to sync
  (409) rather than guess, so a future change to what crosses can be made
  safely by raising it.

## 10. Syncing two instances

Two HomeAPIs can be kept holding the same entries. Each stays a whole HomeAPI:
its own database, no dependence on the other being up.

### 10.1 Shape

```
        instance A                               instance B
  ┌───────────────────┐   POST /api/sync/exchange  ┌───────────────────┐
  │ peersync.Service  │ ─────── A's state ───────► │ peersync.Service  │
  │  (loop, 30 s)     │ ◄────── B's state ──────── │  (answers only)   │
  └────────┬──────────┘                            └────────┬──────────┘
     ExportSync / ApplySync                          ApplySync / ExportSync
  ┌────────▼──────────┐                            ┌────────▼──────────┐
  │ internal/db       │                            │ internal/db       │
  │ decide() + SQLite │                            │ decide() + SQLite │
  └───────────────────┘                            └───────────────────┘
```

- **Carrying** (`internal/peersync`). One side is given the other's address and
  calls it every 30 seconds, and at once after a conflict is settled on it. An
  exchange is one request: the caller sends everything it shares, the callee
  folds that in and answers with everything *it* shares (which by then includes
  what it just took), and the caller folds that in. Whole states, not deltas:
  a HomeAPI holds at most a few thousand small entries, and a whole state makes
  an exchange idempotent and losable — a failed one is just repeated, which is
  all "catching up after being down" needs to be. The called side has nothing
  configured, so an instance bound to loopback (the phone's default) can still
  be the calling half of a pair.
- **Deciding** (`internal/db`). `ExportSync` reads the shared state;
  `ApplySync` folds one in, all or nothing; `decide` (`syncdecide.go`) is the
  rule for one entry and reads nothing but its two arguments.

### 10.2 Identity, versions, deletions

An entry is the same entry on two instances when **category and key** match.
IDs are local autoincrements and never cross. This is deliberately the natural
key rather than a hidden uid per row: scripts commonly delete a key and create
it again, or create the same key on two machines, and with a uid each of those
is two different records that happen to share a name — which then have to be
reconciled by name anyway, with cases where a newer value is mistaken for an
older record. With the natural key those are simply the same entry. The price
is that a rename (or a category move) is a deletion plus a creation rather
than an edit.

Each entry carries a **version vector** — per instance, how many changes it has
made to that entry. One copy is newer than another when it has seen everything
the other has and more; if each has seen something the other has not, they are
concurrent, which a timestamp or a single counter could not tell from "newer".
A deletion leaves a **tombstone** carrying the version it happened at, so
"deleted over there" can be told from "never seen here"; an entry created again
under a deleted name continues from the tombstone's version, so it is newer
than the deletion.

Versions and tombstones are kept by four **triggers** on `entries` (insert,
value change, rename, delete), so every path that writes an entry is counted:
the handlers, an import, a bulk delete, a row edited with `sqlite3`, a build
that predates syncing. What a sync itself writes is the other side's change,
already counted there; it runs with `sync_local.applying = 1`, set and cleared
inside the one transaction, and the triggers stand down while it is set.

### 10.3 The verdict

For each entry the other side sent (live or as a tombstone), against what this
side holds:

| theirs vs mine | outcome |
|---|---|
| not held here | take it (insert, or remember the tombstone) |
| theirs newer | take it: update, insert again, or delete here |
| theirs older or equal | nothing |
| concurrent, same outcome (same value, or deleted on both) | agree: merge the versions |
| concurrent, different outcome | **conflict** |

A conflict changes nothing in `entries`. The other side's copy is stored in
`sync_conflicts`, both instances list the pair, and everything else syncs
around it. The list for a peer is recomputed on every exchange with it, so a
conflict that stops being one (settled on the other side; the two edited into
agreement) disappears by itself. `ResolveSyncConflict` keeps one copy at a
version that has seen both **plus one change of its own** — so the choice
reaches the other instance as an ordinary newer version, and if the two sides
were settled in opposite ways before they next spoke, that is concurrent again
and asked again, instead of each silently keeping its own.

`ApplySync` first plans with nothing locked and returns without writing when
there is nothing to do, so an idle pair — or one sitting on an unanswered
conflict — costs two reads per half minute and no writes (kind to an SD card).
When there is something to do it re-plans inside a transaction whose first
statement takes the write lock.

### 10.4 What stays per instance

- IDs; the instance name; the peer; tombstones and conflicts (the `sync_*`
  tables). None of it is an entry.
- `minion3-prev-quotes` and `minion3-last-seen` (`db.IsLocalKey`). They are
  written by a `frame.bin` request and describe one panel's visits to one
  server; shared, two instances would trade device telemetry, and a panel
  that reached both would raise a conflict at every wake. The entries a
  person or a fetcher writes — `minion-params`, `minion-quotes`, `minion-sum`
  — are shared like any other.
- UI preferences, which were already per browser.

### 10.5 Limits, stated

- Built for two. An instance that several others call converges too (versions
  are per instance, conflicts are kept per peer), but nothing schedules the
  calls so that all are equally current.
- Tombstones are kept indefinitely. One is a few dozen bytes.
- A conflict is over a whole value; there is no field-level merge of JSON.
- An instance must not be cloned by copying its database file while paired:
  the copy has the same instance name and the two refuse each other (`409
  SYNC_SELF`). Export and import instead.
- No authentication (§8). `https://user:password@host` reaches a peer behind a
  proxy that wants Basic auth.
- On Android the server cannot resolve names, so a phone that does the calling
  needs the other's IP address (`internal/hostenv` has no DNS piece yet).
