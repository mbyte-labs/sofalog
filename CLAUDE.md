# sofalog

Self-hosted, multi-user media tracker: **Go backend + embedded Svelte SPA + SQLite**, one binary,
behind a reverse proxy. Tracks movies & TV episodes (TMDB) and games (Steam). An Android app
(`androidApp/`) is a local-first client of the video half.

## The spec, and where the detail lives

[`SPEC.md`](SPEC.md) is the single source of truth — stack, architecture, the two components,
data model, local-first rules, milestones and scope. This file is the enforceable subset of it.

Rules that are surprising on their own carry a `D-00x` id; the reasoning is in
[`SPEC.md` Appendix A](SPEC.md#appendix-a--why-these-decisions). A change that contradicts `SPEC.md`
updates `SPEC.md` in the same commit — never leave the two disagreeing.

This file holds only what applies to every change. **Per-feature implementation notes live in
skills**, one notes file per feature — read the notes of every feature a change touches before
editing it:

- **`video-features`** ([index](.claude/skills/video-features/SKILL.md)) — every shipped video
  feature: watches and bulk marks, Up Next, copies and Jellyfin, streaming, drop, restore, season
  progress, similar, refresh, upcoming, time zones, people, matching, the TMDB account, lists and
  favorites, custom lists (D-048), trending and discover, For you (D-046), stats, IMDb, the web's backup file (D-043), delete data (D-044),
  the Trakt export restore (D-045).
- **`android-and-sync`** ([index](.claude/skills/android-and-sync/SKILL.md)) — the Android app and
  both halves of the linked-device protocol (D-040): tokens, pairing, snapshot, command batch,
  configuration read, backup importer.
- By area: `go-backend`, `svelte-frontend`, `sofalog-schema`, `providers-and-assets`.
- **`release`** ([index](.claude/skills/release/SKILL.md)) — bumping the version, building the
  APK and Play AAB, the one combined GitHub release, and the GitHub, Play and Discord notes.

**When a feature ships or changes, its notes go in its skill's notes file, not here.** This file
gains at most an index entry or a one-line invariant below.

## Current milestone: M4 (games)

Build only what the current milestone lists in [`SPEC.md` §8](SPEC.md#8-milestones). Do not start
export before the active milestone closes. M0, M1 and M2 are closed. **M3 (books) was
withdrawn** (D-035): the product tracks video and games only. There is no books package, no books
table, no Open Library client and no `/books` route, and none is to be added without a new decision.
Update this line when a milestone closes.

The video component is complete: SPEC §6 says what it is and the `video-features` skill how it was
built. The Android app (SPEC §10) is a track beside the milestones and is complete too: the
standalone app, the server side and linking. `SPEC.md` holds what the product is and why; it holds
no implementation detail and no history — those go in the skills' notes and in git.

## Invariants that are easy to break

Each is stated in full in the notes named after it.

- **`seasons.show_id` is `NOT NULL`, and a season VIEW of an untracked show writes nothing.** A
  season row exists **if and only if** its show is tracked (D-015). The one write a view may cause
  is a **tracked** show's missing season (`resolveSeasonRow` → `RefreshSeason`, one transaction).
  Relaxing the column reintroduces materialise-on-view through the side door.
- **A show's whole asset subtree is one unit**, filed `media_type='show', item_id=<shows.id>`,
  season posters and episode stills included: the reconciler deletes what its desired set does not
  name, so a per-season diff would delete the other seasons.
- **`EligibleEpisode` in `common/status.go` is D-012's predicate, spliced verbatim** into the
  recompute, the bulk insert and Up Next's `only_released` filter (never its pick). The upcoming
  calendar's predicate is its **complement** and must never be unified with it. *(watches, up-next,
  upcoming)*
- **Seasons are not rateable** (D-020): one entry in `RateableTargets` refuses it; the `CHECK`
  keeps the value because narrowing it is irreversible.
- **The watchlist (and every list sharing its code) orders and pages in SQL** — never merge two
  per-kind pages in Go; the tie-break and the SPA's `{#each}` key are the `(target_type, id)` pair,
  never the id; `watched` on a show card means **completed**, on a movie any watch. *(lists)*
- **A dated watch always inserts; a future `watched_at` is a 422** (only the device paths — the
  command batch and the backup importer — accept up to ten minutes ahead). **Backdating moves `watched_at` and nothing else** — the state row's
  timestamp and the recompute's `today` keep the real clock. *(watches)*
- **A non-null show `status` IS "at least one episode in the history"** — gate drop on it, never on
  `progress.watched > 0`. `SetShowDropped` is an UPDATE, never an upsert; `StampShowDropped` is the
  backup importer's one upsert. *(drop)*
- **Up Next's pick is the first non-special episode strictly after the highest watched position,
  ignoring airedness**; after a mark the list is **refetched, never patched**. Where the server
  states a fact (`aired`, `airs_today`, status, progress, every stats number), the SPA renders it
  and never derives it. *(up-next, stats)*
- **`Core.ClockFor` is the one definition of a user's day** (D-038); nothing formats a `DateOnly`
  from a bare UTC instant. In the SPA every instant goes through `src/lib/time.js` — **never**
  `toLocaleString`, `getHours`, `getDate` or `new Date(y, m, d, …)` on an instant. *(time-zones)*
- **`StreamingFrom` returns a pointer and nil is not an empty list** (hide vs "on no service");
  **`similar` is never null**. *(streaming-and-show-details, similar)*
- **`ShowDetails`' two addressing forms fall through to ONE staleness gate** — adding an early
  return for the local-id form re-breaks refresh. *(streaming-and-show-details)*
- **A stored TMDB body is TMDB's verbatim** except the season document's credits fold and the
  watch-provider region prune. Foreign titles' posters, provider logos and person portraits go
  through the cache proxy into `data/cache`, **never** `data/assets`.
- **The TMDB outbox fills inside the writer's transaction** (`EnqueueTMDBSync`; the link guard and
  the kind's switch are in its SQL) **and is kicked after commit**, never inside `InTx`; settling is
  guarded by `updated_at`, never by id alone; the setup pull never enqueues. *(tmdb-account)*
- **`jellyfin_library` is shared server state**: not a D-008 reference, never a
  `user_video_copies` row; while a server is configured the scan owns the `jellyfin` kind and
  `AssertAllowedCopyKind` refuses writes to it. *(copies-and-jellyfin)*
- **File imports skip and report, never fail**; they materialise outside the transaction, write one
  transaction per title group, and read the clock per group. A Trakt restore's overwrite deletes
  the library in its own transaction, before the first group. *(ticket-box-restore, trakt-restore,
  server-backup-importer)*
- **Every device command replays through the web's own write function.** A write the batch replays
  calls `o.Begin(ctx, tx)` first in its transaction and guards its asset sync with
  `o.DeferAssets`. *(server-snapshot-and-batch)*
- **A custom list's order is stored on the list, and its page orders and pages in SQL** (D-048);
  `rating` is the user's own, unrated last in both directions. A list travels by its `uid`, never
  its local id; a place on one is a tracking action but never mirrored to TMDB. *(lists,
  server-snapshot-and-batch)*
- **Trending takes no filters, and Up Next stays a pure local page** — no provider rail there.
  *(trending-discover)*

## Commands

```
Backend dev     cd server && go run .
Backend gate    cd server && gofmt -l . && go vet ./... && go test ./...
Frontend dev    cd frontend && npm run dev   # Vite :5173, proxies /api to :8080
Frontend gate   cd frontend && npm run check && npm run lint
Full build      cd frontend && npm run build && cd ../server && go build .
Everything      /verify
```

## Structure & layering

Code is organised **per feature** (D-014, D-037). The Go module is `server/` (module
`mbyte.ro/sofalog` — imports read `mbyte.ro/sofalog/features/video/upnext`); the SPA is
`frontend/` with `src/features/<component>/<feature>/`. There is **no `internal/` and no `cmd/`** —
`package main` is `server/main.go`.

**`androidApp/` is the Android app** — its own Gradle project (Kotlin + Jetpack Compose, module
`app`); nothing under `server/` or `frontend/` depends on it and `/verify` does not build it. Its
scope is **D-040**: video only, **local-first** — the device's own database is the only thing the
UI reads, and the device calls TMDB itself with a key built into the app or the user's own (D-047:
`tmdb.apiKey` in the gitignored `androidApp/local.properties`, else the **deliberately public** key in
the committed `androidApp/gradle.properties`; **the server never hands its TMDB key to a client**). It
runs **standalone** or **linked**, where the server is the source of truth: writes go to the local
database plus an outbox of TMDB-addressed commands, and each time the app comes on screen it
pushes the outbox, then replaces its user state with the server's full snapshot — it never
merges, and nothing on the wire is a local id. **The app is built in two flavors** (D-049): `foss`, the plain APK and what a
build from source (F-Droid) gets, which must **never** depend on a Google service, and `play`, the
Google Play bundle, whose **one** permitted Google dependency is the Play Billing Library, as
`playImplementation`, for the donation — never any other Google service, in either flavor. Code that
differs sits in `src/foss` and `src/play` under the same class names; `src/main` imports no Google
class; adding any Gradle
dependency requires asking first, like a Go module or an npm package. **No background work,
notifications or widgets; no games; no Jellyfin or matching screens.** **The Up Next / status /
aired / upcoming / stats rules — and the backup, restore, TMDB-sync and sync-configuration
formats — exist in Go and Kotlin**, held together by shared JSON fixtures in
`fixtures/video-rules/` that both test suites run: change a rule on one side, change the fixture
and the other side. Everything else: the `android-and-sync` skill.

