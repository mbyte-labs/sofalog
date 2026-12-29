# sofalog — Specification

The single source of truth for **sofalog**, a self-hosted, multi-user media tracker for movies & TV
episodes and games, with an Android app for the video half.

This file says **what the product is and why**. A rule whose reason is not obvious carries a
`D-0xx` id, and [Appendix A](#appendix-a--why-these-decisions) gives, per id, the reason and the
alternatives that were rejected. Ids are stable and never reused: code, `CLAUDE.md` and the skills
cite them. Three other places hold the rest, and this file does not repeat them:

- `CLAUDE.md` — the subset of these rules enforced on every change.
- `.claude/skills/*` — **how** each feature is built: routes, functions, constants, edge cases.
- `api/openapi.yaml` — the API contract.

Section numbers are stable too, because they are cited as "§5" elsewhere. That is why the Android
app is §10 rather than sitting beside the two components.

## Contents

1. [Overview](#1-overview)
2. [Stack](#2-stack)
3. [Architecture](#3-architecture)
4. [Data model](#4-data-model)
5. [Local-first data ownership](#5-local-first-data-ownership)
6. [Movies & TV](#6-movies--tv)
7. [Games](#7-games)
8. [Milestones](#8-milestones)
9. [Out of scope](#9-out-of-scope)
10. [Android app and device sync](#10-android-app-and-device-sync)
- [Appendix A — Why these decisions](#appendix-a--why-these-decisions)

---

## 1. Overview

### Goals & constraints

- **Simple structure** — minimal moving parts, easy to understand and maintain
- **Minimal resource usage** — runs comfortably on a home server, a NAS or a small VPS
- **Multi-user** — with proper authentication
- **Self-hosted via Docker** — single-command deployment
- **Open source** — a clean, documented API so others can build alternative clients
- **PWA** — installable on mobile devices
- **Proxy-friendly** — works behind a reverse proxy (Caddy, nginx, Traefik, NPM…), the typical
  self-hosted setup

### Two components, split by media domain

Each is kept separate — its own metadata provider, fields, progress model and screens — and reads
as an independently shippable feature.

| # | Component | Provider | Core idea |
|---|---|---|---|
| 1 | Movies & TV | TMDB | Watch tracking, down to the individual episode |
| 2 | Games | Steam | Owned collection, hours played, achievements |

There are two clients. The **web app** (a Svelte SPA embedded in the server) covers both
components. The **Android app** covers video only and works with or without a server (§10).

### Guiding principle: your data lives on your server

The app is **local-first**. Everything a tracked item needs in order to be displayed — full text
metadata *and* every related image — is downloaded and stored on the server's own volume. External
providers are used to *discover and enrich*, never as a runtime dependency for showing what you
already track.

The reason is durability: if a provider changes its API, revokes a key, paywalls its images or
disappears, **your library still works and still looks complete**. The rules are in §5 and apply to
both components equally.

---

## 2. Stack

| Layer | Choice | Notes |
|---|---|---|
| Backend language | **Go** | Single static binary, ~20 MB idle RAM, tiny Docker image. Also a deliberate learning goal. |
| Database | **SQLite (primary)**, PostgreSQL (supported) | One file, zero extra containers, WAL mode. SQL stays portable so Postgres stays cheap. |
| API | **Versioned JSON API (`/api/v1/`) with an OpenAPI specification** | The API is the product; the bundled UI is its reference client. |
| Frontend | **Svelte** (plain Svelte + Vite, SPA mode — not SvelteKit) | Built to static files and embedded in the Go binary. No Node runtime in production. |
| PWA | Web app manifest + service worker | Network-first caching. Installable. Requires HTTPS. |
| Authentication | **Local (email + password)** or **OpenID Connect** | Both end in the same server-side session cookie. API tokens for device clients. |
| Reverse proxy / TLS | **Caddy** | Automatic HTTPS. The Go server itself speaks plain HTTP. |
| Deployment | **Docker / docker-compose** | Two containers: app + Caddy. One volume for the database and the assets. |
| Android app | **Kotlin + Jetpack Compose + Room** | Its own Gradle project in `androidApp/`. No Google services outside the Google Play build (§10, D-049). |

Alternatives considered and rejected are in
[Appendix A](#rejected-stack-alternatives).

---

## 3. Architecture

### Feature-first structure

Code is organised **per feature** on both sides (D-014, D-037). The Go module lives at `server/`
and is named `mbyte.ro/sofalog`. Each media component sits under `server/features/` and is split
into one package per feature, with a `common` package for what the features share. There is no
`internal/` and no `cmd/`.

```
server/                Go module: mbyte.ro/sofalog
  main.go              package main: config → open DB → migrate → wire features → serve
  migrations/          the frozen baseline plus numbered, append-only migrations
  config/              env parsing, fail-fast; the only reader of os.Getenv
  httpx/               middleware, error sentinels, the JSON error envelope
  db/                  open SQLite/Postgres, pragmas, transactions, migration runner
  provider/            every outbound client: TMDB, Steam, Jellyfin, OMDb, YouTube thumbnails
  assets/              download queue, path builders, cache pruning
  tz/                  the embedded time-zone database and day arithmetic
  auth/                a feature, kept top-level: users, sessions, login, OIDC, API tokens
  features/
    video/             component: movies + shows; video.go only wires the features together
      common/          Core (dependencies + shared catalog operations), catalog stores,
                       status.go (the single writer of status), shared DTOs
      upnext/ upcoming/ history/ watches/ ratings/ lists/ copies/ jellyfin/ details/
      people/ discover/ media/ restore/ tmdbaccount/ refresh/ stats/ imdb/ devicesync/ erase/
                       one package per feature; each imports common, never a sibling
      videotest/       test-only fixtures
    games/             component (M4), same shape
  web/                 serves the embedded SPA build
frontend/              Svelte SPA (Vite)
  src/features/        auth/ settings/ video/ games/ — video/ split per feature like the Go side
  src/lib/             shared only: the one fetch client, image and time helpers
androidApp/            the Android app (§10)
fixtures/video-rules/  JSON cases for the rules that exist in both Go and Kotlin
```

Components depend on shared packages and never on each other. A feature package imports only its
component's `common`; anything two features need moves there. The one feature that needs other
features' *behaviour* is `devicesync`, which replays a device's writes: it declares interfaces over
`common` types and the wiring passes the services in (D-037).

### Layering inside a feature package

Between packages the direction is enforced by the compiler. Inside a package it is a file-naming
convention, checked by `/verify` greps (D-014):

| File pattern | Role | Rule |
|---|---|---|
| `handlers*.go` | `/api/v1` JSON handlers | decode → validate → one service call → encode; no SQL, no domain branching |
| `service*.go` | all domain logic | never touches `net/http` or SQL |
| `store*.go` | all SQL | the only files containing SQL; every personal-state query filters on `user_id` |

The bundled Svelte UI is the **reference client** of the public API. If a screen needs something
the API cannot express, the API is what gets fixed. The OpenAPI document changes in the same commit
as the API, and an existing response shape is never broken — a field or a version is added.

### Database

- SQLite in **WAL mode**; SQL stays **portable** across SQLite and Postgres.
- Migrations are numbered files applied at startup. The baseline `0001_init.sql` was frozen at
  v1.0.0; every change since is a new file, and the runner refuses to start when an applied file
  has changed (D-016).
- The first migration already carried what later features needed — a nullable password hash, the
  identity and token tables, reserved `CHECK` values — because a `CHECK` cannot be altered later
  (D-007).

### Authentication

Two login methods end in the same thing: a server-side row in `sessions` and an HTTP-only
`SameSite=Lax` cookie. No JWTs — a session is simpler and can be revoked at once.

- **Local**: email + password (argon2id).
- **OpenID Connect**: authorization-code flow with PKCE. **Configuring a provider turns local auth
  off entirely** (D-018): login, first-run setup, user creation and password changes all refuse. An
  account attaches to an identity by **verified email** only, or is provisioned on first sign-in;
  a sign-in with no verified email is refused. Admin comes from a group or role claim, re-read on
  every sign-in.
- **The email is the identity** (D-019). There is no username. `display_name` is an optional,
  non-unique label; an empty one falls back to the email's local part in the client.

Per-account settings live on `users` and are written only by their own account, never by an admin:
the time zone (D-038), the 12/24-hour clock, and the consent to watchlist matching (D-028).

**API tokens** are the one other credential, used by the Android app (§10):

- **Opaque and hashed.** The secret is `sfl_` plus 32 random bytes, shown once. Only its SHA-256 is
  stored — a fast hash is enough because the secret is random, not chosen.
- **Minted by a signed-in session**, so it works under OIDC where no password exists. The Devices
  page lists an account's tokens with their last use and revokes them one by one. At most 20 live
  tokens per account; there is no admin bypass.
- **Judged alone.** A request carrying a token never falls back to its cookie. A bearer value
  without the `sfl_` prefix is ignored as if absent, because a reverse proxy that signs users in
  may forward its own on every request, and a 401 there would lock out the whole app.
- **An allow-list, failing closed.** A token reaches the video API, the health probe and its own
  revoke; every other route is a 403, including any route added later until it is put on the list.
  `/api/v1/auth/*` is never on it, so a leaked token cannot mint, list or revoke tokens or change
  the account. The one thing a token may do to a token is revoke **itself**, through a route outside
  that prefix.
- **No expiry, and independent of the password.** `last_used_at` is what shows a stale device.
  Deleting the account removes its tokens.
- **Two routes answer a token and nothing else**: the linked app's configuration read and its OMDb
  key read (§10).

**Pairing goes through the browser**, with RFC 7636's S256 challenge. The app opens the server's
approval page; the signed-in user taps Allow; the page hands a one-time code back to the app
through a `sofalog://` link; the app exchanges the code plus the verifier only it holds for the
token. The code is single-use, lives five minutes and is kept in memory. **The token never travels
in a link** — only the code does, and it is worthless without the verifier, so another app that
registered the same scheme gains nothing. Minting a token by hand on the Devices page is the
fallback.

### Frontend & PWA

- The production build is embedded in the Go binary. Unknown paths serve `index.html` so client
  routing survives a refresh; a missing `/api/v1/…` route still answers a JSON 404.
- A manifest and a minimal service worker: cache the app shell and images, show an offline fallback
  page, and never cache `/api/v1` mutations.
- **The SPA is not an offline-capable client** (D-004): no local mirror of the library, no write
  queue, no sync layer. Mutations need the server. The Android app is the one client that works
  offline, and it does so without merging anything (D-040).
- The SPA build uses **relative** asset paths, so it works behind a proxy.

### Reverse proxy, configuration and secrets

- **`BASE_URL` is required** and is the only source of truth for OIDC redirect URIs, absolute
  links, the PWA manifest and the cookie `Secure` flag. It is never guessed from the request.
- **`X-Forwarded-*` is honoured only from a configured trusted proxy.** Otherwise a client could
  spoof its own address and defeat rate limiting.
- **The Go server speaks plain HTTP.** TLS is the proxy's job.
- **Configuration is environment variables**, with an optional gitignored `.env` layered *under*
  the real environment, so a container's variable always beats a stale local file. A committed
  `env.example` documents every variable. Configuration is validated at startup and a bad value
  stops the server, because most of these failures are otherwise silent.
- **Provider keys and secrets are server-side only**: never in an API response, never in the SPA
  bundle, never logged — and "never logged" includes error strings, since `net/http` puts the full
  request URL into transport errors and the provider clients redact it. The one exception is the
  OMDb key, which a linked Android app may read after its user chose to (§10).

| Variable | Meaning |
|---|---|
| `BASE_URL` | The external address. Required. |
| `TMDB_API_KEY_V3` or `TMDB_API_KEY_V4` | Either enables the video component's search and add. |
| `TMDB_WATCH_REGION` | Country of the "where to watch" listing (default `RO`). |
| `TMDB_REFRESH_INTERVAL`, `TMDB_ARCHIVE_REFRESH_INTERVAL` | The two refresh cadences (default `7d`, `90d`; `0` disables). |
| `JELLYFIN_URL` + `JELLYFIN_API_KEY`, `JELLYFIN_SCAN_INTERVAL` | The household's Jellyfin server and its scan cadence (default `6h`). |
| `OMDB_API_KEY` | Turns on IMDb scores. Optional. |
| `DEFAULT_TIMEZONE` | Zone of every user who has not picked one (default `UTC`). |
| `OIDC_ISSUER`, `OIDC_CLIENT_ID`, `OIDC_CLIENT_SECRET` | All three or none. Optional extras map the admin claim, scopes and provider name. |

### Deployment

- A multi-stage Dockerfile: build the SPA, compile the binary with it embedded, ship a minimal
  image (~20–30 MB) that carries `ca-certificates` — without them every provider call fails with an
  error that reads like a permanent outage.
- `docker-compose.yml`: `app` with a `./data` volume, plus `caddy`. The compose file names every
  variable and takes its value from the environment; a key is never committed or baked into a
  layer.
- Example proxy configurations are documented for Caddy, nginx and Traefik.

---

## 4. Data model

### Separate tables per media type

Each media type has its own table with its own columns — `movies`, `shows`, `seasons`, `episodes`,
`games` — because the two domains barely share fields. There is **no** shared `items` table and
**no** `media_type` discriminator on catalog rows (D-001).

### Shared catalog, private per-user state

There is **one canonical row** per movie, show, episode and game, fetched once for everyone.
Everything personal is **per user**, in a table whose name starts with **`user_`**.

| Kind | Tables | Rule |
|---|---|---|
| **Catalog** — shared by every user | `movies`, `shows`, `seasons`, `episodes`, `games`, `game_achievements` | Never contains `user_id`, a status, a rating or a personal date |
| **Per-user** — private state | `user_watch_history`, `user_movie_states`, `user_show_states`, `user_video_ratings`, `user_video_watchlist`, `user_video_favorites`, `user_video_copies`, `user_tmdb_accounts`, `user_tmdb_sync`, `user_sync_commands`, and the games tables | Always has `user_id`; every query filters on the authenticated user |
| **Shared server state** — neither of the above | `jellyfin_library`, `imdb_ratings` | A fact about the household's server or about a title, the same for every account |

**No user can see another user's state.** The one exception is opt-in and narrow: watchlist
matching (D-028) shows the overlap between your own watchlist and a consenting user's.

A catalog table may hold a *provider's* status — `shows.status` is TMDB's production status. That
is unrelated to a user's watch status in `user_show_states`.

### Identifiers

Every table uses ordinary integer primary keys, so ids are **unique only within their own table**:
movie 5 and episode 5 both exist (D-013).

Some per-user tables refer to more than one kind of thing — history covers movies and episodes;
ratings cover movies, shows and episodes; the watchlist and favorites cover movies and shows;
copies cover movies and seasons. They carry a **`target_type` + `target_id` pair**, and the pair,
never the id alone, identifies the target. Two prices come with that. Every join through such a
column must carry its `target_type`, or a watch on movie 5 makes episode 5 look watched. And such a
column cannot have a foreign key, so every delete path removes those rows explicitly in the same
transaction.

A season row exists **if and only if its show is tracked**, which is why `seasons.show_id` is
`NOT NULL` (D-015).

### Time

Every instant is stored as one **UTC** RFC3339 string, never with an offset, so ordering is a plain
string comparison on both engines. Air and release dates are zone-less days. Every **day** — what
has aired, where a calendar starts, which month a watch falls in — is measured in the **user's time
zone**, which is their own setting or the server's default (D-038). The server has one definition of
a user's day and the SPA one module that renders instants; neither side reads the machine's local
zone.

### Watch history

`user_watch_history` is a per-user log covering movies and episodes. Each row is one watch: a
`watched_at` instant and a `watch_type` label recording how it was captured (`watch`, `checkin`,
`scrobble` — provenance only; nothing behaves differently because of it). **The same item may be
logged many times**: a rewatch is a new row (D-009).

- **The instant is the user's to state.** A watch may be logged with a past `watched_at`, and
  naming an instant always inserts a row — that is what makes a rewatch reachable. Marking without
  one is idempotent. A future instant is refused; there is no lower bound.
- **Backdating moves `watched_at` and nothing else.** The status row's own timestamp and the aired
  predicate keep the real clock, or a watch logged for last year would decide what had aired then.
- **One row can be removed**, by its own id. The delete and the status recompute it implies are one
  transaction, which is what makes removing the *last* watch safe: a movie reads unwatched again, a
  show falls back or loses its state. A repeat is a 404, since it names one row.

### Progress and status

**Anything countable or positional** — episode counts, percentages, the next episode, the last
watched — is **computed at query time and never stored**.

**`status` is the single stored label** (D-010). It is maintained by the system: marking or
removing a watch recomputes it, and an hourly local sweep recomputes it again because an episode
can become "aired" at midnight with no write anywhere. It must be reproducible from the catalog and
the log alone and is written by one piece of code. `dropped` is the one value that is the user's
intent rather than a derivation.

### Ratings

- **Integers 1–10**, in a separate table per component.
- **One rating per user per item.** Re-rating overwrites; there is no rating history. A watch is an
  *event*, a rating is a *current opinion* (D-009).
- Movies, shows and episodes are rateable. **A season is not** (D-020), although the table's
  `CHECK` admits the value.

The full DDL and the derived queries live in the `sofalog-schema` skill.

---

## 5. Local-first data ownership

This applies identically to movies, shows, episodes and games.

### Images are stored on disk, paths in the database

All artwork is **downloaded to the data volume**; the database stores **relative paths** only. A
provider URL is never stored and never rendered.

| Media type | Artwork |
|---|---|
| Movie | Poster, backdrop, poster and backdrop galleries, cast photos, video thumbnails |
| Show | The same, plus per-season posters |
| Episode | Episode still |
| Game | Cover, one icon per achievement |

**Two sizes per image**, both fetched as **provider size variants** (TMDB `w185`/`w500` for
posters, `w300`/`w1280` for backdrops; Steam capsule vs. library art), so the app contains **no
image-resizing code**. Every card and page carries both URLs, the SPA offers both through `srcset`
with a `sizes` hint, and the browser picks by pixel density and rendered width.

Three kinds of image store a **single** size, each because no second variant is worth fetching:
achievement icons (D-005), video thumbnails (D-017) and an item's cast photos.

### On-disk layout

One top-level folder per component, then one folder per item, keyed by **internal database id** so
that a second provider later strands nothing.

```
data/
├── sofalog.db
├── assets/                         permanent, keyed by internal id
│   ├── video/
│   │   ├── movies/<movie_id>/      poster, backdrop, gallery/, cast/, videos/
│   │   └── shows/<show_id>/        the same, plus
│   │       ├── seasons/<season_number>/poster.jpg
│   │       └── episodes/<season>-<episode>/still.jpg
│   └── games/<game_id>/            cover, achievements/<achievement_key>/icon.jpg
└── cache/                          temporary, keyed by provider id
    └── <provider>/<provider_id>/…
```

- **A show's seasons and episodes live inside the show's directory**, addressed by number. The
  whole subtree is **one asset unit**: the reconciler deletes what its desired set does not name, so
  a per-season unit would delete the other seasons.
- The layout is chosen for two properties: **deleting an item is removing one directory**, and
  **exporting is copying directories**.
- `assets/` and `cache/` are **separate trees**. The cache has a TTL and a maximum size and is
  pruned automatically; no pruning path may reach into `assets/`.

### Downloaded eagerly, but only for tracked items

- **Any tracked state is the trigger.** As soon as any user references an item — watched,
  watchlisted, favorited, owned, or merely rated — its full metadata and every image become
  permanent local data, fetched eagerly. The library must be complete *before* a provider fails.
- **Search results are never stored.** Their images may sit in the temporary cache. When such an
  item is tracked, its cached files are **promoted** into `assets/` rather than downloaded again.
- **Downloads are queued, throttled per provider, and resumable.** One long show is several hundred
  image fetches; an interrupted set is retried rather than left with gaps.
- **A full text snapshot** is stored for every tracked item — descriptions, runtimes, air dates,
  genres — not just ids and titles. A stored TMDB body is TMDB's verbatim, with two exceptions: the
  season document has its credits folded in, and the watch-provider section is pruned to one
  country (D-022).

### The app works with providers down

With no provider access at all, everything except *adding new items* behaves normally.
**Rendering a page over existing local data never requires a provider call.** Provider calls happen
in exactly nine places:

1. **Search** — results are never written to the library.
2. **Add-item enrichment** — an item just became tracked; fetch its metadata and enqueue its images.
3. **User-triggered Steam sync** — manual only (§7).
4. **The scheduled TMDB refresh** — the one scheduler in the system (D-006), carrying two jobs
   (D-025). TMDB only.
5. **The details views** (D-015). An untracked movie, show or season is served **live and stores
   nothing**; a tracked one is served from its snapshot, refreshed on view when older than two days,
   and served stale when that refresh fails — so only the untracked case can answer 503. An episode
   view is a projection of its season's and adds no call. The **person** view is the same rule with
   no tracked half: always live (D-027).
6. **The TMDB account link and its outbox** — the one **write** to a provider (D-029), plus a
   one-time setup pull (D-036). The queue fills inside the local write's transaction, so no request
   ever waits on TMDB.
7. **The Jellyfin library scan** — a background read of the household's own media server (D-033).
8. **The Trending and Discover lists** — live on every view, never stored (D-034).
9. **The IMDb score lookup** — asked beside a details request, never inside it, and it never
   answers 503 (D-042).

The **image proxies** are not a tenth: a file is fetched once and served from the cache afterwards,
and it only became requestable because one of the nine named it. Tracked artwork is served straight
off `data/assets`. The download queue is a background *worker*, not a scheduler — it drains work
that user actions enqueued.

### Cleanup: never abrupt

When the last user removes their reference to an item, nobody tracks it any more. Deleting it at
once would let one misclick discard a local copy the provider may no longer serve, so deletion is
deferred (D-008): queue a `pending_deletions` row, confirm in the UI, and let a sweep re-check the
references after a grace period before removing the row and its one directory. Re-tracking before
the sweep drops the pending row and loses nothing.

A rating, a watchlist row, a favorite or an owned copy **alone** counts as a reference. A show is
referenced eleven ways, and missing one deletes data somebody still tracks.

**The sweep is not built yet.** Until it is, no removal path queues a row, and catalog rows and
their artwork simply stay.

### Export

A user-triggered **archive with both metadata and image files** — JSON per media type plus the
asset directories and the mapping from internal id to provider id and title — so that the export
alone can reconstruct the library. This is M5 and not built yet.

### File imports and the backup file

Three files can be restored under Settings → Backup & restore. All three are read from a file the
user already holds; sofalog never calls the service a file came from. They share one runner: an
in-memory job, one per user across all three kinds, polled by the client. A restart forgets the job
and running the same file again converges. An import **skips and reports** what it cannot take and
never fails on it; it materialises missing titles outside any transaction and writes one transaction
per title.

- **Sofalog backup** (D-043). One user's video state as one JSON document: watch history, ratings,
  watchlist, favorites, dropped shows and owned copies, grouped per title by TMDB id, and the
  user's own lists with each title's place on them (D-048). No catalog, no
  images, no settings, no games, nothing of the TMDB link. The web and the Android app write the
  same document, so a file from either restores on the other. Restoring makes every title the file
  names match it — removing what the file lacks for that title — and leaves every other title alone.
  It is not the export archive above.
- **Ticket Box dump** (D-023). The backup of the author's own Trakt client. A title the file has
  **watches** for has its watches replaced by the file's; a title the file only rates or lists keeps
  its watches. Ratings overwrite; watchlist and favorite rows are added if absent. Only the current
  schema version is read, strictly.
- **Trakt export** (D-045). The zip Trakt's own data export produces, uploaded as it is. The user
  chooses between **merge** (every title the export names is made to match it; the rest of the
  library is untouched and owned copies are kept) and **overwrite** (the library is deleted first,
  then the export imported). Shows hidden from progress on Trakt become dropped.

### Delete data

Settings → Delete data has two actions (D-044). *Delete movies and shows* removes the user's whole
video state in one transaction. *Delete everything* follows it with the TMDB unlink and each
account setting back to its default. The account, its sign-in and its paired devices stay, the
shared catalog and its artwork stay, and **nothing is deleted on TMDB**.

### The user's own TMDB account

A user can link their **own** TMDB account (D-029). From then on, each rating they set or clear,
and each watchlist or favorite change, is sent there — for the kinds whose switch is on. Linking is
followed by a **one-time setup** (D-036): per kind, **pull** TMDB's list into the library once,
**push** what sofalog already holds once, or **skip**, plus a switch for keeping that kind in sync.

- Local is authoritative. After the setup nothing is read back.
- Every local write queues its outbox row in the same transaction, and a background worker sends
  it. TMDB being slow or down defers the push and never fails the local action.
- A session TMDB refuses marks the link **broken** rather than removing it, so the page can name
  the account and offer to link again.
- Unlinking stops the push and leaves everything on TMDB as it is: the account is the user's.
- The watch history is never sent — TMDB has no watch log.

### Provider attribution

TMDB's terms require the notice *"This product uses the TMDB API but is not endorsed or certified
by TMDB"* in the UI. Its home is **Settings → Data Sources**, which documents what each provider
supplies, and it is the **only** home: a page that leans on a provider links there instead of
repeating a disclaimer. One canonical place stays accurate; copies drift and read as boilerplate.

---
## 6. Movies & TV

Track what has been watched and what to watch next, episode by episode. A **movie** is a single
entry. A **show** is tracked **per episode**; season and show progress are derived from the
episodes and never stored.

### Getting items in

Search TMDB inside the app, pick a result, and its metadata and artwork are pulled in and stored.
There is **no manual entry** and no "paste an id" path; the file imports of §5 are the only other
way in. A TMDB key is a prerequisite for adding. Items already tracked keep working without one.

**Tracking is what creates a catalog row** (D-015). Marking watched, rating, watchlisting,
favoriting or adding a copy to an untracked title fetches and stores its full snapshot, then
enqueues its whole media set. With TMDB down that action fails and nothing is written. Merely
viewing an untracked title writes nothing.

### Statuses

Three, for shows: **watching**, **watched**, **dropped**. The system maintains them (D-010):

- Marking an episode recomputes the show. Once every aired episode is watched it becomes *watched*.
- When a new episode airs, a *watched* show returns to *watching*.
- Completion counts **aired, non-special episodes only** (D-012). Specials stay individually
  markable and rateable; they just do not gate completion.

**Dropped is the exception: sticky, user-set, shows only.** A dropped show leaves Up Next and the
upcoming calendar and stays dropped when new episodes air, until the user un-drops it. Un-dropping
recomputes from the log, so a show dropped after finishing returns to *watched*. Only a show the
user has **started** can be dropped: without an episode watch there is no state row, and creating
one would invent a status for a show never begun. The season and episode pages show a read-only
notice that the show is dropped, because that question is asked while looking at an episode.

**A movie has exactly one status: watched.** Dropping means abandoning something partway, and that
needs parts; a movie is one sitting. "Tracked but not watched" is a watchlist row, not a status.
The schema enforces it: the movie state table's `CHECK` admits `watched` and nothing else.

### Three independent axes

None of these is a status, and each is orthogonal to watching and to the others.

- **Watchlist** (D-011) — "want to watch", for movies and shows. An item can be on the watchlist
  and in progress at once.
- **Favorites** (D-030) — the watchlist's shape exactly. A favorite keeps its title on the faster
  refresh cadence and mirrors to a linked TMDB account, but does not feed the upcoming calendar.
- **Custom lists** (D-048) — lists the user makes and names: a name, an optional description and
  an order (by title, by the user's own rating, by date added or by hand; ascending or
  descending). A list holds movies and shows, a title can be on any number of them, and being on
  one is a reference like a watchlist row. They sit under the three built-in lists on the Lists
  page, on the web and in the Android app.
- **Owned copies** (D-021) — which formats or services a user holds an item on: `jellyfin`, `dvd`,
  `bluray`, `uhd`, `physical`, `digital`. Stored **per movie and per season**. A show is never
  itself owned, so at show level a copy action fans out across every non-special season, and the
  show page reports coverage ("3 of 5 seasons"). An episode page shows its season's copies
  read-only. When a Jellyfin server is configured, a **library scan** decides the `jellyfin` kind
  for everyone and the user can no longer set it by hand (D-033).

Each of the three is a **tracking action** and, alone, a reference that keeps the item alive.

### Recording a watch

Marking a movie or an episode opens a small dialog for the date and time, with an optional rating
stored in the same transaction. Confirming always adds an entry, which is how a rewatch is logged.
Each details page carries a timeline of its watches, from which a single entry can be removed.

Marking must never be tedious, so there are two **bulk actions**, each a single API call: **mark
whole season** and **mark whole show**. The dialog asks two independent questions:

- **Which episodes** — the remaining unwatched ones (the default, and idempotent), or every aired
  episode again, as a deliberate full rewatch.
- **Dated when** — now, one fixed instant, each episode's own air date, or each season's premiere.
  The last two mean midnight **in the user's time zone**.

Specials never ride a bulk action. In the web app the watch dialog is the only way to mark: Up Next
cards and the season grid display state and link to the episode page. The Android app also marks
from a long press on an Up Next card.

### Details views

The movie, show, season and episode pages work for tracked and untracked titles alike and answer
the same shape either way (D-015).

- **Where to watch** (D-022) — who streams, rents or sells the item in the server's configured
  country, with locally proxied logos and a credit to JustWatch. The data rides the item's snapshot,
  so it renders with TMDB down. A season and an episode borrow their show's listing. "TMDB named
  nobody for this country" and "no listing was available to read" are different answers, and the
  page words only the first.
- **Similar titles** (D-024) — TMDB's recommendations for a movie or show, stored with the
  snapshot, each card marked against the library by a local join.
- **Cast** — every cast card links to a **person page** (D-027): portrait, biography and acting
  credits, fetched live on every view and never stored. Credits the library holds are marked, and a
  "Seen with" grid narrows the list to titles in the user's own history.
- **IMDb score** (D-042) — beside TMDB's score on the movie, show and episode pages, when the
  server has an OMDb key.
- **Media** — tabbed videos, backdrops and posters. Video thumbnails are proxied from YouTube and
  never hot-linked (D-017).
- **Season page** — the "Your rating" slot shows the average of the user's episode ratings, since a
  season is not rated directly (D-020).

Progress is shown as **watched / aired**, with the full episode count secondary: since completion
counts only aired episodes, `8/10` beside *watched* would otherwise read as a bug.

### Views

- **Up Next** — the home view. Started shows only, dropped excluded, each showing the next
  episode: the first non-special episode **strictly after the highest watched position**. After
  S1E2 the answer is S1E3, never S1E1, and a show with nothing after its highest watched episode is
  absent. An unaired next episode stays listed with a badge. The page is a pure local read and never
  carries a provider-backed rail.
- **Lists** — a hub over three pages: **Watchlist**, **Favorites** and **Dropped**. Movies and
  shows share one grid, ordered together in SQL. On a show card the ✓ means *finished*, on a movie
  card any watch. The watchlist adds the **matching** filter (D-028): pick consenting users and
  narrow the grid to what all of you have listed.
- **History** — a reverse-chronological feed of watches. Rewatches are real entries, so a title can
  appear more than once.
- **Upcoming** (D-026) — one poster grid in date order, each card wearing its date: unwatched dated
  episodes of followed or watchlisted shows, and unreleased movies on the watchlist. Today counts
  until it is marked. Dropped shows and undated episodes are left out.
- **Discover** — three tabs. **Trending** and **Popular** are TMDB's lists, live on every view and
  never stored (D-034); Popular takes TMDB's sort orders and filters. **For you** ranks titles the
  user has not touched by how many of their own titles recommend them, out of data already stored,
  with no provider call (D-046). Every card is marked against the library.
- **Stats** (D-039) — the user's own numbers for all time or one calendar year in their zone:
  hours and plays, ratings, activity over time, genres, decades, rewatches, show completion. The
  server computes every section and the page only renders. Never compared across accounts.

Where the server states a fact — aired, airs today, a status, progress, any statistic — the client
renders it and never derives it.

---

## 7. Games

An owned-games collection with a rich detail page. This is milestone M4 and not built yet.

- **Library page** — a grid of owned games showing cover art and name.
- **Game detail page** — stored game information, **hours played**, the achievement list with its
  icons, and a rating.

**Hours played is the progress metric.** There are no play statuses: played vs unplayed is derived
from hours (0 = unplayed). Per game: platform, store or launcher, hours, achievements, rating.

**Steam is the only provider** (D-002). It supplies metadata and artwork: capsule and library cover
images, and achievement icons. The cover gets two sizes; achievement icons one (D-005). **Hours and
achievements can also be entered by hand**, for games Steam does not know or values the user wants
to set themselves.

**Steam sync is user-driven and never surprising:**

- One shared server-side Steam Web API key, plus a per-user SteamID64.
- Sync is **manually triggered**. There is no scheduler for games (D-006).
- The sync presents its results for **selection**: the user picks which games are imported, and
  for games already in the library decides **per game** whether to overwrite. Manual entries are
  never silently clobbered.
- A private Steam profile returns nothing; that is shown as a clear message, not an empty list.
- The store-description endpoint is undocumented and rate-limited: best-effort, and never a reason
  to fail a sync.

---

## 8. Milestones

Delivery order (D-003). Work does not start on a later milestone before the active one closes;
`CLAUDE.md` names the active one.

| Milestone | Contents | State |
|---|---|---|
| **M0** — skeleton | Repo layout, config, migration runner, health endpoint, embedded SPA shell, Docker and Caddy files | Closed |
| **M1** — auth + movies | Local auth and OIDC, sessions, the asset pipeline, movie tracking | Closed |
| **M2** — shows and the rest of video | Everything in §6 | Closed |
| **M3** — books | Withdrawn (D-035). The number is kept so M4 and M5 keep theirs | Withdrawn |
| **M4** — games | Everything in §7 | **Active** |
| **M5** — the rest | The export archive (§5) | Not started |

The **Android app** (§10) is a track of its own beside the milestones and is complete: the
standalone app, the server side of linking, and linking itself.

The first slice deliberately included the asset pipeline and the catalog/per-user split, because
both are architectural: retrofitting either means rewriting every query and every image path.

---

## 9. Out of scope

Decided against, not forgotten:

- **IGDB** or any metadata for non-Steam games (D-002).
- **Rating history, reviews and free-text notes.**
- **Game replay or session history** — games track hours. Video rewatches *are* in scope (D-009).
- **Live check-in progress and media-player scrobbling.** `watch_type` records those as provenance
  labels and nothing produces them. The Jellyfin scan reads what the server *holds*, never what was
  *played* (D-033).
- **Imports through another service's API** (Trakt, Letterboxd, Goodreads). Files the user already
  holds are the only imports (D-023, D-045); sofalog has no Trakt client or credential.
- **Books** — a third component was withdrawn (D-035). No books table, route or provider client
  is to be added without a new decision.
- **Explicit game play statuses.**
- **A "mark everything up to this episode" bulk action.** Whole-season and whole-show are the two.
- **Social features and sharing.** The one opt-in carve-out is watchlist matching (D-028). Statistics
  cover your own log only (D-039), and no number is ever compared across accounts.
- **Notifications.**
- **An offline-capable web client, and any two-way merge anywhere** (D-004). The Android app is the
  one offline client, and it only queues commands and takes snapshots (D-040).
- **Manual entry for movies and shows.** It is first-class for game hours and achievements.
- **Restoring sofalog's own export archive** — deferred, not rejected. Until then, a full restore is
  restoring the data volume; the per-user backup file (§5) is a different, smaller thing.

---

## 10. Android app and device sync

The Android app is a **local-first client of the video half** (D-040). It serves two people the web
app cannot: someone with no server at all, and someone whose server sits on a home network and who
wants to mark an episode on the train. One design answers both, and it is chosen so that the merge
problem of D-004 never appears: **the device never merges — it sends commands and takes the
server's answer.**

### What the app is, in either mode

- **The device's own database is the only thing the UI reads.** Up Next, history, the calendar,
  the lists and the statistics are computed on the device, so every screen works with no server and
  no network. Search, Discover, person pages and the first view of an untracked title need the
  internet, as they need TMDB on the web.
- **The device calls TMDB itself**, with a key built into the app or the user's own (D-047), and
  takes artwork from TMDB's image CDN into its own cache. **The server never hands its TMDB key to
  a client**, and the app never reads catalog data or artwork from a server — one code path, and
  the reason the app survives the server being down.
- **The domain rules exist twice**, in Go and in Kotlin: the status recompute, the aired predicate,
  the Up Next pick, the upcoming window, the statistics, the user's day, the For you ranking, and
  the backup, restore and TMDB-sync formats. This is the design's real cost. It is held by **shared
  fixtures** in `fixtures/video-rules/` that both test suites run, so a rule changed on one side
  fails the other.
- **No background work.** No scheduled sync, no push, no notifications, no widgets. The app talks
  to anything only while it is on screen. Its catalog refresh — D-025's two cadences — runs in the
  foreground too.
- **No Google services outside the Google Play build** (D-049). The app is built two ways from one
  source: the plain APK, which is also what a build from source gets and has no Google dependency,
  and the Google Play bundle, whose one Google dependency is Google Play's billing library, for
  the donation. No other Google service is added to either build.
- **"Buy me a coffee"** in Settings is a donation: it unlocks nothing, and the app is the same
  with or without one (D-049).
- **Video only.** No games, no Jellyfin screens, no watchlist matching, no user management.
- **IMDb scores** come from OMDb with a key the user supplies (D-041).

### Standalone

No account and no server. The phone is the only copy, so the app offers the **backup file** of §5,
written to a document or shared to another app. The time zone and the watch region are settings of
the app. The TMDB account link, the Ticket Box restore and the Trakt restore all run on the device,
by the server's rules, because a person arriving from Trakt or TMDB needs them on day one and has
no server to run them.

### Linked: the server is the source of truth

**Pairing** issues the device an API token through the browser (§3). The token is a credential for
the data, not the account. A server on plain `http://` is accepted behind a one-time warning,
because a home server on a LAN address usually has no certificate.

**Writes are commands.** Every write lands in the local database and, in the same local
transaction, in an outbox. A command carries a client-generated id, a TMDB-addressed target and
the instant the user acted. Nothing on the wire is a local id: a movie and a show are their TMDB
id, an episode its own TMDB id with show + season + number as the fallback, since TMDB renumbers.

**Each time the app comes on screen: push, then pull.** A write made while the app is on screen is
also pushed a few seconds later.

**The push** is one ordered batch, at most 100 commands a request.

- **Every command replays through the web's own write function**, so validation, the tracking gate,
  the status recompute and the TMDB mirror are exactly the web's.
- Each command is answered on its own: **applied**, **already applied**, **refused** (the device
  drops it and tells the user), **retry** (it stays queued) or **unsupported** (the server is older
  than the app; it stays queued and the app says so). Unsupported is kept apart from refused because
  the app is usually the newer side, and a refusal would drop a write the user made.
- **A retry holds back that title, not the batch**: later commands on the same title wait too, so
  order is kept where it matters and the rest still applies.
- **Outcomes are recorded** per user, in the command's own transaction, so a batch re-sent after a
  lost response applies nothing twice. That matters because a dated watch always inserts. Refusals
  are recorded too, so a replayed command cannot come out differently.
- **A command carries its instant, never "now"**, so both databases hold the same rows and a
  date-ordered list does not reshuffle after a sync. The instant is a label, not a comparison:
  commands apply in arrival order.
- **Clock skew waits rather than refuses.** An instant up to ten minutes ahead of the server is
  accepted as sent; up to two days ahead, the command waits; beyond that it is a wrong date and is
  refused.
- **The device's catalog can be ahead of the server's**, because it fetches TMDB itself. An episode
  the server does not hold makes the server refresh that one season and, if still unknown, wait a
  day before refusing.
- **A bulk mark is sent as the rows it wrote**, one command per episode, never as a rule to
  re-evaluate. The server's catalog and the server's "today" are not the phone's, and a replayed
  rule would mark a different set.
- **Nothing applies while a file import runs** for that user; the import would overwrite it.
- The server stops starting TMDB fetches after 20 seconds of a request, so a batch never outlives a
  proxy timeout.

**The pull** is a full snapshot of the user's video state in the backup file's shape, and it
**replaces** the local copy; commands still queued are re-applied on top. This is why nothing
merges: a deletion made on the web is simply absent from the next snapshot. There are no tombstones,
no change feed and no last-writer-wins comparison. The snapshot carries a **revision**, a hash of
its content, and the server answers "unchanged" when the device already holds it.

**A second read returns the user's server configuration**: the protocol version, the server's
clock, the user's time zone, the watch region, whether the Jellyfin scan owns that copy kind,
whether the server has an OMDb key, and the state of the server's TMDB link. It answers a device
token only.

While linked, a few things change on the device:

- **The server does the TMDB mirroring.** The device's own TMDB link goes inert, and the app shows
  the server's link instead. Its three sync switches can be changed from the phone, as a direct
  request and never a queued command — a setting flipped offline and applied days later would start
  or stop a mirror the user had stopped thinking about.
- **File restores are handed to the server**, since a local restore would be undone by the next
  snapshot.
- **The watch region is the server's.** The time zone is the server's or the phone's own, as the
  user chose when linking: a phone can live in another zone than the account.
- **The server's OMDb key is offered, never imposed**, and read only after the user says yes.

**Switching modes.** Linking a phone that already holds a library asks once: **send** the phone's
library to the server, or **use** the server's. The upload is the backup file handed to the
server's importer, not a run of commands — commands would double every watch both sides already
hold. Unlinking keeps the local copy, revokes the device's own token, and the app continues
standalone.

**Unreachable is normal, not an error.** Away from home the app works from its database and the
outbox grows.

---
## Appendix A — Why these decisions

One entry per id: the rule in a sentence, why it holds, and what was rejected. An id is never
reused; a retired one keeps its line. Implementation detail is in the skills, not here.

### D-001 — Separate tables per media type

Each media type has its own catalog table; there is no shared `items` table.

**Why:** the domains barely overlap — episodes vs. achievements — so a shared table would be mostly
NULL columns plus a discriminator every query has to remember. The "shared" fields a common table
tempts you to add (status, rating, dates) are per-user state and do not belong on a catalog row at
all.

**The carve-out:** a discriminator is fine on **per-user** tables that genuinely span types, and on
`asset_jobs` and `pending_deletions`. It costs two things, both paid by discipline: no foreign key,
so deletes are explicit; and every predicate must carry `target_type` (D-013).

**Rejected:** one `items` table with a `media_type` column.

### D-002 — Steam is the only games provider

**Why:** IGDB would be a second key, rate-limit budget, metadata mapping and image scheme, all to
serve non-Steam games — which manual entry of hours and achievements already covers. It stays
reversible because asset directories are keyed by internal id, not provider id.

**Rejected:** IGDB alongside Steam.

### D-003 — Delivery is milestoned, and the first slice is not minimal

The milestones in §8 are a delivery order, not a scope cut.

**Why:** a movies list that stores provider URLs and keeps a status on the catalog row is not a
smaller version of the product — it is a different thing that has to be rewritten. So the asset
pipeline and the catalog/per-user split shipped in the first slice.

**Rejected:** building every component in parallel. Half-finished components share no working
vertical slice, and the asset queue and auth model are better proven against one domain first.

### D-004 — "Works with providers down" is about providers, not about being offline-capable

The SPA has no local mirror, no write queue and no sync layer.

**Why:** the requirement is about *provider* reachability. A self-hosted app on a LAN still reaches
its own server when the internet is down, so the requirement is met server-side, by storing
metadata and images locally.

**Rejected:** an offline-capable web client. A mirror plus a write queue turns a CRUD app into a
distributed system with a merge problem, against the "minimal moving parts" goal. The Android app
(D-040) is offline-capable and was designed around this same objection: it never merges.

### D-005 — Achievement icons store a single size

**Why:** Steam's `icon` and `icongray` are the same dimensions in two *states* (earned, unearned),
not two sizes, and the icons are already thumbnail-sized. Of the three rules that collide here —
two sizes, provider variants only, no resizing code — the two-sizes rule is the only one that is
not load-bearing.

**Rejected:** a resize step for these icons: an image-processing dependency and a new code path to
shrink an image that is already tiny.

### D-006 — Exactly one scheduler exists

One hourly loop in the video component is the only thing that initiates provider traffic on its
own. It carries the two TMDB refresh jobs (D-025) and the local status sweep (D-010). Anything else
that wants to tick needs a new decision.

**Why:** "sync is manual, there is no scheduler" is true of **Steam** and over-generalises easily,
while the upcoming calendar genuinely needs fresh air dates. The download queue is a worker, not a
scheduler: it drains what user actions enqueued. The Jellyfin scan (D-033) is the one later
addition, and it reads the household's own server, not a metadata provider.

### D-007 — The first migration makes room for OIDC and API tokens

`users.password_hash` is nullable and the identity and token tables exist from migration 1.

**Why:** nine lines of DDL up front, against a schema migration plus an auth refactor later. Both
features then landed with neither.

**Rejected:** a strictly minimal first migration with `password_hash NOT NULL`.

### D-008 — Untracking never hard-deletes

Losing the last reference queues a pending deletion; a confirmed, deferred sweep re-checks and
removes the row and its one directory.

**Why:** the cleanup rule is in direct tension with the durability goal — a provider may no longer
serve what was cached. Without a mechanism decided up front, the first delete path written is an
immediate `RemoveAll`. The one-directory-per-item layout exists for this.

**What makes it easy to get wrong:** a show is referenced eleven ways (its state, a watchlist row, a
favorite, a place on a custom list, any episode watch, a rating on the show, a season or an episode, a copy on the show, a
season or an episode). The polymorphic tables have no foreign keys, so the sweep must delete their
rows itself, before the show, since those statements read rows the show delete cascades away.

**Rejected:** immediate hard delete — one misclick discards copies that may be unobtainable.

### D-009 — Rewatch history is first-class for video

A watch is a dated row and the same item can have many; a rating is one value that overwrites.

**Why:** *a watch is an event — it happened, on a date, possibly repeatedly. A rating is a current
opinion — there is only one, now.* Do not "fix" the asymmetry by adding rating history.

**Rejected:** a `UNIQUE(user, target, watched_at)` constraint for idempotency. It forbids a
legitimate repeat, and with instants rather than days it does not even catch a double submit.
Idempotency lives in the service instead: stating a `watched_at` always inserts, omitting it is the
idempotent mark. Two modes of one endpoint, because both resolve their target the same way.

### D-010 — Status is stored, but system-maintained

`status` is the single stored label, written by one piece of code and reproducible from the catalog
and the log. `dropped` is the one user-set value and survives every recompute.

**Why stored at all:** list endpoints must read it cheaply, and `dropped` cannot be derived from
anything. A movie's status *is* derivable but is stored anyway, so one mechanism covers both kinds.
This does not contradict "progress is derived": that rule forbids stored counters, and a status is
not a counter.

**Accepted cost:** eligibility depends on today's date, so a status can go stale with no write
anywhere. An hourly local sweep bounds the drift. Only the label lags — next-episode and progress
take the date as a parameter and are always right.

**Rejected:** recomputing lazily on read (a write on a read path, a non-idempotent `GET`); a second
cron at midnight (a second scheduler, D-006, to buy a few hours).

### D-011 — The watchlist is an independent axis

"Want to watch" is its own table, not a status value.

**Why:** as a status it would be mutually exclusive with *watching* and *watched*. Watchlisting a
show you are rewatching, or one you dropped and mean to revisit, is ordinary behaviour an enum
would forbid for no reason.

**Rejected:** a `watchlist` status value.

### D-012 — Completion counts aired, non-special episodes only

A show is *watched* when every episode that has aired, outside season 0, has been watched.

**Why:**
- **Unaired episodes are out**, or an airing show could never be *watched* and the "new episode →
  back to watching" transition could never fire. The predicate is "has a date, and it is on or
  before the user's today" — never "no date or …", which would treat an unknown date as aired.
- **Specials are out** because TMDB adds season-0 entries retroactively: a third-party catalog edit
  would silently un-complete somebody's show.
- **Zero eligible episodes is *watching***, or a freshly added show would flash *watched* before
  its episodes arrive.

The predicate is one constant, spliced verbatim wherever it is needed. The upcoming calendar's
window is its **complement** and is deliberately never unified with it (D-026).

**Accepted limitation:** a show TMDB lists with specials only can never reach *watched*.

### D-013 — Catalog rows keep integer primary keys

**Why it is written down:** integer ids are unique only within a table, so wherever a polymorphic
`target_id` appears the id alone identifies nothing. **The `target_type` predicate is a correctness
requirement, not hygiene** — without it a query returns a plausible wrong row. Store tests seed a
movie and an episode with the same id and assert they stay apart.

**Rejected:** UUID keys. They would turn "silently wrong row" into "returns nothing", a real gain,
but the cost lands everywhere — larger indexes and foreign keys, SQLite's rowid optimisation lost,
unreadable asset directories, a generation step on every insert — for a benefit confined to a few
columns that one rule and one test already cover.

### D-014 — Feature-first packages, no `internal/`, no `cmd/`

Code is grouped by feature, not by layer, on both the Go and the Svelte side. D-037 later split each
component into one package per feature.

**Why:** the product is a set of independently shippable features, so everything about one should
sit in one place rather than be sliced across layer directories.

- **No `internal/`**: sofalog is an application; its public contract is `/api/v1`, not its Go
  packages, so compiler-enforced privacy buys almost nothing and costs a path segment everywhere.
- **No `cmd/`**: that convention is for repos building several binaries.
- **`auth` stays top-level**: it is a feature, but every other feature's requests pass through it,
  so it sits with the infrastructure it behaves like.
- **Layering is a file convention**, checked by greps, because one package cannot enforce
  handlers → service → store.
- **Tests run against a real temp-file SQLite**: with service and store in one package there are no
  store interfaces to fake.

**Rejected:** the conventional layer layout (`internal/{api,service,store}`); layer sub-packages per
feature, which keep compiler enforcement but triple the package count and force interface plumbing
inside every feature.

### D-015 — The details views may call TMDB: live for untracked, bounded staleness for tracked

The line is drawn at **tracking**. An untracked view is served live and stores nothing. Tracking
creates the row and downloads the whole media set. A tracked view is served from its snapshot,
refreshed when older than two days, and served stale when the refresh fails. Movies, shows and
seasons behave identically; an episode view is a projection of its season's.

**Why:** the details page must work for a search result the user is still deciding on, and storing
every result is forbidden (§5). The page a user cares about surviving an outage is one they tracked.

**The one write a view may cause:** a *tracked* show whose season has no row yet — TMDB added it —
gets that season materialised, so the asset set and the mark path can see it. Existing seasons are
not re-fetched on a show view; that would cost a call per season every two days. This is why
`seasons.show_id` is `NOT NULL`: a season exists only if its show is tracked, and relaxing the
column is how materialise-on-view would come back.

**Accepted costs:** the refresh is a `GET` that performs an idempotent catalog upsert; an untracked
view is a fresh round-trip every time and is not outage-proof.

**Rejected:** materialising the row on first view — it made a `GET` grow the catalog from mere
browsing and left orphan rows that nothing collected, seasons included. Never refreshing (snapshots
fossilise). Refreshing in the background after serving stale (a second worker and a two-request
experience). Storing search results wholesale.

### D-016 — The schema baseline is frozen; migrations are append-only

`0001_init.sql` has been immutable since v1.0.0. Every schema change is a new numbered file, one
logical change each.

**Why:** from the first deployed release a database exists that cannot be recreated. Before it, the
schema was one editable document, which is why the baseline reads as a whole rather than as a chain
of early wrong guesses. Two mechanisms enforce the freeze instead of prose: a hook that blocks edits
to applied migrations, and a checksum per applied file that **fails startup** on a mismatch — without
it an edited migration is silently skipped, leaving a database that reports itself fully migrated.

**Rejected:** a plain `schema.sql` applied at startup, which throws away the machinery release
needs on day one.

### D-017 — Video thumbnails are proxied from YouTube, not hot-linked

TMDB lists a video by its YouTube id and hosts no frame of it. sofalog fetches the frame once and
serves it from its own cache.

**Why:** it keeps the two rules that matter — no provider URL ever reaches the client, and no render
path waits on a provider — while the media section still looks like one. YouTube is an image source
here, not a metadata provider, so D-002's argument about a second source of truth is not reopened.
One size only: YouTube has no reliable second 16:9 variant.

**Rejected:** hot-linking (a request to Google from every viewer's browser on every details page —
the exact leak a self-hosted tracker exists to avoid); no thumbnail (a media gallery whose largest
tab shows no images); embedding the player (hot-linking plus an iframe and a third-party script); a
YouTube Data API key (a key and a quota to obtain nothing); using the item's backdrop as each
video's image (implies the frame is from that video).

### Rejected stack alternatives

| Option | Why rejected |
|---|---|
| Angular / heavy SPA + separate API containers | 3–5× the complexity for a CRUD app, with no resource benefit at this scale |
| htmx server-rendered UI | A good technical fit, but an SPA guarantees the public API is complete, because the UI has to use it |
| Flutter Web | Canvas rendering: heavy load and poor web-native behaviour |
| Next.js | The heaviest option (Node runtime, 150–300+ MB RAM) — against the minimal-resource goal |
| Quarkus / Spring Boot (native) | Viable, but Go fits the self-hosted ecosystem and was a learning goal |
| Stateless JWT auth | Unnecessary on a single server; sessions are simpler and revocable |
| nginx in front | Go serves static files fine; Caddy is there only for automatic TLS |

### D-018 — Configuring OIDC disables local authentication entirely

**Why:** the point of single sign-on is that credentials live in exactly one place and are revoked
in one place. A password that still works beside the IdP is a second, unaudited way in that
survives an account being disabled centrally. For the same reason a **partial** OIDC configuration
is a startup error: a typo in the issuer must not quietly leave password login open.

**Consequence:** an account links to an identity by **verified** email only. An unverified address
never links — it would let anyone who can set their own email at the IdP seize an account.

**Rejected:** a break-glass local admin for IdP outages. It restores the standing password surface
in the highest-privilege account; recovery from a bad setting is to fix the environment and restart.

### D-019 — The email is the identity; the display name is only a label

**Why:** one identifier shared by both auth modes removes a class of reconciliation. With a
username as the local credential and the email as the OIDC key, the two paths could disagree about
who an account belonged to, and provisioning had to manufacture a unique username from a claim. The
label is deliberately **not** unique — two people in a household may both be "Alice" — and an empty
one falls back in the client, so "never set" stays distinguishable from "chose their address".

**Rejected:** keeping `username` as an optional display field. It reads as an identifier and invites
code to authenticate against it again.

### D-020 — Seasons are not rateable

**Why:** a season is a packaging unit, not a work. The show is what a person has an opinion about
and the episode is where it gets specific; a third control would produce a value nobody sorts,
filters or averages by. The season page shows the **average of the user's episode ratings** instead,
which reads as a decision where a missing control would read as an oversight. TMDB has no season
rating either, so the mirror (D-029) stays symmetric.

**The `CHECK` keeps the value** and the service refuses it: narrowing a `CHECK` cannot be undone on
SQLite, while lifting a service refusal is one line.

### D-021 — Owned copies are per-user, and per-season for shows

A copy is one row per user, target and kind. The writable targets are a movie and a season; "show"
is only a fan-out scope.

**Why per season:** a show is not itself "owned on DVD" — its discs are, and season 1 on DVD beside
season 2 on Jellyfin is the normal case. The show page therefore reports coverage, because a boolean
would have to lie about partial sets. Specials never ride a show-level action. An episode page shows
its season's copies read-only: "do I have this?" is asked at the episode and answered one level up.

**Why a tracking action and a reference:** "I own this" is the strongest claim of interest there is.

**The `CHECK` lists the six kinds** and keeps the unwritable target types (D-020's pattern). A new
kind is a table-rebuild migration, accepted: an open text column would trade one future migration
for permanently unvalidated data.

**Rejected:** a show-level row beside the per-season rows — two granularities of one fact must be
reconciled everywhere they are read, and only the per-season form can express both cases.

### D-022 — Online providers ride the item snapshot; region is server config

"Where to watch" comes from the watch-provider data TMDB returns with the item itself.

**Why:**
- **It rides the existing call**, so it is not a new call site and renders with TMDB down. The cost
  is freshness bounded by the snapshot's age — a stale "Netflix" is a far smaller failure than a
  page that cannot render offline.
- **The stored body is pruned to one country**, with a marker saying which. TMDB returns every
  country at once — about 45% of the whole response to render one. The marker is what makes a
  changed region self-healing: an empty section alone cannot tell "nothing listed here" from
  "pruned to somewhere else".
- **The region is server-wide**: one household is one country in the overwhelming case.
- **"No listing to read" and "TMDB named nobody" stay distinct**, as a nullable field. Asserting an
  unavailability nobody checked is the kind of confident wrongness a local-first app cannot afford.
- **Provider logos go to the cache, not the item's assets**: they are branding that changes weekly,
  and the asset reconciler deletes whatever an item's desired set does not name.

**Rejected:** fetching providers live on render (exactly the call §5 forbids); a `watch_providers`
table (a snapshot of somebody else's data, read in one place, keyed by nothing sofalog owns).

### D-023 — A Ticket Box dump is imported from a file

Ticket Box is the author's own Trakt client; its backup is the record a first-time user already
holds.

**Why:**
- **A file, never Trakt's API** — no client, no credential, no further provider.
- **One schema version, decoded strictly.** The version number *is* the compatibility mechanism, so
  an unknown field is a shape change that should bump it, not slip through.
- **Replace, scoped to titles the file has watches for.** Two sources that disagree about when a
  viewing happened have no reconciliation the app can defend, and the dump is the older, richer
  record. A title the file only rates keeps its watches: a rating names no viewing. This is also
  what makes running the same file twice a no-op.
- **Skip and report, never fail.** A ten-thousand-row import that aborted on its first season
  rating would be useless. After three consecutive provider outages the run stops asking TMDB and
  still imports what is already local.
- **One transaction per title, materialisation outside it**: under WAL the single writer must not
  be held across network calls.
- **An in-memory job.** Resuming is the hard part of a durable job, and replace semantics already
  make the next run converge, so a restart loses the progress display and nothing else.
- **Episodes resolve by their own TMDB id first, then by position**, because TMDB renumbers.

**Rejected:** a Trakt API lookup to resolve old files (a rate-limited provider added for one
purpose); merge-and-dedupe heuristics; a durable job table and a cancel route.

### D-024 — Similar titles ride the item snapshot

The "Similar" rail is TMDB's **recommendations**, appended to the item's own details call and
stored with it.

**Why:** like D-022 it costs no new call site and renders with TMDB down. `recommendations` rather
than `similar`: the latter matches keywords and is noisy, the former is built from what people watch
together and is what TMDB's own pages show. Every entry is a foreign title — it gains no catalog
row, and its poster goes to the cache. The library marks on each card are joined on read and never
stored in the snapshot. Movies and shows only: TMDB publishes none for seasons or episodes.

**Rejected:** a live route on render; materialising recommended titles or giving them a table.

### D-025 — Two refresh jobs, split by current interest, driven by the row timestamp

An **active** job (weekly by default) covers everything on anyone's watchlist or favorites plus
every followed show still in production. An **archive** job (quarterly) covers watched movies and
followed shows that have ended.

**Why:**
- **Two cadences**: what someone is waiting for changes weekly; what they have finished with changes
  only in artwork and streaming listings.
- **The watchlist and favorites always win**: those are where a user says "I am still interested".
- **Production status, not the user's status, splits shows**: a show you finished that is still
  running gets new episodes, which is exactly what the calendar exists to surface. Read across all
  users, so one user dropping a show does not starve another's calendar.
- **Ended shows are still refreshed**: revivals and late specials happen.
- **The row's own `fetched_at` is the schedule.** No last-run table: a restart or a week of downtime
  self-heals on the first tick, and a page view that refreshed an item simply postpones it.
- **Open seasons only**: re-fetching every season of a twenty-season show would cost twenty-one
  calls a week to learn nothing.
- **An episode that aired since the snapshot refreshes its show at once**: air day is when a stale
  snapshot is most visible.
- **Failure keeps the snapshot**; a title TMDB removed keeps its row, because the log may reference
  it.

**Rejected:** a last-run table; per-user selection (the catalog is shared, so an item is due once);
re-fetching every season; a recency window on watched movies; a stored "next air date" on the show
(the episode rows already hold every date).

### D-026 — The upcoming calendar is a dated grid over followed and watchlisted items

Unwatched, dated, non-special episodes of shows the user follows or has watchlisted, plus unreleased
movies on the watchlist.

**Why:**
- **Watchlisted items are in**: "when does this begin?" is exactly what a calendar is for.
- **Dropped wins over the watchlist**: a list row does not override an explicit "I gave up".
- **Today is in** — it is the most useful entry — and leaves when marked. That overlaps the aired
  predicate by one day on purpose: one decides completion, the other display (D-012).
- **The window starts on the user's day** (D-038).
- **The API is flat and ordered in SQL; the client only folds** a same-day run of one season into
  one card. Grouping is presentation.
- **A poster grid with the date on each card**, not a month grid: a month grid spends most of its
  cells on empty days and collapses on a phone.

**Rejected:** a month grid; day sections with a heading over each (a single-card day is a bar and
one poster); server-side grouping; merging two per-kind queries in Go (the ordering rule would live
in two languages, which disagree on non-ASCII case); a "date TBA" tail (Up Next already shows
undated episodes); starting tomorrow; a UTC-only window.

### D-027 — The person page is always live and never a catalog row

**Why:** a person is not a library item — nothing is tracked, so nothing can go stale and there is
nothing to store. "No provider call on a render path" was always about pages over *existing local
data*, and a person page has none. TMDB being down is a 503 there and the library is untouched. The
one local part is the marking of credits the library holds, by a join on TMDB id.

Cast credits only, one card per title. Two marks are kept apart: *watched* (a show: completed) and
*in history* (a show: any episode), which differ exactly for a show started and not finished.

**Rejected:** a `people` table or stored snapshot — rows nothing tracks and no sweep would collect.

### D-028 — Matching watchlists is opt-in and only ever shows the overlap with your own list

A household picks a film together more often than alone. The watchlist's matching filter narrows
your grid to what every picked user has also listed.

**Why it stays narrow** — this is the product's one cross-user read:
- **Consent is the account's own switch.** Not even an admin can set it: consent is not given on
  someone's behalf.
- **Only the overlap travels, and it is your own state.** Every entry returned is on *your* list.
  What leaks is "this consenting user also wants a thing you already want", and nothing else.
- **The consent check is in the SQL**, so an opted-out id matches nothing even if a caller bypasses
  the picker. The service also refuses such an id, so a user who switched sharing off surfaces as
  an error rather than as "nothing in common".
- **The peer list is id and label, never an email.**
- **All of them, not any of them**: three people choosing a film need what all three want.

**Rejected:** showing another user's whole list (that is sharing); union semantics; an admin-set
flag; a per-pair sharing table (one switch is the setting nobody in a household would vary).

### D-029 — Ratings and lists push one way to the user's own TMDB account

**Why:** typing the same rating twice is the chore that makes one of two lists go stale. It is the
product's one write to a provider, and these rules keep it from bending the local-first thesis:

- **The link is the consent, per user**, given on TMDB's own approval page.
- **The outbox fills in the local transaction and drains in the background.** No request and no
  render waits on TMDB; an outage defers a push and never fails a rating. The guard is in the SQL,
  so an unlinked user writes nothing even if a caller forgot to ask.
- **One row per kind and target, holding the current intent**, so a newer rating replaces a pending
  one instead of queueing behind it.
- **Local is authoritative; nothing is read back** after the setup. Two masters is exactly what
  this refuses.
- **A refused session marks the link broken rather than removing it**, or "why did it unlink
  itself" would be unanswerable.
- **Unlinking leaves TMDB alone**: it is the user's account.
- **The session id is a secret** like the application key: never in a response, never logged.

**Rejected:** reading TMDB back as an ongoing sync; pushing inline in the rating request (a rating
would wait on a provider and fail with it); one server-wide TMDB account; asking per action whether
a change should reach TMDB; mirroring the watch history (TMDB has no watch log).

### D-030 — Favorites are a third independent axis

A table of its own, the watchlist's shape exactly.

**Why:**
- **Not a status** (D-011's argument) **and not a flag on the watchlist row**: a favorite you have
  already seen has no watchlist row to hang on, and clearing a watchlist row must not take the
  favorite with it.
- **A tracking action and a reference**: "this one matters to me" is at least as strong as "I want
  to watch this".
- **On the active refresh cadence** (D-025): favorites are the titles a user returns to.
- **Mirrored to TMDB** (D-029), which has a favorites list of the same shape.
- **Not on the upcoming calendar**: favorites are about keeping titles, not waiting for them.

The watchlist and favorites pages share their entry, card and sorting code, so the two cannot drift.

**Rejected:** "rated 10 = favorite" (a rating is quality, a favorite is attachment — people love
films they would rate a 6); per-season or per-episode favorites.

### D-031 — retired

Withdrawn with the books component (D-035). It explained why the books library was shared.

### D-032 — retired

Withdrawn with the books component (D-035). It guaranteed a book was never re-fetched.

### D-033 — The Jellyfin tile mirrors the household's server when one is configured

When a Jellyfin server is configured, a background scan decides the `jellyfin` copy kind for every
user, from what the server actually holds.

**Why:**
- **One server, one shared answer.** "It is on Jellyfin" is a fact about that server, identical for
  every account, so it is stored once in a shared table, not per user.
- **The scan owns the kind while configured.** Hand-set rows are ignored and writes refused. Two
  sources of truth for one tile, or a tile that lies until the next scan, were the alternatives.
- **A pure read and a local join, never a tracking action.** It matches by the TMDB id Jellyfin's
  own metadata carries, never calls TMDB and never adds an item. Its rows are not a reference
  (D-008): the server's contents are not a user's interest.
- **A season is "on Jellyfin" once any episode is**, and the tile changes colour when that is not
  all of it. "On Jellyfin" must never quietly mean "some of it".
- **Presence, never playback** — so §9's exclusion of scrobbling stands.
- A half-set URL/key pair is a startup error, because it looks exactly like "not configured" and
  would silently never scan.

**Rejected:** writing the answer as per-user copy rows (one fact stored N times, and a scan-written
row would be a claim of interest nobody made); per-user Jellyfin links (a second secret store for a
household with one server); matching live on render or at track time; IMDb id as a fallback match.

### D-034 — The trending and popular lists are always live and never a catalog row

D-027's rule applied to a list.

**Why:** there is no local data for these lists to be over, so there is nothing to store, refresh
or serve stale. TMDB being down empties the Discover page and nothing in the library.

- **Entries are marked against the library locally**, by the same join the person page uses.
- **Paging is TMDB's own.**
- **Trending takes no filters**, because TMDB offers none on that list: filtering twenty rows after
  the fetch would thin every page. The Popular tab is the filtered view, and every filter there
  travels to TMDB so a page stays full.
- **The streaming filter is the one request that sends the watch region to TMDB** (D-022 keeps it
  out of every other one). A filter has no stored body to pick a country from.
- **Posters ride the cache**, never an item's assets: every entry is a foreign title.

**Rejected:** a shared cache with stale-serve (a new pattern for a page opened a few times a day);
a provider-backed rail on Up Next (the home page must never wait on a provider or show a 503);
filtering trending rows after the fetch; TMDB's region-dependent "now playing" lists; a `rank` field
(position is presentation).

### D-035 — Books are withdrawn from scope

The product tracks video and games only. A books component existed in the design and was removed
outright; nothing of it remains in the code, the schema or the API.

**Why removed rather than hidden:** code that owns tables and API schemas is maintained code whether
or not a link points at it. A component is either in the product or not.

D-031 and D-032 are retired with their ids kept, and M3 keeps its slot in §8 so the later
milestones keep their numbers. If books return, they return as a new decision and a new slice.

**Rejected:** keeping the code behind a flag; keeping empty tables "for later".

### D-036 — The TMDB link is followed by a one-time setup: pull, push or skip per kind

Linking queues nothing. A setup step then asks, for each of ratings, watchlist and favorites:
pull, push or skip, and whether to keep that kind in sync.

**Why:** a user usually arrives with years of lists on TMDB, and often a library here too. An
unconditional push could neither bring TMDB's lists in nor leave one kind alone.

- **Pull is a one-time import, never a channel.** D-029's "local is authoritative" holds from the
  moment it finishes.
- **A pulled rating overwrites; a pulled listing only adds.** Choosing Pull is the answer to the
  conflict, and nothing local is removed, so an interrupted pull converges when run again.
- **Pulled writes never queue a push** — that would be a loop.
- **Push ignores the switch**: "send what I have, then stop" is a legitimate choice.
- **The switches govern future writes only.** Turning one on backfills nothing; turning one off
  drops that kind's pending rows at once, so "off" means off.
- **Nothing queues before the setup**, so a rating given in between is not sent behind the user's
  back.
- **The setup is marked done when its work finished**, so a failed or interrupted pull leaves the
  panel showing to be run again.
- **Re-linking the same account keeps the answers; a different account resets them.**

**Rejected:** continuous two-way sync; a per-item conflict prompt (a library of thousands cannot be
asked one by one); a "pull again" button (unlink and link is the redo).

### D-037 — One package per feature inside a component, one `common`, no sibling imports

**Why:** as one Go package the video component had grown to about 150 files around a single service
struct; finding "everything about Up Next" meant scanning a flat list.

- **A feature imports only `common`.** Anything two features need moves there, which makes import
  cycles impossible by construction and is checked by one grep.
- **A feature that needs another's *behaviour* is handed it through interfaces** filled by the
  wiring. Moving the functions into `common` would have emptied four features to serve a fifth.
- **`common.Core` holds the dependencies and the shared catalog operations**, and every feature's
  service embeds it, so code reads the same in every package.
- **The cost is Go's export rule**: some two hundred shared names became exported. Accepted — the
  contract is `/api/v1`, so an exported name promises nothing outside the module (D-014).

**Rejected:** letting features import each other where convenient (the first cycle forces the same
move into `common` anyway, later and under pressure); layer sub-packages (D-014).

### D-038 — Every instant is stored in UTC; every day is measured in the user's zone

Each user has one time zone — their own choice, else the server's default — and it decides both
what the server computes and what the client renders.

**Why:** with the server's "today" in UTC and the browser rendering in the device's zone, an episode
dated today counted as unaired for hours east of Greenwich, "mark on air dates" stamped the evening
before to the west, and a page could disagree with the server's own counts near midnight.

- **One definition of a user's day on the server**, feeding everything that asks "has this aired",
  "where does the calendar start" or "which month is this".
- **One module on the client** renders every instant in that zone.
- **The setting is the account's own**, like D-028's consent: it moves that account's day.
- **Day arithmetic left SQL.** "Midnight on this date in this zone" depends on the date (DST), which
  no portable SQL can compute.
- **The zone database is embedded**, so a zone name never depends on the host.

**Rejected:** the device's zone as the default (the server needs a zone for its own decisions, and
two answers is the bug being fixed); `TZ` as the variable name (Go reads it into its local zone,
which nothing here may consult); storing local times or offsets (ordering is a plain string
comparison only while everything is UTC).

### D-039 — Statistics are a read-only projection of your own log, computed on the server in your zone

**Why allowed at all:** statistics usually arrive with social features, which is why §9 excludes
those. The rule that protects against it stays: **a number is only ever about your own state**.

- **The server computes, the page renders**: hours, streaks, verdicts and tie-breaks have one
  definition, with tests.
- **Nothing is stored**: recomputing from the log on every view is cheaper than a counter that can
  drift (D-010).
- **One request answers every section**, so sections cannot disagree about the period.
- **Buckets are measured in the user's zone** and therefore computed in Go, not SQL (D-038).
- **Never a provider call**: "you vs the crowd" reads TMDB's averages out of stored snapshots.

**Rejected:** cached or materialised counters; one endpoint per section; bucketing in SQL (no
portable zone arithmetic) or in the client (two definitions of "today"); any comparison across
accounts.

### D-040 — The Android app is a local-first client: standalone, or an outbox and a snapshot against a server that stays the source of truth

§10 describes the design. The reasons behind it:

- **The device never merges.** It sends commands and replaces its state with the server's snapshot.
  A deletion made elsewhere is simply absent from the next snapshot; a conflict is settled by the
  server having applied commands in arrival order. This is how the app is offline-capable without
  D-004's merge problem.
- **The device fetches its own catalog from TMDB**, linked or not: one code path, and it survives
  the server being unreachable. The cost is that domain rules exist in two languages, held together
  by shared fixtures.
- **The server's TMDB key never reaches a client.** A built-in app key is extractable like any
  TMDB app's, and that is accepted; the household's key is not exposed by it. The OMDb key is the
  one exception, on the user's explicit yes — accepted for a household server.
- **Commands carry instants and are recorded with their outcome**, because a dated watch always
  inserts (D-009): without the record, a batch retried after a lost response would double the log.
- **A failure holds back one title, never the batch**, including a failure nobody planned for. The
  app sends its queue oldest first, so a batch that failed as a whole would be re-sent unchanged and
  one bad command would block every later write forever.
- **Waiting is preferred to refusing** — for clock skew, and for an episode the server does not list
  yet. A refusal is recorded, the app drops the write, and the next snapshot erases it from the
  phone: the user loses something they did. A wait costs nothing.
- **The revision is a hash of the snapshot, opaque to the app.** A stored counter would be cheaper
  to read, but every writer of user state, present and future, would have to bump it, and one
  forgotten bump is a phone that silently stops updating.
- **A linked library is uploaded as a file, not as commands.** A library restored from the same
  file on both sides — the likeliest way to arrive at linking with both sides full — would have
  every watch doubled by commands. A file that wins per title converges.
- **While linked the device's own TMDB link is inert.** A device can mirror only its own writes, so
  the account would hold half the library; two sides both believing the job theirs send everything
  twice; and the device's link may be to a different TMDB account.
- **Plain `http://` is accepted with a warning**: a home server on a LAN address usually has no
  certificate, and requiring one would shut out the setup linked mode exists for.

**Rejected:**
- A thin client of the API — it cannot serve a user with no server and is dead off the home network.
- Two-way sync with tombstones and per-row timestamps — the merge problem, bought to avoid
  downloading a snapshot well under a megabyte.
- Serving the app its catalog and artwork from the server — a second code path that fails exactly
  when the server is unreachable.
- A bulk-mark command that the server re-evaluates — its catalog and its "today" are not the
  phone's.
- Clamping a future instant to the server's clock — the two databases then hold different rows.
- Requiring `https://` to pair.
- Pairing by QR code — scanning needs a library, and the one Android ships needs Google services.
- A link carrying the token itself — it is delivered to whichever app registered the scheme.
- A short typed pairing code — it needs a guessable public route and so a rate limit.
- Background sync — a battery and permissions cost for state the user only sees with the app open.
- A shared-logic module (Kotlin Multiplatform) to avoid duplicated rules — the server is Go, and
  fixtures hold the two together at a fraction of the machinery.

### D-041 — IMDb scores on the Android app come from OMDb, with the user's own key

**Why the user's own key:** OMDb's free key allows 1,000 requests a day *per key*. A key built into
the app would be shared by every install and spent by the first few. The key is optional, so the
app is complete without it. A linked app may take the server's key instead, on the user's yes
(D-040).

- **A score is fetched only when its page is on screen** and kept for a day — never from the
  refresh, a list or a loop. The daily limit is the reason.
- **"IMDb has no score" is stored too**, so it is not asked again on every view.
- **An episode is looked up by its show's IMDb id plus its numbers.** Where TMDB and IMDb number a
  show differently the score can be missing or a neighbour's; accepted.
- **The key is a secret**: encrypted, outside the database, in no backup. Removing it forgets what
  it fetched.

**Rejected:** a built-in key; fetching scores during the catalog refresh (a few hundred titles would
spend the day's limit in one tick); scraping IMDb.

### D-042 — IMDb scores on the web app come from OMDb, with one server-wide key and a shared cache

**Why not the app's model:** a server already has an operator who holds its other keys. A
per-account key would be a secret per user to store, to serve a household that shares its titles
anyway. A score is a fact about a title, not a user, so one cache serves everyone.

- **Its own request, beside the details request** — the details views never wait on OMDb.
- **One day of staleness, fetched on view only.** Never on a schedule, in a list or in a loop.
- **It never fails the page.** An outage, a spent limit or a refused key serves the cached answer
  or an empty one. The score is decoration on a page that is otherwise complete.
- **Any signed-in account may ask**, with an id the client supplies. That an account could spend the
  day's requests is accepted for a household server, bounded by the id's shape and the cache.

**Rejected:** per-account keys; putting the score on the details response; refreshing scores in the
scheduled job; a 503 when OMDb is down.

### D-043 — The backup file is one document, written and restored by both the web and the Android app

**Why:** a web user could neither keep a copy of their own library nor move a phone's backup onto a
server without linking. A per-user file is also the only way one account's state moves to another
account or server — restoring the data volume moves everyone at once.

- **One format, two writers**, held together by a shared fixture. The server writes no field the
  app's strict reader does not define.
- **The restore is the same importer a linked device uses.**
- **It holds no secret and no settings**, and it is not the export archive (§5).

**Rejected:** building the file in the browser (a third copy of the format to keep in step); a
web-only format (two files to restore is the problem being solved).

### D-044 — The web app can delete a user's library, and the server says nothing to TMDB about it

**Why:** the only whole-user removal was an admin deleting the account, which a user cannot do to
themselves and which takes the sign-in with it. Restoring a backup never removes a title the file
does not name, so there was no way back to an empty library.

- **Nothing is deleted on TMDB** — D-029's unlink rule: the account is the user's.
- **The catalog and its artwork stay**: they are shared.
- **The account stays**, with its devices and its record of applied device commands — which must
  outlive the delete so a command a phone re-sends is acknowledged, not applied twice.
- **A paired phone is emptied with no new protocol**: the empty library is just a new snapshot.
- **Refused while a file import or the TMDB setup pull runs**: a delete beside one would be half
  undone.
- **A session only.** A device token cannot call it, so a batch of commands can never end in one.
- **"Delete everything" is deliberately not one transaction**: every step is idempotent, so a
  failure midway is finished by pressing the button again.

**Rejected:** pushing removals to TMDB (one click emptying an account sofalog does not own, with no
undo); self-service account deletion (under OIDC the next sign-in provisions it again, and the last
local admin could lock the server); a tombstone that makes a phone drop queued commands.

### D-045 — A Trakt export archive restores a whole Trakt account, from a file

**Why:** D-023's reasoning, for far more people: a decade of viewings is not re-marked by hand, and
reading a file the user already downloaded makes sofalog no more dependent on Trakt than reading a
spreadsheet would.

- **A file, never Trakt's API.**
- **The decode is lenient**, unlike the other two imports: the format is Trakt's, with no version
  number guarding it. But a file of the export that is not the list it should be refuses the whole
  export — an unread history page would read as "never watched".
- **Two modes, asked first.** Merge is the default because it cannot lose what Trakt does not know.
- **Owned copies are not the export's to state**: merge keeps them. Trakt's collection says a title
  is owned, not on what, so it is not imported as copies.
- **Hidden from progress is Trakt's drop**, but only for a show the export has a watch for: a show
  nobody started cannot be dropped.
- **Trakt's `action` is the `watch_type`**: the three labels are the same three.
- **A device may start it, overwrite included**: it is one request the user confirmed on the phone,
  not a queued command, which is what D-044's session-only rule guards.
- The archive is size-limited and nothing unrecognised in it is opened.

**Rejected:** a Trakt API import; unzipping in the browser (a second reader of the format);
Ticket Box's "replace only where there are watches" rule (an export is the whole account, so a row
Trakt no longer has is stale, not missing); a mode that only adds (run twice, it doubles the log).

### D-046 — "For you" ranks the recommendations already stored with your own titles

**Why:** Trending and Popular are the same for everyone. The one personal signal the server holds
is the user's own state, and the one list of related titles it holds is TMDB's per-title
recommendations (D-024). Counting those across a library gives a ranking that improves as the
library grows, renders with TMDB down, and can say *why* each title is there.

- **No provider call, nothing stored.** The lists are as fresh as the refresh jobs keep them.
- **Every title the user has touched is a seed, weighted by how much they liked it**: a high rating
  or a favorite counts most, a low rating or a drop counts against. Weights fade with time.
- **A candidate's score is the sum over the seeds recommending it**, higher for entries nearer the
  top of a seed's list. Nothing the user has already touched is listed.
- **Each entry names the titles it comes from.**
- **The rule exists in Go and Kotlin**, held together by a fixture.

**Rejected:** a live TMDB call per seed, or TMDB's per-account recommendations (new call sites);
pooling other household accounts (the cross-account comparison §9 rules out); matching on genres or
cast (noisier than co-watching lists); storing the ranking (it would go stale on every watch).

### D-047 — The Android app's TMDB key is a public one in the source, and a user can bring their own

**Why:** a build from the public source alone — as F-Droid's is — can only carry a key that is
public. A key made for that purpose keeps every other key out of the repository. A public key can be
abused and TMDB may end its access, which would stop search and refresh on every install sharing it;
the user's own key is the way out that needs no new release.

- **The committed key is made for the app alone**, never the server's.
- **The user's key wins and never falls back silently**: when TMDB refuses it, the app says so.
- **It is kept as the OMDb key is** (D-041) and is never sent to a linked server.

**Rejected:** hiding the key by encoding it or keeping it only in a build recipe (as public as the
source); shipping with no key (every new user would need a TMDB account before the first search); a
proxy that holds the key (a service to run, and it would see what every user looks up).

### D-048 — Custom lists are the user's own named lists, each with one stored order

Two per-user tables: the lists (name, description, order) and their items (a movie or a show, the
date it was added, a position). The built-in lists stay what they are — the watchlist and the
favorites are axes with their own rules, the dropped list a view — and custom lists come after them.

**Why:**
- **A tracking action and a reference**, like the watchlist: adding an untracked title brings it
  into the library, and a title that is only on a custom list is kept.
- **The order belongs to the list, not to the page**: a ranking or a watch order is part of what
  the list is, so it is stored, shown at the top of the list, and the same on every device.
- **"By rating" is the user's own rating**, unrated titles last: a personal list is ranked by its
  owner, and the TMDB score lives only in a stored snapshot, where the database cannot sort by it.
- **A custom order is a position per item**, rewritten by a reorder; a new item goes last.
- **Never mirrored to TMDB, never on the faster refresh cadence, not on the upcoming calendar**:
  a list is the user's own arrangement and says nothing about waiting for a title.
- **Linked devices address a list by an id the creating side made up** (D-040: nothing on the wire
  is a local id). List changes are commands like any other write; the snapshot and the backup file
  carry the lists, and each title's memberships travel with that title. The backup file's schema
  version is 2; both readers still take version 1.
- **"Delete movies and shows" (D-044) deletes the custom lists too**: they are part of the library.

**Rejected:** generalising the watchlist and favorites into rows of the same table (they carry a
TMDB mirror and a refresh cadence a custom list must not); sorting chosen per visit (a list's order
would then differ between the web and the phone); seasons and episodes as items (a list names
titles, as the watchlist does); sharing a list with another account (§9).

### D-049 — The Android app is built two ways: a plain APK with no Google service, and a Google Play build that may take a donation

**Why:** Google Play only lets an app take money for itself through its own billing library, which
is a Google service; the plain APK is for phones without them, and F-Droid builds nothing that
depends on one. One source with two builds keeps both: the Google dependency exists only in the
Play build.

- **The billing library is the only Google service, and only in the Play build.** No analytics,
  crash reporting, sign-in, in-app updates or reviews, maps or any other Google library, in either
  build.
- **A donation unlocks nothing.** No feature, no badge, no reminder: both builds do the same.
- **Everything else is shared.** The two builds differ in how "Buy me a coffee" is answered and in
  nothing a user's data touches; a backup file, a link to a server and the outbox are the same.
- **The server and the web app know nothing about it**: no payment state, no account flag.

**Rejected:** two applications or two repositories (two things to release and keep alike); taking
the donation through a web page from the Play build (Play's payments policy); a paid tier (the
product is free, and a linked server would then have to know who paid).
