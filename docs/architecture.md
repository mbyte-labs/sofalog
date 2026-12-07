# Architecture overview

A visual companion to [`SPEC.md`](../SPEC.md), which remains the single source of truth. If a
diagram here disagrees with the spec, the spec wins and the diagram needs updating. Decision ids
(`D-00x`) refer to [SPEC.md Appendix A](../SPEC.md#appendix-a--why-these-decisions).

## Runtime shape

One Go binary serves everything: the embedded Svelte SPA, the `/api/v1` JSON API, and the
background jobs (the asset queue, the scheduled TMDB refresh, the Jellyfin scan, the TMDB account
outbox). A reverse proxy in front owns TLS and the public hostname; the binary
speaks plain HTTP only and honours `X-Forwarded-*` headers solely from configured trusted proxies,
with `BASE_URL` as the single source of truth for external URLs.

![Runtime architecture](diagrams/runtime-architecture.svg)

What the picture encodes:

- **Two clients, one API.** The browser runs the embedded SPA and signs in with a session cookie.
  The Android app (`androidApp/`, D-040) is local-first: it keeps its own database and calls TMDB
  itself, so it works with no server at all. Linked to a server, it authenticates with an **API
  token** it receives by pairing through the browser, or one minted by hand on the SPA's Devices
  page — a token reaches the video API only, never
  `/api/v1/auth/` — and talks to the routes under `/api/v1/video/sync/`: it pushes an outbox of
  commands (`commands`), uploads a backup file (`backup`), reads its configuration (`config`, and
  `omdb-key` once its user chose the server's OMDb key), and replaces its user state with the
  server's snapshot (`snapshot`). Beside them it sends a Ticket Box restore to
  `/api/v1/video/restore/ticket-box` and flips the TMDB link's sync switches through
  `/api/v1/video/tmdb/link/sync`, and unlinking revokes the app's own token through
  `DELETE /api/v1/token`. It never merges. Both sides of this are built. The picture draws only
  the linked app's path to the server: linked or not, the app still fetches metadata and artwork
  from TMDB directly, and the server never hands it its TMDB key.
- **One backup file, either way round** (D-043). The file the Android app writes is the file the
  SPA downloads from `/api/v1/video/backup` and restores under Settings; one made on either side
  restores on the other, through the same server-side importer the linked app's upload uses.
- **Provider calls happen only at the call sites [SPEC.md §5](../SPEC.md) lists**, all through
  `server/provider` and the throttled download queue: search, tracking, the details views of
  untracked or stale items, the scheduled refresh, and the few live pages. Rendering a tracked
  item never touches TMDB or Steam (D-004, D-006). Search results land in `data/cache/`; adding an
  item *promotes* the cached files into `data/assets/` (keyed by internal database id) and stores
  a full metadata snapshot in SQLite. The app stays fully usable when providers are down or gone.
- **Four outside services, each optional but TMDB.** TMDB supplies movie and TV metadata; OMDb
  supplies IMDb scores when the server has a key (D-042); a household Jellyfin server is read for
  what it holds (D-033); Steam is the games component's provider.
- **`data/` is the entire state of the system** — the SQLite database, permanent artwork in
  `assets/`, and a TTL-bound `cache/`. Back up that directory and you have backed up everything.
  Untracking never hard-deletes from it without confirmation and a deferred sweep (D-008).
- **Deploying is copying one file.** The SPA build is compiled into the binary via `go:embed`;
  migrations apply automatically at startup.

## Code structure

Code is organised per feature, not per technical layer (D-014, D-037). The media components live
under `server/features/` — `features/video` today, `features/games` with milestone M4 — and each is
split into **one Go package per feature** (`features/video/upnext`, `…/watches`, `…/devicesync`, …; imports read
`mbyte.ro/sofalog/features/video/upnext`). `auth` is also a feature but stays top-level because it
is cross-cutting. Inside a package the `handlers → service → store` layering survives as a strict
file-naming convention checked by `/verify` greps, not compiler-enforced package boundaries.

![Code structure](diagrams/code-structure.svg)

- A request flows: the handler decodes and validates, calls exactly **one** service function, and
  encodes the result. All domain logic lives in `service*.go`; all SQL lives in `store*.go`, where
  every personal-state query filters on the authenticated user's id.
- A feature package imports its component's `common` package and the shared infrastructure
  (`config`, `httpx`, `db`, `provider`, `assets`, `web`, `tz`) — never a sibling feature, and never
  another component. What two features need lives in `common`: for video, the `Core` struct every
  feature's `Service` embeds, the catalog stores and the status single-writer. The component's
  own package (`video.go`) is wiring only.
- One feature needs other features' behaviour rather than their data: `devicesync`'s command
  batch replays the web's own write functions. It declares small interfaces over `common` types
  and the wiring hands the services in, so the no-sibling rule still holds.
- The frontend mirrors the layout: `frontend/src/features/<component>/<feature>/` holds each feature's routes,
  components and stores, with only the fetch client and the image and time helpers shared in
  `src/lib/`. `features/settings` holds the pages that belong to no one component. The
  bundled SPA is the reference client of `/api/v1` — screens never get data the public API cannot
  express.

## Updating the diagrams

The diagrams are plain hand-editable SVGs in [`diagrams/`](diagrams/). Keep them in sync with
`SPEC.md` §3 when the architecture changes.