- Media components live under `server/features/`: `features/video` (movies + shows together) and
  `features/games` (M4 — not created yet). `server/auth` is also a feature (same layering) but
  stays **top-level** — it is cross-cutting. Shared infrastructure:
  `server/{config,httpx,db,provider,assets,web,tz}`.
  Components depend on shared packages, **never on each other**. (Full tree and contracts: the
  `go-backend` skill.)
- **A component is split into one Go package per feature** (D-037): `features/video/upnext`,
  `…/upcoming`, `…/history`, `…/watches`, `…/ratings`, `…/lists`, `…/copies`, `…/jellyfin`,
  `…/details`, `…/people`, `…/discover`, `…/media`, `…/restore`, `…/tmdbaccount`, `…/refresh`,
  `…/stats`, `…/imdb`, `…/devicesync`, `…/erase`.
  **A feature package imports only `video/common`** (plus shared infrastructure) — **never a
  sibling feature**; anything two features need moves into `common`. `/verify` greps for it.
  Only test files may import a sibling (to set up state through another feature's service).
  The one feature that needs other features' BEHAVIOUR rather than their data is `devicesync`,
  whose command batch replays writes owned by four of them: it declares interfaces over `common`
  types and `video.go` passes the services in — still no sibling import.
- `video/common` holds what features share: the `Core` struct (the dependencies — `DB`, `TMDB`,
  `Now`, … — plus server-wide settings) whose methods are the shared catalog operations
  (tracking gate, snapshot refresh, asset sync), the catalog stores, `common/status.go`, the
  shared DTOs and card helpers. Every feature's `Service` embeds `*common.Core`, so `s.DB` and
  `s.RefreshMovie(…)` read the same in every package. `video` itself (`video.go`) is wiring only:
  it builds the `Core` and every feature, registers each feature's routes and runs the
  background loops. `video/videotest` is test-only support (DB, seeds, provider stubs) imported
  only from `_test.go` files.
- Inside each package, layering is a **file convention**, direction strictly one way:
  `handlers*.go` → `service*.go` → `store*.go`. Each feature declares its `Service` and
  `NewService` in `service.go`, and its `Handler` and `RegisterRoutes` in `handlers.go`.
- All domain logic lives in the feature's `service*.go` files. Handlers decode → validate → call
  **one** service function → encode. A conditional about domain rules inside a handler is a bug:
  move it to service. `service` and `store` code never touches `net/http`.
- SQL appears **only** in `store*.go` files (plus `server/features/video/common/status.go`, the
  status single-writer, and the `videotest` seed helpers); only `server/db` imports a database
  driver.
- SQL must run unmodified on **both** SQLite and Postgres. SQLite is primary, WAL mode on. No
  dialect-specific functions or types in queries.
- Every change to `/api/v1` lands with the `api/openapi.yaml` update **in the same commit**. Never
  break an existing `/api/v1` response shape — add a field, or add a version.
- Adding a Go module or an npm package requires asking first.

## Data model

- **Separate tables per media type**: `movies`, `shows`, `seasons`, `episodes`, `games`.
  There is **no** shared `items` table and **no** `media_type` discriminator column (D-001).
- **Catalog** tables hold one canonical row per real-world item, shared by all users, and **never**
  contain `user_id`, a status, a rating, or a personal date. They keep bare names.
- **Every** per-user table is prefixed `user_` (`user_watch_history`, `user_show_states`,
  `user_video_ratings`, …). The prefix is how you tell private state from catalog at a glance.
- Ids are `INTEGER PRIMARY KEY` throughout, and therefore **unique only within their own table** —
  movie 5 and episode 5 both exist (D-013).
- Every store query touching personal state filters on the authenticated user's id. No endpoint may
  return another user's state, ever.
- **Polymorphic columns** (`user_watch_history`, `user_video_ratings`, `user_video_watchlist`,
  `user_video_favorites`, `user_video_list_items`, `user_video_copies`, `user_tmdb_sync`, `asset_jobs`, `pending_deletions`) carry `target_type` + `target_id`. **The pair identifies the
  target; the id alone identifies nothing** — every join or predicate through one must carry its
  `target_type`, or a watch on movie 5 makes episode 5 look watched. They also **cannot have a foreign
  key**, so every delete path removes those rows explicitly in the same transaction.
- **`user_watch_history` is many-per-target** — a rewatch is a new dated row (D-009). It fans out, so **never `LEFT JOIN` it**; use `EXISTS`/`NOT EXISTS`. Marking
  watched is idempotent; logging a rewatch is a separate operation.
- **Deleting a watch recomputes status in the same transaction**, exactly as marking one does — that
  is what makes the recompute functions' collapse branches reachable, and why removing the last
  watch correctly un-watches a movie. The delete is scoped `WHERE id = ? AND user_id = ?`:
  `user_watch_history.id` is a global sequence, so the id alone would reach another user's row.
  Unlike the watchlist and rating deletes it is **not idempotent** — it names one row, so a repeat
  is a 404. It writes **no** `pending_deletions` row, matching those two removals: the D-008 sweep
  is not built, and this must not become its only call site.
- **Progress is always derived**, from `episodes` + `user_watch_history` — `ShowProgress` recomputes
  it per request, and counts episodes rather than watch rows so a rewatch cannot exceed the total.
  Never store a counter, a
  percentage, or a "last watched episode" field. **`status` is the one stored label** — system
  maintained, written only by `common/status.go`'s two recompute functions, reproducible from the log
  alone; `dropped` is the sole user-set value and is sticky (D-010), carried through every recompute
  by a WHERE clause and never a Go conditional.
- Show completion counts **aired, non-special** episodes only (D-012).
- **Watchlist is not a status.** `user_video_watchlist` is an independent axis for movies and shows
  (D-011); an item can be watchlisted and in progress at once. **Favorites are a third axis**
  (`user_video_favorites`, D-030), the watchlist's shape byte for byte and never a status either.
- **Ratings**: integer 1–10 with a `CHECK`. Two tables — `user_video_ratings`
  (`target_type` movie|show|season|episode + `target_id`) and `user_game_ratings`.
  A **season cannot be rated** (D-020): the `CHECK` keeps the value because narrowing it is
  irreversible, and `RateableTargets` refuses it with a 422.
  `UNIQUE(user_id, target)`; re-rating is an upsert that **overwrites**. No history rows.
- **Games have no play status**: played/unplayed is derived from `hours_played` (0 = unplayed).
- **The schema baseline is frozen** (D-016): `server/migrations/FROZEN` was created at v1.0.0, so
  `server/migrations/sql/0001_init.sql` is **immutable** and every schema change is a new numbered
  file (`0002_*.sql`, then `0003_*.sql`, …), append-only, one logical change per file. Never edit an
  applied migration: `db.Migrate` checksums applied files and fails at startup when one changed, and
  a deployed database cannot be recreated.

## Local-first (the product's whole thesis)

- **No provider call on a render path.** Serving any page or read API response must not touch TMDB or
  Steam. Provider calls happen only at these call sites (SPEC §5; each one's detail is in its
  notes):
  - search, add-item enrichment, and user-triggered Steam sync;
  - the scheduled TMDB refresh (D-006's one scheduler, D-025's two jobs);
  - the Jellyfin library scan (D-033 — a background read of the household's own server that
    writes the shared `jellyfin_library` table and nothing else);
  - the TMDB account link and its outbox worker (D-029 — the one **write** to a provider: the
    user's own Link/Unlink, and a background push out of a durable queue filled inside the local
    write's transaction, so no request waits on it), with its one-time setup pull (D-036 — once
    per link, only on the user's say-so, never scheduled, never read again);
  - the movie, show and season details views (D-015). An untracked view is served live and
    **stores nothing**; tracking materialises the row and eagerly downloads its full media set; a
    tracked item's stale snapshot refreshes on view, falls back to the stale data when TMDB is down
    (never a 503 — only the untracked case 503s), and a successful refresh deletes artwork the new
    snapshot no longer names. A show or season refresh has one bounded extra: it materialises a
    season the show did not have, and never re-fetches the seasons it already has. An **episode**
    view is not a further call site — it projects one entry out of its season's result and stores
    nothing of its own. The **person** view (D-027) is the same rule with no tracked half: always
    live, 503 when TMDB is down, its library marks a local join;
  - the Trending and Discover lists (D-034): `GET /video/trending`, `GET /video/discover` and its
    options — D-027's rule applied to a list: live on every view, store nothing, 503 whenever TMDB
    is down, marked against the library by the same local join;
  - the IMDb score lookup (D-042): `GET /video/imdb-rating`, asked **beside** the movie, show and
    episode details requests, never inside them; it never returns a 503. Never fetch scores on a
    schedule, in a list or in a loop: the free OMDb key is 1,000 requests a day for the whole
    server.
- The **image proxies** are not a tenth call site: a filename is fetched once and served from
  `data/cache` after, and it only became requestable because one of the nine above named it. Video
  thumbnails proxy from **YouTube** (`/api/v1/video/youtube-thumbs/{key}`, D-017) — an image source,
  not a metadata provider, single size variant, never hot-linked.
- A **full text metadata snapshot** is stored in the DB for every tracked item — descriptions,
  runtimes, air dates, genres — not just IDs and titles.
- Images live on disk under `data/assets/<component>/…/<internal_db_id>/`. The DB stores **relative
  paths only**. Never store an absolute path and never render a provider URL.
- **Two size variants per image**, both fetched as provider variants (TMDB `w185`/`w500` for
  posters, `w300`/`w1280` for backdrops, Steam capsule vs
  `library_600x900`). **Never write image-resizing code.** Every card DTO carries **both** URLs
  (`AssetLinker.Poster` / `Backdrop` / `SeasonPoster` are the one builder of a pair) and the SPA
  offers both through `srcset` + `sizes` (`posterSrcset` / `backdropSrcset` in `lib/images.js`),
  so the browser picks by pixel density and rendered width — never the SPA. Achievement icons (D-005), video
  thumbnails (D-017) and an item's cast photos (`w185`) are the three single-size exceptions; the
  person page's portrait is not one — it is two cache-proxied variants (`w185` / `h632`, TMDB's
  profile ladder) that never enter `data/assets` (D-027).
- `data/assets/` (permanent, keyed by internal id) and `data/cache/` (temporary, keyed by provider
  id, TTL + max size) are **separate trees**. No cache-pruning path may traverse into `assets/`.
  Adding a searched item **promotes** its cached files into `assets/` instead of re-downloading.
- All provider downloads go through the single throttled, per-provider rate-limited, **resumable**
  queue. Never call a provider from a handler, and never in a bare loop.
- Untracking the last reference **does not hard-delete**: queue a `pending_deletions` row, confirm in
  the UI, and let a deferred sweep remove the row plus one `os.RemoveAll` of the item directory
  (D-008). A show is referenced eleven ways — state, watchlist, favorite, a place on a custom
  list (D-048), any episode watch, a rating on the show, a season or an episode, or an owned copy
  on the show, a season or an episode. A rating, a watchlist row, a favorite, a place on a list
  or a copy alone counts.
- The TMDB attribution notice must be **visible in the UI**: "This product uses the TMDB API but is
  not endorsed or certified by TMDB". It lives on **Settings → Data Sources and nowhere else** — that
  page is the single home for every provider disclosure. Never repeat a provider disclaimer on an
  individual page, even one that shows a provider's logo; link to Data Sources instead. An exception
  is a per-case call the user makes explicitly.

## Config, proxy, secrets

- `BASE_URL` is required config and the **only** source of truth for OIDC redirect URIs, absolute
  links, the PWA manifest and the cookie `Secure` flag. Never derive it from `Host` or
  `X-Forwarded-Host`.
- `X-Forwarded-*` headers are honoured **only** when the peer is in the configured trusted-proxy
  list; otherwise use the real connection values.
- The Go server speaks **plain HTTP only**. No TLS listener, no certificate handling in the app —
  that is the proxy's job.
- The SPA build uses **relative** asset paths (`base: './'`). No absolute `/assets/…` URL may be
  baked into the bundle.
- `TMDB_WATCH_REGION` (ISO-3166-1 alpha-2, default `RO`) is the **one** source of the country whose
  "where to watch" listing the detail pages show (D-022). It is never sent to TMDB when fetching
  an item — the stored snapshot holds every country, so it only picks a key at render time. The
  **one** request that carries it is the Discover page's streaming-service filter (D-034), as
  `watch_region` beside `with_watch_providers`, and the watch-provider option list. A malformed value is a
  startup error, because the failure is otherwise silent: the section would just look empty.
- `TMDB_REFRESH_INTERVAL` (default `7d`) and `TMDB_ARCHIVE_REFRESH_INTERVAL` (default `90d`) are the
  two scheduled refresh jobs' cadences (D-025): a whole number of days (`7d`) or a Go duration
  (`36h`); `0` disables that job; a mixed form (`7d12h`), a non-zero value under `1h`, or garbage is
  a startup error. The hourly tick that checks for due items is a constant, not config.
- `JELLYFIN_URL` + `JELLYFIN_API_KEY` (both or neither; a partial pair is a startup error) name the
  household's Jellyfin server for the library scan (D-033), and `JELLYFIN_SCAN_INTERVAL` (default
  `6h`, same syntax and floor as the refresh intervals, `0` = "Scan now" only) its cadence. The URL
  must be absolute http(s); a trailing slash is trimmed. Server-wide, never per-user.
