# sofalog — Specification

The single source of truth for **sofalog**, a self-hosted, multi-user media tracker for watched
movies & TV episodes and games.

Everything here is settled. Where a rule is surprising or its alternative looks obviously better,
the reasoning is in [Appendix A](#appendix-a--why-these-decisions) under a stable `D-00x` id.
`CLAUDE.md` carries the subset of these rules that must be enforced on every change.

> **Maintaining this file** (about the document, not the product): it is deliberately one file.
> When any *single* component section — [§6](#6-movies--tv), [§7](#7-games) — grows
> past roughly 150 lines, split **that one** out to `docs/spec/<component>.md` and link it from the
> Contents. Do not split both preemptively; at ~60 lines each they do not earn separate files.
> The cross-cutting sections ([§4](#4-data-model), [§5](#5-local-first-data-ownership),
> [Appendix A](#appendix-a--why-these-decisions)) stay here regardless — they apply to both
> components identically and have no per-component split.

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
- [Appendix A — Why these decisions](#appendix-a--why-these-decisions)

---

## 1. Overview

### Goals & constraints

- **Simple structure** — minimal moving parts, easy to understand and maintain
- **Minimal resource usage** — must run comfortably on a home server / NAS / small VPS
- **Multi-user** — with proper authentication
- **Self-hosted via Docker** — single-command deployment
- **Open source** — clean, documented API so the community can build alternative UIs and clients
- **PWA** — installable on mobile devices
- **Proxy-friendly** — must work correctly behind a reverse proxy (Caddy, nginx, Traefik, NPM…),
  the typical self-hosted setup

### Two components, split by media domain

Each is deliberately kept separate — its own metadata provider, its own fields, its own progress
model, its own screens. Each should read as an independently shippable feature.

| # | Component | Provider | Core idea |
|---|---|---|---|
| 1 | Movies & TV | TMDB | Watch tracking, down to the individual episode |
| 2 | Games | Steam | Owned collection, hours played, achievements |

### Guiding principle: your data lives on your server

The app is **local-first**. Every piece of data a tracked item needs in order to be displayed — full
text metadata *and* every related image — is downloaded and stored on the server's own volume.
External providers are used to *discover and enrich*, never as a runtime dependency for showing what
you already track.

The reason is durability: if a provider changes its API, revokes a key, paywalls its images or
disappears entirely, **your library still works and still looks complete**. The full rules are in
[§5](#5-local-first-data-ownership) and apply to both components equally.

---

## 2. Stack

| Layer | Choice | Notes |
|---|---|---|
| Backend language | **Go** | Single static binary, ~20 MB idle RAM, tiny Docker image. Also a deliberate learning goal. |
| Database | **SQLite (primary)**, PostgreSQL (supported) | SQLite first-class: one file, zero extra containers, WAL mode. Postgres as an optional alternative. |
| API | **Versioned JSON API (`/api/v1/`) with OpenAPI specification** | The API is the first-class product. The spec is published and versioned so third parties can build clients against it. |
| Frontend | **Svelte** (plain Svelte + Vite, SPA mode — *not* SvelteKit) | Built to static files, embedded into the Go binary via `embed.FS`. No Node runtime in production. |
| PWA | Web app manifest + service worker | Network-first caching. Installable on Android/iOS. Requires HTTPS. |
| Authentication | **Local (email + password)** and **OpenID Connect** | Both create the same server-side session cookie. API tokens for third-party clients. |
| Reverse proxy / TLS | **Caddy** | Automatic HTTPS (required for the PWA service worker). Two-line config. |
| Deployment | **Docker / docker-compose** | Two containers: app + Caddy. One volume for the SQLite file and assets. |

Alternatives considered and rejected are in [Appendix A](#rejected-stack-alternatives).

---

## 3. Architecture

### Feature-first structure

Code is organised **per feature**, on both sides, mirroring the two components plus auth. The Go
module lives at `server/` and is named `mbyte.ro/sofalog`; the media components live under
`server/features/`, each split into one package per feature with a `common` package for what the
features share, so imports read `mbyte.ro/sofalog/features/video/upnext`. `auth` stays top-level
next to the shared infrastructure. There is no `internal/` and no `cmd/` — see
[D-014](#d-014--feature-first-packages-no-internal-no-cmd) and
[D-037](#d-037--one-package-per-feature-inside-a-component-one-common-no-sibling-imports).

```
server/                Go module: mbyte.ro/sofalog
  main.go              ← package main: config → open DB → migrate → wire features → serve
  migrations/          ← the baseline schema (append-only from release), embedded and applied at startup
  config/              ← env parsing, fail-fast; the ONLY reader of os.Getenv
  httpx/               ← middleware, error sentinels, the JSON error envelope
  db/                  ← open SQLite/Postgres, pragmas, transactions, migration runner
  provider/            ← shared TMDB / Steam clients
  assets/              ← download queue, path builders, cache pruning, deletion sweep
  auth/                ← FEATURE, kept top-level: users, sessions, login, OIDC, API tokens
  features/
    video/             ← COMPONENT: movies + shows; video.go only wires the features together
      common/          ← what 2+ features share: Core (deps + shared catalog operations),
                         catalog stores, status.go (the status single writer), shared DTOs
      upnext/ upcoming/ history/ watches/ ratings/ lists/ copies/ jellyfin/
      details/ people/ discover/ media/ restore/ tmdbaccount/ refresh/
      stats/ imdb/ devicesync/
                       ← one package per feature; imports common, never a sibling
      videotest/       ← test-only fixtures, imported from _test.go files only
    games/             ← COMPONENT (M4), same shape
  web/                 ← serves the embedded Svelte SPA static build (go:embed of web/dist)
frontend/              Svelte SPA (Vite)
  src/features/        ← auth/ settings/ video/ games/ — routes, components, stores per feature;
                         video/ is split per feature like the Go side (upnext/, lists/, details/, …)
                         with video/common/ for the api module and shared components
  src/lib/             ← shared only: the one fetch client, image helper
androidApp/            Android app (its own Gradle project: Kotlin + Jetpack Compose): video only,
                       local-first with its own database, standalone or linked to a server
                       through /api/v1 (D-040). See androidApp/README.md
fixtures/video-rules/  JSON cases for the rules that exist in both Go and Kotlin (D-040); both
                       test suites run them
```

### Layering inside a feature package

Each Go feature is **one package** (D-037) whose files follow a fixed naming convention. Between
packages the direction is compiler-enforced — a feature imports its component's `common`, never a
sibling. Inside a package the dependency direction handlers → service → store is enforced by
convention and `/verify` greps rather than by package boundaries (D-014):

| File pattern | Role | Rule |
|---|---|---|
| `handlers*.go` | /api/v1 JSON handlers | thin: decode → validate → one service call → encode; no SQL, no domain branching |
| `service*.go` | ALL domain logic | never touches `net/http` or SQL |
| `store*.go` | ALL SQL | the only files containing SQL; every personal-state query filters `user_id` |

- Handlers are **thin** wrappers over the same service functions everywhere.
- The bundled Svelte UI is just the **reference client** of the public API. If a screen needs
  something the API cannot express, the API is what gets fixed.
- The OpenAPI spec is maintained alongside the API and versioned with releases.

### Database

- SQLite with **WAL mode** enabled — handles self-hosted multi-user scale easily.
- SQL stays **portable** across SQLite and Postgres, so Postgres support stays cheap.
- Migrations are checked into the repo, numbered, and applied automatically on startup. Until the
  first deployed release there was exactly **one** — the baseline `0001_init.sql`, edited in place;
  it was frozen at v1.0.0 and migrations are append-only since ([D-016](#d-016--pre-release-the-schema-is-one-editable-baseline-not-a-migration-chain)).
- Schema shape is in [§4](#4-data-model).

### Authentication

- **Local auth**: email + password (argon2id), server-side sessions in a `sessions` table, token
  in an HTTP-only cookie. Instant revocation via `DELETE`. The **email is the identifier**; a
  separate optional `display_name` carries the human label
  ([D-019](#d-019--the-email-is-the-identity-the-display-name-is-only-a-label)).
- **OpenID Connect**: standard authorization-code flow with PKCE (`golang.org/x/oauth2` +
  `github.com/coreos/go-oidc/v3`). After the callback the *same* session cookie is created — OIDC is
  an alternate login method, not a separate auth architecture. **Configuring a provider disables
  local auth entirely** ([D-018](#d-018--configuring-oidc-disables-local-authentication-entirely)):
  login, first-run setup, user creation and password changes all refuse, and accounts attach to an
  identity by **verified email** (or are provisioned on first sign-in). Admin is mapped from an IdP
  group/role claim and re-evaluated on every sign-in.
- **API tokens** (bearer keys) for third-party clients consuming the JSON API — first of all the
  Android app, whose pairing is one
  ([D-040](#d-040--the-android-app-is-a-local-first-client-standalone-or-an-outbox-and-a-snapshot-against-a-server-that-stays-the-source-of-truth)).
  **Built.** A signed-in **session** mints one (`POST /auth/tokens`, with a device name), so it
  works under OIDC where no password exists; `GET /auth/tokens` lists the account's live tokens and
  `DELETE /auth/tokens/{id}` revokes one. Six rules hold them:
  - **Only a hash is stored, never the token.** The secret is `sfl_` + 32 random bytes, returned
    once by the mint; the row keeps its SHA-256 — a fast hash, because the secret is random rather
    than chosen, and equality on it is how a request finds its row.
  - **Sent as `Authorization: Bearer …`, and judged alone.** A request carrying a token never
    falls back to its cookie: an unknown or revoked token is a 401 even beside a valid session.
    **A bearer credential without the `sfl_` prefix is not a token request at all** — it cannot
    be one of ours, and a reverse proxy that signs its users in may forward its own on every
    request, which a blanket 401 would turn into a lockout of the whole app, the SPA shell
    included. It is ignored as if the header were absent and grants nothing.
  - **A token reaches the video API and nothing else under `/api/`** — `/api/v1/video/*`, the
    health probe and its own revoke; every other API route answers 403, enforced in the auth
    middleware. It is an **allow-list**, so a route added later (the games component, an admin
    surface) is closed to tokens until it is put on the list — the fail-closed posture a request
    with no credential already gets. A paired device speaks video only (D-040). **`/api/v1/auth/*`
    is never on it**: one prefix with no exceptions, so a leaked token can not
    mint another, list or revoke tokens, or change the account's password, email or users. The
    one thing it may do to a token is revoke **itself**, through a route outside this prefix —
    **`DELETE /api/v1/token`**, the Android app's unlink (D-040). It takes no id: the token ended
    is the one presented, which the middleware stamped on the request, so no other token is in
    reach; a session presents none and is a 403. It revokes as the web's Revoke does (the row is
    kept and stamped), and a token already revoked from the web in the same instant is still a
    204. `auth` registers it — one of that package's two routes outside `/api/v1/auth/`, both
    under `/api/v1/token`: this self-revoke and the public pairing redemption `POST` (in `publicAPI`).
  - **Two routes answer a token and nothing else**: `GET /video/sync/config`, the linked app's
    configuration read (D-040), and `GET /video/sync/omdb-key`, which hands a device whose user
    chose it the server's OMDb key; both refuse a session with a 403. The middleware stamps the presenting token's id on the request beside the user's;
    that id is how the route knows its caller is a paired device.
  - **Tokens never expire.** The table has no expiry column; `last_used_at` (rewritten at most once
    an hour) is what shows a stale device to revoke by hand.
  - **A password change or reset leaves them alone.** They are a credential of their own, revoked
    one by one — or all at once when the account is deleted, by the foreign key's cascade.
  - **Self only, and at most 20 live tokens per account.** There is no admin bypass and no user id
    in the path; revoking stamps `revoked_at` and keeps the row.

  The mint also answers **`base_url`** — `BASE_URL` itself, never the request's host — so a client
  holding the response knows both halves of a pairing. The SPA's **Devices page**
  (`settings/devices`) is the UI: the list with each device's last use, a two-step Revoke, and a
  mint by hand whose result is shown once as text — the fallback when the browser pairing below
  cannot reach the app.
  - **The Android app pairs through the browser** (D-040), with RFC 7636's S256 code challenge.
    It opens the SPA's approval page, `settings/devices/pair?name=&challenge=&state=`; the
    signed-in user taps Allow, which is **`POST /auth/device-pairings`** (session only, like
    everything under `/auth`) answering a one-time code; the page hands `sofalog://pair?code=&state=`
    back to the app as a link the user taps; the app sends the code and its verifier to
    **`POST /token`** — public, since the app holds no credential yet — and gets the mint's answer.
    The code is single-use (spent by the first attempt, right or wrong), lives five minutes, is
    kept in memory (a restart forgets it), and at most five wait per account. An account already
    at its token limit is refused at the approval, on the page, not at the redemption. The **token never
    travels in a link**; the code does, and it is useless without the verifier, so an app that
    registered the same scheme gains nothing. Every refusal of a code is the same 401. The single
    sign-on login carries the page's query string through its `next`, so the approval page
    survives a sign-in.
- Schema: `users.email` is `NOT NULL UNIQUE` (the identifier), `users.display_name` is nullable and
  **not** unique, `users.password_hash` is **nullable** (an OIDC-only user has no local password),
  `users.match_watchlist` is the [D-028](#d-028--matching-watchlists-is-opt-in-and-only-ever-shows-the-overlap-with-your-own-list) consent flag (`NOT NULL DEFAULT 0`, written only by its
  own account — never by an admin), `users.clock_24h` (`NOT NULL DEFAULT 1`, migration 0005) is
  the account's own 24-hour vs 12-hour clock preference — display only, self-set through
  `PUT /auth/users/{id}/clock-24h`, carried on the session probe and applied by the SPA's
  `src/lib/time.js` to every time of day it renders — plus an
  `oauth_identities` table (`provider`, `provider_user_id`, `user_id`) and an `api_tokens` table.
  All three exist from the **first migration** — see
  [D-007](#d-007--oidc-and-api-tokens-ship-in-m5-but-the-schema-makes-room-in-migration-1), which is
  what let OIDC land early with no migration. API tokens were to ship in M5; they are pulled
  forward as the Android app's device pairing
  ([D-040](#d-040--the-android-app-is-a-local-first-client-standalone-or-an-outbox-and-a-snapshot-against-a-server-that-stays-the-source-of-truth)),
  in that decision's phase 2.
- No JWTs. Server-side sessions are simpler and revocable for a single-server app.

### Frontend & PWA

- Svelte SPA built with Vite; the production build is embedded in the Go binary (`//go:embed`).
- SPA fallback route in Go: unknown paths serve `index.html` so client-side routing survives a
  refresh. A missing `/api/v1/…` route must still return a JSON 404, never `index.html`.
- `manifest.json` (name, icons, `display: standalone`) + a minimal service worker: cache the app
  shell and `/assets/` images, provide an offline fallback page, and **never** cache `/api/v1`
  mutations.
- **The SPA is not an offline-capable client.** No IndexedDB mirror of the library, no client-side
  write queue, no sync or conflict-resolution layer. Mutations require the server. The "works with
  providers down" requirement in [§5](#the-app-works-with-providers-down) is about *provider*
  reachability, not client↔server connectivity — see
  [D-004](#d-004--works-with-providers-down-is-about-providers-not-about-being-offline-capable).
  The Android app is the one client that works offline, and it does so without a merge layer
  ([D-040](#d-040--the-android-app-is-a-local-first-client-standalone-or-an-outbox-and-a-snapshot-against-a-server-that-stays-the-source-of-truth)).
- Dev workflow: `vite dev` proxying `/api` to the Go server; embedding happens only in the
  production build.

### Reverse proxy friendliness

Self-hosted deployments almost always sit behind a reverse proxy — the bundled Caddy, or the user's
existing nginx / Traefik / Nginx Proxy Manager. The app must behave correctly there:

- **Respect `X-Forwarded-*`** (`X-Forwarded-For`, `-Proto`, `-Host`) so client IPs (rate limiting,
  audit logs) and scheme detection (redirects, OIDC callbacks, cookie `Secure`) are correct behind a
  TLS-terminating proxy. **Only trust these headers when the request comes from a configured trusted
  proxy** — otherwise a client can spoof its own IP and defeat rate limiting.
- **Configurable external base URL** (`BASE_URL=https://media.example.com`), used for OIDC redirect
  URIs, absolute links, the PWA manifest and the cookie `Secure` flag. Never guessed from the
  incoming request.
- **Configuration is environment variables.** As a convenience, an optional `.env` file — searched at
  `$ENV_FILE`, then the working directory, then `../` so `cd server && go run .` finds the repo-root
  file `docker compose` also reads — is layered *under* the real environment: a real variable always
  wins, so a container or unit file overrides a stale local file rather than the reverse. The file is
  never committed; a committed `env.example` documents the variables. A missing file is not an error;
  a malformed one is reported alongside every other configuration problem.
- **No assumptions about TLS at the app** — the Go server speaks plain HTTP; HTTPS is the proxy's
  job. Cookie `Secure` follows the `BASE_URL` scheme, not the local listener.
- **Relative asset paths in the SPA build**, so the UI doesn't break behind a proxy. Serving under a
  sub-path (`/media/`) is a nice-to-have; a dedicated (sub)domain is the documented default.
- **Ship example proxy configs** in the docs — Caddy by default, plus nginx and Traefik snippets,
  including WebSocket upgrade headers if live features are added later.

### Deployment

- Multi-stage Dockerfile:
  1. Node stage — build the Svelte `dist/`
  2. Go stage — compile the binary with the embedded frontend
  3. Final stage — minimal `alpine`/`distroless` image (~20–30 MB)
- `docker-compose.yml`: `app` (with a `./data` volume) + `caddy` (TLS termination).
- Provider API keys are server-side configuration only — never in an API response, never in the SPA
  bundle, never logged. The one exception is the OMDb key, which a linked Android app may take,
  on its user's say-so, over a route that answers a device token only
  ([D-040](#d-040--the-android-app-is-a-local-first-client-standalone-or-an-outbox-and-a-snapshot-against-a-server-that-stays-the-source-of-truth)).
  The compose file *names* every variable and takes its value from
  `.env` or the environment; a key is never written into a committed file or baked into an image
  layer. Error strings are part of "never logged": the provider clients redact `api_key` and
  `Bearer` values, because `net/http` puts the full request URL into its transport errors.
- The runtime image must carry `ca-certificates`, or every HTTPS call to a provider fails with an
  x509 error that reads like a permanently unreachable provider.

---

## 4. Data model

### Separate tables per media type

Each media type gets its own table with its own columns — `movies`, `shows`, `seasons`, `episodes`,
`games` — because the two domains barely share fields (episodes vs. achievements).

There is **no** shared `items` table and **no** `media_type` discriminator column. See
[D-001](#d-001--separate-tables-per-media-type).

### Multi-user: shared catalog, private per-user state

There is **one canonical row** per movie, show, episode and game — provider metadata is fetched
and cached once, for everyone. Everything personal is **per user**, and every per-user table carries a
**`user_`** name prefix so the two halves are distinguishable at a glance.

| Kind | Tables | Rule |
|---|---|---|
| **Catalog** — one row per real-world thing, shared by every user | `movies`, `shows`, `seasons`, `episodes`, `games`, `game_achievements` | **Never** contains `user_id`, a status, a rating, or a personal date |
| **Per-user** — private state | `user_watch_history`, `user_movie_states`, `user_show_states`, `user_video_watchlist`, `user_video_favorites`, `user_video_copies`, `user_tmdb_accounts`, `user_tmdb_sync`, `user_sync_commands`, `user_game_states`, `user_achievements`, and the two ratings tables | Always has `user_id`; every query filters on the authenticated user |

No duplicate provider fetches, and **no user can see another user's progress**. The one deliberate
exception is opt-in and narrow: the watchlist's matching filter ([D-028](#d-028--matching-watchlists-is-opt-in-and-only-ever-shows-the-overlap-with-your-own-list)) shows a user the
**overlap** between their own watchlist and a consenting user's — never the other list itself, and
never anyone's progress, ratings or history.

Note that a catalog table may hold a *provider* status — `shows.status` is TMDB's production status
(Returning Series / Ended). That is catalog data, unrelated to a user's watch status in
`user_show_states`.

### Identifiers

Every table uses ordinary integer primary keys. Ids are therefore **unique only within their own
table** — movie 5 and episode 5 both exist.

A few per-user tables reference more than one kind of thing (`user_watch_history` covers movies and
episodes; `user_video_ratings` covers movies, shows, seasons and episodes; `user_video_watchlist`
and `user_video_favorites` cover movies and shows; `user_video_copies` covers movies and seasons). These carry a
**`target_type` + `target_id` pair**, and that pair — never the
id alone — identifies the thing referred to. Looking up episode 5 means matching `target_id = 5`
**and** `target_type = 'episode'`. See
[D-013](#d-013--catalog-rows-keep-integer-primary-keys).

### Watch history

Watches are recorded in **`user_watch_history`**, a per-user log covering both movies and episodes.
Each row is one watch: a `watched_at` **instant** (RFC3339 UTC, like every other `_at` column — a
day would make a same-day rewatch unorderable and would hide the time the feed shows), and a
`watch_type` label recording how it was captured (`watch` | `checkin` | `scrobble`). **The same item
may be logged many times** — rewatches are new rows. See
[D-009](#d-009--rewatch-history-is-first-class-for-video).

**The instant is the user's to state.** A watch may be logged with an explicit past `watched_at` —
"I saw this in July" — and that is also what makes a rewatch reachable: naming an instant always
writes a row, where marking without one is idempotent. The two modes are one endpoint
(`POST /video/watches`), discriminated by the field's presence. A `watched_at` in the future is
refused; there is no lower bound, because a watch legitimately predates the library. Backdating
moves that column and nothing else: the status row's own timestamp and the aired-episode predicate
([D-012](#d-012--completion-counts-aired-non-special-episodes)) keep taking the real clock, or a
watch logged for last year would decide what had aired by then.

**A single row can be removed**, addressed by its own id — the correction path for a mis-marked or
duplicated watch. Unlike taking a target off the watchlist or clearing a rating, this is not
idempotent: it names one row, so removing it twice is a 404, and a row belonging to another user is
the same 404. The delete and the status recompute it implies are one transaction, which is what
makes removing the *last* watch safe: a movie loses its state row and reads unwatched again, a show
falls back to `watching` or loses its row too, and a user-set `dropped` survives because it is
intent rather than a derivation. Nothing else needs correcting, because progress is always derived.
The catalog row and its stored artwork stay even when this was the last reference —
[D-008](#d-008--untracking-never-hard-deletes) governs that, and nothing is queued here.

`watched_at` is stored as one UTC instant and never with an offset, so ordering is a plain string
comparison on both engines. Clients render it in the **user's time zone**
([D-038](#d-038--every-instant-is-stored-in-utc-every-day-is-measured-in-the-users-zone)), which
means the day or month an entry shows can differ from its UTC one near midnight — anything grouping
the feed by day or month groups on the zoned value, not on a prefix of the stored string. Derived values keep the same
precision: `last_watched_at` is `MAX(watched_at)`, not a truncated day.

### Progress and status — where the line falls

**Anything countable or positional** — episode counts, totals, percentages, "next unwatched episode",
"last watched" — is **computed at query time and never persisted**. No progress counters, no
percentage columns, no `last_watched_episode` field.

**`status` is the single stored label.** It is *system-maintained*: marking a watch recomputes it, and
the scheduled air-date refresh recomputes it again when new episodes arrive. It must be reproducible
from `episodes` + `user_watch_history` alone, and it is written by exactly one service function.
`dropped` is the one value that is user intent rather than a derivation. See
[D-010](#d-010--status-is-stored-but-system-maintained).

### Ratings

- **Scale: integers 1–10**, uniform across both components.
- **Both components have ratings**, stored in **separate tables per category**:
  - **`user_video_ratings`** — movies, shows and episodes, with a target-type discriminator;
    individual episodes are rateable. It carries a `season` target type as well, but **every write
    path refuses one** — see [D-020](#d-020--seasons-are-not-rateable)
  - **`user_game_ratings`**
- **One rating per user per item.** Re-rating **overwrites** the previous value — no rating history,
  no duplicate rows for the same item. Deliberately unlike watches: a watch is an *event*, a rating is
  a *current opinion*.
- **Video ratings can be pushed to the user's own TMDB account**, one way, opt-in per user
  ([D-029](#d-029--ratings-push-one-way-to-the-users-own-tmdb-account)). Two per-user tables carry it: `user_tmdb_accounts` (the link — its row IS the
  opt-in — holding TMDB's long-lived session id, which never leaves the server) and
  `user_tmdb_sync`, an **outbox** filled in the same transaction as every local rating write and
  drained by a background worker. Watchlist adds and removes ride the same outbox, while their
  switch is on. Linking is followed by a **one-time setup** — per kind, pull TMDB's list into the
  library once, push sofalog's once, or skip, plus a per-kind switch for the ongoing push
  ([D-036](#d-036--the-link-is-followed-by-a-one-time-setup-pull-push-or-skip-per-kind-and-per-kind-switches)).
  Local stays authoritative; after that setup nothing is read back.

The full DDL, the derived queries and the SQLite/Postgres portability rules live in the
`sofalog-schema` skill.

---

## 5. Local-first data ownership

This applies identically to **movies, shows, episodes and games**.

### Images are stored on disk, paths in the DB

All artwork is **downloaded to the data volume**, next to the SQLite file; the database stores
**relative paths**. This keeps SQLite small, backs assets up with the same volume, and lets images be
served with ordinary HTTP caching.

| Media type | Artwork |
|---|---|
| Movie | Poster, backdrop, media-section poster and backdrop galleries, video thumbnails |
| Show | Poster, backdrop, per-season posters |
| Episode | Episode still |
| Game | Cover, one icon per achievement |

**Two sizes per image — thumbnail + full.** Both are fetched as **provider size variants** (TMDB
`w185`/`w500` for posters and `w300`/`w1280` for backdrops, Steam capsule
vs. library art), so the app needs **no image-resizing code** of its own. Every card, list and page DTO carries
**both** (`poster` / `poster_full`, `backdrop` / `backdrop_full`, `still` / `still_full`; the Lists
hub's `backdrops` / `backdrops_full` as parallel arrays), the SPA offers both through `srcset` with
a `sizes` hint, and the **browser** picks by device pixel ratio × rendered width — so a phone's
grid still pulls `w185` where that is enough, a retina screen gets `w500`, and a page-wide banner
gets `w1280` instead of a stretched `w300`. Only the media section's lightbox pins the full size.
A grid that sends no `sizes` is the mistake to avoid: the browser then assumes the full viewport
width and over-fetches.

**Three exceptions** store a **single** size: achievement icons
([D-005](#d-005--achievement-icons-store-a-single-size)) and video thumbnails
([D-017](#d-017--video-thumbnails-are-proxied-from-youtube-not-hot-linked)) because the provider
publishes no second variant worth fetching, and an item's cast photos (`w185`) because no *item*
page renders a larger one — a lightbox for actor portraits does not exist. The **person** page does
render a portrait at TMDB's profile detail size (`h632`), but that page is served live and owns no
assets ([D-027](#d-027--the-person-page-is-always-live-and-never-a-catalog-row)): both of its portrait variants
go through the cache proxy only, so the item directories keep their one cast-photo size.

### On-disk layout

Assets are organised **one top-level folder per component**, then **one folder per item**. The video
folder is named `video/` rather than `tv/` because it holds movies as well as shows. Item folders are
keyed by **internal database ID**, not provider ID, so adding a second provider later strands nothing.
No sharding — item folders sit directly under their media-type folder.

```
data/
├── sofalog.db
├── assets/
│   ├── video/
│   │   ├── movies/<movie_id>/
│   │   │   ├── poster.jpg          poster.thumb.jpg
│   │   │   ├── backdrop.jpg        backdrop.thumb.jpg
│   │   │   ├── gallery/backdrops/<tmdb_file>.jpg  <tmdb_file>.thumb.jpg
│   │   │   ├── gallery/posters/<tmdb_file>.jpg    <tmdb_file>.thumb.jpg
│   │   │   ├── cast/<tmdb_file>.jpg               # single size, w185
│   │   │   └── videos/<youtube_key>.jpg           # single size (D-017)
│   │   └── shows/<show_id>/
│   │       ├── poster.jpg          poster.thumb.jpg
│   │       ├── backdrop.jpg        backdrop.thumb.jpg
│   │       ├── gallery/backdrops/<tmdb_file>.jpg  <tmdb_file>.thumb.jpg
│   │       ├── gallery/posters/<tmdb_file>.jpg    <tmdb_file>.thumb.jpg
│   │       ├── cast/<tmdb_file>.jpg               # single size, w185
│   │       ├── videos/<youtube_key>.jpg           # single size (D-017)
│   │       ├── seasons/<season_number>/poster.jpg     poster.thumb.jpg
│   │       └── episodes/<season>-<episode>/still.jpg  still.thumb.jpg
│   └── games/<game_id>/
│       ├── cover.jpg               cover.thumb.jpg
│       └── achievements/<achievement_key>/icon.jpg
└── cache/                          # temporary only — see below
    └── <provider>/<provider_id>/…
```

Note the levels that are *not* database ids: season and episode folders use the positional
`season_number` / `episode_number`, and achievement folders use Steam's `api_name`. So a season is
addressed by number on disk but by `seasons.id` everywhere in the database — do not mix the two. The
`<season>-<episode>` name is unambiguous without zero-padding, because both numbers are non-negative
and rendered plainly: `1-23` and `12-3` cannot collide.

A show's seasons and episodes live **inside the show's directory**, not in trees of their own. That
is what keeps "deleting an item is removing one directory" true for a show, and it is why the whole
subtree reconciles as **one** asset unit keyed `(show, shows.id)` — `asset_jobs`' `season` and
`episode` media types stay unused for video.

Two properties this layout is chosen for: **deleting an item is removing one directory**, and
**exporting is copying directories** — no filename globbing or path parsing in either case.

### Downloaded eagerly, but only for tracked items

- **Trigger: any tracked state at all.** As soon as an item is referenced by any user — watched,
  watching, dropped, watchlist, owned, wishlist, lent out, or **merely rated** — its full metadata
  and all its images become **permanent local data**, fetched eagerly rather than on first view. The
  library must be complete *before* a provider fails, not after.
- **Search results are never stored permanently.** Searching a provider for something not tracked
  writes nothing to the library. Result images may be held in the **separate temporary cache
  directory** `data/cache/`, with a **TTL and a maximum size**, pruned automatically. The cache is
  deliberately a different location from permanent assets, so cache pruning can never touch library
  data.
  The cache is keyed by **provider ID**, not internal ID — a search result is not in the database
  yet, so it has no internal ID. When such an item is actually added, its cached files are
  **promoted** into `assets/…/<internal_id>/` rather than re-downloaded.
- **Downloads are queued and throttled**, never fired in a burst. Adding one 200-episode show queues
  several hundred image fetches. The queue is **per-provider** rate-limited, runs in the background, and is **resumable** —
  an interrupted or partial download set is retried rather than left with gaps.

### Metadata is stored, not just referenced

A **full text metadata snapshot** is kept locally for every tracked item — descriptions, runtimes,
air dates, genres, and so on — not merely provider IDs and titles. **Rendering
any page must never require a provider call.**

### The app works with providers down

An explicit requirement: with **no provider access at all**, everything except *adding new items*
behaves normally — browsing the library, marking episodes watched, changing statuses, and rating.
Loss of provider access degrades discovery, never the existing library.

Provider calls are therefore allowed in exactly nine places:

1. **Search** — the user typed a query; results are never written to the library
2. **Add-item enrichment** — an item just became tracked; fetch metadata and enqueue images.
3. **User-triggered Steam sync** — manual only ([§7](#steam-sync-user-driven-never-surprising))
4. **The one scheduler** — the TMDB refresh: two jobs on one hourly loop, re-fetching watchlisted,
   favorited and in-production items weekly and finished ones quarterly by default, and feeding the
   upcoming-episodes calendar ([D-006](#d-006--exactly-one-scheduled-job-exists), [D-025](#d-025--two-refresh-jobs-split-by-current-interest-on-the-row-timestamp)).
   **TMDB only** — games are deliberately not on it, and adding anything to it takes a
   new decision ([D-006](#d-006--exactly-one-scheduled-job-exists))
5. **The movie, show, season and person details views** — serve an untracked `tmdb_id` **live from
   TMDB, storing nothing**; one with a catalog row is served from its snapshot, refreshed on view
   when older than 2 days, with the stale snapshot served when the refresh fails. Movie, show and
   season behave identically; the only write a view may cause is a **tracked** show's missing season
   being materialised, on either the show or the season page
   ([D-015](#d-015--the-details-views-may-call-tmdb-live-for-untracked-snapshot-with-bounded-staleness-for-tracked)).
   The **person** view is the same rule with no tracked half: people have no catalog table, so
   every person view is live-and-discarded and TMDB being down is always a 503 there. Its
   filmography's library marks are a local join by `tmdb_id`, not a second call
   ([D-027](#d-027--the-person-page-is-always-live-and-never-a-catalog-row)).
6. **The TMDB account link and its rating outbox** — the one **write** to a provider: a user's own
   Link (request token, session exchange, one account lookup for the username) and Unlink (session
   revoke), plus a background worker that pushes queued rating changes to that user's TMDB account.
   The queue fills inside the local rating's own transaction, so no request and no render ever
   waits on TMDB, and TMDB being down defers the push rather than failing the rating
   ([D-029](#d-029--ratings-push-one-way-to-the-users-own-tmdb-account)). Its one read into the
   library is the **setup pull** — once per link, only when the user asks for it right after
   linking, the account's rated, watchlist and favorite lists are read into the library as a
   background job; never afterwards
   ([D-036](#d-036--the-link-is-followed-by-a-one-time-setup-pull-push-or-skip-per-kind-and-per-kind-switches))
7. **The Jellyfin library scan** — a background read of the household's **own** media server, on
   a schedule and on a "scan now" from Settings, that answers one question — which catalog movies
   and seasons are on it — and writes the answer to one shared table the details views read as the
   `jellyfin` copy kind. It is not a metadata source: nothing it returns becomes catalog data, it
   never calls TMDB, never adds an item to the library, and reads presence, never playback
   ([D-033](#d-033--the-jellyfin-tile-mirrors-the-households-server-when-one-is-configured))
8. **The trending and discover lists** — TMDB's `/trending` list and its `/discover` catalog
   listing (the popular list when unfiltered) on the Trending page, plus the genre, language and
   watch-provider option lists the Discover filters offer, served **live on every view and never
   stored**: the person view's rule with no tracked half — there is no catalog row to be over, so
   TMDB being down is always a 503 there and never anywhere in the library. Each entry is marked
   against the library by the same local join by `tmdb_id`, never a second call. The streaming-
   service filter is the **one** request that sends `TMDB_WATCH_REGION` to TMDB (as
   `watch_region`). **TMDB's alone**, like site 5
   ([D-034](#d-034--the-trending-and-popular-lists-are-always-live-and-never-a-catalog-row))
9. **The IMDb score lookup** — `GET /video/imdb-rating`, asked by the movie, show and episode
   pages **beside** their details request, never inside it. Served from a shared cache; OMDb is
   asked only when the cached answer is missing or a day old, and only when the server has an
   `OMDB_API_KEY`. An outage, a spent daily limit or a refused key serves the cached score (or an
   unanswered one), so this is the one call site that **never returns a 503** and never holds a
   page back. **OMDb's alone** ([D-042](#d-042--imdb-scores-on-the-web-app-come-from-omdb-with-one-server-wide-key-and-a-shared-cache))

The **episode details view** does not extend that list. An episode has no snapshot of its own — it
is one entry in its season's, projected out of `seasons.metadata_json`.
It resolves its season through the season view's own path, so whatever provider call it causes is
that call site, not a new one, and it stores nothing of its own.

The **image proxies** look like a tenth and are not. A poster, cast photo, gallery image or video
thumbnail is fetched once for a given filename and then served from `data/cache` — the miss rides
whichever of the sanctioned calls above named that filename in the first place. No page render and no
read API response ever waits on a provider. Video thumbnails come from YouTube rather than a
metadata provider, which is why they get their own decision
([D-017](#d-017--video-thumbnails-are-proxied-from-youtube-not-hot-linked)). Tracked artwork is
served from a second route straight off `data/assets` — pure disk, no provider path at all — with
the proxy as the fallback while the download queue is still draining.

That is the **only** scheduled job in the system; see
[D-006](#d-006--exactly-one-scheduled-job-exists). The asset download queue is a background *worker*,
not a scheduler: it drains work that user actions enqueued and never initiates provider traffic on
its own.

### Cleanup: unreferenced items are removed, but never abruptly

When the **last** user removes their reference to an item, that item is no longer tracked by anyone
and its row and image files should go. But an accidental untrack would discard a local copy the
provider may no longer serve — the exact failure this whole section exists to prevent. So deletion is
deferred and confirmed rather than immediate:

1. When the last reference drops, insert a `pending_deletions` row. Nothing is deleted yet.
2. The UI confirms when a user's action would orphan an item.
3. A deferred sweep, after a grace period, **re-checks** the reference count and then removes the
   row plus its asset directory — in one operation.
4. Re-tracking before the sweep runs simply drops the `pending_deletions` row. Nothing was lost and
   nothing is re-downloaded.

A **rating, a watchlist row, a favorite or an owned copy alone counts as a reference**. See
[D-008](#d-008--untracking-never-hard-deletes).

### Export

A user-triggered **export archive containing both metadata and the image files** (a zip of JSON per
media type plus the assets), so the export on its own can reconstruct the library. The data must be
portable *out* of the app, not merely present on the server.

Because asset folders are keyed by internal database ID, the archive must also include the
**ID → provider ID + title mapping**. Without it the exported tree is just numbered directories and
the "reconstructs the library on its own" requirement fails.

### Restore from a Ticket Box dump

The first of the two third-party file imports ([D-023](#d-023--a-ticket-box-dump-is-the-one-import-path);
the other is a Trakt export archive, [D-045](#d-045--a-trakt-export-archive-restores-a-whole-trakt-account-from-a-file)): Settings → Backup &
restore → Ticket Box dump takes the JSON backup file exported by **Ticket Box**, the author's own
Trakt client, and folds its watch history, ratings, watchlist and favorites into the signed-in
user's state. sofalog reads the **file**; it never calls Trakt. Only the export's `schemaVersion` 5
is accepted — version 1 named episodes by their own TMDB id, which nothing can resolve to a show — and
the decode is strict, so a field the version does not define is a 422 naming it rather than a silent
mis-read.

Per movie or show the file names: an item the file has **watches** for is **replaced** — this user's
existing watch rows for it (every season, for a show) are removed and the file's rows written, with
the file's provenance label as `watch_type` and its instant as `watched_at`. An item the file only
rates, watchlists or favorites keeps its watches: the file is the record for what it names, and a
rating names no viewing. Ratings upsert, watchlist and favorite rows insert if absent (D-030), and
anything sofalog cannot take — a season
rating (D-020), a season or episode on the watchlist, an entry with no TMDB id, an episode TMDB's
listing lacks, a show TMDB does not know — is **skipped and reported**, never a failure. Items not yet
in the catalog are materialised exactly as any tracking write materialises them (D-015), which makes a
whole-library import minutes long: it runs as an in-memory job, one per user, polled by the SPA, and a
restart forgets it — the groups it committed stay, and re-running the same file converges. Restoring
sofalog's own export archive is deferred, not decided against (see [§9](#9-out-of-scope)), and the
SPA's Restore page shows no card for it: its **Sofalog backup** card, which restores the backup file
below, is the one sofalog entry there.

### Backup file

One user's video state as one JSON file, the Android app's backup file
([D-043](#d-043--the-backup-file-is-one-document-written-and-restored-by-both-the-web-and-the-android-app)): Settings → Backup & restore downloads it (`GET /video/backup`), and Settings → Backup & restore →
Sofalog backup restores it through the server's backup-file importer (`POST /video/sync/backup`,
the route a linked device uses). The two sides write the same document, so a file made on the web
restores on a phone and a phone's restores on the web. It holds watch history, ratings, the
watchlist, favorites, dropped shows and owned copies, grouped per title by TMDB id — no catalog,
no images, no settings, no games, nothing of the TMDB link. The restore makes every title the file
names match it — removing what the file lacks for that title — and leaves every other title alone;
it runs as the same per-user in-memory job as the Ticket Box restore, and a user runs one file
import at a time. It is not the M5 export archive.

### Restore from a Trakt export

A whole Trakt account, from the zip Trakt's own data export gives a user
([D-045](#d-045--a-trakt-export-archive-restores-a-whole-trakt-account-from-a-file)): Settings → Backup & restore →
Trakt export. The page states the steps first — export on trakt.tv, download the zip, choose it here
as it is — then shows what the file holds, and asks the one question the two other restores do not:

- **Only what is in Trakt** (`merge`, the default): every movie and show the export names is made to
  match it — watch history, ratings, watchlist, favorite and, for a show, its drop, including the
  removal of what Trakt lacks for that title. Every other title in the library is untouched, and a
  named title keeps its owned copies, which the export does not carry.
- **Replace my whole library** (`overwrite`): the library is deleted first — exactly what *Delete
  movies and shows* removes (D-044), copies included — and the export imported after, so the library
  ends up holding what Trakt has and nothing else.

sofalog reads the **file**; it never calls Trakt. Out of the archive it opens the watch history
(`watched-history-N.json` — every watch its own dated row, Trakt's `action` as the `watch_type`), the
movie, show and episode ratings, the watchlist, the favorites and the shows hidden from progress,
which become **dropped** when the export has at least one watch for them (D-010). Season ratings
(D-020), seasons and episodes on the watchlist, a hidden season, a hidden show nobody started and an
entry with no TMDB id are **skipped and reported**; personal lists, comments, notes, the collection
and playback progress are never opened. The write is the backup file's importer — a diff per title,
one transaction per title, the same in-memory job — so the same export twice writes nothing. The
Android app restores the same archive on the device when standalone, and hands it to the server when
linked.

### Ratings pushed to the user's own TMDB account

The one outward flow ([D-029](#d-029--ratings-push-one-way-to-the-users-own-tmdb-account)): Settings → External services → TMDB account lets a user link their **own** TMDB
account, and from then on every rating they set or clear on a movie, show or episode, and every
movie or show they add to or remove from their watchlist or their favorites, is sent there — for
the kinds whose switch is on. The link is made through TMDB's own approval
page: the browser is sent to TMDB with a request token, the user approves, TMDB sends them back to
`{BASE_URL}/api/v1/video/tmdb/link/callback`, and the token is exchanged for a long-lived session
stored per user. The link queues nothing by itself. It is followed by a **one-time setup**
([D-036](#d-036--the-link-is-followed-by-a-one-time-setup-pull-push-or-skip-per-kind-and-per-kind-switches)):
for each of ratings, watchlist and favorites the user picks **Pull** (TMDB's list is read into the
library once, as a background job — a rating there overwrites the local one, rounded half up to
1–10; a listing is added if absent and nothing local is removed; an unknown item is materialised
through the ordinary tracking gate; nothing pulled is queued back), **Push** (everything sofalog
already holds of that kind is queued once) or **Skip**, and ticks whether to keep that kind in sync
from then on. The three switches stay on the page afterwards and govern future writes only: turning
one on never resends what is already held, turning one off drops that kind's pending queue. Writes
go through an **outbox** table filled in the same transaction as the local rating write and drained
by a worker the video service owns, with backoff on outages and a durable queue, so TMDB being slow
or down never touches the local action. A session TMDB refuses marks the link **broken** rather
than silently unlinking: the page names the account and offers to link again, which keeps the setup
and the switches (linking a different account resets them). Unlinking removes the link and the
pending rows, cancels a pull still running, and revokes the session; **TMDB's ratings stay** — the
account is the user's, not sofalog's. After the setup nothing is read back from the account; local
is authoritative.

### Provider attribution

Caching TMDB images and metadata requires the attribution notice their terms mandate — *"This
product uses the TMDB API but is not endorsed or certified by TMDB"* — shown in the UI, somewhere
permanent. Its home is the **Settings → Data Sources** page, which also documents what each provider
supplies and how its data is handled. The sidebar's account chip links to Settings unconditionally,
so the notice is always reachable.

That page is the **only** home. Provider disclaimers are not repeated per page: a page that leans on
a provider — search, a details view, anything showing a provider's mark — explains itself in its own
words and links to Data Sources for the rest. One canonical place stays accurate; copies scattered
across pages drift and read as legal boilerplate. Adding a second instance is a deliberate per-case
decision, not a default.

---

## 6. Movies & TV

### Purpose

Track what has been watched, and what to watch next — episode by episode.

### Tracking unit: individual episodes

- A **movie** is a single entry.
- A **show** is tracked **per episode**. Season and show progress are **derived** from the episodes,
  never stored as a separate source of truth.

### Statuses

Three, for shows:

- **Watching** — in progress
- **Watched** — completed
- **Dropped** — started and abandoned (kept out of the completed count)

**A movie has exactly one status: *watched*.** Dropping means abandoning something partway with
content left that you have decided not to come back to — and that needs parts. A show has episodes,
so stopping after two of ten is a real, lasting state worth recording and acting on. A movie is a
single sitting with no episode granularity: it is watched or it is not, and "started it, gave up"
leaves nothing behind to model and nothing a later view could do with it. *Watching* is
inapplicable for the same reason — a movie in progress is a partial-watch position, which
[§9](#9-out-of-scope) rules out. So *watched* is the only status ever stored for a movie:
**there is no dropped movie, in any milestone.** "Tracked but not watched" is a watchlist row, not
a status.

**Watchlist is not a status.** "Want to watch" is a separate, independent axis — its own table,
covering movies and shows. An item can be
on the watchlist *and* in progress at the same time. See
[D-011](#d-011--the-watchlist-is-an-independent-axis).

**Owned copies are another independent axis.** `user_video_copies` records which formats or services
a user holds an item on — `jellyfin`, `dvd`, `bluray`, `uhd`, or the unbranded `physical` / `digital`
— never a status, and orthogonal to both watching and watchlisting. Copies are stored **per movie and
per season**: a show is never itself "owned on DVD", its discs are, so at show level `show` is only a
**bulk fan-out scope** (add or remove a kind across every non-special season in one call), never a
stored target. Specials (season 0) never ride a show-level action and are managed from their own
season page. An **episode** is never itself owned, so the episode page displays its **season's**
copies read-only, with the way to change them being that season's page. When a Jellyfin server is
configured, the `jellyfin` kind stops being hand-set: a **library scan** decides it for every user,
from what the server actually holds
([D-033](#d-033--the-jellyfin-tile-mirrors-the-households-server-when-one-is-configured)). Adding a copy is a
**tracking action** — it materialises an untracked item exactly as
watchlisting does
([D-015](#d-015--the-details-views-may-call-tmdb-live-for-untracked-snapshot-with-bounded-staleness-for-tracked))
— and a copy row alone is a [D-008](#d-008--untracking-never-hard-deletes) reference that keeps the
item and its artwork alive. See
[D-021](#d-021--owned-copies-are-per-user-and-per-season-for-shows).

**Favorites are a third independent axis.** `user_video_favorites` records the movies and shows a
user calls their favorites — never a status, and orthogonal to watching, watchlisting and owning: a
favorite can be unwatched, in progress, finished or dropped. It is the watchlist's shape byte for
byte (movies and shows only, one row per user and target), and it carries the watchlist's weight:
favoriting is a **tracking action** that materialises an untracked item and downloads its full media
set ([D-015](#d-015--the-details-views-may-call-tmdb-live-for-untracked-snapshot-with-bounded-staleness-for-tracked)),
a favorite row alone is a [D-008](#d-008--untracking-never-hard-deletes) reference, it puts the item
on the scheduled refresh's **active** cadence
([D-025](#d-025--two-refresh-jobs-split-by-current-interest-on-the-row-timestamp)), and it mirrors
to the user's linked TMDB account
([D-029](#d-029--ratings-push-one-way-to-the-users-own-tmdb-account)). It does **not** feed the
upcoming calendar. The movie and show pages carry a heart beside the bookmark, and a Favorites page
lists both kinds together. See [D-030](#d-030--favorites-are-a-third-independent-axis).

**The system maintains these statuses; the user does not set them by hand** (see
[D-010](#d-010--status-is-stored-but-system-maintained)):

- Marking a movie watched records the watch **and** sets its status.
- Marking an episode watched recomputes the show: once every aired episode is watched, it flips from
  *watching* to *watched*.
- When a new episode airs, a *watched* show flips back to *watching* — there is something to watch
  again. This happens during the periodic TMDB refresh, so the label can lag by up to one refresh
  interval; the next-episode and progress figures are computed live and are never stale.
- Completion counts **aired, non-special episodes only** — otherwise a currently-airing show could
  never be *watched*. Specials remain individually markable and rateable, they just don't gate
  completion. See [D-012](#d-012--completion-counts-aired-non-special-episodes-only).

**Dropped is the exception, it is sticky, and it applies to shows only.** Only the user sets or
clears it. A dropped show is excluded from the currently-watching view and the upcoming-episodes
calendar, and stays dropped when new episodes air, until the user explicitly un-drops it.
Un-dropping recomputes from the watch log, so a show dropped after finishing returns to *watched*,
not *watching*. It is also the one piece of show state that **reads downward**, the way copies do:
a season and an episode page each show a notice saying the show is dropped, read-only, because
"have I given up on this?" is a question you ask while looking at an episode, and the answer lives
two levels up. Only the notice travels — the show's status label and its progress stay on the show
page.

**Enforced in the schema, not in a comment.** `user_movie_states.status` permits `watched` and
nothing else; `watching` and `dropped` live in the show state table's `CHECK` and nowhere else. A
movie therefore cannot be given either value even by a bug — the same trick that keeps `watchlist`
out of every status `CHECK` ([D-011](#d-011--the-watchlist-is-an-independent-axis)).

**The path itself is `POST` / `DELETE /video/shows/{id}/drop`**, pulled forward into M1.5 on request
([§8](#8-milestones)). Only a show the user has **started** can be dropped: without an episode watch
there is no state row, and a drop that created one would invent a watch status for a show never
begun — the same reason watchlisting and rating leave the status absent. A state row exists if and
only if the log holds an episode watch or the user already dropped the show, which is exactly why a
non-null status is what the show page's button turns on. Neither direction is a tracking action: the
show is already local, so both address it by its own id, never a `tmdb_id`, and neither can call a
provider. Both are idempotent, and the removal answers with the **recomputed** status rather than a
bare 204, because which label the log implies is not the client's to derive
([D-010](#d-010--status-is-stored-but-system-maintained)).

### Data recorded per watch

A watch records **the instant it happened, plus how it was captured** — `watch` (marked in the app),
`checkin`, or `scrobble`. The instant is asked for rather than assumed: marking a movie or an episode
watched opens a small dialog for the date and time, with an optional rating stored in the same
transaction, so "I watched this last Tuesday and thought it was an 8" is one action. Confirming it
always adds an entry, which is how a rewatch is logged. The show page's whole-show mark opens the
same dialog in a bulk shape (see [Bulk actions](#bulk-actions)). An Up Next card offers no mark of its own in the SPA: its
poster links to the episode page, where the dialog is. The Android app differs on purpose: a long
press on its Up Next card opens the mark action, and that is a requirement of the app. The season page's episode grid marks nothing: each still only
displays whether the episode is watched, and binge-marking is the season-level bulk action below it.
The undated, idempotent first-mark remains a mode of the API with no caller in the SPA. The type is a provenance label only; nothing in the app behaves differently
because of it, and the features that produce the other two values are deferred (see
[§9](#9-out-of-scope)).

**The same movie or episode can be watched many times.** Each watch is a new dated row, so rewatch
history is first-class. See
[D-009](#d-009--rewatch-history-is-first-class-for-video). Because rows accumulate, a single one can
also be removed by its own id, and the status recompute follows it in the same transaction — see
[§4](#watch-history).

Still not in scope here: notes and reviews. (Ratings do exist — see [§4](#ratings) — but a rating is
one current opinion that gets overwritten, not a history.)

### Getting items in: TMDB search only

Search TMDB inside the app, pick a result, and its metadata + poster are pulled in and stored. There
is **no manual entry**, no CSV / Letterboxd import, no Trakt *API* import, and no "paste an IMDb ID"
path. The one way records enter other than by search is the Ticket Box dump restore
([§5](#restore-from-a-ticket-box-dump)), which reads a file the user already holds.

**A TMDB API key is required for this component** — either the v3 *API Key* (`TMDB_API_KEY_V3`, sent
as an `api_key` query parameter) or the v4 *API Read Access Token* (`TMDB_API_KEY_V4`, sent as a
Bearer header). Either satisfies it: TMDB documents the v4 token as valid for v3 endpoints, and this
component calls nothing else. Without a configured key, **adding new items** is
impossible — setup documentation treats the key as a prerequisite. Items already tracked keep working
without it, because their metadata and images are stored locally.

### Where to watch

Every movie and show details page carries an **online providers** section beside the user's owned
copies: who streams, rents or sells the item, with locally proxied service logos and a link to
JustWatch. TMDB supplies the data (it sources it from JustWatch, which the section credits) and it
rides the movie and show metadata calls, so it is **not** a sixth provider call site and it renders
with TMDB unreachable, like every other snapshot field.

The listing is **per country**, chosen by one server-wide setting, `TMDB_WATCH_REGION` (ISO-3166-1
alpha-2, default `RO`). TMDB answers with every country at once — 111 of them for one film, some
45% of the whole response — so the snapshot is **pruned to the configured region before it is
stored**, with a marker recording which. Changing the setting therefore costs each item **one**
refresh, taken automatically on its next view. A **season** and an **episode** have no listing of their
own — TMDB publishes providers per movie and per show — so both borrow the owning show's, and both
show nothing while the show is untracked.

"Nothing to show" is **two different answers**, and the section words them differently: when TMDB
has answered for the country and named nobody, the page says so ("This show isn't on any streaming
service in RO"); when no listing was available to read at all — an untracked show's season, or a
snapshot that has none yet — the section is simply absent, because claiming unavailability off a
lookup nobody performed would be a guess. See
[D-022](#d-022--online-providers-ride-the-item-snapshot-region-is-server-config).

### Similar titles

Every movie and show details page ends with a **"Similar movies" / "Similar shows"** rail: TMDB's
recommendations for the item, at most twenty, in TMDB's own order. Like the providers section it
**rides the item's snapshot** — the list is appended to the one details call the snapshot already
makes and stored with it, so a tracked item's rail renders with TMDB unreachable and is as current as
its `fetched_at`. Each card's poster is served through the cache proxy rather than filed under the
item's artwork, and the rail is **marked against your library** on every view, by a local join and
never a provider call: a title you already hold links by its local id and shows that you watched it
(or only started it), dropped it, put it on your watchlist or in your favorites, and your own
rating; any other card links by TMDB id, exactly as a search result does. A season and an episode
page carry no rail — TMDB
publishes recommendations per movie and per show only. See
[D-024](#d-024--similar-titles-ride-the-item-snapshot).

### People

Every cast card — on the movie, show, season and episode pages, guest stars included — links to a
**person page**: portrait, biography, birth and death dates, outbound TMDB / IMDb / homepage links,
and a filmography of the person's acting credits, one card per title, movies and shows together
with a filter for either kind. It is fed by TMDB's `/person/{id}` with combined credits appended,
**fetched live on every view and never stored** — a person is not a library item, has no catalog
row and nothing to track, so the page is discovery and TMDB being unreachable is a 503 there. The
one thing of the user's it shows is the **library marks**: each credit the catalog holds carries its
local id (the card links by it and wears an "In library" chip) and whether this user has watched it
(a movie: any watch in the log; a show: completed — the watchlist page's ✓), from a local join by
TMDB id. Above the filmography, a **"Seen with"** grid narrows the same list to the titles in the
user's own history — a movie they watched, a show they watched **any** episode of, finished or not
(`in_history`, distinct from `watched`) — so "where do I know them from" is answered before the
whole list. The person's department ("Acting", "Directing") is named on the page; crew credits are
not listed. See [D-027](#d-027--the-person-page-is-always-live-and-never-a-catalog-row).

### Images stored locally

Per [§5](#5-local-first-data-ownership), for every tracked item:

- **Movies** — poster + backdrop, plus the media galleries, cast photos and video thumbnails
- **Shows** — the same set, plus **per-season posters**
- **Episodes** — **episode still** for each episode

Each in two sizes. A long-running show is therefore a few hundred image files; that is intended, and
is why downloads are queued and throttled rather than fired in a burst.

### Bulk actions

Episode-level truth stays, but marking must never be tedious:

- **Mark whole season watched**
- **Mark whole show watched** — for shows finished long ago that just need to be in the library

Each is a single API call, not a loop of per-episode requests.

Bulk marking is **idempotent by default** — episodes already watched are skipped, so running it
twice does not create duplicate watches. The whole-show and whole-season marks (one endpoint, a
`scope` field — the season is the target then, and Specials are refused because they never gate
completion) open the watch dialog in a bulk shape asking two independent questions. **Which
episodes**: the remaining unwatched ones (the default), or *every* aired episode again — a full
deliberate rewatch, the one non-idempotent bulk path, guarded by the dialog's awaited pending state
exactly like the single dated log. **Dated when**: now (the default), one fixed instant, each
episode's own release date, or each season's premiere — the last two derived server-side as
midnight **in the user's time zone**, stored as its UTC instant
([D-038](#d-038--every-instant-is-stored-in-utc-every-day-is-measured-in-the-users-zone)). Every
markable episode has an air date (that is what makes it markable —
[D-012](#d-012--completion-counts-aired-non-special-episodes)), but a season's premiere can be
missing or unaired, and those episodes take a user-supplied fallback date, required exactly when
such seasons exist — the season scope checks only its own season's premiere. Backdating in any of
these shapes moves `watched_at` and nothing else, as always; the status recompute (and the status
and progress a bulk response reports) stays the owning show's whatever the scope, because a season
has no status of its own.

### Views

- **Currently watching + next episode** — the home view: shows in progress, each showing the exact
  next unwatched episode, markable from the card itself. Excludes dropped shows.
- **Watchlist** — fed by the watchlist table, independent of status; movies and shows in one
  grid, ordered together, with a filter for either kind alone. A show sorts on its first air date
  where a movie sorts on its release date, and its ✓ badge means **finished**, not started. A
  **"Matching watchlist"** filter picks one or more other users who turned "Allow matching
  watchlist" on in Settings → Account and narrows the grid to what **all** of you have listed — an
  intersection, never a union, and never the other lists themselves ([D-028](#d-028--matching-watchlists-is-opt-in-and-only-ever-shows-the-overlap-with-your-own-list)).
- **Favorites** — fed by the favorites table, the watchlist page's twin without the matching
  filter: movies and shows in one grid, most recently favorited first by default, the same kind
  filter and sort keys, the same card ([D-030](#d-030--favorites-are-a-third-independent-axis)).
- **Dropped** — every show the user has dropped, most recently dropped first by default
  (`GET /video/dropped`). Not a list of its own but a view over the `dropped` state rows (D-010),
  so un-dropping a show takes it off; shows only, since a movie cannot be dropped. The favorites
  page's grid, sort keys and card without the kind filter, the card's date reading "Dropped …".
- **Lists** — the one nav entry the Watchlist, Favorites and Dropped pages sit under
  (`video/lists/watchlist`, `video/lists/favorites`, `video/lists/dropped`): a hub of banner cards,
  one per list, each with its movie and show counts and a collage of up to four backdrops from its
  most recently added items, all from one local read (`GET /video/lists`).
- **History by date** — reverse-chronological feed of what was watched when. Because rewatches are
  real entries, the same title can legitimately appear more than once. The same feed, narrowed,
  is what each details page's timeline renders: one target's watches on a movie or episode page,
  one season's episodes on a season page, one show's across every season on a show page.
- **Upcoming calendar** — one poster grid in date order, each card wearing its date, not a month
  grid: the air dates of future / unwatched episodes for followed shows **and** for shows on the
  watchlist, plus the release dates of unwatched movies on the watchlist, over a chosen horizon. Today's unwatched episode counts as
  upcoming until it is marked; dropped shows are excluded even when watchlisted, and undated
  episodes are left out (Up Next badges them instead). Fed by the periodic TMDB refresh
  ([D-026](#d-026--the-upcoming-calendar-is-a-day-agenda-over-followed-and-watchlisted-items)).
- **Trending** — TMDB's trending list (today / this week) and a Discover tab over TMDB's
  `/discover` listing — the popular list by default, with TMDB's own sort orders (popularity,
  rating, newest, votes) and filters (score range, minimum votes, genres, original language, year
  range, streaming service in the server's region) — movies and shows together or one kind alone,
  in one ranked poster grid that grows by "Load more". The one view that is **not** over the
  library: it is fetched live on every open and never stored, so TMDB being down empties it and
  nothing else. Each card is marked against the library the way the person page's filmography is —
  "In library" and a link by local id when the catalog holds the title, the ✓ when this user has
  watched it ([D-034](#d-034--the-trending-and-popular-lists-are-always-live-and-never-a-catalog-row)).
  The page is called **Discover** and its tabs are Trending, Popular (the Discover listing above)
  and **For you**: titles the user has not touched, ranked by how many of their own titles
  recommend them and how much they liked those titles, out of the recommendations already stored
  with each tracked item — a local read, never a provider call, each card saying which of the
  user's titles it comes from ([D-046](#d-046--for-you-ranks-the-recommendations-already-stored-with-your-own-titles)).
- **Stats** — the user's own numbers over one period, all time or one calendar year in their zone
  (`GET /video/stats`): hours and plays, the most watched show, the rating distribution and the
  rating trend, "you vs the crowd" against TMDB's averages out of the stored snapshots, the watched
  movies still waiting for a rating (rateable from the page), watch activity — plays per month, a
  daily heatmap, weekdays, time of day, streaks, the first play — release decades, the most
  rewatched titles, show completion and top genres. For all time the two per-month charts
  (ratings, plays) cover the whole history: each calendar month over every year at once, with a
  second chart of one bar per year that holds something. The server computes every section from the
  log, the ratings and the show states and the page only renders; a section with nothing to show
  is null and hidden. A pure local read — never a provider call
  ([D-039](#d-039--statistics-are-a-read-only-projection-of-your-own-log-computed-on-the-server-in-your-zone)).

Progress is shown as **watched / aired**, with the season's full episode count secondary. Since
completion counts only aired episodes, showing `8/10` next to a status of *watched* would otherwise
read as a bug.

---

## 7. Games

### Purpose

An owned-games collection with a rich detail page.

- **Library page** — a grid of owned games showing **cover art and name only**. Nothing else for now.
- **Game detail page** — locally stored game information, **hours played**, the user's **achievement
  list** (including achievement images), and a rating.

### Progress: hours played

**Hours played is the progress metric.** There are no explicit play statuses — played vs unplayed is
**derived from hours** (0 hours = unplayed). No backlog / finished / dropped states.

### Per-game data

- Platform
- Store / launcher
- Hours played
- Achievements (with images)
- Rating

### Metadata source: Steam only

Steam supplies both the metadata and the artwork — header/capsule and `library_600x900` cover images
from the Steam CDN, and achievement icons via `GetSchemaForGame` — so no second provider is needed.
See [D-002](#d-002--steam-is-the-only-games-provider).

**Hours played and achievements can also be entered manually**, for games Steam doesn't know about or
values the user wants to set themselves.

### Images stored locally

The same rules as the other two components, not a games-only arrangement: the **game cover** and
**every achievement icon** are downloaded and stored. The cover gets two sizes; achievement icons get
one ([D-005](#d-005--achievement-icons-store-a-single-size)).

### Steam sync: user-driven, never surprising

- One **shared server-side Steam Web API key** — admin configuration, held server-side and never
  exposed to the browser — plus a **per-user SteamID64**.
- Sync is **manually triggered** by the user. There is no scheduler and no background refresh for
  games.
- The sync presents its results for **selection**: the user picks which games are actually imported.
- For games already in the library, the user **decides per game whether to overwrite** existing data
  with the freshly fetched values. Manually entered hours and achievements are never silently
  clobbered.

Caveats to document for users:

- A user's Steam profile and game details must be **public** for `GetOwnedGames` to return anything.
  Surface that as a clear message, not an empty list.
- The `appdetails` endpoint used for store descriptions is **undocumented and rate-limited** — treat
  it as best-effort and never fail a sync because of it.

---

## 8. Milestones

Delivery order. Each milestone is shippable. `CLAUDE.md` names the currently active one, and work
does not start on a later milestone before the active one closes.

| Milestone | Contents |
|---|---|
| **M0** — skeleton | Repo layout, config loading (fail-fast on required env), migration runner applied at startup, health endpoint, embedded SPA shell, multi-stage Dockerfile, `docker-compose.yml`, Caddyfile |
| **M1** — auth + movies | Local auth (argon2id) + server-side sessions, **plus OIDC login pulled forward from M5** (D-018); movies: TMDB search, add, mark watched, the watchlist axis, ratings; `user_watch_history` with rewatches, **plus the history-by-date feed over it pulled forward from M2** — movies only, since the episode arm needs M2's catalog tables; poster + backdrop stored locally **through the throttled queue**; TMDB attribution in the UI. *watched* is the only status a movie ever has — **a movie cannot be dropped, in this or any milestone** (see [§6](#statuses)) |
| **M1.5** — show tracking | Pulled forward from M2 on request, because a show page whose "Mark As Watched" is permanently disabled is a dead end. Adds the `shows` and `episodes` catalog tables, `user_show_states`, and a `show_id` on `seasons` (see [D-015](#d-015--the-details-views-may-call-tmdb-live-for-untracked-snapshot-with-bounded-staleness-for-tracked) — a season VIEW must not create rows at all; only tracking writes a season, so the column is **NOT NULL**); `RecomputeShowStatus` as the second writer in `common/status.go`; episode marking and the **"mark whole show watched"** bulk action; show and episode ratings but **not** seasons ([D-020](#d-020--seasons-are-not-rateable)); derived show progress; the show asset tree with every season poster and episode still downloaded eagerly; the show details view gains its snapshot/refresh/stale-serve half; the history feed **gains its episode entries**; and **show watchlisting, also pulled forward on request** — a show is watchlistable from its details page and the watchlist page lists both kinds together; and **removing a single watch entry, also pulled forward on request** — a watch-history list you cannot correct is one where a mis-tap is permanent, so the details-page timeline deletes one row by its id and the status recomputes with it; and **dated watch logging with an optional rating, also pulled forward on request** — [D-009](#d-009--rewatch-history-is-first-class-for-video)'s deferred "log a rewatch" operation, which is what lets the movie and episode pages' watch button stay usable after the first press. The timeline itself runs on **all four** video details pages, scoped three ways — one target, one season's episodes, or one show's across every season. The season and show forms are **scopes, not targets** (neither is ever itself watched), so they are separate query parameters rather than `target_type` values, and at most one narrowing may be sent. The whole-show mark later gained the **bulk dialog** — remaining episodes vs a full rewatch, and per-row dating: now, one fixed instant, each episode's air date, or each season's premiere with a fallback for seasons that have none (see [Bulk actions](#bulk-actions)). **"Mark whole season watched" was then pulled forward too**, on request: the same endpoint's `scope: season` (the season is the target; Specials are refused), the same dialog on the season page, the premiere fallback narrowed to that one season. **The currently-watching home view ("Up Next") was then pulled forward too**, on request, replacing the M0 dummy: started shows only (≥1 episode watch, dropped excluded — a watchlisted-but-never-started show does not appear), and the next episode is the first non-special episode **strictly after the highest watched position** — after S1E2 the answer is S1E3, never S1E1, and a show with nothing after its highest watched episode is absent rather than wrapping around. An unaired or undated next episode stays listed, flagged `aired: false` and badged "Upcoming" on the card, unless the release-date filters remove it — and an episode dated the user's today, which already reads as aired, carries its own `airs_today` flag and an "Airs today" badge; `only_released` splices D-012's predicate verbatim. **Owned copies were then pulled forward too**, on request — they belonged to no milestone: `user_video_copies` records which formats/services a user holds an item on, per movie and **per season** ([D-021](#d-021--owned-copies-are-per-user-and-per-season-for-shows)); the detail pages' "Your copies" tiles stop being a demo, a show-level tap fans out across every non-special season, and the show page's tiles report per-kind coverage ("3 of 5 seasons"). **Online providers were then pulled forward too**, on request — they belonged to no milestone either: the "Watch now" section's streaming half stops being a demo and renders TMDB's watch-provider data for one server-configured country, on the movie, show, season and episode pages, with locally proxied service logos and the JustWatch credit ([D-022](#d-022--online-providers-ride-the-item-snapshot-region-is-server-config)). **The Up Next card's mark-watched action was then pulled forward too**, on request, because a card that could only take you elsewhere made the one thing the view is for a trip through another page — and later **removed from the SPA**, on request: the SPA being desktop-first, a click on the card's poster goes to the episode's details page (a real link), and that page's dated watch dialog is the one place an episode is marked; the SPA's Up Next page itself is read-only. The Android app keeps the action behind a long press on the card, which is a requirement there. The season grid's per-episode tick was later removed: its stills are read-only badges (watched, the user's rating, the TMDB score — the history card's), and the season-level bulk button is that page's only mark action, so no one-tap undated mark remains in the SPA. **The user-set drop / un-drop path was then pulled forward too**, on request, because a show page that could mark and watchlist but never say "I gave up on this" left `dropped` as a value the whole app could read and nothing could write: `POST` / `DELETE /video/shows/{id}/drop`, show-only, idempotent both ways, never a provider call, with the two statements that write the value living in `common/status.go` beside the recomputes — the single-writer rule covers the column, not just the recompute. Only a started show can be dropped (no episode watch, no state row, a 422), the un-drop clears to `watching` and recomputes in the same transaction so a show dropped after finishing returns to *watched*, and Up Next needed no change at all: its query already excluded dropped shows. **Restoring a Ticket Box backup was then pulled forward too**, on request — it belonged to no milestone: `POST` / `GET /video/restore/ticket-box` take the version-2 JSON export of the author's own Trakt client and fold its history, ratings and watchlist into the user's state, replacing the watches of every item the file has watches for and upserting the rest, skipping-and-reporting what sofalog cannot take, materialising untracked items through the ordinary tracking gate, as an in-memory job the SPA polls from Settings → Restore backup ([D-023](#d-023--a-ticket-box-dump-is-the-one-import-path)). **Per-season progress and the episode-rating average on the show page's season grid were then pulled forward too**, on request: two derived, additive per-user fields on each season entry — watched / aired / total for that one season (Specials counting their own episodes, since this is display rather than the completion rule), and the mean of the user's episode ratings in it, a season not being rateable itself ([D-020](#d-020--seasons-are-not-rateable)); both null for an untracked show. **Similar titles were then pulled forward too**, on request — they belonged to no milestone: the movie and show pages' placeholder "Similar" rail renders TMDB's **recommendations** out of the item's own snapshot — no new provider call, stored verbatim in `metadata_json`, every card a foreign title reached by `tmdb_id` with its poster through the cache proxy ([D-024](#d-024--similar-titles-ride-the-item-snapshot)). **The scheduled TMDB refresh was then pulled forward too**, on request — D-006's one scheduler, now carrying two separately configured jobs ([D-025](#d-025--two-refresh-jobs-split-by-current-interest-on-the-row-timestamp)): an **active** job (default weekly) for every movie and show on any watchlist and every followed show still in production, and an **archive** job (default quarterly) for watched movies and followed shows TMDB has ended or cancelled, neither on any watchlist. Both re-fetch a show's root and its **open** seasons only, both are driven by the row's own `fetched_at` rather than a last-run record, and every hourly tick ends with the local status sweep — D-010's whole-table pass — whatever the intervals say. **A person details page was then pulled forward too**, on request — it belonged to no milestone: every cast card with a TMDB person id links to `video/person-details?tmdb_id=`, served live from TMDB on every view and never a catalog row, its filmography marked against the library by TMDB id ([D-027](#d-027--the-person-page-is-always-live-and-never-a-catalog-row)). **Matching watchlists were then pulled forward too**, on request — they belonged to no milestone and carve one narrow, opt-in exception out of "no sharing": a `users.match_watchlist` consent flag only its own account may set, a `match_user` filter on `GET /video/watchlist` that intersects the caller's list with every named consenting user's, and a peer list carrying id and label only ([D-028](#d-028--matching-watchlists-is-opt-in-and-only-ever-shows-the-overlap-with-your-own-list)). **One-way rating sync to the user's own TMDB account was then pulled forward too**, on request — it belonged to no milestone and is the product's first write to a provider: Settings → TMDB account links the user's own account through TMDB's approval page (the link is the opt-in), every local rating write queues a row in an outbox inside its own transaction, a worker drains it in the background, linking backfills the ratings already held, watchlist adds and removes ride the same outbox, and unlinking stops the push without touching TMDB's ratings or list ([D-029](#d-029--ratings-push-one-way-to-the-users-own-tmdb-account)). **A setup step after linking was then added**, on request: per kind, pull TMDB's list into the library once, push sofalog's once, or skip, plus a per-kind switch for the ongoing push that lives on the page afterwards ([D-036](#d-036--the-link-is-followed-by-a-one-time-setup-pull-push-or-skip-per-kind-and-per-kind-switches)). **Favorites were then pulled forward too**, on request — they belonged to no milestone: a third independent axis for movies and shows, modelled on the watchlist byte for byte — `POST` / `DELETE /video/favorites`, a heart beside the bookmark on the movie and show pages, and a Favorites page over `GET /video/favorites`. A favorite is a tracking action and a D-008 reference, keeps the item on the active refresh cadence, mirrors to the linked TMDB account through the same outbox, and stays off the upcoming calendar ([D-030](#d-030--favorites-are-a-third-independent-axis)). **The Jellyfin library scan was then pulled forward too**, on request — it belonged to no milestone and reverses one line of D-021: when `JELLYFIN_URL` and `JELLYFIN_API_KEY` are set, a background scan reads what the household's Jellyfin server holds, matches movies and seasons by TMDB id, and the `jellyfin` copy tile mirrors the answer for every user — read-only, refused by the copy routes, refetched on a schedule and on "Scan now" under Settings → External services → Jellyfin. It never calls TMDB, never adds an item, and reads presence, not playback ([D-033](#d-033--the-jellyfin-tile-mirrors-the-households-server-when-one-is-configured)). **Trending and popular lists were then pulled forward too**, on request — they belonged to no milestone: a Trending page over `GET /video/trending` (today / this week) and a Discover tab over `GET /video/discover` — TMDB's `/discover` listing with its sort orders and filters, the popular list when unfiltered, its option lists from `GET /video/discover/options` — every list served live on every view, paged by TMDB's own `page` behind a "Load more" button and never stored — the person page's rule, an eighth provider call site — each card marked against the library by a local join and linking by local id when the catalog holds it ([D-034](#d-034--the-trending-and-popular-lists-are-always-live-and-never-a-catalog-row)). **Statistics were then pulled forward too**, on request — they belonged to no milestone and reverse one word of §9: a Stats page over `GET /video/stats`, every section computed on the server from the user's own log, ratings and show states for all time or one calendar year in their zone, never stored, never shared, never a provider call ([D-039](#d-039--statistics-are-a-read-only-projection-of-your-own-log-computed-on-the-server-in-your-zone)). **The backup file on the web was then pulled forward too**, on request — it belonged to no milestone: Settings → Backup & restore downloads the Android app's backup file from `GET /video/backup`, and the Restore page's Sofalog backup card restores one through the backup-file importer, so a file made on either side restores on the other ([D-043](#d-043--the-backup-file-is-one-document-written-and-restored-by-both-the-web-and-the-android-app)). **Deleting your data on the web was then pulled forward too**, on request — it belonged to no milestone: Settings → Delete data has the Android app's two actions, *Delete movies and shows* over `DELETE /video/library` and *Delete everything*, which follows it with the TMDB unlink and each account setting back to its default; nothing is deleted on TMDB, and a paired device takes the empty library at its next sync ([D-044](#d-044--the-web-app-can-delete-a-users-library-and-the-server-says-nothing-to-tmdb-about-it)). **Restoring a Trakt account was then added**, on request — it belonged to no milestone: `POST` / `GET /video/restore/trakt` take the zip Trakt's own data export gives, and the user picks between making the titles it names match Trakt and replacing the whole library with it; the Android app has the same restore ([D-045](#d-045--a-trakt-export-archive-restores-a-whole-trakt-account-from-a-file)). **A "For you" list was then added**, on request — it belonged to no milestone: the Trending page is renamed Discover, its tabs are Trending / Popular / For you, and `GET /video/for-you` ranks the titles that the user's own movies and shows recommend, out of the stored snapshots, with no provider call; the Android app's Discover screen has the same tab, ranked on the device ([D-046](#d-046--for-you-ranks-the-recommendations-already-stored-with-your-own-titles)) |
| **M2** — shows, the rest | What M1.5 left: the upcoming calendar — shipped as a poster grid in date order with the date on each card, widened on request to watchlisted shows and to unreleased watchlisted movies ([D-026](#d-026--the-upcoming-calendar-is-a-day-agenda-over-followed-and-watchlisted-items)). **Closed.** |
| **M3** — books | **Withdrawn** ([D-035](#d-035--books-are-withdrawn-from-scope)): the component was specified, its first slice shipped, and the whole of it was then removed when the product narrowed to video and games. The number is kept so M4 and M5 keep theirs |
| **M4** — games | Manual Steam sync with per-game import selection and per-game overwrite choice; achievements + icons; hours played; manual entry of hours and achievements |
| **M5** — the rest | Export archive (OIDC login shipped early, in M1; API tokens moved to the Android track below) |

**The Android app is a track of its own beside the milestones**
([D-040](#d-040--the-android-app-is-a-local-first-client-standalone-or-an-outbox-and-a-snapshot-against-a-server-that-stays-the-source-of-truth)),
in three phases: the standalone app (no server change); the server side — API tokens with the
Devices page, `episodes.tmdb_id`, the snapshot, the configuration read, the command batch, the
backup-file importer and the token's self-revoke; then linking.

**M1 is deliberately more than a movies list with a toggle.** The local-first asset pipeline and the
catalog/per-user split ship in the first slice, because both are architectural — retrofitting either
means rewriting every query and every image path that exists by then. Everything else about M1 stays
as small as possible. See [D-003](#d-003--delivery-is-milestoned-m0m5).

---

## 9. Out of scope

Decided against rather than forgotten:

- **IGDB integration** / metadata for non-Steam games ([D-002](#d-002--steam-is-the-only-games-provider))
- **Rating history** — only the latest rating is kept
- **Reviews and free-text notes** on any media type
- **Game replay history** — games track hours, not sessions. (Video rewatches *are*
  in scope — see [D-009](#d-009--rewatch-history-is-first-class-for-video).)
- **Live check-in progress** (partial-watch position) and **media-player scrobbling** (Plex, Jellyfin,
  Emby, Trakt). `watch_type` records these as provenance labels so a third-party API client can set
  them, but no integration, webhook endpoint or progress tracking is built. The Jellyfin library
  scan ([D-033](#d-033--the-jellyfin-tile-mirrors-the-households-server-when-one-is-configured))
  reads what the server *holds*, never what was *played*: presence, not scrobbling.
- **Trakt / Letterboxd / Goodreads imports through their APIs.** Two **files** are the only imports:
  the Ticket Box dump ([D-023](#d-023--a-ticket-box-dump-is-the-one-import-path)), the user's own
  Trakt client's export, and the archive Trakt's own data export produces
  ([D-045](#d-045--a-trakt-export-archive-restores-a-whole-trakt-account-from-a-file)). Both are read from a
  file the user already holds; sofalog never calls Trakt, holds no Trakt credential and gains no
  Trakt client.
  sofalog's own backup file ([D-043](#d-043--the-backup-file-is-one-document-written-and-restored-by-both-the-web-and-the-android-app)) is not a third-party import: it is read back where it was written.
- **Books** — the third component (Open Library, ownership and reading state) was specified and
  its first slice built, then withdrawn ([D-035](#d-035--books-are-withdrawn-from-scope)). No
  books table, route or provider client exists
- **Explicit game play statuses** (backlog / playing / finished / dropped)
- **A "mark all previous watched" bulk action** (everything up to and including a tapped
  episode). Once planned for M2, dropped by decision: whole-season and whole-show are the two bulk
  marks, and a single episode is logged through the dated watch dialog
- **Social features and sharing** — with exactly one opt-in carve-out: the watchlist's
  matching filter ([D-028](#d-028--matching-watchlists-is-opt-in-and-only-ever-shows-the-overlap-with-your-own-list)), which shows the intersection of your list with a consenting user's
  and nothing else. No feeds, no profiles, no seeing anyone's list, progress, ratings or history.
  Statistics over your **own** log are in ([D-039](#d-039--statistics-are-a-read-only-projection-of-your-own-log-computed-on-the-server-in-your-zone));
  nobody else's ever are, and no number is ever compared across accounts
- **An offline-capable web client, and any two-way merge** — the SPA has no library mirror, write
  queue, or sync layer
  ([D-004](#d-004--works-with-providers-down-is-about-providers-not-about-being-offline-capable)).
  The Android app is the one offline client
  ([D-040](#d-040--the-android-app-is-a-local-first-client-standalone-or-an-outbox-and-a-snapshot-against-a-server-that-stays-the-source-of-truth)):
  it queues commands and takes the server's snapshot, and never merges. Background sync,
  notifications and widgets stay out, as do games in the app.
  The one-way rating push to your own TMDB account ([D-029](#d-029--ratings-push-one-way-to-the-users-own-tmdb-account)) is not a sync layer: it exports
  your opinions outward and, after the one-time setup import ([D-036](#d-036--the-link-is-followed-by-a-one-time-setup-pull-push-or-skip-per-kind-and-per-kind-switches)), reads nothing back
- **Manual entry for movies and shows** — TMDB search is the only path. Manual entry *is* first-class
  for game hours and achievements.

Deferred but anticipated: **importing sofalog's own export archive back in**; the Restore page
carries no placeholder for it. Until it lands, restore is done by restoring the data volume.
The Android backup file's server-side importer
([D-040](#d-040--the-android-app-is-a-local-first-client-standalone-or-an-outbox-and-a-snapshot-against-a-server-that-stays-the-source-of-truth))
is not that archive: it carries a user's video state only — no catalog, no images, no games. It is
reached by a linked device and, since [D-043](#d-043--the-backup-file-is-one-document-written-and-restored-by-both-the-web-and-the-android-app), from the Restore page's Sofalog backup card, beside a
download of the same file on Settings → Backup & restore.

---

## Appendix A — Why these decisions

Reasoning for the rules above that are not guessable from their own statement. Each has a stable id;
`CLAUDE.md` and the skills reference these.

### D-001 — Separate tables per media type

An earlier draft proposed a common `items` table with a `media_type` discriminator and shared
`title` / `cover` / `status` / `rating` / `dates` columns, plus an `episodes` table for TV progress.

**Rejected** because the domains barely overlap — episodes vs. achievements
— so the shared table would be mostly-NULL columns plus a discriminator every single query has to
remember to filter on.

Two traps that came with that draft and are worth naming explicitly:

- The "shared fields" `status`, `rating` and `dates` are **per-user state**, not catalog data. They
  must not live on a catalog table at all, not even temporarily.
- "An `episodes` table for TV progress" conflates two things. `episodes` is a **catalog** table (one
  canonical row per real episode, shared by all users); watch state belongs in a separate per-user
  table.

**The carve-out.** D-001 rejects a discriminator on *catalog* rows. It does not forbid one on
**per-user** tables that legitimately span media types — `user_watch_history` (movie|episode),
`user_video_ratings` (movie|show|season|episode) and `user_video_watchlist` (movie|show) all carry
`target_type` + `target_id`, as do `asset_jobs` and `pending_deletions`. Two prices come with that,
and both are paid by discipline rather than by the database:

- A polymorphic column **cannot have a foreign key**, so deleting a catalog row does not cascade.
  Every delete path removes those rows explicitly in the same transaction.
- Ids are unique only within their own table, so **every** join or predicate through a polymorphic id
  must carry its `target_type` alongside. Omit it and a watch on movie 5 makes episode 5 look
  watched — the query returns the wrong row and nothing about the result looks wrong (D-013).

### D-002 — Steam is the only games provider

An earlier draft listed IGDB alongside TMDB and Open Library.

**Rejected for now:** IGDB is a second API key, a second rate-limit budget, a second metadata mapping
and a second image-variant scheme, all to serve non-Steam games. Manual entry of hours and
achievements already covers that case, and Steam supplies both metadata and artwork.

What keeps this reversible is already required elsewhere: asset directories are keyed by **internal
database id**, not provider id, so adding IGDB later strands no files. Keep it that way.

### D-003 — Delivery is milestoned M0–M5

An earlier draft described v1 as "local auth, movies list, watched toggle", while the product
requirements described every component in full. These are not in conflict — one is a *delivery
order*, the other a *target scope*. [§8](#8-milestones) records the order.

The one deliberate departure: **M1 includes the asset pipeline and the catalog/per-user split**, both
of which that minimal v1 would have skipped. Both are architectural. A movies list that stores
provider URLs and a `status` column on the catalog row is not a smaller version of the real thing —
it is a different thing that has to be rewritten.

**Rejected:** building every component in parallel. Nothing forces the choice technically, but
three half-finished components share no working vertical slice, and the asset queue and auth model
are better validated against one domain before three depend on them.

### D-004 — "Works with providers down" is about providers, not about being offline-capable

Read carelessly together, "network-first PWA caching with an offline fallback page" and "with no
internet access at all, everything except adding items behaves normally" imply an offline-capable
client. They don't.

The requirement is about **provider** reachability. A self-hosted app on a LAN still reaches its own
server when the WAN is down, so the requirement is satisfied **server-side**, by storing metadata and
images locally — not by the client.

**Rejected:** the literal joint reading. It turns a CRUD app into a distributed system with a merge
problem, and directly contradicts the "simple structure / minimal moving parts" goal. Hence: no
IndexedDB mirror, no client write queue, no sync layer.

**Amended by [D-040](#d-040--the-android-app-is-a-local-first-client-standalone-or-an-outbox-and-a-snapshot-against-a-server-that-stays-the-source-of-truth).**
The Android app is offline-capable. This decision still governs the SPA, and its objection — the
merge problem — is what shaped D-040: the app queues commands and replaces its state with the
server's snapshot, so nothing is ever merged.

### D-005 — Achievement icons store a single size

Three rules collide for this one case: two sizes per image; both fetched as provider variants; no
image-resizing code. Steam's `GetSchemaForGame` returns `icon` and `icongray`, which are the same
dimensions in different **states** (earned / unearned), not two sizes. There is no second size to
fetch.

So the two-sizes rule bends — it is the only one of the three that isn't load-bearing, since
achievement icons are already thumbnail-sized (64×64). The thumbnail path resolves to the same file.

**Rejected:** adding a resize step just for achievement icons. It adds an image-processing dependency
and a code path to the whole asset pipeline in order to downscale an image that is already tiny.

Note `icongray` is a *state* variant, orthogonal to sizing: store both if the UI distinguishes earned
from unearned.

### D-006 — Exactly one scheduled job exists

"Sync is manually triggered, there is no scheduler and no background refresh" is scoped to **Steam**.
The upcoming-episodes calendar separately requires a periodic TMDB refresh. Both are true.

Recorded explicitly because "no scheduler" is the memorable phrase and over-generalises easily.
Anything that wants to become a second scheduled job needs a new decision here. The asset download
queue is a background *worker*, not a scheduler — it drains user-enqueued work and never initiates
provider traffic on its own.

The one scheduler is an hourly loop in the video feature. It carries **two refresh jobs** with their
own intervals — active and archive, [D-025](#d-025--two-refresh-jobs-split-by-current-interest-on-the-row-timestamp) — plus the status sweep
[D-010](#d-010--status-is-stored-but-system-maintained) promises. That is still one scheduled job in
this decision's sense: one loop, one clock, one place that initiates provider traffic on its own.
D-025 is the decision that widened what rides it; anything else that wants to ride it, or to tick
on its own, needs another.

### D-007 — OIDC and API tokens ship in M5, but the schema makes room in migration 1

Both features are deferred to M5. The **schema** accommodates them from the first migration:
`users.password_hash` nullable, plus `oauth_identities` and `api_tokens`.

**Rejected:** a strictly minimal first migration with `password_hash NOT NULL` and no
`oauth_identities`. It saves nine lines of DDL and buys a schema migration plus an auth refactor
later.

**Vindicated in M1.** OIDC was subsequently pulled forward into M1 on request, and landed with **no
migration and no auth refactor** — exactly the cost this decision was taken to avoid. API tokens
were later pulled forward too, as the Android app's device pairing
([D-040](#d-040--the-android-app-is-a-local-first-client-standalone-or-an-outbox-and-a-snapshot-against-a-server-that-stays-the-source-of-truth)).

### D-008 — Untracking never hard-deletes

The cleanup rule (last reference dropped → row and assets deleted) is in direct tension with the
durability goal (a provider may no longer serve what we cached). Naming that as "a risk to handle at
implementation time" is not enough — without a mechanism decided up front, the first delete path
written will be an immediate `RemoveAll`.

Hence the queue → confirm → deferred sweep design in
[§5](#cleanup-unreferenced-items-are-removed-but-never-abruptly). The single-directory-removal
property is why the on-disk layout is one directory per item.

**Rejected:** immediate hard delete on last-untrack. One misclick discards local copies that may be
unobtainable — the exact failure the local-first design exists to prevent.

**The reference set is larger than it looks.** A show is referenced by its state row, a watchlist row,
a favorite row, **any** episode watch, a rating on the show, **a season**, or an episode, or an owned
copy on the show, **a season**, or an episode — ten ways, and missing one
deletes data somebody still tracks. Because the polymorphic tables have no foreign keys (D-001), the
sweep must also delete their rows explicitly, *before* deleting the show, since those statements read
`seasons` and `episodes` which the show delete cascades away.

### D-009 — Rewatch history is first-class for video

Earlier drafts recorded at most one watch per episode and stated "the watched date, and nothing else",
with rewatch history explicitly deferred. Both are now reversed: `user_watch_history` holds many
timestamped rows per movie or episode, plus a `watch_type` provenance label.

The reversal was made for consistency with the books component the spec then carried, whose read log
was always multi-entry (books have since been withdrawn — [D-035](#d-035--books-are-withdrawn-from-scope)
— but the reasoning stands on its own). There was never a principled reason for "I read this twice" to be recordable while "I watched this twice"
was not.

**The asymmetry that survives, and why it is not an oversight:** rewatches accumulate, re-ratings
overwrite. *A watch is an **event** — it happened, on a date, possibly repeatedly. A rating is a
**current opinion** — there is only one, now.* Do not "fix" this by adding rating history.

**Rejected:** a `UNIQUE(user_id, target, watched_at)` constraint to make inserts idempotent. It
forbids a legitimate repeat watch — and once `watched_at` is an instant rather than a day, it stops
catching the duplicate it was meant to catch anyway, since two submissions a second apart differ. Idempotency belongs in the service layer instead, which
is why marking watched and logging a rewatch are two distinct operations rather than one. They are
two *modes* of one endpoint, not two routes: both resolve the same target the same way, so
`POST /video/watches` switches on whether the request states a `watched_at`. Stating one is the
user's explicit "this viewing happened, then", and always inserts; omitting one is the idempotent
mark a grid tick or a retry means.

### D-010 — Status is stored, but system-maintained

Status could have been derived on read like progress is. It is stored instead, because it must survive
being read cheaply from a list endpoint, and because `dropped` is not derivable from anything.

`dropped` is a **show** value. A movie's only status is *watched*, which means a movie's status
genuinely *is* derivable — it is `EXISTS(a watch row)`. It stays stored anyway, for the same
cheap-list-read reason and so that one recompute function covers both media types; see
[§6](#statuses) for why a movie has no other status to hold.

**The boundary, stated so it can be enforced:** *anything countable or positional — episode counts,
totals, percentages, "next episode", "last watched" — is computed at query time and never persisted.
`status` is the single stored label; it is written only by the recompute function, must be reproducible
from `episodes` + `user_watch_history` alone, and `dropped` is the one value that is user intent rather
than a derivation.*

This is not in conflict with the derived-progress rule — that rule forbids stored *counters*, and a
status is not a counter. Enforcement is mechanical: a grep asserts a single writer, and a repair query
asserts that any stored status still matches what the log implies.

**Accepted cost.** Eligibility depends on today's date, so a status can go stale with **no write
anywhere** — midnight passes, an episode becomes aired, nothing in the database changed. The recompute
therefore runs as a whole-table pass inside the existing TMDB refresh, which bounds drift to one
refresh interval without adding a second scheduler (D-006). Only the *label* lags: next-episode and
progress take the date as a parameter and are always correct.

**Rejected:** recomputing lazily on read. It puts a write on a read path and makes `GET` non-idempotent.
**Also rejected:** a second cron at midnight — it needs a new decision under D-006 and buys a few hours.

### D-011 — The watchlist is an independent axis

"Want to watch" was a value in the status enum, which made it mutually exclusive with *watching* and
*watched*. It is now its own table for movies and shows.

The precedent was the books component's two axes — ownership and reading status, deliberately
separate because you can own an unread book (books have since been withdrawn,
[D-035](#d-035--books-are-withdrawn-from-scope); the reasoning stands). The same logic applies to video: watchlisting a show you are already rewatching, or
one you dropped and mean to revisit, is ordinary behaviour that an enum forbids for no reason.

**Rejected:** keeping it as a status value stored in a separate table — that would be a storage change
with no behaviour change, which is not worth a table.

### D-012 — Completion counts aired, non-special episodes only

A show is *watched* when every episode that has actually aired, outside season 0, has been watched.

- **Unaired episodes are excluded** because otherwise a currently-airing show could never reach
  *watched*, and the "new episode → back to watching" transition could never fire. The predicate is
  `air_date IS NOT NULL AND air_date <= today` — never `IS NULL OR …`, which would treat an unknown
  date as aired and permanently block completion for any show with an announced-but-undated episode.
  `today` is the **user's** day, in their time zone
  ([D-038](#d-038--every-instant-is-stored-in-utc-every-day-is-measured-in-the-users-zone)): an
  episode dated the 19th has aired at midnight on the 19th where they live.
- **Specials are excluded** because TMDB adds season-0 entries retroactively. If they counted, a
  third-party catalog edit would silently un-complete somebody's show — a status change with no user
  action and no new content. Specials stay individually markable, rateable and present in history.
- A show with **zero eligible episodes** is *watching*, not *watched*. Without that guard "all zero
  episodes are watched" is vacuously true and a freshly added show flashes *watched* before its
  episodes are fetched.

Known limitation, accepted: a specials-only TMDB entry can never reach *watched*. Rare; the escape
hatch is *dropped*.

### D-013 — Catalog rows keep integer primary keys

Every table uses `INTEGER PRIMARY KEY` — SQLite's rowid alias, mapping to `BIGSERIAL` /
`GENERATED AS IDENTITY` on Postgres. Ordinary, boring, and the right default.

**The consequence that makes this worth writing down:** integer ids are unique only *within a table*,
so movie 5 and episode 5 both exist. Everywhere a polymorphic `target_id` appears — in
`user_watch_history`, `user_video_ratings`, `user_video_watchlist`, `asset_jobs` and
`pending_deletions` — the id alone does not identify anything. **The `target_type` predicate is a
correctness requirement, not hygiene.** A query that matches `target_id = 5` without
`target_type = 'episode'` will happily return a watch on movie 5, and the result will look entirely
plausible. Store tests should seed a movie and an episode with the same id and assert they stay
separate.

**Rejected: UUID primary keys.** Making catalog ids globally unique would turn that class of mistake
from "silently wrong row" into "returns nothing" — a real safety gain. It was rejected because the
cost lands everywhere while the benefit is confined to five columns that a single well-stated rule and
one test already cover: 36-byte keys inflate every index and foreign key, SQLite loses the rowid-alias
optimisation (and can't use `WITHOUT ROWID` without breaking dialect portability), asset directories
become unreadable when browsing the data volume, and it adds a dependency and a generation step to
every insert. For a self-hosted app at this scale, the discipline is cheaper than the machinery.

### D-014 — Feature-first packages, no `internal/`, no `cmd/`

*(Amended by [D-037](#d-037--one-package-per-feature-inside-a-component-one-common-no-sibling-imports):
"one package per feature" now means per feature **inside** a media component — `video/upnext`,
`video/lists`, … — not one package per component. Everything below about `internal/`, `cmd/`,
`features/` and the file-convention layering still holds, now per feature package.)*

Code is grouped by **feature** (`auth`, `video`, `games`), not by layer. An earlier draft
used the conventional Go layer layout — `cmd/sofalog` plus `internal/{api,service,store,web}` with
per-feature *files* inside each layer package.

**Rejected** in favour of one package per feature, because the product is explicitly "three
components, each an independently shippable feature": everything about the video domain should sit
in one place, not be sliced across four layer directories. The same applies to the SPA, which groups
routes/components/stores under `src/features/<feature>/`.

The choices that came with it, and their accepted costs:

- **No `internal/`.** `internal/` is a Go toolchain keyword granting compiler-enforced privacy
  against external importers. sofalog is an application, not a library — its public contract is
  `/api/v1`, not its Go packages — so that enforcement buys almost nothing here and costs a path
  segment in every import. Accepted cost: packages are technically importable by anyone who vendors
  the repo.
- **No `cmd/`.** The `cmd/<name>` convention exists for repos building several binaries. sofalog
  builds one; `package main` lives at `server/main.go`.
- **`server/` + `frontend/`** as the two top-level halves, with `go.mod` at `server/` declaring
  module `mbyte.ro/sofalog`. The media features are grouped under a `features/` directory — so
  imports read `mbyte.ro/sofalog/features/video` and the package name in code is still the bare
  feature name (`video.Service`). Grouping them keeps the `server/` root scannable: everything
  under `features/` is a product domain, everything beside it is infrastructure.
- **`auth` stays top-level**, not under `features/`. It is still a feature package (same file
  layering, same rules), but it is cross-cutting — every other feature's requests pass through its
  session middleware — so it sits with the infrastructure it behaves like. `features/` is reserved
  for the media domains a user tracks.
- **Layering survives as a file convention.** One package per feature means the compiler no longer
  enforces handlers → service → store or "only store code touches SQL". The direction still holds,
  carried by the `handlers*.go` / `service*.go` / `store*.go` naming rule and checked by `/verify`
  greps. **Also rejected:** layer *subpackages* per feature (`video/api`, `video/service`,
  `video/store`), which keeps compiler enforcement but triples the package count and forces
  interface plumbing inside every feature — the wrong trade for a "minimal moving parts" app.
- **Shared infrastructure stays flat** next to the features: `config`, `httpx`, `db`, `provider`
  (the metadata clients together), `assets` (the download queue and cache), `web` (the
  embedded SPA server). Features depend on shared packages, never on each other.
- A consequence for tests: with service and store in the same package there are no store interfaces
  to fake — service tests run against a real temp-file SQLite with the real migrations, which is
  what store tests were required to do anyway.

### D-015 — The details views may call TMDB (live for untracked, snapshot with bounded staleness for tracked)

*(Revised: the original decision materialised the catalog row on first view. That reversal is
recorded below under Rejected.)*

The details page must work for movies that are **not tracked yet** — a search result the user is
still deciding on. Storing every search result is forbidden ([§5](#5-local-first-architecture)), so
the line is drawn at tracking:

- **An untracked `tmdb_id` view is served live and stores nothing.** The endpoint fetches
  `/movie/{id}` (credits, external ids, videos and images appended), builds the same DTO the
  snapshot path builds — never a raw provider response — and discards it. No catalog row, no
  eagerly cached images: artwork downloads through the `data/cache` proxy only as the browser
  actually requests it. The response carries `id: null` and `tracked: false`. TMDB being down fails
  exactly this case (503), like search.
- **Tracking creates the row.** Marking watched or watchlisting an untracked movie fetches and
  stores the full snapshot (that is the §5 *add-item enrichment* call site — with TMDB down the
  action fails and nothing is written), then enqueues the movie's **entire details-page media
  set** — poster and backdrop (both variants), both 30-image galleries (both variants), cast
  photos, video thumbnails — through the asset queue into `data/assets/video/movies/<id>/`,
  promoting files the cache already holds instead of re-downloading. Once the queue drains, the
  page renders identically with TMDB fully down, media section included. Until it drains, image
  URLs fall back to the cache proxy per file.
- **A movie with a catalog row is served from its snapshot.** One older than **2 days** is
  refreshed synchronously on view; **if the refresh fails, the stale snapshot is served and the
  failure is logged** — a movie with a local row never returns a 503. A successful refresh also
  reconciles the stored artwork: files the new snapshot no longer names are **deleted** and newly
  named ones enqueued, so replaced artwork never accumulates as orphans. A lookup by local `id`
  never falls through to TMDB — a miss is a plain 404.

- **A show details view behaves exactly like a movie's**, since [M1.5](#8-milestones) gave shows a
  catalog table. An **untracked** show is fetched live from `/tv/{id}` (aggregate credits, external
  ids, videos and images appended — the seasons array rides the show root, so the whole seasons grid
  costs no extra call; `aggregate_credits` rather than `credits`, because TMDB's TV `credits` is the
  *latest season's* regulars only, while the aggregate is everyone credited across every episode
  with a per-actor episode count — what TMDB's own "Series Cast" page shows) and **discarded**: nothing stored, nothing downloaded, `id` null and the
  tracking flags false, and TMDB being down is a 503 because there is no snapshot to fall back on.
  A **tracked** show is served from its snapshot, refreshed past 2 days, and **stale-served** when
  that refresh fails — so a tracked show never 503s. A local `id` miss is a plain 404, never a TMDB
  call. The response contract is the same in all three cases, which is what it was written for.

  One bounded extra: a refresh that finds a season the show did not have before materialises that
  season. Existing seasons and episodes are **not** re-fetched on a view — that would cost one call
  per season every two days per tracked show — so their freshness stays the season view's business
  and the scheduled air-date refresh's ([D-006](#d-006--exactly-one-scheduled-job-exists)).

- **A season details view behaves exactly like a show's.** The season is fetched as
  `/tv/{id}?append_to_response=season/{n},season/{n}/aggregate_credits,season/{n}/credits` — one
  call for the show title, the season document, the season's OWN cast (everyone credited in its
  episodes, with per-season episode counts) and its regular cast; the nested appends come back as
  sibling keys, so the provider folds them into the stored season document under
  `aggregate_credits` and `credits`, the second place after the watch-region prune where a stored
  body is not TMDB's verbatim. The episode page reads its cast out of that same document — the
  season's regulars plus the episode's own `guest_stars`, which TMDB puts on every episode entry —
  so an episode view is still not a provider call site. A season of an **untracked** show is
  fetched by `(show tmdb_id, season_number)` — `/tv/{id}?append_to_response=season/{n}`, one call,
  the root supplying the denormalised `show_title` because the season document does not name its
  show — and **discarded**: nothing stored, `id` null, its episodes' ids null, and TMDB being down
  is a 503. A season of a **tracked** show is served from its snapshot, refreshed past 2 days, and
  stale-served when that refresh fails, so it never 503s. A local-`id` miss is a plain 404, never a
  TMDB call.

  The one bounded write is the show view's, in season form: a tmdb-key view of a **tracked** show
  whose season has no row — TMDB gained a season since the show was written — materialises and links
  that season with its episodes and enqueues its artwork, rather than leaving a season the asset
  diff and the mark path can never see. The show refresh's new-season branch does the same thing
  from the other page; whichever the user opens first wins, and both converge on the same row.

  This is why `seasons.show_id` is **NOT NULL**: a season row exists if and only if its show is
  tracked, so the link is always known at insert time. Relaxing that column is how
  materialise-on-view would come back.

- **An episode details view is a projection of its season's, not a fourth case.** `GET
  /video/episodes/details` addresses a season exactly as the season view does — `season_id`, or the
  show's `tmdb_id` plus `season` — plus an `episode` number, resolves it through the same function,
  and returns one entry of the resulting snapshot with its season and show context denormalised in.
  It adds no table, no provider call of its own and no stored state: every rule above carries over
  unchanged, including that a `season_id` with no row is a plain 404 with no TMDB call, that an
  untracked show's season carries a null `season_id`, and that a season with a row never 503s. An `episode` the season does not list is a 404. The `episodes`
  catalog table that [M1.5](#8-milestones) added does **not** change this: an episode row is what a
  watch or a rating targets, while what the page *renders* still comes out of the season snapshot,
  so there is still exactly one projection and still no second provider call site.

This keeps the details views the **fifth allowed provider call site** in §5. Accepted costs:

- **The refresh GET still performs a write** — an idempotent catalog upsert
  (`ON CONFLICT (tmdb_id) DO UPDATE`), touching no per-user state; two concurrent refreshes
  collapse via the conflict clause.
- **Untracked views are not outage-proof and not cheap to revisit** — every view of an untracked
  movie, show or season is a fresh TMDB round-trip. That is the price of storing nothing; the page a
  user cares about surviving an outage is one they tracked.
- **A row that loses its last reference keeps serving from its snapshot** (strictly better than
  going live and failing on an outage); its rows and files await the
  [D-008](#d-008--untracking-never-hard-deletes) sweep.

**Rejected:** *materialising the row on first view* (the original form of this decision — it made a
GET grow the catalog from mere browsing, left invisible rows and orphaned cache files behind
readers, and forced the D-008 sweep to clean up after a page view rather than after a user choice).
This holds for movies, shows AND seasons; seasons were briefly the exception and no longer are —
browsing a show's seasons left permanent orphan rows that nothing collected, since seasons have no
delete path of their own.

Also rejected: never refreshing (snapshots of tracked movies would fossilise); refreshing in the background after
serving stale (a second worker and a two-request UX for a page that is already waiting on the
response); storing search results wholesale (§5 forbids it, and 20 rows per keystroke is write
amplification for nothing).

### D-016 — Pre-release the schema is one editable baseline, not a migration chain

sofalog is not deployed anywhere and has no users, so there is no database in existence whose
history has to be preserved. Numbering the schema's construction into `0002`, `0003`, … while it is
still being designed buys nothing and costs plenty: `users` would arrive in one file, the movie state
tables in another, and a reader wanting to know the shape of the schema would have to replay four
files and apply the deltas in their head. SQLite makes it worse — dropping a column or changing a
`CHECK` is create-new → copy → drop → rename, so an early wrong guess becomes a permanent scar in
the file that documents it.

So until release the schema is a **single baseline**, `server/migrations/sql/0001_init.sql`, and
changing it means **editing that file** and recreating the development database. It is the schema as
one readable document.

**Release flips this permanently.** Creating `server/migrations/FROZEN` freezes the baseline; from
then on every change is a new numbered file and the baseline is immutable, because from that moment
a database exists that cannot be recreated. **This happened at v1.0.0**: `FROZEN` exists, and the
next schema change is `0002_*.sql`. Two mechanisms enforce it rather than prose:

- `.claude/hooks/guard-immutable.sh` blocks edits to any migration except the un-frozen baseline.
- `db.Migrate` records a checksum per applied file and **fails at startup** when an applied file no
  longer matches, telling the developer to recreate the database. Without this, editing the baseline
  is silently skipped on an existing database — the worst outcome available, a database missing the
  change while reporting itself fully migrated.

This does **not** loosen anything else. The baseline still carries the shapes that exist for the
sake of later milestones ([D-007](#d-007--oidc-and-api-tokens-ship-in-m5-but-the-schema-makes-room-in-migration-1),
the reserved `CHECK` values), because those exist to avoid *post-release* migrations, which is
exactly the constraint that survives the freeze.

**Rejected:** dropping the migration runner for a plain `schema.sql` applied at startup. It reads
the same pre-release and throws away the machinery — plus its tests — that release needs on day one.
The runner already handles a one-file set; only the immutability rule needed a pre-release carve-out.

### D-017 — Video thumbnails are proxied from YouTube, not hot-linked

The movie details page has a media section mirroring TMDB's own: tabbed videos, backdrops and
posters. Backdrops and posters are TMDB images and need nothing new. Videos are the awkward case —
**TMDB lists a video by its YouTube id and hosts no frame of it.** So a video card has three options,
and all three cost something:

- **Hot-link YouTube's thumbnail.** Free, but it puts a provider URL in an API response and in the
  DOM, which §5 forbids outright, and it makes every viewer's browser issue a request to Google from
  every details page — with whatever cookies that carries. A self-hosted tracker leaking a page view
  to a third party per movie is precisely the shape this project exists to avoid.
- **No thumbnail.** A gradient tile with a play glyph. Costs nothing and stays inside the three
  providers, but a media gallery whose largest tab shows no images is a poor version of the feature.
- **Proxy the frame**, the same way TMDB posters are already proxied.

Proxying wins. It keeps the two rules that actually matter — **no provider URL ever reaches the
client**, and **no render path waits on a provider** — while the section still looks like a media
section. `server/provider/youtube.go` is a credential-free image client with its own rate limiter;
`/api/v1/video/youtube-thumbs/{key}` serves from `data/cache` and fetches on the first miss, exactly
like the poster proxy. The browser talks only to sofalog.

**What it honestly costs:** a fourth external host, outside the three *metadata* providers the spec
otherwise enumerates. YouTube supplies no metadata here — TMDB already named the video — it is an
image source and nothing more, which is why this does not reopen
[D-002](#d-002--igdb-is-out-of-scope): the argument there was about a second source of *truth*.

**Single size variant**, unlike every other image (§5): `mqdefault` at 320×180. YouTube's larger
`maxresdefault` 404s for anything but major releases and `hqdefault` is 4:3 with black bars, so there
is no reliable second 16:9 variant to fetch — the same reasoning as
[D-005](#d-005--achievement-icons-store-a-single-size). Video cards link out to YouTube rather than
opening the lightbox, so nothing needs the larger frame.

**Rejected:** embedding the YouTube player (every objection to hot-linking, plus an iframe and a
third-party script); adding YouTube as a configured provider with a Data API key (a key and a quota
to obtain nothing — the thumbnail CDN needs neither); using the movie's own backdrop as each video
card's image (implies the frame is from that video when it is not).

### Rejected stack alternatives

| Option | Why rejected |
|---|---|
| Angular / heavy SPA + separate API containers | 3–5× complexity for a CRUD app; no real server-resource benefit at this scale |
| htmx server-rendered UI | Great fit technically, but a Svelte SPA guarantees the public API is complete (dogfooding) and keeps the frontend familiar territory |
| Flutter Web | Canvas rendering: heavy load, poor web-native behaviour. Flutter remains a good option **later** as a native mobile client of the API |
| Next.js | Coherent stack, but the heaviest option (Node runtime, 150–300+ MB RAM, framework churn) — conflicts with the minimal-resource goal |
| Quarkus / Spring Boot (native) | Genuinely viable (native images reach ~50–100 MB RAM), but Go chosen for learning value and fit with the self-hosted ecosystem |
| Stateless JWT auth | Unnecessary for a single-server app; server-side sessions are simpler and revocable |
| nginx in front | Go serves static files fine; Caddy chosen solely for automatic TLS |

### D-018 — configuring OIDC disables local authentication entirely

When `OIDC_ISSUER`, `OIDC_CLIENT_ID` and `OIDC_CLIENT_SECRET` are all set, the built-in
email/password paths stop working: `/auth/login`, `/auth/setup`, local user creation and password
changes all return 404 with a message naming the reason, and the boot probe never reports
`setup_required`. Account management that is *not* authentication — listing, deleting, setting an
email — stays available.

The point of single sign-on in a self-hosted deployment is that there is exactly **one** place where
credentials live and exactly one place to revoke them. A password that still works alongside the IdP
is a second, unaudited way in that survives an account being disabled centrally — which is the
failure SSO is adopted to prevent. One auth path is also one path to reason about: no question of
which takes precedence, no half-migrated accounts.

A **partial** OIDC configuration is a startup error rather than a fallback, for the same reason: a
typo in the issuer must not quietly leave password login open on an instance the operator believes
is SSO-only.

**Rejected:** a break-glass `OIDC_ALLOW_LOCAL_ADMIN` escape hatch for IdP outages. It reintroduces
precisely the standing password surface the decision removes, in the highest-privilege account.
Config is validated fail-fast at startup, so recovery from a bad provider setting is to fix the
environment and restart — not to keep a spare key under the mat.

**Consequence:** an account attaches to an identity by **verified email only** — which, since
[D-019](#d-019--the-email-is-the-identity-the-display-name-is-only-a-label) made the email the
identifier, is simply "the addresses match". An unverified address never links (it would let anyone
who can set their own email at the IdP seize an account), and a sign-in carrying no verified email
at all is **refused** rather than provisioning an account nobody can reach — without one there is
no identifier to key on. An address that differs from the one someone registered with is corrected
by an admin under Settings → Users, which is why that affordance exists.

### D-020 — seasons are not rateable

Movies, shows and episodes carry ratings. **A season does not**, even though `user_video_ratings`
admits a `season` target type that could hold one.

A season is a **packaging unit**, not a work. The show is the thing a person has an opinion about,
and the episode is where the opinion gets specific — "season 4 was the good one" is a statement
about its episodes, and the app can already show that as a run of episode ratings. A third control
on a third page buys a value nobody sorts, filters or averages by, and it splits the user's attention
between three scales where two are enough.

**The `CHECK` keeps the value.** Narrowing it to three types is the one version of this decision that
cannot be undone: SQLite cannot alter a `CHECK` after the fact, and once the baseline freezes
([D-016](#d-016--pre-release-the-schema-is-one-editable-baseline-not-a-migration-chain)) the column
is immutable. So the schema stays permissive and the **service** refuses — one entry in
`RateableTargets` in `server/features/video/common/service_tracking.go`, with the refusal surfacing as a
422. Reversing this decision is adding `"season"` to that slice and wiring the shared rating control
(the score stack and its rate dialog) into the season page's ratings row; nothing else changes, and `seasons.id` is the id it
would target.

The season page's "Your rating" slot therefore holds no control: it renders the **average of this
user's episode ratings**, with a rated-of-total count ("7 of 13 episodes rated") and a note that
seasons aren't rated directly. That is the "run of episode ratings" made legible at season level —
a derived display recomputed from `user_video_ratings` per request, never a stored season rating —
and it reads as a decision where a silently absent control would read as an oversight.

### D-019 — the email is the identity; the display name is only a label

`users` has no `username`. The **email** is `NOT NULL UNIQUE` and is what you log in with and what
an OIDC sign-in matches on. A separate nullable `display_name` carries the human label, and is
deliberately **not** unique.

One identifier, shared by both auth modes, removes a class of reconciliation. Previously a username
was the local credential while email was the OIDC linking key, so the two paths could disagree about
who an account belonged to — and provisioning had to *derive* a unique username from an IdP claim,
sanitising it into a restricted charset and appending `-2`, `-3` on collision. That machinery
existed only to manufacture uniqueness that the email already had. It is gone.

Non-uniqueness of the label is the point of the split: two people in a household may both be
"Alice" and nothing breaks, because nothing keys on it. It is presentation, so an empty one falls
back to the email's local part **in the client** rather than being stored pre-filled — which keeps
"never set a name" distinguishable from "chose one that happens to match the address".

**Rejected:** keeping `username` as an optional display field. It reads as an identifier, would
have kept its uniqueness constraint out of habit, and invites code to authenticate against it again
later. Dropping the column is what makes the rule enforceable rather than merely intended.

### D-021 — owned copies are per-user, and per-season for shows

`user_video_copies` records which formats or services a user holds an item on — one row per
`(user, target, kind)`, with six kinds: `jellyfin`, `dvd`, `bluray`, `uhd`, and the unbranded
`physical` / `digital`. Four rules define the axis:

- **It is an independent axis, exactly like the watchlist (D-011).** Owning a copy says nothing
  about having watched it and never appears in a status `CHECK`. The precedent is D-011's again: an
  ownership axis was already the model for the watchlist, and a video copy is literally ownership.
- **For a show, copies live on seasons — `show` is a scope, never a stored target.** A show is not
  itself "owned on DVD"; its discs are, and season 1 on DVD beside season 2 on Jellyfin is the
  normal case, not the edge case. So the writable targets are `movie` and `season`, and a
  show-scoped call fans out to one row per **non-special** season — the mirror image of the bulk
  watch, where the season/show scopes name groups of episode targets. Specials never ride a
  show-level action (they are box-set extras the way they are completion extras, D-012) but stay
  fully manageable from their own season page. The show page renders coverage per kind
  ("3 of 5 seasons") rather than a boolean, because a boolean would have to lie about partial sets.
  The **episode** page is the same rule read downward: an episode owns nothing, so it borrows its
  season's copies (`EpisodeDetails.season_copies`) and shows them read-only, sending the user to
  the season page to change them. Displaying nothing there would be worse — "do I have this?" is a
  question you ask at the episode, and its honest answer lives one level up.
- **A copy is a reference and a tracking action.** Adding one to an untracked item materialises it
  (D-015) and syncs its assets — "I own this" is the strongest possible claim of interest, so a
  copies-only item must render from its snapshot and survive the D-008 sweep. `MovieReferenced` and
  `ShowReferenced` each carry copy arms; the show check carries **defensive** arms for `show`- and
  `episode`-target copies too, which are unwritable through the API but admitted by the CHECK — the
  same posture as the season-rating arm.
- **The CHECK keeps `show` and `episode`, and the six kinds are the CHECK.** Target types follow
  the D-020 pattern: SQLite cannot alter a CHECK later, so the column admits all four and the
  service allow-list is where the refusal lives. The kind list is enforceable in the CHECK today
  because the baseline is editable (D-016); once `FROZEN` exists, adding a kind is a
  create-copy-drop-rename migration — accepted, because an open TEXT column would trade that one
  future migration for permanently unvalidated data.

**Rejected:** a show-level copy row ("the complete series on DVD") beside the per-season rows. Two
granularities of the same fact must be reconciled everywhere they are read — is a show "on DVD"
when the show row says yes but half its season rows are missing, or vice versa? The per-season
representation can express the complete-series case (every season carries the kind); the reverse is
not true, so only the per-season form is stored and the show level is derived.

**Rejected, then partly reversed:** scrobbling or library-syncing against the named services. As
written here, `jellyfin` was a shelf label the user sets by hand, not an integration.
[D-033](#d-033--the-jellyfin-tile-mirrors-the-households-server-when-one-is-configured) later
made the `jellyfin` kind the answer of a **library scan** when a Jellyfin server is configured —
presence on the server, read in the background, never playback. §9's exclusion of media-player
**scrobbling** (Plex, Jellyfin, Emby, Trakt) is unchanged: nothing the scan reads touches the
watch history.

### D-022 — online providers ride the item snapshot; region is server config

The details pages answer "where can I watch this" from TMDB's watch-provider data. Four rules keep
that from costing anything:

- **It rides the existing calls, so it is not a new provider call site.** `watch/providers` is
  appended to the `/movie/{id}` and `/tv/{id}` requests the details snapshot already makes, and is
  parsed back out of the stored body like `credits` and `images`. §5's "no provider call on a render
  path" is therefore untouched, and a tracked item lists its providers with TMDB down. The cost is
  that availability — which really does change weekly — is only as fresh as the 48-hour snapshot
  window (D-015). Accepted: a stale row that says "Netflix" is a far smaller failure than a details
  page that cannot render without the network.
- **The snapshot is pruned to the configured region at fetch, and says which.** TMDB returns every
  country in one document: for *The Matrix* that is 111 of them and 87 KB of a 196 KB response —
  about 45% of the snapshot, to render one country. So `PruneWatchProviders` keeps `region`'s
  listing and writes a `sofalog_region` marker beside it before the body is stored. This is the one
  place a stored body is **not** TMDB's verbatim, which is the price of the saving; only the top
  level is re-serialized, and the pruned section still keys by region, so one parser still serves
  both a fresh fetch and a stored row. The marker is what makes a changed `TMDB_WATCH_REGION`
  self-healing: an empty `results` alone cannot distinguish "nothing listed here" from "pruned to
  somewhere else", so without it a region change would silently render nothing until each item aged
  out of its 48-hour window. With it, the same probe that backfills a widened append asks for
  **one** refresh per item on its next view.
- **The region is server config, not per-user.** One household is one country in the overwhelming
  case, and a per-user region would mean a `users` column, an endpoint and a settings control for a
  value nobody in a shared install would set differently. Making it per-user later is additive.
- **"No answer" and "the answer is nothing" are distinct, and the DTO field is nullable to keep
  them apart.** Null means no listing was available to read; an empty provider list means TMDB
  answered for the country and named nobody. Collapsing the two would force a choice between
  staying silent when there is something to say, and asserting an unavailability nobody checked —
  and the second is the kind of confident wrongness a local-first app cannot afford.
- **Seasons and episodes borrow the show's; provider logos live in `data/cache`, never
  `data/assets`.** TMDB publishes providers per movie and per show only, so a season and an episode
  read the owning show's row — a local read, never a fetch, and null while the show is untracked.
  The logos go through the existing image proxy (one variant, like achievement icons in D-005 and
  video thumbnails in D-017) because they are provider *branding*, not the item's artwork: filing
  them under an item's asset directory would put a weekly-changing set in front of a reconciler
  that deletes everything its desired set does not name (D-008's tree).

**Rejected:** fetching providers live on the details render, to keep availability current. That is
precisely the call §5 forbids, and it would make a page that works offline today fail when TMDB
does.

**Rejected:** a `watch_providers` table. It is a snapshot of somebody else's data, read only in one
place, keyed by nothing sofalog owns — exactly the shape `metadata_json` exists for (D-001's
per-media-type tables hold what sofalog reasons about; this is not that).


### D-023 — a Ticket Box dump is the one import path

§9 rules out Trakt, Letterboxd and Goodreads imports, and this decision does not reverse that: it
admits one **file**, from one app, and nothing over the wire. ([D-045](#d-045--a-trakt-export-archive-restores-a-whole-trakt-account-from-a-file)
later admitted a second file by the same reasoning — the archive Trakt itself exports — so "the
one import path" in this heading now reads "the first".) Ticket Box is the author's own Trakt
client, and its backup export — watch history, ratings, watchlist and favorites, each entry
addressed by TMDB id — is the record a first-time sofalog user already holds. Refusing it would mean re-marking a
decade of viewings by hand, which is the failure "your data lives on your server" exists to avoid.

- **A file, never Trakt's API.** The dump is read from an upload; sofalog gains no Trakt client, no
  credential, no fourth provider. The only provider traffic a restore causes is the materialisation
  of items the file names that are not yet in the catalog — the same add-item enrichment call every
  tracking write makes (D-015), through the same `ResolveTrackedShow` / `RefreshMovie` gate. Nothing
  about "no provider call on a render path" changes.
- **One version at a time — now 5 — decoded strictly.** Ticket Box's version-1 export identified an
  episode by the
  episode's own TMDB id and nothing else — no show id, no season or episode number — and TMDB has no
  endpoint that resolves one of those. Rather than add a Trakt lookup to bridge the gap, the export
  was extended (version 2 carries the show's TMDB id and the position on every episode entry, adds
  the watchlist, and writes UTC), and sofalog refuses anything else with a 422 that says so. The
  decode disallows unknown fields because `schemaVersion` **is** the compatibility mechanism: a field
  the version does not define is a shape change and should bump the version, not slip through. The
  two sides move in lockstep and only the current version is read: version 3 dropped every Trakt
  id, 4 added the `favorites` section (movies and shows, each with a `favoritedAt`, imported
  insert-if-absent like the watchlist and mirrored to a linked TMDB account like every favorite,
  D-029/D-030), and 5 added an `imdbId` that is accepted and ignored.
- **Replace, scoped to what the file has watches for.** The user said the dump wins where the two
  disagree. "Wins" is defined as: for every movie or show the file has **watch rows** for, this
  user's existing watch rows for that item (every season, for a show) are deleted and the file's
  inserted, in one transaction with one status recompute. An item the file only rates, watchlists or
  favorites keeps its watches — a rating names no viewing, so it is no evidence about the log. Items the file
  does not name are untouched. This is what makes re-running the same file idempotent, and what
  makes "run it again" the whole recovery story below. Merge-and-dedupe heuristics (same target and
  timestamp?) were rejected: two sources that disagree about when a viewing happened have no
  reconciliation the app can defend, and the dump is the older, richer record.
- **Skip and report, never fail.** A ten-thousand-row import that aborted on its first season rating
  would be useless, so every entry sofalog cannot take is one line in the report with a stable
  reason: a season rating (D-020 — the refusal is the same `RateableTargets` policy), a season or
  episode on the watchlist (`watchlistTargets`), an entry with no TMDB id, an instant in the future
  or unparsable, an episode TMDB's listing lacks, a show TMDB does not know or could not be fetched.
  A report line must be actionable, so each names its movie or show by the catalog title (looked up
  locally when the job ends) and the SPA links it — and its season — by TMDB id; a missing episode
  also carries a hint deduced from the numbers TMDB lists for that season: specials (numbered
  differently on Trakt and TMDB), a season TMDB lacks, a number past the season's last, or a gap
  mid-season — the last two being how TMDB lists a two-part episode as one.
  After three consecutive provider outages the run stops asking and skips everything that would need
  a fetch, while items already local still import — an untracked show costs a full materialisation
  with its own timeouts, and a dead TMDB must not turn a restore into an hour of failing.
- **One transaction per movie or show, materialisation outside it.** The same shape as every other
  tracking write, for the same reason: under WAL the single writer must not be held across network
  calls. The clock is read once per group, not once per run — an import can cross UTC midnight, and
  D-012's aired predicate must not lag by the end. The file's instants move `watched_at` and nothing
  else; a rating's `updated_at` does take the file's `ratedAt`, because a restore reproduces the
  source's record where `MarkWatched` stamps a fresh opinion.
- **An in-memory job, one per user.** A durable job table would survive a restart, but resuming is
  the hard part of one — which groups committed, whether a half-materialised show is whole — and
  replace semantics already make the next run converge. So a restart loses the progress display and
  nothing else. The job outlives its request (the goroutine runs on a context detached from the
  request's cancellation) and is cancelled at process shutdown; a second start while one runs is a
  409. There is no cancel route: re-running is the correction.
- **The restore needs no episode TMDB id column — it resolves by the id first all the same.** The
  position within the show stays the handle every other path uses. The file's episode id is not
  ignored, though: an export's positions are whatever Ticket Box cached, and TMDB renumbers — a real
  backup named Top Gear's specials 0x1–0x15 where TMDB now lists them at 0x401 and up, so a
  position-only import skipped them. The id needs no column to be useful here, because every stored
  season document keeps TMDB's episode ids verbatim: the restore reads the show's season documents,
  places the entry by its id within that show, and falls back to the position only when the file
  has no id or the show's listing does not know it. Restore-only; no other path changes.
  **A nullable `episodes.tmdb_id` was added later for a different caller**
  ([D-040](#d-040--the-android-app-is-a-local-first-client-standalone-or-an-outbox-and-a-snapshot-against-a-server-that-stays-the-source-of-truth)),
  deliberately **not unique**, so the baseline comment's objection — a second UNIQUE would turn a
  TMDB renumber into a hard failure of the refresh upsert — still holds. The restore keeps reading
  the season documents.

**Rejected:** a Trakt API lookup to resolve version-1 files. It would have made sofalog a Trakt
client for one purpose, added a rate-limited provider (about fifty minutes of lookups for a real
library at Trakt's ceiling), and contradicted §9 for a problem the export's author could fix at the
source.

**Rejected:** a `restore_jobs` table, and a `DELETE` route to cancel. See the in-memory bullet.

### D-024 — similar titles ride the item snapshot

The movie and show details pages each end with a "Similar movies" / "Similar shows" rail. It renders
TMDB's **recommendations** for the item, and it arrives the way D-022's providers did: appended to
the one `/movie/{id}` or `/tv/{id}` call the snapshot already makes, stored, and parsed back out at
projection time. Nothing about §5's call-site list changes.

- **It rides the existing calls, so it is not a new provider call site.** `recommendations` is
  appended to `MovieDetails` and `TVDetails` beside `credits`, `images` and `watch/providers`. A
  tracked item's rail therefore renders with TMDB down, and an untracked view gets it from the same
  live body it gets everything else from. A dedicated `/similar` route answered on render would be
  the sixth provider call site §5 forbids.
- **TMDB's `recommendations`, not its `similar`.** TMDB publishes two lists. `similar` matches on
  keywords and genres and is noticeably noisy; `recommendations` is built from what its users watch
  together and is the list TMDB's own title pages show. The rail keeps the "Similar" label because
  that is what a reader expects the section to be called — the source is an implementation choice.
- **Stored verbatim.** Unlike the providers section, which spans every country and had to be pruned
  to one (D-022), a recommendations page is one list of at most twenty compact entries. It is stored
  byte for byte like `credits` and `images`; the fold and the region prune stay the only two places
  a stored body is not TMDB's. One page only — a second page is a second call, and twenty is already
  more than a rail scrolls.
- **Movies and shows only; a season and an episode carry no rail.** TMDB publishes recommendations
  per movie and per show, so `TVSeasonDetails` does not append the section and the season and
  episode DTOs do not borrow it downward the way they borrow `streaming` — a season page recommending
  whole shows would answer a question nobody asked there.
- **Every entry is a foreign title as far as the snapshot goes.** A recommended movie or show gains
  no catalog row by being recommended (D-015), and its poster goes through the poster proxy into
  `data/cache`, **never** `data/assets`: it is not this item's artwork, and filing it under the
  item's directory would put it in front of a reconciler that deletes whatever the item's desired
  asset set does not name. The DTO carries no `media_type`, because a movie's list holds movies and
  a show's holds shows — the page already knows the kind.
- **The rail is marked against the library per request.** The library may already hold a
  recommended title, so each entry carries the trending entry's marks (D-034) — the local `id`,
  `watched`, `in_history`, `watchlisted`, `favorited`, `dropped` — and the user's own
  `user_rating`, joined by `tmdb_id` within the rail's own kind. It is the person page's local join
  (D-027), computed on read and never stored in the snapshot, for a tracked and an untracked page
  alike. A card links by the local id when there is one, else by `tmdb_id`. The Android app reads
  the same marks from its own database.
- **`similar` is never null.** D-022 distinguishes "no listing to read" from "TMDB named nobody"
  because the page words them differently. A rail does not: "no section yet" and "no
  recommendations" both render the same empty note, so the field is a plain array and the missing
  case is decided elsewhere — the two missing-sections probes gained a `recommendations` clause, so
  every existing row refetches once on its next view and then never again for this reason.

**Rejected:** a `GET …/similar` route fetching live on render. The whole point of §5 is that a page
of a tracked item never waits on TMDB.

**Rejected:** materialising recommended titles as catalog rows, or storing the list in a table of its
own. It is TMDB's opinion about other titles, read in exactly one place; that is what `metadata_json`
is for (D-022's argument).

### D-025 — two refresh jobs, split by current interest, on the row timestamp

The scheduled TMDB refresh ([D-006](#d-006--exactly-one-scheduled-job-exists)) was pulled forward from M2 and shipped as **two jobs on
one hourly loop**, each with its own interval. Nine rules hold it:

- **Two jobs, two intervals.** The **active** job (`TMDB_REFRESH_INTERVAL`, default 7 days) covers
  every movie and show on **anyone's** watchlist or among anyone's favorites (D-030), plus every
  followed show TMDB still lists as in production. The **archive** job (`TMDB_ARCHIVE_REFRESH_INTERVAL`, default 90 days) covers watched
  movies and followed shows TMDB marks `Ended` or `Canceled`. What someone is waiting for changes
  weekly — air dates, a release date, a new season; what they have finished with changes only in
  artwork and streaming listings, and that moves in months. `0` disables a job.
- **The watchlist and the favorites always win.** The archive arms all begin with *not on any
  watchlist and not among anyone's favorites*, so the two selections are disjoint and either row
  means the faster cadence whatever the production status. Those are the two places a user says
  "I am still interested".
- **Production status, not user status, splits shows.** A show the user has finished but TMDB still
  lists as returning gets new episodes — exactly what the calendar exists to surface — so it stays
  active. A `NULL` production status counts as in production until TMDB says otherwise. "Followed"
  is any non-dropped state row (which exists iff the log holds an episode watch, D-010), and it is
  read across all users: one user dropping a show must not starve another's calendar.
- **Ended shows are refreshed at all.** Revivals happen, specials land years later, and streaming
  availability moves; the cost is bounded by the slow cadence rather than avoided.
- **The row timestamp is the schedule.** There is no last-run table and no job state that survives
  the process. A pass selects the items of its class whose `fetched_at` predates now minus that
  job's interval — `fetched_at` is fixed-width RFC3339 UTC, written for exactly this range predicate
  — so a restart or a week of downtime self-heals on the first tick, and a page view that refreshed
  an item on its own simply postpones it. Movies use the details view's own pair (`RefreshMovie` +
  the asset reconcile); shows use `RefreshShow` (root + seasons TMDB has added since) and then their
  open seasons.
- **Open seasons only.** A season is re-fetched only if it is the show's highest-numbered one or a
  non-special season still holding an undated or future episode, and its own snapshot is due.
  Specials are left out of the undated arm because undated specials are common and permanent. A
  closed season is never re-fetched by the job; the season page's 48h rule still covers it on view.
  Open seasons are computed **after** the root refresh so a season the root just materialised is not
  fetched twice.
- **An episode that aired since the snapshot refreshes its show whatever the age.** The active job
  carries one arm that is not a cutoff: a followed show holding a non-special episode dated after
  the day its season was last fetched, and on or before today, joins the pass, and that season is
  refetched with it. Air day is when a stale snapshot is most visible — a date TMDB moved after the
  last fetch reads as aired, and an episode announced since is missing, so the show would leave
  Up Next once the aired one is watched. Both days are read in the server's default zone (the job
  has no user), compared in Go because no portable SQL knows the day an instant falls on. A
  snapshot taken on the air day counts as current, so one refetch ends the arm, and because it
  moves `fetched_at` it restarts the interval rather than adding to it: a weekly show still costs
  about one fetch a week, now on the day it airs. It rides the active job only — `0` there turns
  it off — and it is the one case an `Ended` show is fetched outside the archive cadence.
- **The status sweep is local and hourly.** Every tick ends by running `RecomputeShowStatus` for
  every non-dropped (user, show) pair holding a state row or an episode watch — D-010's whole-table
  pass, done as a loop over the scoped single writer so there is still exactly one recompute in the
  codebase. It touches no provider and runs whatever the intervals say, even with both jobs disabled
  or no TMDB credential; it is what flips `watched → watching` when an episode aired overnight with
  nothing fetched.
- **Failure keeps the snapshot.** A fetch that fails leaves the row and is retried next tick; three
  consecutive outages trip a breaker shared by both passes for the rest of the tick. A TMDB 404
  keeps the row — the log may reference it — and silences that item for one interval, in memory,
  so a removed title is not asked for every hour.

**Rejected:** a last-run table. Resuming is the hard part of one, and the row timestamps already
say what is due. **Rejected:** per-user selection — the catalog is shared, so an item is due once.
**Rejected:** re-fetching every season of a selected show; a twenty-season show would cost
twenty-one calls a week to learn nothing. **Rejected:** a recency window on watched movies (the
original sketch refreshed only those released in the last two years) — the archive cadence makes
the distinction unnecessary and the rule simpler. **Rejected:** a stored "next episode air date"
on the show to drive the aired-since arm — the episode rows already hold every date, and a second
copy would need its own refresh.

### D-026 — the upcoming calendar is a day agenda over followed and watchlisted items

M2's calendar shipped as `GET /video/upcoming` and the SPA's **Upcoming** page, widened on request
beyond §6's original "followed shows" to two more sources. Seven rules hold it:

- **Three sources, one window.** Unwatched, dated, non-special episodes of every show the user
  **follows** (a non-dropped `user_show_states` row — which exists iff the log holds an episode
  watch, [D-010](#d-010--status-is-stored-but-system-maintained)) **or has on their watchlist**, and
  unwatched **movies on their watchlist** with a release date in the window. A watchlisted show the
  user has not started is exactly what a calendar is for — "when does this begin?" — and a movie's
  release date is the same question with one entry.
- **Dropped wins over the watchlist.** §6 already excluded dropped shows from the calendar; a
  watchlist row does not override the user's explicit "I gave up on this".
- **Today is in, and the window is `[from, from + days)`.** An episode airing today is the most
  useful entry on the page, and the `NOT EXISTS` on the watch log is what makes it leave once
  marked. That overlaps [D-012](#d-012--completion-counts-aired-non-special-episodes-only)'s aired
  predicate by one day deliberately: `listUpcoming`'s window is the **complement** of
  `EligibleEpisode`, not that constant, and the two are never to be unified — one decides
  completion, the other display. `days` is 1..366, default 90; the SPA offers two weeks, a month,
  three months and a year.
- **`from` is the user's day.** The server defaults to the user's today in their time zone, and the
  SPA sends that same day explicitly. A calendar headed "Today" must agree with the viewer's clock,
  and west of Greenwich in the evening UTC today is already local tomorrow. Completion, the status
  sweep and Up Next's `aired` measure "today" in the same zone
  ([D-038](#d-038--every-instant-is-stored-in-utc-every-day-is-measured-in-the-users-zone)), so the
  calendar and the aired predicate can no longer disagree about which day it is.
- **Undated episodes and specials are out.** A calendar entry needs a date; an announced-but-undated
  episode is surfaced by Up Next with its Upcoming badge, which is the honest place for "coming,
  when TMDB knows". Season 0 never gates completion and TMDB dates it loosely.
- **The API is flat; the client folds.** Entries are ordered by date, then case-folded title, then
  show id, season and episode — one `UNION ALL` over the two arms so ordering has one definition, in
  SQL, with the sort key emitted as a result column (a compound SELECT may only order by its result
  columns on both engines). The SPA collapses a same-show, same-season, same-day run — a whole
  season released in one day — into a single card and otherwise keeps the server's order. This is
  the history feed's convention: grouping is presentation.
- **One poster grid, the date on the card — not a month grid.** A month grid spends most of its
  cells on empty days in a personal library and collapses below 600px. The app's poster grid — the
  same card size as Up Next, the watchlist and history — in date order, with each poster carrying
  its date in a corner badge ("Today" and "Tomorrow" highlighted), reads the same at every width,
  needs no per-device fork, and needs no day headings that would only repeat what every card says.

**Rejected:** a month-grid calendar (above). **Rejected:** day sections with a heading bar over each
day's cards — tried first; a single-card day is a bar and one poster, and the badge on the poster
says the same thing in less room. **Rejected:** server-side grouping — a nested response shape for
what is one ordered list. **Rejected:** two per-kind queries merged in Go — the ordering
rule would then live in two languages, and `strings.ToLower` and SQL `LOWER` disagree on non-ASCII.
**Rejected:** a wide nullable `UNION` row carrying both catalog shapes — the watchlist store already
rejects scanning two shapes through one row; identity columns plus the feed's projection helpers
keep poster choice in one place. **Rejected:** including undated episodes in a "date TBA" tail — Up
Next already shows them, with a badge, where the action is. **Rejected:** starting the window
tomorrow — it hides the one day that matters most. **Rejected:** a UTC-only window — see the
`from` rule. (This decision first kept completion on the server's UTC clock while the calendar
took the client's day; D-038 replaced both with the user's zone.)

### D-027 — the person page is always live and never a catalog row

Clicking an actor on any cast rail opens a person page: portrait, biography and a filmography from
TMDB's `/person/{id}?append_to_response=combined_credits,external_ids`. It is
[§5](#5-local-first-data-ownership)'s call site 5 — a details view — in its purest form, and four
rules hold it:

- **Every view is live and stores nothing.** There is no `people` table and no per-user state on a
  person, so nothing is materialised, nothing refreshes and nothing goes stale. TMDB being down is a
  503 on every view, not only an untracked one — the page is discovery, and the library is
  untouched. This is what "no provider call on a render path" was always about: a page over
  **existing local data** never waits on a provider, and a person page has no local data to be
  over.
- **The filmography is marked against the library locally.** Each credit the catalog holds carries
  its local `id` and this user's `watched` — the watchlist page's meaning (movie: any watch in the
  log; show: completed, [D-012](#d-012--completion-counts-aired-non-special-episodes-only)) — from a
  join by `tmdb_id` over the catalog, never a second provider call. A second mark, `in_history`,
  is the looser "have I seen any of it" — the same fact for a movie, **any episode watch** for a
  show — and feeds the "Seen with" grid above the filmography; the two differ exactly for a show
  that is started and not finished. The join is two compile-time queries scanning the whole
  catalog (a household's library, each row one indexed `EXISTS`), mapped in Go, rather than a
  variable-length `IN` list spliced at runtime.
- **Cast credits only, deduplicated per title.** TMDB lists a title once per character; the page
  shows it once with the parts joined " / ", and a show's episode count is the largest part's — a
  sum would exceed the show. `known_for_department` names the person's craft, so a director who
  also acts is not misdescribed. Crew credits are deferred, not rejected: an additive `crew` array.
- **The portrait rides the cache, at two provider variants.** `w185` and `h632` — TMDB's profile
  ladder, not the poster one — through the poster proxy into `data/cache`, never `data/assets`: a
  person owns no asset directory, and there is no reconciler to put a file in front of. An item's
  own cast photos stay single-size `w185` (§5).

The cast DTO gained a nullable `tmdb_id` for this — the stored bodies always carried the person id,
it was simply never declared — and a card is a link exactly when it is present.

**Rejected:** a `people` catalog table or a stored snapshot — a row nothing tracks, that no action
references and no sweep would ever collect. **Rejected:** a crew section in this slice — the entry
point is a cast rail. **Rejected:** a variable `IN` list for the library join — a spliced fragment.
**Rejected:** a `w500` portrait — TMDB publishes no such profile variant; `h632` is its detail size.

### D-028 — matching watchlists is opt-in and only ever shows the overlap with your own list

A household picks a film together more often than alone, and two watchlists that both hold it are
the shortest answer to "what shall we watch". The watchlist page's **"Matching watchlist"** filter
takes one or more other users and narrows the grid to what **every** one of them and the viewer
have listed. It is the product's first cross-user read, [§4](#4-data-model) says no user sees
another's state, and [§9](#9-out-of-scope) says no sharing — so this is a deliberate exception,
and five rules keep it narrow:

- **Consent is a `users` column, and only its own account writes it.** `users.match_watchlist`
  (`NOT NULL DEFAULT 0`) is flipped by `PUT /auth/users/{id}/match-watchlist`, **self only** —
  unlike the display name and email, an admin cannot act on another account, because this is
  consent to be visible and consent is not given on someone's behalf. It rides the session probe's
  `User` so the Settings switch renders the stored state. Auth owns the write; the video feature
  only reads the column, as it reads `movies`.
- **Only the overlap travels, and it is the caller's own state.** `match_user` (repeated) on
  `GET /video/watchlist` adds one `EXISTS` on `user_video_watchlist` per named user; every entry
  returned is on the caller's list, with the caller's `added_at`, `user_rating` and `watched`.
  Nothing of the other user's list is ever listed, and nothing about their progress, ratings or
  history is read at all. What leaks is exactly "this consenting user also wants a thing you
  already want" — for items on **your** list only.
- **The consent check lives in the SQL, not only in the service.** Each `EXISTS` joins `users` on
  `match_watchlist = 1`, so an id whose owner opted out — or that names nobody — matches no row
  even if a caller bypassed the picker. The service additionally refuses a non-sharing, unknown,
  duplicate or self id with a 422, so a user who switched sharing off after being picked surfaces
  as an error the client acts on (drop them, re-read who is sharing) rather than as an empty list
  that reads as "nothing in common". The intersection is capped at 10 users.
- **The peer list is id and label, never an email.** `GET /video/watchlist/match-users` lists the
  OTHER accounts that opted in, each as an id and a label — the display name, else the email's
  local part, [D-019](#d-019--the-email-is-the-identity-the-display-name-is-only-a-label)'s
  fallback applied server-side so the address never leaves the server. It is not the admin user
  list, which stays admin-only.
- **All of them, not any of them.** Several picked users mean an intersection: three people
  choosing a film need what all three want, and a union is a different, larger question this filter
  does not ask.

The `EXISTS` fragment is a compile-time constant appended once per id with one bound argument —
the same idiom as the `type` narrowing, only repeated — not a spliced `IN` list.

**Rejected:** showing another user's whole watchlist — that is sharing, and the product does not
do it. **Rejected:** union semantics or an any-of toggle — a bigger list is not what "what shall we
watch together" asks for. **Rejected:** letting an admin set the flag — consent belongs to the
account. **Rejected:** exposing the email in the peer list — the label is enough, and the admin
list already exists for the one role that needs addresses. **Rejected:** a per-pair sharing table
("share with Bob only") — a household has a handful of accounts, and one switch is the setting
nobody would set differently per person.

### D-029 — ratings push one way to the user's own TMDB account

A user who rates in sofalog may also keep a TMDB account, and typing the same number twice is the
kind of chore that makes one of the two lists go stale. So a user can link their **own** TMDB
account, after which every rating they set or clear here, every watchlist add or remove, and every
favorite add or remove (D-030), is sent there. It is the product's first
**write** to a provider and [§5](#5-local-first-data-ownership)'s sixth call site, and six rules keep
it from bending the local-first thesis:

- **The link is the consent, and it is per user.** There is no server-wide TMDB account: a
  `user_tmdb_accounts` row means "this is my account", and deleting it means stop. Which kinds are
  sent is the setup's and the three per-kind switches' to say ([D-036](#d-036--the-link-is-followed-by-a-one-time-setup-pull-push-or-skip-per-kind-and-per-kind-switches)); the link alone
  queues nothing. Consent is given by the account owner on TMDB's own approval page, through the same
  browser round trip as single sign-on — a request token, a redirect to TMDB, a callback at
  `{BASE_URL}/api/v1/video/tmdb/link/callback` derived from `BASE_URL` alone, a flow cookie binding
  the token to the user and browser that started it, and an exchange for TMDB's long-lived session.
- **The outbox fills in the local transaction and is drained in the background.** `Rate`,
  `RatingRemove`, a watch logged with a rating, `WatchlistAdd`, `WatchlistRemove`, `FavoriteAdd`,
  `FavoriteRemove` and the Ticket Box restore's rating and watchlist writes each write a
  `user_tmdb_sync` row in the same transaction as
  the local write, guarded in the SQL by the link's existence and that kind's switch — so an
  unlinked user, or one who turned the kind off, writes nothing even if a caller forgot to ask. A worker
  the video service owns sends the rows with backoff and a per-batch breaker; the rows are durable,
  so a restart resumes. The push is the one non-render provider call that a user does not trigger
  directly, and no request and no render ever waits on it. TMDB down defers a rating; it never fails
  one.
- **One row per (kind, target), holding the current intent.** A newer rating replaces a pending row
  rather than queueing behind it, and every settle is guarded on the row's `updated_at`, so a rating
  rewritten while its row was in flight is sent again instead of being deleted as "sent".
- **Ratings, the watchlist and the favorites each mirror automatically while their switch is on.**
  Each is one thing both sides mean the same by — a number, "I want to watch this", or "this one
  matters to me" — so none needs a per-action question; the setup answered it per kind. The `kind`
  column keeps the three apart in the outbox, and the setup's Push backfills whichever the user
  chose. The watch history is **not** mirrored: TMDB has no watch log, and a watch is not a
  value the other side can hold.
- **Local is authoritative, and nothing is read back after the setup.** The account is read once at
  link time, for the username the Settings page shows, and once at setup if the user chose Pull
  (D-036) — a migration, not a channel. Ratings on TMDB are then a mirror of sofalog's, never a
  source; the two-masters problem is exactly what this rule refuses.
- **A refused session marks the link broken; it does not unlink.** TMDB answering 401 for the
  stored session sets `broken_at`, discards the user's pending rows and stops new ones queueing.
  The row stays so the page can name the account and offer "Link again", which heals it and keeps
  the setup and the switches. Deleting the row would make "why did it unlink itself" unanswerable.
- **Unlinking stops the push and leaves TMDB alone.** The link and the pending rows go, the session
  is revoked at TMDB, and every rating and listing already there stays — it is the user's account.
  The setup's Push, by contrast, **backfills**: every rating, watchlist entry or favorite the user
  already holds of a pushed kind is queued, so the account reflects the whole library and not only
  what comes after.

The session id is a secret exactly like the application key: stored as TMDB issued it (there is no
application secret to encrypt it with, and one would live in the same environment as the key it
protects), never in a DTO, never logged — `server/provider` redacts `session_id` and
`request_token` values from every error the way it redacts `api_key`. Seasons are never pushed:
TMDB has no season rating either, which is what makes [D-020](#d-020--seasons-are-not-rateable)
symmetric. The outbox's polymorphic target has no foreign key, so the D-008 sweep, when built, must
delete matching rows in its transaction.

**Rejected:** reading TMDB's ratings back into the library as an ongoing sync — two masters, and the
local-first thesis has one (the one-time import at setup is D-036, and it is a migration).
**Rejected:** pushing inline in the rating request — a rating would then wait up to a
provider timeout and fail when TMDB is down, which is the failure mode the whole design exists to
avoid. **Rejected:** a server-wide TMDB account every user writes through — ratings are personal,
and one account cannot hold several people's. **Rejected:** a single sync switch beside the link —
two concepts that can disagree where one suffices; the per-kind switches of D-036 are a different
thing, a choice the link cannot express. **Rejected:** asking per action whether a watchlist change
should reach TMDB — a question on every tap for a choice the link already answered; it was built and
removed within the same change. **Rejected:** mirroring the watch history — TMDB holds no watch log.

### D-030 — favorites are a third independent axis

A user asked to mark a movie or show as a **favorite**, have it cached like a watchlist or history
item so it works with TMDB down, and see all favorites on one page. `user_video_favorites` is the
answer: the watchlist's table shape byte for byte — movies and shows only, one row per (user,
target), an `added_at` — and the watchlist's weight in every rule that reads it. Five rules define
the axis:

- **It is a table, not a status value and not a flag on the watchlist row.** "Favorite" says nothing
  about having watched a thing, so it cannot live in a status `CHECK` (the D-011 argument, a third
  time). It is not a column on `user_video_watchlist` either: a favorite you have already seen has
  no watchlist row to hang it on, and a watchlist row you clear must not take the favorite with it.
  Two independent axes are two tables; the precedent is copies (D-021).
- **A favorite is a tracking action and a D-008 reference.** "This one matters to me" is at least
  as strong a claim of interest as "I want to watch this", so favoriting an untracked title
  materialises it through the ordinary tracking gate (D-015) and syncs its full asset set, and a
  favorite row alone keeps the row and its artwork alive. `MovieReferenced` and `ShowReferenced`
  each carry a favorites arm — a show is now referenced **ten** ways.
- **A favorite is the active refresh cadence (D-025).** Like a watchlist row, it overrides the
  production-status split: a favorited movie the user watched years ago, or a favorited show TMDB
  has ended, stays on the weekly job. Favorites are the titles a user returns to, and their
  streaming listings and artwork are what that page shows first.
- **It mirrors to the linked TMDB account (D-029).** TMDB has a per-account favorites list with the
  watchlist's exact call shape (`POST /account/{id}/favorite`), so the outbox gained a third `kind`,
  the link backfills favorites beside ratings and listings, and nothing is asked per action — the
  link already answered.
- **It does not feed the upcoming calendar (D-026).** Favorites are about keeping and finding
  titles, not waiting for them; a favorited show the user follows is on the calendar through the
  follow, and a favorited movie already seen is not something they are waiting for.

The favorites page is the watchlist page's twin without the matching filter (D-028 is a watchlist
feature), and the entry, the two card projections and the parameter parser are **shared** with the
watchlist rather than copied, so the two lists cannot drift on what "sorted by title" means. The
movie and show pages carry a heart beside the bookmark; both toggles are the same round control.

**Rejected:** a `favorite` value in the rating scale, or "rated 10 = favorite" — a rating is an
opinion of quality and a favorite is attachment; people love films they would rate a 6.
**Rejected:** per-season or per-episode favorites — a favorite names a title, the way a watchlist
entry does; a favorite episode is a use nobody asked for and a rating already covers it.
**Rejected:** putting favorites on the upcoming calendar — see the last rule.

### D-031 — retired (the books library was the shared catalog)

Withdrawn with the books component — see [D-035](#d-035--books-are-withdrawn-from-scope). The id
is kept so it is never reused; the entry described why `GET /books` listed every user's books with
only the viewer's own marks on them.

### D-032 — retired (a book was enriched once and never re-fetched)

Withdrawn with the books component — see [D-035](#d-035--books-are-withdrawn-from-scope). The id
is kept so it is never reused; the entry was the standing guarantee that nothing about a book was
ever re-fetched automatically, and the reason `/verify` grepped the books package for the video
refresh gate's vocabulary.

### D-033 — the Jellyfin tile mirrors the household's server when one is configured

A user asked for the obvious thing: the Jellyfin tile under "Watch now" should light itself,
from the Jellyfin server in the same house, instead of being a label everyone forgets to set.
D-021 had explicitly rejected "library-syncing against the named services"; this entry reverses
that one line and nothing else about D-021. Six rules hold it:

- **One server, configured by the operator, and the answer is everyone's.** `JELLYFIN_URL` and
  `JELLYFIN_API_KEY` (both or neither — a startup error otherwise, because a half-set pair looks
  exactly like "not configured" and would silently never scan) name the household's server. "It is
  on Jellyfin" is a fact about that server, identical for every account, so it is stored **once**,
  in a shared `jellyfin_library` table (`target_type` movie | season, `target_id`, the Jellyfin
  id, `seen_at`) with **no `user_` prefix** — the same posture as the streaming listing (D-022:
  catalog-side, same for everyone), not the per-user shelf. The details views read it into the
  `copies` list as the `jellyfin` kind, and carry a `jellyfin_synced` flag so the client knows the
  entry is the scan's — server config on the DTO exactly as `streaming.region` is.
- **The scan owns the kind while a server is configured.** It adds and removes — a movie deleted
  from the server goes dark on the next scan — the copy routes refuse `kind: jellyfin` with a 422,
  a hand-set `jellyfin` row is ignored by the projection, and the SPA renders the tile read-only
  (no `aria-pressed`, a "synced" caption, a tap opens an explanation with a link to the scan's
  settings page). Unconfigured, nothing here runs and the kind is the hand-set label D-021
  described. Two sources of truth for one tile, or a tile that lies until the next scan, were the
  alternatives; neither is honest.
- **It is a pure read plus a local join, and never a tracking action.** The scan pages every movie,
  series and episode file out of Jellyfin's `/Items` (with an API key, so no Jellyfin user is
  involved), matches movies on `movies.tmdb_id` and seasons on `(show_tmdb_id, season_number)` —
  the TMDB id Jellyfin's own metadata carries — and rewrites the table in one transaction, so a
  failed scan leaves the previous answer standing. It never calls TMDB, never materialises an item
  (an untracked movie on the server is simply not matched until somebody tracks it; "scan now"
  covers the gap), and a `jellyfin_library` row is **not** a D-008 reference: the server's contents
  are not a user's interest. Jellyfin's virtual "missing episode" placeholders are excluded, and a
  file Jellyfin never identified is invisible — there is nothing to match it on.
- **A season is "on Jellyfin" once any of its episodes is, and the tile says when that is not all
  of it.** The tile answers "can I watch some of this there", so a season being downloaded lights
  up rather than staying dark until complete — but the row also counts the distinct episode files
  found, and a lit tile turns **amber** instead of the accent when a season holds fewer files
  than its aired episodes, or when any non-special season of a show is absent or partial. "On
  Jellyfin" must never quietly mean "some of it". The comparison is the client's: only the page
  knows the aired denominator it already renders. Specials match like any other season: the row
  exists and its own page manages it (D-021).
- **Scheduled and on demand; presence, never playback.** `JELLYFIN_SCAN_INTERVAL` (default `6h`,
  `0` leaves only the button, under `1h` a startup error — the refresh jobs' parser) runs it on a
  loop started by `Service.Run`, and `POST /video/jellyfin/scan` wakes it from Settings → External services → Jellyfin,
  a 409 while one runs. Any signed-in user may press it — the scan is server-wide, idempotent and
  cheap. The report (what the server holds, what matched, a stable error code) lives in memory like
  the restore job's. Nothing it reads is play state, so §9's exclusion of scrobbling stands.
- **It is §5's seventh call site, in `server/provider` like every other outbound client.** The API
  key is a secret like the TMDB key — header-borne, never in a URL, redacted from every error
  string, never in a DTO — and a refused key is `ErrJellyfinAuth`, deliberately not an outage.

**Rejected:** writing the scan's answer as per-user `user_video_copies` rows. One row per user per
matched item is the same fact stored N times, to be kept in step across account creation and
deletion, and it would make a scan-written row a D-008 reference — a claim of interest nobody made.
**Rejected:** per-user Jellyfin links (each account its own URL and key). Real, but a second secret
store and a settings page for a household that has one server; the shared table makes it additive
later.
**Rejected:** matching live on the details render, or at track time. The first is precisely the
call §5 forbids; the second would make tracking a movie wait on a second server for a tile that
the next scan fills anyway.
**Rejected:** matching by IMDb id as a fallback. It lives in `metadata_json` only, so every scan
would parse every snapshot; Jellyfin's default agents carry the TMDB id. Additive later if needed.

### D-034 — the trending and popular lists are always live and never a catalog row

The Trending page lists what TMDB ranks as trending today or this week (`/trending/{all|movie|tv}/{day|week}`)
and, on its Discover tab, TMDB's `/discover/{movie|tv}` catalog listing — the popular list when
unfiltered, otherwise TMDB's own sort orders and filters — the discovery view Trakt users know as
"trending". It is [§5](#5-local-first-data-ownership)'s call site 8, and it is
[D-027](#d-027--the-person-page-is-always-live-and-never-a-catalog-row)'s rule applied to a list
instead of a person. Eight rules hold it:

- **Every view is live and stores nothing.** There is no table, no snapshot, no scheduler and no
  per-user state behind the page, so nothing is materialised, nothing refreshes and nothing goes
  stale. TMDB being down is a 503 on every view — the page is discovery, and the library is
  untouched. This is what "no provider call on a render path" was always about: a page over
  **existing local data** never waits on a provider, and a trending list has no local data to be
  over. A request is one TMDB call (two for a combined Discover page), then two local reads.
- **Entries are marked against the library locally.** Each title the catalog holds carries its
  local `id` — the card then links by it, as a watchlist card does — and this user's `watched` and
  `in_history`, with the person page's meanings (movie: any watch; show: completed / any episode
  watch). The join is the person page's two compile-time whole-catalog reads mapped by `tmdb_id`,
  never a second provider call and never a spliced `IN` list. The DTO is the search result plus
  those three fields, which is what lets the card be the filmography card unchanged.
- **Paging is TMDB's own.** Both routes take `page` and answer TMDB's envelope — `entries`,
  `page`, `total_pages`, the spec's one paged object — and the SPA's "Load more" asks for the next
  page and appends, ranks continuing. TMDB serves no page past 500, and neither route asks.
- **Trending "all" is TMDB's own ranking, and Trending has no filters.** TMDB publishes a
  cross-type trending list, so the page reads it as one call and keeps its order — the people it
  ranks alongside are dropped, which is why a page can come up a few short of twenty. TMDB offers
  no filters on that list, so the route offers none either: filtering the twenty rows after the
  fetch would thin every page, and the Discover tab answers the same question properly.
- **Discover is `/discover`, filtered by TMDB.** The sort (`popularity` — TMDB's popular order —
  `rating`, `newest`, `votes`) and every filter (score range, minimum votes, genres, original
  language, year range, streaming service) travel to TMDB, so a page stays full. Genres combine
  with AND (a title must carry every selected genre); providers with OR. The provider translates
  the kind-neutral query into TMDB's per-kind parameter names, because movies and shows name their
  dates differently. Two defaults keep the orders honest: `rating` with no vote floor applies
  TMDB's own site's 200 votes, and `newest` caps the date at today so announced titles do not lead.
  TMDB has no cross-type discover list, so "all" is both kinds' page merged by the chosen sort's
  own key and **not** capped — a cap would drop titles no later page brings back; search's "all"
  keeps its cap, since a search is not paged.
- **The streaming filter is the one request that sends `TMDB_WATCH_REGION` to TMDB.**
  [D-022](#d-022--online-providers-ride-the-item-snapshot-region-is-server-config) keeps the
  region out of every snapshot fetch, because the stored body holds every country and the region
  only picks a key at render time; a discover filter has no stored body to pick from, and TMDB
  needs `watch_region` beside `with_watch_providers`. It is sent exactly when a provider is
  selected and nowhere else. The region stays a server setting.
- **The option lists are TMDB's, cached for the process.** Genres per kind, the language list
  and the watch providers of the configured region come from TMDB (`/genre/{movie|tv}/list`,
  `/configuration/languages`, `/watch/providers/{movie|tv}`), cached in the provider the way the
  image configuration is — only a success is cached — and served by `GET /video/discover/options`.
  They are effectively static; a restart is the refresh. Their outage is only the panel's: the
  grid and the typed filters still work.
- **Posters ride the cache, never `data/assets`; no disclaimer on the page.** Every entry is a
  foreign title, held or not, so its poster — and a provider's logo — is the cache-proxied variant
  the search card uses; nothing here files under an item's directory, where the reconciler would
  delete it. The page carries no TMDB notice: the attribution lives on Data Sources alone, which
  the page links to, and Data Sources names the lists and the one region-carrying request.

**Rejected:** a shared in-memory cache with stale-serve for the lists. It would be a new pattern
for a page a household opens a few times a day, and there is nothing local for it to be stale
against; the lists are TMDB's answer at the moment of asking. Additive later if the calls ever
matter.
**Rejected:** a rail on the Up Next page. That view is the home page over existing local data and
must never wait on a provider or show a 503.
**Rejected:** filtering the trending rows after the fetch, or fetching several trending pages to
refill a filtered one. Both thin or multiply calls for a list TMDB does not filter; Discover is
the filtered view.
**Rejected:** TMDB's `now_playing` / `on_the_air` lists. Region-dependent and not asked for;
Discover's `newest` sort covers the need.
**Rejected:** a `rank` field on the DTO. The position is presentation; the client numbers the grid.

### D-035 — books are withdrawn from scope

The product was specified with three components — movies & TV, books and games — and the books
component had shipped its first slice: the shared library over `GET /books`, manual entry, the
hand-edit route, and the `books`, `user_book_states`, `user_book_reads` and `user_book_ratings`
tables, under D-031 and D-032. The user then decided the application would track **video and games
only**, and the slice was removed outright rather than left dormant.

- **What went.** `server/features/books`, `frontend/src/features/books`, the four tables, the
  `book` value in `asset_jobs.media_type` and `pending_deletions.media_type`, the `openlibrary`
  value in `asset_jobs.provider`, the `assets/books/<id>/` layout and its path builders, the
  `/books` routes and schemas in the OpenAPI document, the Books navigation group, and the `/verify`
  greps that guarded D-032. The baseline is pre-release
  ([D-016](#d-016--pre-release-the-schema-is-one-editable-baseline-not-a-migration-chain)), so the
  tables are gone from `0001_init.sql` rather than dropped by a later migration.
- **What stays.** The reasoning books lent to video: [D-009](#d-009--rewatch-history-is-first-class-for-video),
  [D-011](#d-011--the-watchlist-is-an-independent-axis) and
  [D-021](#d-021--owned-copies-are-per-user-and-per-season-for-shows) cite the books component's
  two-axis model and multi-entry read log as their precedent. The precedent is historical now; the
  rules it justified stand on their own. The asset tree's three-or-four-element item directory stays
  too, because games use the shallower depth.
- **Numbering.** D-031 and D-032 are retired with their ids kept. Books was §7, so Games, Milestones
  and Out of scope each moved up one number; M3 keeps its slot in the milestone table as
  "withdrawn" so M4 and M5 keep theirs.

**Rejected:** keeping the code behind a flag or an unlinked route. Code that owns tables and API
schemas is maintained code whether or not a link points at it; a component is either in the product
or not.
**Rejected:** keeping the empty tables "for later". Pre-release the baseline is editable (D-016),
and a table with no writer is exactly what the freeze would make permanent.

If books ever return, they return as a fresh decision and a fresh slice. Nothing here forbids it,
and Open Library remains the obvious provider.

### D-036 — the link is followed by a one-time setup: pull, push or skip per kind, and per-kind switches

A user who links their TMDB account usually arrives with lists already on it — years of ratings, a
watchlist, favorites — and often with a library here too. [D-029](#d-029--ratings-push-one-way-to-the-users-own-tmdb-account)'s
unconditional push could neither bring TMDB's lists in nor leave one kind alone. So linking now
queues nothing, and a **setup step** follows it on the TMDB account page: for each of ratings,
watchlist and favorites the user picks **Pull**, **Push** or **Skip**, and ticks whether to keep
that kind in sync from then on. The three switches stay on the page afterwards. Nine rules hold it:

- **Pull is a one-time import, never an ongoing read-back.** It runs once, as a background job
  (`POST /video/tmdb/link/setup`, polled through `GET /video/tmdb/link`), reads the account's
  rated-movies, rated-shows, rated-episodes, watchlist and favorite lists page by page, and is
  never scheduled. D-029's "local is authoritative" holds from the moment it finishes: the pull is
  a migration, not a channel.
- **A pulled rating overwrites; a pulled listing adds.** The user chose Pull, so TMDB's number
  replaces the local one — rounded half up from TMDB's 0.5 steps to sofalog's 1–10 (`0.5 → 1`,
  `7.5 → 8`). A watchlist or favorite entry is inserted if absent and nothing local is ever
  removed, so re-running an interrupted pull converges.
- **Pulled items go through the ordinary tracking gate** (D-015): a movie or show the library has
  never seen is materialised exactly as the Ticket Box restore materialises one, with the same
  outage breaker, and an episode is resolved by show, season and episode number — the catalog's
  own address — so an episode the snapshot lacks is a skip, never a guess.
- **Pulled writes never queue a push.** They came from TMDB; sending them back would be a loop. The
  job writes the local rows directly and leaves the outbox alone, whatever the switches say.
- **Push is the old backfill, chosen per kind, and it ignores the switch.** "Send what I have, then
  stop" is a legitimate choice, so a pushed kind with its switch off still sends once.
- **The switches govern future writes only, and they live in the SQL.** `EnqueueTMDBSync`'s guard
  checks the link AND the kind's switch, so every write path is covered without touching it.
  Turning a switch on queues nothing already held — the setup's Push is the one backfill; turning
  one off deletes that kind's pending rows in the same transaction, so "off" means off at once.
- **Nothing queues before the setup.** Every switch is off at link time, so a rating given between
  linking and confirming the setup is not sent behind the user's back.
- **`setup_done` lands when the work finished.** At submit when nothing pulls, at the end of the
  pull job otherwise — so a pull that fails, or is cut by a restart (the job is in memory, like
  the restore's), leaves the setup panel showing and the user runs it again. A second setup for a
  finished one is a 409.
- **Re-linking the same account keeps the setup and switches; a different account resets them.**
  Healing a broken link must not re-ask what was already answered, while a new account's lists are
  a new question, and the old account's pending rows must not reach it.

**Rejected:** continuous two-way sync — two masters; D-029's refusal stands, the pull is the one
read and it happens once. **Rejected:** a per-item conflict prompt during the pull — choosing Pull
is the answer, and a library of thousands cannot be asked one by one. **Rejected:** a "pull again"
button — one-time by definition; unlink and link is the redo, and it asks the question afresh.
**Rejected:** writing `setup_done` at submit — a failed pull would then need an unlink to recover.

### D-037 — one package per feature inside a component, one `common`, no sibling imports

`features/video` had grown into one Go package of ~31k lines (half tests) and ~150 files, with a
single `Service` struct whose methods were spread across every file: finding "everything about Up
Next" meant scanning a flat list. The component is now split **by feature** — `upnext`,
`upcoming`, `history`, `watches`, `ratings`, `lists`, `copies`, `jellyfin`, `details`, `people`,
`discover`, `media`, `restore`, `tmdbaccount`, `refresh` (and, since, `stats`, `imdb`,
`devicesync` and `erase`) — with one `common` package for what they share. The SPA's `src/features/video/` mirrors it (`upnext/`, `lists/`, `details/`, …, plus
`common/` for the api module and shared components).

The choices that came with it:

- **A feature imports only `common`, never a sibling.** Anything two features need moves into
  `common`; that makes import cycles impossible by construction and is checked by one `/verify`
  grep. Only `video` itself (the wiring, `video.go`) imports the features. Test files are the one
  exception: a test may call another feature's service on the same core to set up state.
- **A feature that needs another's behaviour is handed it, and still imports nothing.** Moving
  code into `common` answers shared data and shared rules. It does not answer `devicesync`, whose
  command batch ([D-040](#d-040--the-android-app-is-a-local-first-client-standalone-or-an-outbox-and-a-snapshot-against-a-server-that-stays-the-source-of-truth))
  must replay a device's writes through the functions `watches`, `ratings`, `lists` and `copies`
  own — moving all ten into `common` would empty four features to serve a fifth. Instead
  `devicesync` declares small interfaces over `common` types and `video.go` passes the four
  services in. Only the request and result structs both sides must name moved to `common`
  (`service_writes.go`), with an alias left in each owning package. The import rule and its grep
  are untouched; the dependency is visible in one place, the wiring.
- **`common.Core` replaces the god-struct.** Its fields are the dependencies and server-wide
  settings (`DB`, `TMDB`, `Now`, `WatchRegion`, …); its methods are the shared catalog operations
  (the tracking gate, snapshot refresh, asset sync). Every feature's `Service` embeds
  `*common.Core`, so code reads the same in every package and runner state (the restore, refresh,
  outbox and scan loops) lives on the feature that owns it. The TMDB outbox kick is a channel on
  the Core, because writers in four features must wake a worker that lives in one.
- **Go's export rule is the cost.** A name that crosses a package boundary must be capitalised, so
  roughly two hundred shared identifiers became exported (`RecomputeShowStatus`,
  `ResolveTrackedTarget`, `GetMovieByID`, …). Accepted: the API contract is `/api/v1`, not the Go
  packages (D-014), so an exported name promises nothing outside the module.
- **The file convention and the `/verify` greps are unchanged** inside each package; file names
  were kept where a file moved whole.
- **Shared test fixtures live in `videotest`**, a normal package imported only from `_test.go`
  files — Go does not let one package see another's `_test.go` helpers. It imports only `common`,
  so any feature's tests can use it; `common`'s own tests are the external package `common_test`.

**Rejected:** folders without packages — Go has no such thing; a directory is a package.
**Rejected:** layer sub-packages (D-014's rejection stands). **Rejected:** letting features import
each other where convenient — the first cycle forces the same move into `common` anyway, later
and under pressure.

### D-038 — every instant is stored in UTC; every day is measured in the user's zone

Storing UTC was already the rule — every `_at` column is RFC3339 UTC written by Go, every air and
release date a zone-less `YYYY-MM-DD`. What the app lacked was a **zone**: the server's "today" was
the UTC date, and the SPA rendered in whatever zone the device happened to be in. East of UTC an
episode dated today counted as unaired until 02:00 or 03:00; west of it, "mark watched on air
dates" stamped midnight UTC, which renders as the evening *before*; and the season page (device
zone) could disagree with the server's aired counts near midnight.

So each user has one zone, and it decides both sides:

- **`users.timezone`** (nullable IANA name) is the user's choice, set on the Account page through
  `PUT /auth/users/{id}/timezone` — **self only**, like D-028's consent: it moves the account's own
  day. NULL follows **`DEFAULT_TIMEZONE`** (server config, default `UTC`; an unknown name is a
  startup error). The session probe's `User` carries both `timezone` and the resolved
  **`effective_timezone`**, so no client computes the fallback.
- **Server side, `Core.ClockFor` is the one definition of a user's day**: one clock reading, the
  instant still UTC for storage, the day formatted in the user's zone. It feeds D-012's aired
  predicate (every recompute, the bulk insert, Up Next's `aired` and `only_released`, show and
  season progress), the upcoming calendar's default `from`, Discover's `newest` cap and restore.
  The hourly status sweep reads each pair's zone in the same query and evaluates each user at their
  own midnight. Catalog-only work with no user (the refresh job's open-season check) uses the
  server default.
- **The bulk air-date modes left SQL.** "Midnight on the air date in this zone" has a UTC offset that
  depends on the date (DST), which no portable SQL can compute. `episode_air` / `season_air` now
  select the eligible rows under the same predicates and insert one row each inside the same
  transaction; `now` / `fixed` stay one `INSERT … SELECT`. The stored string stays fixed-width
  RFC3339, so the feed's plain-text ordering holds.
- **Client side, `src/lib/time.js`** renders every instant in `effective_timezone`, derives the
  user's day from it, and turns the watch dialog's date + time fields into an instant in that zone
  (a time a spring-forward skips lands after the jump; one a fall-back repeats takes its first
  occurrence). Plain dates are formatted anchored at UTC midnight with a UTC formatter, so no zone
  can move them. Every format there that shows an hour also follows the account's
  `clock_24h` preference (24-hour by default) unless the caller pins an hour cycle itself.
- The zone database is embedded (`time/tzdata`, imported by the shared `tz` package), so a name
  never depends on the host shipping zoneinfo.

Backdating still moves `watched_at` and nothing else — the zone changes where the *real* clock's
day ends, never which instant is "now".

**Rejected:** the device's zone as the default for an unset user — the server needs a zone for its
own decisions anyway, and two answers is the bug this fixes. **Rejected:** `TZ` as the variable name
— Go reads it into `time.Local`, which nothing here may consult. **Rejected:** storing local times or
offsets — ordering is a plain string comparison only while every instant is UTC.

### D-039 — statistics are a read-only projection of your own log, computed on the server in your zone

§9 used to rule statistics out with social features and sharing, because the two usually arrive
together: a stats page is where products start comparing people. Ticket Box, the author's own
Trakt client, has a Stats page whose every number comes from the device's own history, and the
same numbers were wanted here — the log, the ratings and the show states already hold everything
they need, so nothing new is stored. The rule that stays is the one §9 was protecting: **a number
is only ever about your own state**, and no account's figures are visible to, or compared with,
another's.

- **One endpoint, one object.** `GET /video/stats?period=all|YYYY` answers every section at once.
  A section the page would hide is **null** (or an empty list where it lists items), and the page
  decides visibility from the data — no `shown` flags, no per-section routes to keep in step.
- **The server computes, the page renders.** Hours, distinct titles, streaks, quartile shades,
  verdicts and tie-breaks have one definition, in Go, with tests; the SPA formats labels. The
  numbers are recomputed on every request from the log — **no stats table, no cached counters**:
  D-010's "progress is always derived" holds here as it does on the show page, and a page view
  that costs a few queries is cheaper than a counter that can drift.
- **Every bucket is measured in the user's zone** ([D-038](#d-038--every-instant-is-stored-in-utc-every-day-is-measured-in-the-users-zone)):
  a play at 23:30 belongs to the day the user experienced. The period is the user's calendar year
  (`tz.Midnight` on 1 January, half-open), and month, day, weekday and hour come from the play's
  instant read in that zone — so the bucketing happens in Go, from **one bulk read** of the
  period's plays, exactly as the bulk air-date modes left SQL: no portable SQL knows a zone's
  offset on a given day. A play at exactly local midnight is left out of the time-of-day chart,
  because those modes stamp precisely that instant.
- **Never a provider call.** "You vs the crowd" reads TMDB's vote average and count out of the
  stored snapshots and compares only titles with at least 50 votes; a title with no stored
  score is simply not compared. Every title on the page is tracked (it was watched or rated), so
  its artwork is its own.
- **What differs from Ticket Box, and why.** No check-ins exist, so every history row is a play.
  Progress is derived, not a table, so "episodes" counts distinct episodes played in the period
  in both modes, and show completion is read live from the non-dropped show states — all time
  only, since a state row has no date. Seasons are not rateable ([D-020](#d-020--seasons-are-not-rateable)),
  so the per-kind averages are movie, show and episode. Genres count movies **and** shows,
  because the catalog stores both. The default period and the offered years are the server's
  answer to the first request, not a client guess.
- **The one write on the page is a rating**, through the existing `PUT /video/ratings` and its
  TMDB outbox ([D-029](#d-029--ratings-push-one-way-to-the-users-own-tmdb-account)); the page
  then re-reads itself, so which movie is "waiting" next stays the server's to say.

**Rejected:** a stats cache or materialised counters — D-010's drift argument, and the log is small
enough to fold on every view. **Rejected:** one endpoint per section — twelve round trips that
must agree on the period. **Rejected:** bucketing in SQL — no portable zone arithmetic, and
`strftime` is exactly the dialect trap the schema rules forbid. **Rejected:** bucketing in the
client — two definitions of "today", the bug D-038 removed. **Rejected:** any comparison across
accounts, leaderboards or shared stats — §9's rule stands; the carve-out is D-028's, and it is
not widened here.

### D-040 — the Android app is a local-first client: standalone, or an outbox and a snapshot against a server that stays the source of truth

§9 used to rule out an offline-capable client, and [D-004](#d-004--works-with-providers-down-is-about-providers-not-about-being-offline-capable)
gave the reason: a mirror plus a write queue turns a CRUD app into a distributed system with a
merge problem. Two things were then wanted that the SPA cannot give. People **without** the means
to self-host should be able to use sofalog at all; and people **with** a server, which sits on a
home network, should be able to mark an episode on the train and have it reach the server when
they are back. Both are answered by one design, chosen so that D-004's merge problem never
appears: **the device never merges — it sends commands and receives the answer.**

The app covers **video only**; games stay on the web. It is not at parity with the SPA from the
start, but the video section is meant to reach it, and the first screen is Up Next.

**What both modes share**

- **The device's own database is the only thing the UI reads.** Up Next, history, the upcoming
  calendar, the lists and the statistics are computed on the device, so every screen works with
  no server and no network. Search, Discover, Trending, person pages and the first view of an
  untracked title need the internet, exactly as they need TMDB on the web.
- **The device calls TMDB itself**, with a key built into the app — a build-time secret supplied
  outside the repository, never committed. It is extractable from the APK like every TMDB app's,
  and that is accepted. The consequence that matters: **the server never hands its TMDB key to a
  client**, so for that key — and the Steam, Jellyfin and OIDC secrets — the rule that keys are
  server-side only, never in an API response, stands untouched.
  OMDb is the one other service the device may call: standalone, only with a key the user supplies
  ([D-041](#d-041--imdb-scores-on-the-android-app-come-from-omdb-with-the-users-own-key)). The
  server has its own OMDb key
  ([D-042](#d-042--imdb-scores-on-the-web-app-come-from-omdb-with-one-server-wide-key-and-a-shared-cache)),
  and **a linked app may take that one key** — offered to a user with no key of their own, read
  only on their yes, through a route described below — the single exception to the rule,
  decided on request so a linked phone shows IMDb scores without a second key and away from the
  home network.
- **Artwork comes from TMDB's image CDN into the app's own cache**; a tracked item's posters are
  kept, the rest are fetched on demand. The app never reads `data/assets` from a server.
- **The domain rules exist twice**, in Go and in Kotlin: the status recompute and its sticky
  `dropped` ([D-010](#d-010--status-is-stored-but-system-maintained)), the aired predicate
  ([D-012](#d-012--completion-counts-aired-non-special-episodes-only)), the Up Next pick, the
  upcoming window, the statistics folds and the user's day
  ([D-038](#d-038--every-instant-is-stored-in-utc-every-day-is-measured-in-the-users-zone)).
  The device's TMDB account and Ticket Box restore add theirs: the rating rounding, the outbox
  backoff, the instant rule, the file's validation and the episode hint.
  This is the design's real cost. It is held by **shared fixtures**: JSON cases (a log and a
  catalog in, the expected status / pick / numbers out) that both the Go and the Kotlin test
  suites run, so a rule changed on one side fails the other.
- **The TMDB attribution notice is shown in the app**, on its own data-sources screen, under the
  same single-home rule the SPA follows.
- **No background work.** No scheduled sync, no push, no notifications, no widgets. The app talks
  to anything only while it is open; "on open" includes returning to the foreground.
- **The catalog refresh runs on the device, in the foreground.** D-025's two classes — active
  (7 days: anything on the watchlist or a favorite, plus followed shows still in production) and
  archive (90 days: watched movies and followed shows that ended) — selected by each row's
  `fetched_at`, ticked when the app comes on screen and every six hours while it stays there, and
  cancelled when it leaves, with D-025's aired-since arm read in the user's zone. Every tick ends
  with the local status sweep. It is what brings a
  finished show back to Up Next when a new season is announced; the intervals are constants, not
  settings.

**Standalone**

No account and no server. Everything lives on the phone, which makes the phone the only copy — so
the app offers a **backup file** (export, and import of its own export) — described below. The
time zone and the watch region are **settings of the app**, kept in its own database: the zone follows the device
until the user picks one ([D-038](#d-038--every-instant-is-stored-in-utc-every-day-is-measured-in-the-users-zone)),
and the region — an environment variable on a server — is a country picked on the device,
defaulting to `RO`; changing it costs each tracked title one refetch on its next view, by the same
`sofalog_region` marker ([D-022](#d-022--online-providers-are-tmdbs-watch-provider-data-for-one-server-configured-country)).

**Linked — the server is the source of truth**

- **Pairing is an API token, issued by the server to a signed-in user — through the browser.**
  In the app's Settings → Server the user types the address they open sofalog at and a name for
  the phone; the app opens the server's approval page in the browser, the user signs in there if
  asked (local or single sign-on, [D-018](#d-018--configuring-oidc-disables-local-authentication-entirely))
  and taps Allow, and the page hands the app a one-time code through `sofalog://pair`, which the
  app exchanges with the verifier only it holds (RFC 7636 S256) for the token. §3 has the routes
  and the code's rules. Only the hash is stored (§3), each device is listed by name on the
  Devices page and revocable on its own. The token is a credential for the data, not for the
  account: it reaches the video API and never `/auth`, never expires, and survives a password
  change (§3 has the rules). **The token never travels in a link** — only the code, which is
  worth nothing without the verifier, so another app that registered the scheme gains nothing.
  The app keeps the verifier, the state and the token encrypted in its no-backup storage, never
  logged. **Pairing by hand stays as the fallback**: the Devices page mints a token and shows the
  address and the secret once, as text, and the app's Server screen takes the two typed or pasted
  — it tries the token against the configuration read and keeps it only once the server accepts
  it. The secret exists in the browser only while that panel
  is open — never in storage, a URL or a log. **The app ships without Google services** — besides Google Play
  it is distributed as a plain APK, for phones without them — which is why it scans nothing: a QR scanner would have
  been the app's one library for a one-time step. This pulls **API tokens
  forward from M5** ([D-007](#d-007--oidc-and-api-tokens-ship-in-m5-but-the-schema-makes-room-in-migration-1)
  made room for them in the first migration).
- **Every write lands in the local database and in an outbox, in one local transaction.** An
  outbox entry is a **command** — mark watched at an instant, delete a watch, rate,
  un-rate, watchlist / favorite / copy add and remove, drop, un-drop — carrying a
  **client-generated id** and **TMDB-addressed targets**. The screen updates from the local
  database at once, by the Kotlin rules.
- **Each time the app comes on screen, if the server answers: push, then pull.** That is every
  return to the foreground, not only a cold start. **A write made while the app is on screen is
  also pushed shortly after it lands** — a push alone, with no pull — so the web sees a phone's
  mark within seconds instead of at the next open. The pull stays a foreground event. None of
  this is background work: nothing runs once the app leaves the screen.
- **The push is one ordered batch.** The outbox is sent in order to one batch endpoint, which
  must be as happy with one command as with a thousand. The server replays each command
  **through the existing service functions**, so the tracking gate, the 422s and the recompute
  are the ones every other caller gets. Each command comes back **applied**, **already applied**,
  **refused** (the device drops it and tells the user; the next pull corrects what the screen
  showed optimistically), **retry** (the server could not reach TMDB to materialise the title;
  it stays queued) or **unsupported** (the server does not know the command's type; it stays
  queued and the app says the server needs updating). **A retry holds back that title, not the
  batch:** every later command of the batch on the same title is answered retry too, so order is
  kept where it matters, and the rest of the batch is still applied. An unsupported command holds
  its title back the same way. **No command applies while a file import runs for that user** — a
  Ticket Box restore, a Trakt restore (D-045) or a backup upload (below): every command not
  already settled is answered retry (`import_running`). An import makes a title's state the
  file's when it reaches that
  title, and the file was written before the command; applied to a title the job has not reached
  yet, the command's row would be removed by it, and since the command was acknowledged the next
  snapshot would take it off the phone as well. A first upload to an empty server materialises
  every title and runs for minutes, so this is not a narrow window. The server asks per command
  (`devicesync.ImportGate`, which is the restore feature's service), so it holds for a second
  device too. **A failure nobody planned for is one command's retry
  (`internal`), never a 500 for the request:** the app sends its queue oldest first, so a batch
  that failed as a whole would be sent again unchanged, and a command that failed every time
  would keep every write queued behind it from reaching the server. The server logs the cause,
  records nothing, holds that title back and applies the rest. **What the write would refuse is
  refused before the title is looked for:** a `rate` with no rating or one out of range, and a
  `copyAdd` of an unknown kind or of the `jellyfin` kind while the scan owns it (D-033), never
  cost a TMDB call and never bring a title into the catalog that nothing would then reference. **It is built: `POST /video/sync/commands`** (package
  `features/video/devicesync`). The body is `{"commands":[…]}` and the answer
  `{"results":[{id, status, reason?, message?}]}`, one result per command in the order sent,
  always a 200 for a well-formed batch; names are camelCase, like the snapshot's. A command is
  `id`, `type`, `target` (`movie` | `show` | `season` | `episode`), `tmdbId` (the movie's, else
  the show's), `season`, `episode`, `episodeTmdbId`, `at`, and the type's own `rating` or `kind`.
  The twelve types are `watch`, `watchDelete`, `rate`,
  `unrate`, `watchlistAdd`, `watchlistRemove`, `favoriteAdd`, `favoriteRemove`, `copyAdd`,
  `copyRemove`, `drop` and `undrop`; `status` is `applied`, `alreadyApplied`, `refused`, `retry`
  or `unsupported`, with `reason` `validation` | `not_found` | `conflict` on a refusal and
  `provider_unavailable` | `time_budget` | `held_back` | `clock_ahead` | `not_listed_yet` |
  `import_running` | `internal` on a retry. A `watch` carries no rating —
  the app queues a `rate` beside it. Each command is decoded on its own and leniently, so a field
  a newer app added never fails the batch — and so is the envelope around them, where an unknown
  field is ignored rather than a 400 at every push; the request as a whole is a 422 only for more
  than 100 commands, a command with no usable `id` or no `type`, or an `id` used twice. A command
  that cannot be read (a field of the wrong JSON type) still names its title by the fields that
  did decode, so it waits behind a held title and holds its own back when answered unsupported.
  When the `target` itself cannot be read — the wrong type, or a kind a newer app added — the
  command may be about the movie of that id or the show of that id, and counts as both: one
  title held too many only delays a command, one too few lets it run ahead of its turn. (A command with
  no type is a client bug, not a newer app's command: answered unsupported it would stay queued
  for good.) Every tracking command defers its title's artwork reconcile, which the batch runs
  **once per title** when the request ends — a bulk mark is a command per episode, all on one
  show. It answers a session as well
  as a token. `fixtures/video-rules/sync-commands.json` holds one command of every type.
- **A bulk mark is not a command: the app sends the rows it wrote.** "Mark the whole show" on
  the phone queues **one `watch` per episode it marked**, each with that episode's own instant
  (the shared one, or the air-date midnight the phone computed in the user's zone), and the
  server marks exactly those. There was a `watchBulk` type that replayed
  `POST /video/watches/bulk`; it was removed before any app spoke the protocol. That function
  picks its episodes from the **server's** catalog and the **server's** today, and neither is
  the phone's: a batch pushed days after an offline mark would also mark what aired in between,
  dated before it aired, and a show whose newest season only the phone had fetched would be
  marked short — and either way the next snapshot would rewrite the phone to match. Per-episode
  commands also get the one-season refresh below, which a rule-shaped command could not. The
  cost is a few hundred small commands for a long show, in batches of 100.
  **A show-wide copy is sent the same way**: one `copyAdd` / `copyRemove` per season the phone
  wrote, and `show` is not a target of those two types (a command naming it is refused). The
  web's show scope fans out over every non-special season the *server* holds, so a phone that
  knew a newer season would be rewritten to the server's shorter list, and a removal would take
  the copy off a season the phone never showed.
- **The batch decides every TMDB call; the write functions decide everything else.** The batch
  turns TMDB ids into local ones — materialising a title through the ordinary tracking gate when
  a command adds one — and then calls the web's own write function **by local id**, so that
  function fetches nothing and its validation, transaction, recompute and TMDB mirror
  ([D-029](#d-029--ratings-push-one-way-to-the-users-own-tmdb-account))
  are exactly the web's. A command that only removes (`watchDelete`, `unrate`, the three
  `…Remove`, `undrop`) never calls TMDB: a title, season or episode the server does not hold
  carries nothing to remove, and the command is answered already applied. A `drop` of a show the
  server does not hold is refused. `devicesync` reaches those functions through interfaces the
  wiring fills ([D-037](#d-037--one-package-per-feature-inside-a-component-one-common-no-sibling-imports)).
- **Unsupported is not refused, because the app is usually the newer side.** It updates from a
  store; a server is updated by hand. A server that answered an unknown command type as refused
  would make the device drop a write the user made, so the first version of the batch already
  answers it apart, and the configuration read (below) carries the **protocol version** the
  server speaks, so the app can say what is wrong before the user queues a week of such commands.
- **A retry is for an outage only.** A title TMDB answers 404 for is **refused**: it will never
  materialise, and a retry with no end would hold that title's commands back for good. An outage
  — the provider unreachable, or the request's own time budget (below) spent — is a retry.
- **An episode the server does not hold is refreshed for, not refused.** The device fetches TMDB
  itself, so its catalog can be ahead of the server's: an episode that aired this morning is on
  the phone and not yet in the server's season snapshot. On every other path an episode number
  the show does not have is a 404, and that stands. On the batch path alone, an episode command
  whose show is tracked but whose episode resolves by neither its own TMDB id nor its position
  makes the server refresh **that one season** once and resolve again: found, it is applied; TMDB
  down, it is a retry; still unknown, it **waits for a day and is then refused** — a retry
  (`not_listed_yet`) while the command's own instant is less than 24 hours old, a refusal after.
  TMDB does not hand every caller the same copy at the same moment, so an episode the phone was
  shown an hour ago can be absent from the season the server is given; refused at once, the write
  would be dropped and the next snapshot would erase it from the phone too. The bound is the
  command's instant because a retry is never recorded: a mark made now for an episode listed
  today is the case the wait exists for, and one stamped long ago names a position no lag
  explains. A **season** the server does not hold — a
  season-scoped copy on one TMDB just announced — gets the same one refresh. It is
  once per (show, season) per request, however many commands name it — a season TMDB answers 404
  for counts as asked — and it is skipped when the
  show was materialised whole by that very command. **A position the server lists under a
  different TMDB id is not held either.** When a command names an episode by an id the server
  does not know, and the row at its position carries another id, the server's season is stale
  (TMDB renumbered) or the id is gone from TMDB — and only a refresh can tell. Taken by position
  at once, the watch would sit on the right row but the snapshot would name it by the stale id,
  and the phone would move it to a different episode until the server's next refresh. So the
  position fallback is **strict until the season is current** in that request (refreshed, or the
  show just materialised) and lenient after: TMDB deletes and re-creates episodes under new ids,
  and that must not cost the user a write. A command that only removes fetches nothing and keeps
  the plain fallback. The backup-file importer (below) is the one
  other caller that refreshes this way, for the same reason and with a different ending: an
  entry still unknown is skipped and reported, since a file has no retry.
- **The batch is bounded on both sides.** The app sends at most **100 commands per request** and
  goes on with the next request while the answers allow. The server starts no new TMDB fetch once
  a request has run for **20 seconds**: from then on a command that needs one is answered retry
  (holding its title back), and commands that need none are still applied. A request therefore
  never outlives a reverse proxy's timeout, however many untracked titles a batch names. **A
  fetch already started is finished even if the caller stops waiting** (capped at two minutes):
  a show is fetched one season at a time and written in one transaction, so a fetch that died
  with its request would keep nothing, and the app — which sends its queue oldest first — would
  start it over at every sync and never get past that command. Finished, it leaves the title in
  the catalog; the request ends as cancelled, and the retry needs no call.
- **A command refused at first sight leaves nothing in the catalog.** A show the server does not hold is
  fetched whole and looked at before it is written: a command about a season or an episode TMDB
  does not list, stamped too long ago to be waited for, is refused with nothing stored — written
  first, the show would sit there with no reference to it
  ([D-008](#d-008--untracking-never-hard-deletes)). The fetch is kept for the rest of the request,
  so a later command on that show does not pay for it twice. A command still within its grace
  is waiting, not refused, and its show is written: the retry then costs one season's refresh.
  That is the one case the rule does not cover — a command that waits out its whole grace and is
  refused only then leaves the show it was waiting on, stored and unreferenced like any title
  whose last reference was removed. Keeping nothing while it waited would mean fetching the
  whole show again at every sync for a day.
- **Applied command ids are recorded, in the command's own transaction.** A per-user table (a
  new numbered migration) holds each applied id with its outcome, so a batch retried after a lost
  response applies nothing twice — which matters because a dated watch always inserts
  ([D-009](#d-009--rewatch-history-is-first-class-for-video)). The id is written in the **same
  transaction as the command's effect**; recorded after it, a crash between the two would
  double-apply on the retry. Rows older than 90 days are pruned by the hourly tick: a retry
  follows a lost response at the next sync, so that is a wide margin. The table is
  `user_sync_commands` (migration `0004`), keyed `(user_id, command_id)` — an id is the
  client's own and unique per user only.
- **Every settled outcome is recorded, not only an effect.** A command that was **refused**, and
  one that **changed nothing**, are written to the same table. Judged again on a replayed batch,
  either could come out differently once a later command of that batch had run: a `drop` refused
  because the show was not started would succeed on the replay, the very next command having
  started it, and the server would hold a drop the app was never told about — and may by then
  have dropped from its queue. A replayed command is therefore answered from its record:
  already applied, or refused with the first refusal's reason and message. A **retry** and an
  **unsupported** command are never recorded; they stay queued and are judged afresh. The same
  batch arriving twice at once is settled by the table's key: the second writer's transaction
  finds the id taken, rolls back, and answers already applied.
- **A command carries an instant, never "now" — every command that writes a dated row, not only
  a mark.** A mark is sent with the instant the device stamped, and a bulk mark is sent as one
  such mark per episode (above), so both databases hold the same rows. A rating, a
  watchlist or favorite add, a copy and a drop carry theirs too, and it becomes the rating's
  `updated_at`, the listing's or the copy's added date, the drop's instant. The service functions
  those commands replay through take an **optional instant that only the batch passes**; every
  other caller keeps the server's clock. Without it a watchlist add made on Monday and pushed on
  Friday comes back in the next snapshot as added on Friday, and every date-ordered list
  reshuffles after a sync. As with a dated watch
  ([D-009](#d-009--rewatch-history-is-first-class-for-video)), the instant moves the row's own
  timestamp and nothing else: the recompute's `today` and `now` keep the real clock. And it is a
  **label, never a comparison** — commands are applied in the order they arrive, so a rating
  made on the phone on Monday and pushed on Friday replaces one made on the web on Wednesday.
- **The future check has a tolerance on this path.** Everywhere else a `watched_at` after the
  server's clock is a 422, and stays one. The app pushes seconds after a write, so a phone a few
  seconds ahead of the server would have a fresh mark refused, and refused means dropped. A
  command's instant up to **ten minutes** ahead of the server's clock is therefore accepted **as
  sent**. It is not clamped to the server's clock: the two databases would then hold different
  rows, and the delete below would miss.
- **Further ahead than that, the command waits; it is not refused.** An instant more than ten
  minutes and up to **two days** ahead is answered `retry` with reason `clock_ahead`: the phone's
  clock runs fast (or the server's slow), and a refusal would be recorded, the app would drop a
  write the user made, and the next snapshot would erase it from the phone. A retry is never
  recorded, the command stays in the outbox — where the app re-applies it on top of each
  snapshot — and it applies exactly as sent once the server's clock has passed its instant; like
  any retry it holds back later commands on the same title. Time zones play no part: both sides
  compare UTC instants. Two days covers a clock set by hand to the wrong zone (the widest gap
  between two zones is 26 hours); beyond it the instant is a wrong date and the command is
  refused, since waiting would hold its title back for good.
- **A watch is deleted without a local id**, which the shared instant allows: the command names
  the title and the watch's `watched_at`, and the server deletes **one** matching row. Two rows
  of one target at one instant are indistinguishable, so which one goes does not matter; no
  matching row is "already applied", not a refusal.
- **The pull is a full snapshot of the user's video state, and it replaces the local copy** —
  history, ratings, watchlist, favorites, hand-set copies and the dropped flags, every target
  TMDB-addressed, **in the backup file's shape** (grouped per title; described below). It is user
  state only: no catalog data, no artwork, no settings, nothing derived — the device rebuilds
  each show's status from the log with its own single writer. Commands still queued are
  re-applied on top. **This is why nothing merges:** a deletion made on the web is simply absent
  from the next snapshot, and a conflict is settled by the server having applied the commands in
  order before answering. No tombstones, no change feed, no last-writer-wins clock comparison.
  **It is built: `GET /video/sync/snapshot`** (package `features/video/devicesync`) answers
  `{revision, movies, shows}`, the two lists being the backup file's title groups under the
  file's own camelCase names — always present, and inside a title absent means "not there". It
  has no `format` / `schemaVersion` / `exportedAt` envelope: it is not a file, and an export
  instant would change the revision on every call. The whole state is read in **one read
  transaction** (`db.ReadTx`), so a watch and the rating written with it are both there or both
  absent. Rows the document has no place for are not sent: a polymorphic row whose target is
  gone, a season rating ([D-020](#d-020--seasons-are-not-rateable)), a copy on the unwritable
  show and episode targets. **While the Jellyfin scan owns the `jellyfin` copy kind
  ([D-033](#d-033--the-jellyfin-tile-mirrors-the-households-server-when-one-is-configured)) that
  kind is left out** — a hand-set row of it is one the web ignores, and the scan's own answer is
  a fact about the server, not user state. `title` travels, as in the file, for the device's
  skip report; a TMDB retitle therefore moves the revision once and costs one pull that applies
  nothing. The route answers a session as well as a token — nothing in it is secret from its own
  user. The Go fold and the Kotlin writer are held together by
  `fixtures/video-rules/backup-document.json`.
- **The revision is a hash of the snapshot, and opaque to the app.** The app sends back the
  revision it last finished applying; the server builds the snapshot, hashes it, and answers
  with no body when the two match. On the wire that is **`?revision=` and a 204**, the revision
  itself riding in the 200's body — not `ETag` / `If-None-Match`, which a reverse proxy may
  weaken or strip. A value that matches nothing, malformed included, is answered in full and
  never refused. Being a hash of the state rather than a count of writes, it returns to its
  earlier value when a write is undone. A stored per-user counter was the alternative: one point read
  instead of a full read of the user's rows, but every writer of user state, present and future,
  would have to bump it, and one forgotten bump is a phone that silently stops updating. The full
  read is small at this scale, and because the app never interprets the value the server may
  change the mechanism without changing the protocol.
- **Applying a snapshot is the backup restore's run, per title and visibly.** The device fetches
  catalog data from TMDB itself, so a first link of a large library is thousands of TMDB calls —
  the expensive part of linking, not the snapshot. Each title is materialised outside any
  transaction and written in one of its own, with progress on screen, the provider breaker, and
  the app usable throughout; a title already on the device costs no call. It differs from a
  backup restore in one way: **a title the snapshot does not name loses its user state**, since
  the snapshot is the whole truth and a backup file is not. The device records the revision
  **only when the whole snapshot has been applied**, so a run cut short — by an outage or by
  leaving the app — is simply pulled again and converges. A title TMDB no longer lists is skipped
  and reported and does not hold the revision back; an outage does. The device also **forgets**
  the revision whenever it may hold what the snapshot does not — a command the server refused
  (which leaves the server's hash unchanged), a pending command that changed a title as it was
  re-applied on top (it may be one the server already holds, its answer lost), or a local wipe —
  so the next pull is fetched in full rather than answered "unchanged". Applying a snapshot never
  writes to the outbox and never mirrors to TMDB.
- **Applying costs nothing for a title that already matches.** Every write the phone itself makes
  changes the revision, so nearly every return to the foreground brings a snapshot. The app
  compares each title's group with what it holds and opens no transaction and makes no call for
  one that already matches; progress is shown only when a title has to be fetched from TMDB. This
  is the device's own rule and changes nothing on the wire.
- **Push and pull never overlap, and an acknowledged command outlives a stale snapshot.** One
  sync runs at a time, and a push is not sent while a snapshot is being fetched. Applying one is
  long, though, and a write made meanwhile is pushed as usual — acknowledged, it would leave the
  outbox while the snapshot in hand still predates it. So a command acknowledged after that
  snapshot was fetched is **kept until the apply has written its title**: reaching the title, the
  apply re-applies it on top, exactly as it does a command still queued. A title the apply has
  already written takes the write like any local write and needs nothing. Without this the title
  would be replaced by a state from before the command, the mark would vanish from the screen,
  and nothing would be queued to put it back before the next return to the foreground.
- **A second read returns the user's server configuration**, fetched with each foreground sync:
  the server's **TMDB account link** for this user (its state and its three sync switches —
  what the app's TMDB screen shows while linked, below), **whether the server has an OMDb key**
  (never the key itself), the user's **effective time zone** on the server
  ([D-038](#d-038--every-instant-is-stored-in-utc-every-day-is-measured-in-the-users-zone)),
  the server's **watch region**, whether its **Jellyfin library scan owns the `jellyfin` copy
  kind**, and the **protocol version** it speaks (an integer, starting at
  1, raised when a command type or a snapshot field is added). These left the snapshot: they are
  settings, not log. A linked app lists providers for that region, which is **not editable on
  the device while linked**. **This route answers a token and nothing else.**
  **It is built: `GET /video/sync/config`** (package `features/video/devicesync`) answers
  `{protocolVersion, timezone, serverTime, watchRegion, omdbAvailable, jellyfinSynced, tmdbLink}` — camelCase like the rest of
  the linked protocol, every field always present and null where there is none (these are
  settings, so the backup file's "absent means not there" has no claim on them). `tmdbLink` is
  `{linked, broken, username, setupDone, sync{ratings, watchlist, favorites}}`.
  `serverTime` is the server's clock at the moment of the answer, RFC3339 UTC: the app reads
  the configuration on every foreground sync, compares it with its own clock, and **warns when
  the two differ by more than a few minutes** — before a command has to wait as `clock_ahead`,
  and whichever side is the wrong one.
  `jellyfinSynced` is [D-033](#d-033--the-jellyfin-tile-mirrors-the-households-server-when-one-is-configured)'s
  flag: while it is true the snapshot carries no `jellyfin` copy and a `copyAdd` or `copyRemove`
  of that kind is refused, so the app shows the kind as not the user's to set instead of
  offering a tap the next sync would undo. Four rules hold
  it. **A session is a 403**, refused before anything is read: the auth middleware stamps the
  presenting token's id on the request (`httpx.TokenIDFrom`; a cookie request carries none), and
  the service refuses a call without one — the mirror image of a token on `/api/v1/auth/*`.
  **The link has one reading**: `common.TMDBLinkState` is what both this route and
  `GET /video/tmdb/link` project, so the two cannot describe a link differently, and its query
  does not select the TMDB session id — a column never read cannot be sent. **The zone is the
  one the server measures the user's day in** (`ClockFor`, D-038), which is `effective_timezone`
  for every name the server can load. **It never carries the OMDb key**, only `omdbAvailable`
  (`provider.OMDb.Configured`); the key's one accessor, `provider.OMDb.APIKey`, has the key
  route below as its only caller, answered `Cache-Control: no-store`. It is read on every
  foreground sync rather than once at pairing, because everything in it can change on the server
  afterwards. A pure local read: never a provider call, never a 503. **`omdbAvailable` replaced
  an earlier `omdbApiKey`** that carried the key itself — the one recorded exception to "never
  break an existing `/api/v1` response shape": the field reached `main` but no release tag and no
  client ever read it, so `protocolVersion` stayed 1 and no version was added.
- **The time zone is the device's choice, asked at the first link.** Beside upload or discard,
  linking asks once whether the app measures its day in **the server's zone** for this user
  (named in the prompt) or keeps **the device's own** zone setting — the standalone one, which
  follows the device until a zone is picked. The answer is kept in the device's database and
  can be changed later under Settings → Account. Following the server's, the zone is shown
  and not editable on the device — it is set on the web, since its route is under `/auth`,
  which a token cannot reach (§3) — and a change there reaches the device at its next
  foreground sync. Keeping its own, the zone is edited on the device as when standalone and is
  never sent to the server. **Why:** the server's zone is the account's, and a phone can live
  somewhere else — a user travelling, or one who wants the phone's day to be the place they are
  in — so imposing it would make the phone's "today" the wrong one for its user. **What it
  costs:** only the device's day-measured views follow the choice — Up Next's aired and
  airs-today flags, the upcoming calendar, the statistics' years, the refresh's aired-since arm
  and the device's own status recompute; the log never differs, every instant being UTC on both
  sides. A phone in another zone than the web can therefore call a show finished a few hours
  before or after the web does, around an episode that has aired today in one zone and not yet
  in the other — accepted, since each side reads its own user's day out of the same log, and
  the next recompute on either side settles it.
- **The server's OMDb key is offered, never imposed.** The configuration read says only
  whether the server has one (`omdbAvailable`). A linked app with no OMDb key of its own tells
  its user so — at the first link and on Settings → External services → IMDb ratings — and offers to use it; only
  on that yes does it read the key, from `GET /video/sync/omdb-key`, and save it as **the
  device's own key**
  ([D-041](#d-041--imdb-scores-on-the-android-app-come-from-omdb-with-the-users-own-key)) in
  the encrypted store a typed one uses, where it is shown masked and replaced or cleared like
  one. A device that already has a key is not offered the server's, and nothing replaces a key
  the user saved. Unlinking leaves it in place — the user chose to keep it on the phone. That
  route answers a token and nothing else, so the key never reaches a browser, and is never
  logged; a server with no key answers it 404. Any paired device of any account can read the
  server's OMDb key — accepted for a household server. **It is built: `GET /video/sync/omdb-key`**
  (package `features/video/devicesync`) answers `{apiKey}`, `Cache-Control: no-store`.
- **Unreachable is normal, not an error.** Away from the home network the app keeps working from
  its database and the outbox grows; a failed push is silent and nothing is retried until the
  next write or the next return to the foreground.
- **Identity across databases is TMDB's.** Ids are local to each database
  ([D-013](#d-013--catalog-rows-keep-integer-primary-keys)), so nothing on the wire is a local id.
  A movie and a show are their `tmdb_id`. An episode is its **own TMDB id**, with show + season +
  number as the fallback — TMDB renumbers, as the Ticket Box restore found
  ([D-023](#d-023--a-ticket-box-dump-is-the-one-import-path)). That needs a nullable
  `episodes.tmdb_id`. D-023 declined that column for the restore alone; a sync protocol is the
  second caller that earns it. **The column is built** (migration `0003`, the first piece of
  phase 2), on three rules. It is **not unique**: the baseline refused a second UNIQUE because a
  TMDB renumber would then fail the refresh upsert, so position stays the natural key and
  `upsertEpisodes` — the one writer — **releases** an id from any other position of the show
  before giving it to the new one, which keeps one row per id per show without a constraint that
  could fail; a body naming no id keeps the id the row has. Readers scope by `show_id`
  (`GetEpisodeByShowTMDBID`). And **nothing backfills it**: the writer stores the id with every
  season it writes, so a database created with the column never has a row to fill. A startup
  pass that filled older rows out of the stored season documents was built and then removed —
  no release predates the column, and the pass read every such document into memory at once. A
  row written before the column existed holds NULL until its season is next refreshed, and a
  phantom episode TMDB no longer lists simply stays NULL; position is the fallback for both.
  (`0003`'s own comment still describes the startup step: an applied migration is never edited.)
- **Catalog metadata is still fetched by the device from TMDB**, linked or not — one code path,
  and the reason the app survives the server being down. The server's snapshots are not served to
  the app.

**Switching modes.** Linking a standalone app asks once: **upload** what the device holds or
**discard** it and take the server's state. The same first link also asks **which time zone the
phone follows** — the server's or its own — and, when the server has an OMDb key and the phone
has none, **whether to use the server's** (both above).

- **The upload is the backup file, sent to a server-side importer — not a run of commands.** The
  app writes its backup document (below) and posts it; the server runs it as a job in the Ticket
  Box restore's shape — one per user, in memory, a 202 and a status to poll, the larger body
  limit — and the app pulls the snapshot when it ends. It is the device's own restore, on the
  server: **file-wins-per-title**, the same reader discipline, materialise outside the
  transaction, one transaction and one recompute per title, the breaker, skip-and-report. Every
  movie and show the file names is replaced by the file's state; a title it does not name is
  untouched. The prompt says so: "for every title on this phone, the phone's history replaces
  the server's". **It is built: `POST` / `GET /video/sync/backup`** (package
  `features/video/restore`, which owns the runner; the route sits under the linked protocol's
  prefix because a linked device is its only caller). The job answers `RestoreJob` with `kind`
  `sofalog_backup`, keeps its own status and last report beside the Ticket Box job's and the
  Trakt job's (D-045), and is refused with a 409 while a file import of **any** kind runs for that
  user. It answers a session as
  well as a token. Six rules are the server's own:
  - **The replace is a diff, not a rewrite.** Each title's rows are read in the transaction that
    changes them. A watch the server already holds at that instant stays the same row — its id,
    which the History page's removal addresses, and its `watch_type`, which the file cannot
    carry; a surplus row is deleted and a missing one inserted as `watch`. A rating, a list row
    or a copy is rewritten only when its value or its date differs. The same file twice
    therefore writes nothing at all, and a status recompute runs only when the log changed.
  - **The drop has its own writer.** A show the file does not call dropped is released
    (`ClearShowDropped`) and recomputed; the file's `droppedAt` is then stamped by
    `StampShowDropped` in `status.go`, an upsert with the file's instant. It is the one writer
    that can create a `dropped` row, which the invariant allows — "dropped, with no watch left"
    is a state the app reaches by itself and the snapshot emits — and only the importer calls
    it; the user's own drop stays an UPDATE.
  - **A season the server does not hold is refreshed once**, as on the batch path: the phone's
    catalog can be ahead, and the app takes the snapshot after an import as the whole truth, so
    an entry skipped here would then vanish from the phone as well. Still unknown after it:
    `episode_not_found` / `season_not_found`, reported, and the rest of the title is written.
    **Unless the entry is recent**: one stamped less than 24 hours ago is skipped as
    `not_listed_yet` instead — the batch's rule and the batch's day (`common.NotListedGrace`),
    for the batch's reason: TMDB does not hand every caller the same copy at the same moment. A
    command can wait in the queue; a file entry cannot, so the reason is what lets the app
    upload again later rather than pull and lose the entry.
    **A season TMDB could not be asked about is not "not found"**: when that refresh fails on an
    outage, or the run's breaker had already stopped it asking, the season's unplaced entries are
    skipped as `provider_unavailable` — the reason the app reads as "upload again", below.
    **So is a season where an entry's position is listed under a different TMDB id** than the
    file names (`episodeResolver.settled`), for the batch's reason; after that one refresh — or
    with TMDB down — the position is accepted, so this never skips an entry.
  - **An instant up to ten minutes ahead of the server's clock is accepted as sent** — the
    batch's allowance, for the batch's reason: a phone stamped it, and an exact replace that
    refused the newest watch would remove it.
  - **A `jellyfin` copy is not the file's to state while the library scan owns that kind**
    ([D-033](#d-033--the-jellyfin-tile-mirrors-the-households-server-when-one-is-configured)): it
    is skipped as `copy_kind_managed` and the stored rows of that kind are left alone. The
    snapshot never showed the device that kind, so the file cannot speak for it.
  - **A refused entry reads as absent**, as on the device: a title with one bad rating and good
    watches has its stored rating removed. Only a title with *no* entry the import can take is
    left alone. One file gives one result on both sides, and both validators run
    `fixtures/video-rules/backup-restore.json`.
- **A job that ends `done` is not thereby a complete upload** (phase 3, the app's side). A
  title TMDB could not be reached for is skipped as `movie_unavailable` / `show_unavailable` —
  or `provider_unavailable` once the breaker has tripped, which is also what an unreachable
  season's entries get — the job still finishes, and what was skipped is then missing from the
  snapshot, which the app applies by dropping everything the snapshot does not name. So is an
  entry skipped as `not_listed_yet`. **The app reads the report before its first pull**: with
  any skip of those four reasons it uploads again later instead of pulling, or the phone loses
  what the server never received.
- **The file supersedes the queued commands on the titles it names** (phase 3, the app's side).
  A file import answers every command `retry` (`import_running`) until it ends, so a `watch`
  queued before the upload would apply after it and, a dated watch always inserting, be a second
  row beside the file's. The commands on a title the file names are therefore held back from the
  push from the moment the file is read — in the same transaction — and dropped once the server
  takes the file; refused, they are sent as usual. A command on a title the file does not name
  (one whose every watch was removed, say) stays queued: the import leaves that title alone. An
  upload whose answer was lost is never sent again blind: the app asks the importer's status
  route whether a job started after the one it saw before posting.
- **The app does not upload while the clocks disagree** (phase 3, the app's side). A file entry
  stamped more than ten minutes ahead of the server's clock is skipped as `future_timestamp`,
  and since the file wins per title a skipped entry reads as absent — unlike a command, a file
  entry cannot wait. So before an upload the app compares its clock with the configuration
  read's `serverTime` and does not start while they differ by more than the tolerance; it says
  which clock is ahead and by how much instead.
- **Why not commands.** A dated watch always inserts
  ([D-009](#d-009--rewatch-history-is-first-class-for-video)), so a library restored from the
  same Ticket Box file on the phone and on the server — the likeliest way to arrive at this
  prompt with both sides full — would have every watch doubled. A file that wins per title
  converges instead, and the same upload twice changes nothing. It is also one job rather than
  tens of thousands of commands, each a transaction and a recompute, with thousands of TMDB
  fetches behind HTTP requests.
- **What it sends to TMDB is the import rule** (below): what the importer adds or updates goes
  through the server's ordinary mirroring, under the user's switches, and it **never queues a
  removal** — a rating or a listing the file lacks goes from sofalog and stays on TMDB. "Adds
  or updates" is read strictly: a rating is queued when it is new or its **value** changed
  (TMDB keeps no date), a list row when it was not there. A library both sides already hold
  therefore sends nothing — unlike the Ticket Box restore, which queues every rating it writes.
- **Unlinking keeps the local copy** and the app continues standalone. The app **revokes its own
  token**, through a route outside `/auth` that deletes the presenting token and no other — the
  one thing about tokens a token may do; `/api/v1/auth/*` still answers a token 403 without
  exception (§3). With the server unreachable the app forgets the token anyway and says the
  device is still listed on the web's Devices page, to be revoked there. **It is built:
  `DELETE /api/v1/token`** (package `auth`, §3) — 204 for a token, which is dead from that
  request on; 403 for a session; a repeat is the middleware's 401, which the app reads as
  "already gone".

**The app's Settings mirror the web's, as far as a device can.** Data Sources, the time zone and
the watch region are the device's own while it is standalone; linked, the region is the
server's, shown and not editable, and the zone is the server's or the device's as the user chose
at linking (the configuration read above). The TMDB account shown is
the server's too; its three sync switches are the one server setting the phone can change. The
account's server parts
(name, sign-in, matching) stay on the web. **There is no Log out**: a device has a link, not a
session, so removing it is the Server page's Unlink, behind one confirm, and nowhere else. **Users is not in the app**: a token is refused on every `/auth/` route, so a phone can
never manage accounts.

**The TMDB account link and the Ticket Box restore run on the device** — reversed on request; this
decision first kept both on the web. A standalone user has no server to run them, and both are
what a person arriving from Trakt or TMDB needs on day one.

- **The TMDB account** ([D-029](#d-029--ratings-push-one-way-to-the-users-own-tmdb-account),
  [D-036](#d-036--the-link-is-followed-by-a-one-time-setup-pull-push-or-skip-per-kind-and-per-kind-switches))
  keeps every rule of the server's: the link is the consent and the setup the opt-in; an outbox
  row is written in the local write's transaction, guarded in SQL by the link and that kind's
  switch; `updated_at` is the replace marker; a refused session breaks the link and empties the
  queue; a pull overwrites ratings, inserts listings if absent and never queues anything back; the
  watch history is never sent. Three things differ. The approval returns through the app's own
  link (`sofalog://tmdb-link`) instead of a callback route, with the pending token persisted and
  the exchange retried when the app comes back to the front, because a browser may not follow a
  custom scheme. The outbox is **TMDB-addressed** (a movie's or show's id, plus a position for an
  episode), so a row is sent without a local lookup. And **nothing runs in the background**: the
  queue moves only while the app is on screen, and the setup's import dies with the process —
  its end is what marks the setup done, so one cut short is offered again and converges. The
  session id is a secret like the key: it is kept out of the database, encrypted in the app's
  no-backup storage, so no device backup, transfer or backup file carries it; a library restored
  without it shows the link as broken and asks to link again.
- **The backup file** is one JSON document, `"format": "sofalog-backup"`, `"schemaVersion": 1`,
  holding the user's state and nothing else: watch history, ratings, watchlist, favorites, dropped
  shows and hand-set copies. It is **grouped per title and TMDB-addressed** — `movies[]` (each
  with `watches`, `rating {value, at}`, `watchlistAt`, `favoriteAt`, `copies[]`) and `shows[]`
  (`rating`, `watchlistAt`, `favoriteAt`, `droppedAt`, `episodes[]` by the episode's own TMDB id
  **and** its season + number, each with `watches` and `rating`, and `seasonCopies[]` by season
  number) — with no local id, no catalog data and no artwork; `title` is there for a human reader
  and is never trusted. Absent means "not there": no nulls, no empty lists. The **settings and the
  TMDB link are not in it**. Creating one is a consistent read in one transaction, written either
  into a document the user creates (the system's file picker) or into the app's cache and handed
  to another app through the share sheet by a `FileProvider` read grant — which is also how it
  reaches another device. **Restoring one is file-wins-per-title**: every movie and show the file
  names is replaced by the file's state — watches, ratings, list membership with the file's dates,
  copies, and the drop, including the removal of what the file lacks — and every title the file
  does not name is untouched, so a run cut short loses nothing and the same file twice changes
  nothing. It is the Ticket Box restore's run (same reader discipline: a lenient probe of `format`
  and `schemaVersion`, then a strict decode; same materialise-outside-the-transaction, one
  transaction and one recompute per title, breaker, skip-and-report) with the group marked
  *exact*. A show's status is rebuilt from the restored log by the single writer, then the file's
  drop is stamped with its own instant.
- **An import asks before it touches TMDB, and never removes there.** Both restores — the backup
  file's and Ticket Box's — are the one local write that does not mirror on its own: with a
  linked, working, set-up account the confirm asks "Also send to my TMDB account" **per kind** —
  Ratings, Watchlist, Favorites, each unticked and offered only when the file holds that kind. A
  ticked kind queues what the import **adds or updates** of it — every rating it writes (movie,
  show, episode), every watchlist or favorite row it newly adds — through the ordinary outbox.
  The choice is the import's own, like the setup's Push: it is sent once **whatever that kind's
  "keep in sync" switch says** (the link guard still applies). An unticked kind queues nothing.
  No answer ever queues a removal: what an exact restore takes off the device (a rating or a listing the file lacks) stays
  on TMDB. A file is a bulk statement about the library, and a bulk delete on someone's account is
  not something to infer from it. The server's restore is unchanged and mirrors as it always did.
- **The Ticket Box restore** ([D-023](#d-023--a-ticket-box-dump-is-the-one-import-path)) keeps the
  server's rules too — version 5 only with the lenient probe before the strict decode, replace
  only for a group the file has watches for, skip and report with the 200 cap, the breaker after
  three outages, one transaction and at most one recompute per group — and reads the **file**:
  it calls nobody but TMDB, for the titles it names. An episode is resolved by its own TMDB id
  first through the device's `episodes.tmdb_id` column, which it has always had. It adds a
  **Stop** action (the job ends as cancelled; committed groups stay), since the only alternative
  on a phone is killing the app. What it sends to TMDB is the import rule above.

Both write through the tracking gate like any other action. **While linked, the server does
this work instead:**

- **The device's TMDB link is inert for as long as the app is linked to a server** — whether or
  not the server has a TMDB link of its own. Mirroring to TMDB is the server's job in that mode:
  it mirrors every write it applies, the device's commands included, once they arrive. Inert
  means the device's outbox takes no rows and sends none, the setup's pull and push are not
  offered, and the app's TMDB account screen is read-only. Linking to a server **empties the
  device's TMDB outbox**; the device's link and its stored session are kept, and mirroring
  resumes when the app is unlinked — from then on, with no backfill of what happened meanwhile.
- **While linked, the app's TMDB account screen shows the server's link, not the device's.** The
  configuration read carries the server's link for this user — whether one exists, whether it is
  broken, the TMDB username, whether the setup is done, and the three "keep in sync" switches
  (ratings, watchlist, favorites) — the fields `GET /video/tmdb/link` already answers, so the
  two cannot describe it differently. The screen renders them as the web's page does: the
  account's name and the three switches in the state the server holds. **The switches are
  editable from the phone, and a tap changes the server's setting**: it is a direct request to
  the web's own `PUT /video/tmdb/link/sync`, which a token reaches, and the screen takes its new
  state from the answer. It is **not a command and never queued** — a switch is a setting, not
  log, and one flipped offline and applied days later would delete or start a mirror the user
  had stopped thinking about. With the server unreachable the tap fails, the switch goes back,
  and the screen says the server could not be reached. The server's rules are the ones that
  apply: a switch turned on never backfills, one turned off deletes that kind's pending rows,
  and the switches are offered only for a working link whose setup is done
  ([D-036](#d-036--the-link-is-followed-by-a-one-time-setup-pull-push-or-skip-per-kind-and-per-kind-switches)).
  **Linking, unlinking and the setup stay on the web**, and the screen says so — the approval is
  a browser flow that needs the session; with no link on the server it reads "your server has no
  TMDB account — link one in the web app's settings". The device's own switches are kept in its
  database, untouched and unseen, and are the ones shown again once the app is unlinked. None of
  this makes the device a mirror: a server with no link mirrors nothing, and the device does not
  step in. An earlier draft had it step in; it was
  dropped because a device can mirror only its **own** writes — nothing made on the web, and
  nothing a snapshot brings, ever goes through its outbox — so the TMDB account would hold half
  the library; because a flag read at the last foreground goes stale, and a device and a server
  both believing the job theirs send everything twice; and because the device's link may be to a
  different TMDB account than the server's.
- **A Ticket Box file is uploaded to the server**, to the same `POST /video/restore/ticket-box`
  the web uses, exactly as picked; the app polls the job, shows its report, then pulls the snapshot.
  **The outbox is pushed first**, and the file posted only once that push was answered: the file
  is not the phone's library and carries none of the queued writes, so — unlike the first link's
  upload, which holds back the commands its file covers — every write made before the restore
  reaches the server before it, as on the phone a restore applies on top of what is there. No
  snapshot is pulled while the job runs (it would be half the file's), and its end is followed by
  a pull **whatever the report says**: the phone holds only the server's state and what it pushed,
  so a skip loses it nothing. The server's
  rules apply unchanged, including its mirroring, and the "Also send to my TMDB account" question
  is not asked. No restore command exists, and the server must be reachable to start one.
- **The app's own backup file is uploaded to the server too**, to the importer the link's upload
  uses (above), exactly as picked, after the same push and with the upload's clock check; the app
  polls the job, shows its report, then pulls the snapshot. Restoring one
  **on the device** is disabled while linked — the server is the copy of record in that mode, and
  a local restore would be undone by the next snapshot. The server must be reachable to start
  one; creating a backup stays available.

**Not in the app:** the Jellyfin scan and its synced tile
([D-033](#d-033--the-jellyfin-tile-mirrors-the-households-server-when-one-is-configured)) and
matching watchlists ([D-028](#d-028--matching-watchlists-is-opt-in-and-only-ever-shows-the-overlap-with-your-own-list)).
They need a server and stay on the web; a linked user's server still runs them, and their results
reach the app only where they are ordinary user state.

**Delivery** is its own track beside the milestones, in three phases: **(1)** the standalone
app, which changes nothing on the server; **(2)** the server side — API tokens and the Devices
page, `episodes.tmdb_id`, the snapshot with its revision, the configuration read, the command
batch with its table of applied ids, the backup-file importer, the token's self-revoke and the
browser pairing's two routes, each
landing with its `api/openapi.yaml` change; **(3)** linking. Route names are settled when phase 2
is built; the linked protocol's own routes share the prefix `/video/sync/`. Of phase 2,
`episodes.tmdb_id`, the **API tokens** (`/auth/tokens`, [§3](#authentication)), the **Devices
page**, the **snapshot** (`GET /video/sync/snapshot`), the **command batch**
(`POST /video/sync/commands`), the **configuration read** (`GET /video/sync/config`) with its
**OMDb key read** (`GET /video/sync/omdb-key`), the
**token's self-revoke** (`DELETE /token` — an account route, so not under the linked protocol's
prefix), the **backup-file importer** (`POST` / `GET /video/sync/backup`) and the **browser
pairing** (`POST /auth/device-pairings`, `POST /token`, the SPA's approval page) are built: phase 2
is complete, and what remains is phase 3, the app's side of linking. **Phase 3's first piece is
built: pairing** — Settings → Server types the address, signs in through the browser, stores the
token encrypted, reads the configuration (warning when the clocks differ by more than three
minutes) and unlinks through the self-revoke; the same screen takes an access code by hand. A
redemption that got no answer keeps the attempt (the code is unspent; a certificate the app does
not trust ends it and is reported as such), one cancelled mid-exchange
does not link, and a waiting attempt past its thirty minutes is started over when the browser is
reopened. **The second piece is built too: the outbox and its push** — every write made while
linked lands in the device's database and, in the same transaction, in an outbox of commands,
sent in order when the app comes on screen and a few seconds after each write; linking empties
the device's TMDB outbox and makes its TMDB link inert. **The third piece is built: the snapshot
pull** — after the push each time the app comes on screen (and once at linking), the snapshot is
fetched with the last applied revision and applied title by title, the commands still held
re-applied on top, a matching title costing nothing, and the revision recorded only once the
whole of it is applied. **No snapshot is applied until the link's first pull is settled**, since
a pull removes what the server does not hold: a phone with no user state of its own settles it by
itself, and a phone with a library is offered the first link's choice on Settings → Server.
**The fourth piece is built: the upload half of that choice** ("Send this phone's library") —
the clock check, the backup file posted to the importer, the job polled while on screen, its
report read before the first pull — beside the **discard** half ("Use the server's library").
**The fifth piece is built: the configuration applied** — the configuration read on every return
to the foreground and kept on the phone, so the zone and the country it decides hold away from the
server; the first link's **time-zone question** (follow the server's zone, or keep the phone's
own — unanswered keeps the phone's own; changeable under Settings → Account) and its **OMDb
question** (asked when the server has a key and the phone none; also offered on Settings → External services → IMDb
ratings); and the **server's where-to-watch country**, read-only on the phone while linked.
**The sixth piece is built: files go to the server while linked** — a Ticket Box export or the
app's backup file picked under Backup & Restore is posted as picked to that kind's importer after
the push, the job followed while on screen and its end followed by a pull; restoring on the phone
is refused while linked. **The seventh piece is built: the TMDB screen's server link** — while
linked, Settings → External services → TMDB account shows the server's link from the stored configuration read (none,
broken, setup not done, or working), and for a working link whose setup is done its three
switches, each tap a direct `PUT /video/tmdb/link/sync` whose answer is stored in place of the
configuration's link, never a queued command. **The eighth and last piece is built: the
Jellyfin-owned copy kind** — while the configuration read's `jellyfinSynced` is true the detail
pages hide the `jellyfin` tile (the phone never learns the scan's answer, so a tile could only
read wrong) and the copy writes do nothing for that kind, before anything is tracked. Phase 3 is
complete.

**A server on plain `http://` is accepted, with a warning at pairing.** A home server reached by
its LAN address usually has no certificate, and requiring one would shut out the very setup the
linked mode exists for. Three rules hold it:

- **The warning is a confirm, shown once, before the browser is opened.** When the typed
  address is `http://` (the sign-in crosses the network too), the app says that the connection is not encrypted — anyone on the same
  network can read the token and the library it opens, and the token never expires — and that
  `https://` is the answer for a server reached from outside the home. Declining links nothing.
  An `https://` address shows no warning.
- **The app permits cleartext as a whole, and only the user's server ever uses it.** Android
  cannot allow cleartext for a host unknown at build time, so the permission is app-wide; the
  TMDB, OMDb and image hosts are `https` constants in the app and are never built from input.
- **The address is the one the user typed, and nothing rewrites it.** It is the address the
  browser reached the approval page at, so it is known to work; the redemption's `base_url` is
  not substituted, and the app neither upgrades `http` to `https` nor falls back the other way.
  A server that moves is paired again. With single sign-on the typed address must be the one the
  provider returns to (`BASE_URL`'s), or the sign-in's flow cookie is on the wrong host.
  **The app follows no redirect from the server**: followed, a 301 would turn the code exchange
  into a GET and an `http` → `https` hop would drop the token's header, both reading as a refusal
  when the fault is the address. A redirect is reported as one, and the user pairs with the
  address the browser ended up at.

**What D-004 still means.** The **SPA** stays exactly as it was: no IndexedDB mirror, no write
queue, mutations need the server. And "works with providers down" is still satisfied server-side.
D-040 does not make the product a distributed system; it adds one client that is allowed to be
behind, and never allowed to disagree.

**Rejected:** a thin client of `/api/v1` — it cannot serve a user with no server, and it is dead
off the home network, the two cases the app exists for. **Rejected:** two-way sync with
tombstones and per-row timestamps — the merge problem D-004 names, bought to avoid downloading a
snapshot that is well under a megabyte for a history of twenty thousand plays. **Rejected:**
handing the server's TMDB key to a paired device — any account could extract the household's key,
and it reverses a rule that a built-in key leaves intact. **Rejected:** serving the app its
catalog and artwork from the server — a second code path that fails precisely when the server is
unreachable. **Rejected:** uploading a standalone library as commands when linking — it doubles
every watch both sides already hold. **Rejected:** clamping a command's future instant to the
server's clock — the two databases then hold different rows and a delete by instant misses.
**Rejected:** requiring `https://` to pair — it protects the token and locks out a server with no
certificate on a home network, the common case. **Rejected:** pairing by scanning a QR code
shown on the Devices page — the code was built first, but scanning needs a library, the free
ones are either in maintenance mode or native, and the one Android ships with needs Google
services, which an app also distributed as a plain APK cannot assume. **Rejected:** a
`sofalog://` link carrying the token itself — it is delivered to whichever app registered the
scheme. **Rejected:** a short code typed into the app — it needs a public route that can be
guessed at, and so a rate limit, where the browser hand-off's code is 256 random bits.
**Rejected:** background sync — a battery and permissions cost for a state the user
only looks at when the app is open. **Rejected:** a Kotlin Multiplatform or shared-logic module
to avoid the duplicated rules — the server is Go; shared fixtures hold the two together at a
fraction of the machinery.

### D-041 — IMDb scores on the Android app come from OMDb, with the user's own key

**Decision:** the Android app shows a title's IMDb score beside its TMDB score on the **movie,
show and episode** pages, fetched from OMDb with a key **the user supplies** under Settings →
IMDb ratings. With no key saved the IMDb stack is hidden and the app never contacts OMDb. This
decision is the app's alone; the web app's IMDb scores are [D-042](#d-042--imdb-scores-on-the-web-app-come-from-omdb-with-one-server-wide-key-and-a-shared-cache) — a different key model on
purpose.

**Why a user-supplied key:** OMDb's free key allows 1,000 requests a day **per key**. A key built
into the app would be shared by every install and spent by the first few; a key each user creates
is theirs alone. It is optional, so the app stays complete without it. **A linked app is the
exception:** when the user has no key and the server has one, the app offers the server's, and
on a yes saves it as the user's own key
([D-040](#d-040--the-android-app-is-a-local-first-client-standalone-or-an-outbox-and-a-snapshot-against-a-server-that-stays-the-source-of-truth)).
The phone and the server then spend the same key's daily limit from two separate caches.

The rules:

- **The key is a secret and is kept like the TMDB session id** — outside the database, in a file
  in the no-backup directory, encrypted with a device-keystore key (`data/omdb/OmdbKeyStore.kt`).
  It is never logged, never in the app's backup file, never in an OS backup or device transfer.
  Errors carry a reason and nothing else: the key rides in OMDb's URL, so a transport error is
  never chained.
- **Saving checks the key with one request.** A key OMDb refuses, or one that could not be
  checked because OMDb was unreachable, is not saved. A key whose daily limit is spent is a
  working key.
- **A score is fetched only when its page is on screen**, and kept for one day in
  `imdb_ratings` (Room schema version 2). Never from the catalog refresh, a list, a grid or any
  loop — the daily limit is the reason. "IMDb has no score" is stored too, so it is not asked for
  again on every view; an outage or a spent limit stores nothing and the stored score, if any,
  keeps showing.
- **A movie and a show are looked up by their own IMDb id**, already in the stored TMDB body
  (`external_ids`). **An episode is looked up by its show's IMDb id and its season and episode
  numbers** — the app holds no IMDb id for an episode. Where TMDB and IMDb number a show
  differently the episode's score can be missing or belong to a neighbour; that is accepted.
  Specials (season 0) are never looked up. The season page and every card show no IMDb score.
- **Removing the key forgets what it fetched**: the key file and the `imdb_ratings` rows go
  together, and "Delete everything" removes both.
- **The cache is catalog data, not library state**: it is in no backup file and no outbox, and a
  linked server never hears of it.
- **The disclosure lives on About**, the app's one home for provider notices: what is sent (an
  IMDb id and the user's key), and that sofalog is not affiliated with IMDb or OMDb.

**Rejected:** a key built into the app — one shared daily limit for every install.
**Not this decision:** an OMDb provider on the server — a server-wide key is a different feature
with its own call-site and caching questions, settled in [D-042](#d-042--imdb-scores-on-the-web-app-come-from-omdb-with-one-server-wide-key-and-a-shared-cache). **Rejected:** fetching scores in
the catalog refresh so they are always warm — a library of a few hundred titles would spend the
day's limit in one tick. **Rejected:** scraping IMDb — against its terms, and brittle.

### D-042 — IMDb scores on the web app come from OMDb, with one server-wide key and a shared cache

**Decision:** when the server has an `OMDB_API_KEY`, the movie, show and episode pages show
IMDb's score and vote count beside TMDB's. The key is the **server's** — one for the household,
set by whoever runs it — and the fetched scores are cached once, for **every** account. Without
the key nothing calls OMDb and the pages show no IMDb stack. This is the **ninth provider call
site** (§5).

**Why not the app's model** ([D-041](#d-041--imdb-scores-on-the-android-app-come-from-omdb-with-the-users-own-key)):
the app is one person's device, so its key is theirs. A server already has an operator who holds
its TMDB and Jellyfin keys; a per-account OMDb key would be a secret per user to store with no
application secret to encrypt it, to serve one household that shares a library of titles anyway.
A score is a fact about a title, not about a user, so one cache serves everyone.

The rules:

- **`GET /video/imdb-rating?imdb_id=…[&season=&episode=]`** is its own request, sent by the page
  beside its details request. The details views never wait on OMDb: they carry only
  `imdb_ratings` (bool — server config on the DTO, like `jellyfin_synced`) and, on the episode
  view, `show_imdb_id`.
- **The cache is the shared `imdb_ratings` table** (`lookup`, `rating`, `votes`, `fetched_at`; no
  `user_` prefix, migration `0002`). `lookup` is the IMDb id, or `<show id>/<season>/<episode>`.
  Not a D-008 reference and not joined to the catalog — an untracked title can have a row.
- **One day of staleness, on view.** A cached answer younger than 24 hours is served with no
  call; an older or missing one is fetched when its page is viewed. Nothing fetches on a
  schedule, in a list or in a loop — the free key allows 1,000 requests a day for the whole
  server. "IMDb has no score" and "OMDb does not list it" are cached too, as a null rating.
- **It never fails the page and never returns a 503.** An outage, a spent daily limit or a
  refused key serves the cached answer however old, or one with every field null when nothing
  was cached; the failure is logged. Unconfigured is a 404; a malformed `imdb_id` (anything but
  `tt` + digits), a lone `season` or `episode`, or season 0 is a 422 and reaches nobody.
- **A movie and a show are addressed by their own IMDb id**, which the details DTOs already
  carry from TMDB's `external_ids` — so an untracked title has a score too. **An episode is
  addressed by its show's id plus its season and episode numbers**; sofalog holds no IMDb id for
  an episode. `show_imdb_id` is read from the tracked show's stored body, so an untracked show's
  episode has none and shows no IMDb stack. Where TMDB and IMDb number a show differently the
  episode's score can be missing or a neighbour's; accepted. Specials are never looked up. The
  season page and every card show no IMDb score.
- **The key is a server secret like the others**: `OMDB_API_KEY`, never logged and never in a
  response — **with one exception**, `GET /video/sync/omdb-key`, which a linked Android app
  asks only once its user chose the server's key, and which answers a device token only
  ([D-040](#d-040--the-android-app-is-a-local-first-client-standalone-or-an-outbox-and-a-snapshot-against-a-server-that-stays-the-source-of-truth)).
  It never reaches the SPA. OMDb takes it only as the `apikey` query parameter, so `server/provider` redacts that
  spelling too, and a refused key is `provider.ErrOMDbAuth`, which does not wrap
  `ErrProviderUnavailable`.
- **Any signed-in account may ask**, and the `imdb_id` comes from the client: that an account
  could spend the day's requests on arbitrary ids is accepted for a household server, bounded by
  the id's shape and the one-day cache.
- **The disclosure is an article on Settings → Data Sources**, which also says how to turn the
  feature on. There is no settings page of its own: nothing here is a user's to set. **Settings →
  External services** — the entry holding the TMDB account and the Jellyfin scan, named like the
  Android app's screen — carries an
  IMDb ratings card that says whether the feature is active, why it cannot be set up there (the
  key is the server's) and how the administrator turns it on. Its state comes from
  `GET /video/imdb-status` (`{enabled}`), a config read that never calls OMDb and never reveals
  the key.

**Rejected:** per-account keys — see above. **Rejected:** putting the score on the details DTOs
— a tracked view would wait on a second provider, or serve a stale score with no way to refresh
it without one. **Rejected:** refreshing scores in the scheduled TMDB refresh — a library of a
few hundred titles would spend the daily limit in one tick. **Rejected:** a 503 when OMDb is
down — the score is decoration on a page that is otherwise complete.

### D-043 — the backup file is one document, written and restored by both the web and the Android app

**Decision:** the web app gets the Android app's backup file
([D-040](#d-040--the-android-app-is-a-local-first-client-standalone-or-an-outbox-and-a-snapshot-against-a-server-that-stays-the-source-of-truth))
in both directions. `GET /video/backup` serves the signed-in user's state as that file — the
snapshot's `movies` and `shows` under the envelope (`format` `sofalog-backup`, `schemaVersion` 1,
`exportedAt`) — as a download named for the user's own day; the Restore page's **Sofalog backup**
card sends a picked file to the importer the linked app already uses, `POST /video/sync/backup`,
and polls it like the Ticket Box restore. A file written on either side restores on the other.

**Why:** the importer and the document both existed — a linked device uploads its file, and the
snapshot is the file without its envelope — but a web user could neither keep a copy of their own
library nor move a phone's backup onto the server without linking. A per-user file is also the
only way one account's state can move to another account or another server: restoring the data
volume moves every user at once.

The rules:

- **One format, two writers.** The server writes no field the app's strict reader does not
  define: no `revision`, no `appVersion` (that names the app's build). The fold is the snapshot's,
  already held to the app's by `fixtures/video-rules/backup-document.json`; the envelope's
  constants live in `video/common` for the writer (`devicesync`) and the reader (`restore`) both.
- **The restore is D-040's importer, unchanged** — per title, a diff, nothing removed on TMDB,
  `jellyfin` copies left to the scan while it owns the kind. A web restore is one more caller.
- **It is not the M5 export archive** and does not start it: no catalog, no images, no games, no
  settings. The Restore page has no card for that archive; its placeholder was removed as a
  duplicate of **Sofalog backup**.
- **A pure local read and a file the user asked for**, so it needs no milestone of its own beyond
  this pull-forward. It holds no secret: no TMDB session, no key, no setting.

**Rejected:** building the file in the SPA from the snapshot — the envelope and the day in the
file's name are the server's to state (D-038), and a second writer in JavaScript would be one more
copy of the format to keep in step. **Rejected:** a separate web-only format or importer — two
formats would make the phone's file and the web's two things to restore, which is the problem.

### D-044 — the web app can delete a user's library, and the server says nothing to TMDB about it

**Decision:** Settings → **Delete data** in the web app carries the Android app's two actions.
*Delete movies and shows* is `DELETE /video/library`: one transaction that removes the signed-in
user's rows from `user_watch_history`, `user_movie_states`, `user_show_states`,
`user_video_ratings`, `user_video_watchlist`, `user_video_favorites` and `user_video_copies`, and
empties their `user_tmdb_sync` queue. *Delete everything* is that request followed, from the SPA,
by the routes that already exist: the TMDB unlink, then the time zone, the clock and the matching
consent each set back to its default.

**Why:** the phone could start over and the server could not — the only whole-user removal was an
admin deleting the account, which a user cannot do to themselves and which takes the sign-in with
it. Restoring a backup replaces titles one at a time and never removes a title the file does not
name, so there was no way back to an empty library.

The rules:

- **Nothing is deleted on TMDB.** The queue is emptied; no `delete` row is enqueued. This is the
  Android action's rule and D-029's unlink rule: the account is the user's, not sofalog's. A user
  who wants TMDB emptied too does that on TMDB.
- **The catalog and its artwork stay.** They are shared, and D-008's sweep is not built, so — like
  the account delete — this writes no `pending_deletions` row and must not become that sweep's
  only caller.
- **The state rows are deleted directly.** `common/status.go` stays the single writer of a
  *value*; with no watch left its recompute would remove the row anyway, and `dropped`, the one
  value a recompute carries through, is meant to go here.
- **The account stays**: its sign-in, sessions, paired devices and `user_sync_commands` — the
  batch's ledger of applied command ids, which must outlive the delete so a command a phone
  re-sends is acknowledged rather than applied twice.
- **A paired device is emptied, and needs no new protocol.** The server is the source of truth
  (D-040) and the snapshot's revision is a hash of its content, so the empty library is a new
  revision the phone applies at its next pull. This is the opposite of the phone's own delete,
  which refills from the server. Commands a phone queued before the delete still apply when they
  arrive: they are writes the user made.
- **Refused with a 409 while a file import or the TMDB setup pull runs** for the account: both
  write one title at a time, and a delete beside one would be half undone. The `erase` package
  asks through two interfaces `video.go` fills, naming no sibling (D-037).
- **A session only.** A device token gets a 403: the phone has no command for it, and a batch of
  commands must never be able to end in one. The one other caller of the delete itself
  (`common.DeleteLibrary`) is a Trakt restore in its overwrite mode
  ([D-045](#d-045--a-trakt-export-archive-restores-a-whole-trakt-account-from-a-file)), which a token may
  start: that is one request the user confirmed on the phone, not a queued command.
- ***Delete everything* is not one transaction, on purpose.** The library goes first, since it is
  the only step that can be refused; every step is idempotent, so a failure midway is finished by
  pressing the button again. A server-side "everything" would have `erase` reach into the TMDB
  link and into `auth`'s columns for the sake of an atomicity nothing reads.

**Rejected:** pushing removals to TMDB — one click would empty an account sofalog does not own,
with no undo on either side. **Rejected:** letting a user delete their own account here — under
OIDC the next sign-in would provision it again, and with local auth the last admin could lock the
server; that stays the admin's action on the Users page. **Rejected:** a tombstone that makes a
phone drop its queued commands — a protocol change on both sides for writes that are still the
user's own.

### D-045 — a Trakt export archive restores a whole Trakt account, from a file

**Decision:** Settings → Backup & restore gains a third source, **Trakt export**: the zip Trakt's
own data export gives a user, uploaded as it is. `POST /video/restore/trakt?mode=merge|overwrite`
starts the restore, `GET` on the same path reads its job, and `POST /video/restore/trakt/preview`
counts what the archive would bring without writing. The Android app has the same restore: on the
device when standalone, handed to the server when linked.

**Why:** [D-023](#d-023--a-ticket-box-dump-is-the-one-import-path) admitted one file because it was
the record a first-time user already held. That is true of far more people for Trakt's own export
than for Ticket Box's, which only its author's app writes. The reasoning is D-023's unchanged: a
decade of viewings is not re-marked by hand, and reading a file the user already downloaded makes
sofalog no more dependent on Trakt than reading a spreadsheet would.

The rules:

- **A file, never Trakt's API.** No Trakt client, no credential, no OAuth, no fourth provider.
  §9's line stands: the import *through their APIs* is still out. The only provider traffic is the
  materialisation of titles not yet in the catalog (D-015), as for every restore.
- **The format is Trakt's, so the decode is lenient.** Unlike the two other imports, a field
  sofalog does not read is ignored — Trakt adds fields as it pleases and no version number guards
  the format. Files are matched by bare name and numeric page (`watched-history-N.json`,
  `ratings-movies|shows|seasons|episodes-N.json`, `lists-watchlist.json`, `lists-favorites.json`,
  `hidden-progress-watched.json`, `user-profile.json` for the account's name); everything else in
  the archive is never opened. A file of the export that is *not* the JSON list it should be
  refuses the whole export rather than importing without it: with titles made to match the file,
  an unread history page would read as "never watched".
- **Two modes, asked before anything is written.** `merge`: every title the export names is one
  exact group, as in a sofalog backup (D-043) — its watches, ratings, watchlist and favorite rows
  and a show's drop are made to match, what the export lacks for that title is removed, and every
  other title is untouched. `overwrite`: the library is deleted first by the delete D-044 defines
  (`common.DeleteLibrary`, its one other caller), then the same import runs. Merge is the default
  because it cannot lose what Trakt does not know.
- **Owned copies are not the export's to state.** In `merge` a named title keeps its copies
  (`keepCopies` on the group — the one thing an exact group may not decide); in `overwrite` they go
  with the library, because that is what "replace my whole library" says.
- **Hidden from progress is Trakt's drop** (D-010). A hidden show becomes `dropped` at its
  `hidden_at`, but only when the export itself has a watch for it — a show nobody started cannot be
  dropped, and a hidden show the export says nothing else about must not become a group at all, or
  the exact write would only empty it. A hidden season is skipped: sofalog drops a show, never one
  season.
- **What sofalog has no place for is skipped and reported**, never a failure: season ratings
  (D-020), seasons and episodes on the watchlist (D-011), entries with no TMDB id. Personal lists,
  comments, notes, the collection and playback progress are not read; importing the collection as
  owned copies was considered and left out — Trakt's collection says a title is owned, not on what.
- **`action` is the `watch_type`.** `watch`, `checkin` and `scrobble` are sofalog's own three
  provenance labels, so the restore keeps them; it still builds no scrobbling (§9).
- **It is the backup importer's run** — a diff per title, one transaction per title, one job per
  user across all three kinds of file, TMDB's outbox filled for what changed (D-029). The
  overwrite's delete is its own transaction ahead of the first title: an interrupted run leaves the
  library partly restored, and the same archive again finishes it. An overwrite is refused for an
  export that names no title (it would only delete) and while the TMDB setup pull runs (D-036).
- **A device token may start it, overwrite included.** A linked phone hands the archive over
  exactly as it hands a backup file (D-040); the overwrite is one request the user confirmed on the
  phone, not a command a batch can end in, which is what D-044's session-only rule guards.
- **The upload is the zip itself**, not JSON and not a form, capped at 32 MiB; the files read may
  unzip to 256 MiB together and hold 500,000 entries together, and nothing unrecognised is inflated
  on the server. The entries are counted as they are decoded, because the bytes alone do not bound
  the memory a list of empty entries decodes into; an export past either limit is refused whole.
- **The rules exist in Go and Kotlin**, held together by `fixtures/video-rules/trakt-restore.json`.

**Rejected:** a Trakt API import (OAuth, a client id, a fourth provider, and a dependency on a
service the project exists to be independent of). **Rejected:** unzipping in the browser and
posting JSON — a second reader of the format in JavaScript, where the preview route gives the page
the server's own count. **Rejected:** Ticket Box's replace-only-where-the-file-has-watches rule for
`merge` — an export is the whole account, so a title's rating or watchlist row that Trakt no longer
has is stale, not missing. **Rejected:** a third mode that only adds — it is what merging two
histories would need, and a dated watch always inserts, so running it twice would double the log.

### D-046 — "For you" ranks the recommendations already stored with your own titles

**Decision:** The Discover page (the web's Trending page, renamed to match the Android app) gains a
third tab beside **Trending** and **Popular**: **For you**, over `GET /video/for-you`. It lists
movies and shows this user has not touched yet, ranked by how many of their own titles recommend
them and how much they liked those titles. Every candidate comes out of the `recommendations`
section that D-024 already stores in each tracked item's snapshot, so the list costs **no provider
call**: it is a read-only projection of the user's own state and the catalog, the way Stats is
([D-039](#d-039--statistics-are-a-read-only-projection-of-your-own-log-computed-on-the-server-in-your-zone)).

**Why:** Trending and Popular are the same for everyone. The one personal signal the server holds
is the user's log, ratings, favorites, watchlist and drops, and the one list of related titles it
holds is TMDB's per-title recommendations, built from what TMDB's users watch together. Counting
those lists across a whole library gives a ranking that gets better as the library grows, renders
with TMDB down, and can say *why* each title is there.

The rules:

- **No provider call, nothing stored.** The route reads the catalog's snapshots and the user's
  rows and answers; there is no table, no cache, no scheduler, no new call site in §5. A
  recommendation list is as current as its item's `fetched_at`, which D-025's two refresh jobs keep
  within a week (active) or a quarter (archive). TMDB being down changes nothing here.
- **Seeds are every movie and show this user has touched**: watched (a movie with any watch, a show
  with a state row), rated, favorited, on the watchlist, or dropped. Each seed has a weight:
  a rating speaks first (9–10: 2, 7–8: 1.5, 6: 1, 5: 0.5, 1–4: −1); with no rating a dropped show
  is −1, a watched or started title 1, a watchlist-only title 0.5; a favorite lifts the weight to
  at least 2. The weight then fades with the seed's last activity (its latest watch, rating,
  favorite or watchlist add) toward half over about a year: × (0.5 + 0.5 × 2^(−days/365)). Season
  and episode ratings are not seeds; TMDB publishes no recommendations for them.
- **A candidate's score is the sum over the seeds that recommend it** of the seed's weight times
  its position in that seed's list (TMDB orders by relevance): × (1 − position/40), so the first
  entry counts 1 and the twentieth about half. Only a positive total is listed. Ties go to more
  recommending seeds, then TMDB's score, then the pair `(kind, tmdb_id)`, so the order is stable.
- **Nothing the user has touched is listed.** Every seed is excluded by its `(kind, tmdb_id)` pair,
  which also removes everything watched, rated, favorited, watchlisted or dropped. A movie list
  recommends movies and a show list shows, so the kind of a candidate is the kind of its seed.
- **Each entry says why.** It is Trending's entry (the search result plus the library marks, from
  the same local join) with `because`: the titles of up to three seeds that contributed most,
  positive contributions only. The card shows the first.
- **The envelope is Trending's**: `entries`, `page`, `total_pages`, twenty a page, behind the same
  "Load more", plus `seeds`, the number of titles the ranking started from, so an empty list can
  tell "tell us what you like first" from "nothing new to suggest". `type` filters to one kind.
- **Posters ride the cache proxy**, never `data/assets` — every entry is a foreign title, as on the
  Similar rail (D-024).
- **Up Next stays a pure local page**: no rail there (D-034's rejection stands).
- **The Android app has the same tab**, ranked on the device out of its own stored bodies — the
  rule exists in Go and Kotlin, held together by `fixtures/video-rules/for-you.json`. The device
  shows the whole list at once (it is local, so there is no page to load); the web pages it by
  twenty.

**Rejected:** a live TMDB call per seed (`/movie/{id}/recommendations`), or TMDB's per-account
recommendations — both are new call sites, the second needs the D-029 link, and the stored lists
already hold the same data. **Rejected:** pooling other household accounts ("people here also
liked") — comparing accounts is the sharing §9 rules out, D-028's opt-in overlap aside.
**Rejected:** content matching on stored genres, cast or keywords — noisier than TMDB's
co-watching lists, and keywords are not in the snapshot; additive later as a tie-breaker.
**Rejected:** storing the ranking — it is a few milliseconds of arithmetic over rows already read,
and a stored copy would go stale on every watch.