- `OMDB_API_KEY` (optional) turns on IMDb scores on the movie, show and episode pages (D-042).
  Server-wide, never per-user; unset means no call to OMDb and no IMDb stack on any page.
- `DEFAULT_TIMEZONE` (IANA name, default `UTC`) is the zone of every user who has not picked one
  (D-038): where their day ends server-side and the zone the SPA renders in. An unknown name or
  `Local` is a startup error. Not `TZ` — Go feeds that into `time.Local`, which nothing may read.
  Every instant is stored in UTC regardless.
- TMDB key, Steam Web API key, OIDC client secret, the Jellyfin API key, the OMDb key (D-042) and
  every user's TMDB session id (D-029) are
  **server-side only**: never in an API response, never in the SPA bundle, never logged. The one
  exception is the OMDb key, handed to a linked Android app only once its user chose to use it,
  over a route that answers a device token only (`GET /video/sync/omdb-key`, D-040) — the
  configuration read says only whether the server has one. "Never
  logged" includes error strings — `net/http` embeds the full request URL in transport errors, so
  `server/provider` redacts `api_key` (and OMDb's `apikey`), `Bearer`, `session_id`, `request_token` and the MediaBrowser
  `Token="…"` values before
  returning any error.
- Config is environment variables, with an optional gitignored `.env` layered **under** the real
  environment (`$ENV_FILE`, then `./.env`, then `../.env`). A real variable always wins. `env.example`
  is the committed template — placeholders only, never a real value.
- Sessions are server-side rows in `sessions` + an HTTP-only `SameSite=Lax` cookie. Passwords are
  **argon2id**. No JWTs. **API tokens** (D-040) are the one other credential: opaque bearer
  secrets of which only the SHA-256 is stored, never logged and never in a response after the
  mint, good for the video API only, and refused on every `/api/v1/auth/` route (a token revokes
  itself through a route outside that prefix, `DELETE /api/v1/token` — D-040).
- **The email is the identity** (`users.email`, `NOT NULL UNIQUE`) — there is no `username` column.
  `display_name` is an optional, **non-unique** label; an empty one falls back to the email's local
  part in the client (D-019). Email is also what an OIDC sign-in matches on, so a sign-in with no
  verified email is refused rather than provisioning an unreachable account.
- **OIDC** is configured by `OIDC_ISSUER` + `OIDC_CLIENT_ID` + `OIDC_CLIENT_SECRET` (all three, or
  none — a partial set is a startup error). Optional: `OIDC_ADMIN_CLAIM`/`OIDC_ADMIN_VALUE` (the
  group or role granting admin, re-read on every sign-in), `OIDC_SCOPES`, `OIDC_PROVIDER_NAME`.
  Enabling it **turns local auth off** — login, setup, user creation and password changes all 404
  (D-018). The redirect URI is derived from `BASE_URL` alone and is logged at startup. Accounts link
  to an identity by **verified email only**; an unverified address never links and is never stored.

## Out of scope — do not build

IGDB (D-002), a "mark all previous watched" bulk action, rating history, reviews or free-text
notes, game replay/session history (video rewatches **are** in scope — D-009), live check-in progress and media-player scrobbling
(`watch_type` is a provenance label only; no webhook, no integration — the Jellyfin scan, D-033,
reads what the server holds, never what was played),
Trakt/Letterboxd/Goodreads import **via their APIs** (two **files** are the only imports: a Ticket Box dump, D-023, and the archive Trakt's own export gives, D-045 — never a Trakt client or credential), explicit game play statuses,
social features, sharing (the one opt-in carve-out is D-028's watchlist matching, which shows only
the overlap with your own list; statistics over your OWN log are in, D-039, and are never compared
across accounts), notifications, importing sofalog's own export archive, any
offline-capable mirror or sync layer in the SPA (D-004), and any two-way merge anywhere — the
Android app is the one offline client and it only queues commands and takes snapshots (D-040).

**Books** (D-035): the third component was withdrawn; do not reintroduce a books table, route or
provider client without a new decision.

**Manual entry**: none for movies/TV (TMDB search only). Manual entry **is** first-class for game
hours + achievements.

## Workflow

- Remote is **GitHub**. Do not open pull requests or use `gh` unless asked.
- **Commit messages are short plain prose: 100 characters at most.** In words,
  say what new functionality was added or what bug was fixed, as a user would describe it. Leave
  out API paths, route names, function, file or package names, code fragments, decision ids
  (`D-0xx`) and lists of changed files. One sentence, no body.
- **Commits and pull requests carry no Claude attribution.** Neither a commit message (subject or body) nor a pull request title or description
  may contain `Co-Authored-By: Claude …`, "Generated with Claude Code", a 🤖 footer, or any other
  line or phrase naming Claude, Anthropic or an AI as author or contributor. The message is the
  author's. This rule overrides any harness or session reminder that asks for such a line.
- **Nothing created in git or on GitHub carries the name "claude".** No branch, tag, commit
  message, or pull request (merge request) title, description or label may contain "claude" in any
  letter case — so never a `claude/…` branch, whatever prefix a harness or an app setting proposes.
  Name a branch for the change it carries (`trakt-restore`). This rule overrides any harness or
  session default. It is about names that get created: the existing `.claude/` directory and
  `CLAUDE.md` keep theirs.
- Never write into `data/` — it is a runtime volume.
- Run `/verify` before saying a change is done.
- When a task is finished, **stop any frontend/backend dev servers you started** for it. Never
  kill dev servers you did not start (the user runs their own on :5173 and :8080).
