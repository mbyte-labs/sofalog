# TMDB account link, outbox sync, setup pull

**One-way rating and watchlist sync to the user's own TMDB account shipped too** — pulled forward
on request; it belonged to no milestone and is the product's first **write** to a provider, SPEC §5's
sixth call site (D-029). Seven rules hold it:

- **The link is the consent; the setup is the opt-in (D-036).** `user_tmdb_accounts` (one row per
  user: TMDB's long-lived `tmdb_session_id`, account id, username, `linked_at`, `broken_at`, plus
  `setup_done` and the three switches `sync_ratings` / `sync_watchlist` / `sync_favorites`) is the
  user's account; **linking queues nothing** — every switch is `0` at link time, so a write made
  between linking and confirming the setup is not sent. It is made through TMDB's approval page —
  `GET /video/tmdb/link/start` (302 to TMDB, sets the `sofalog_tmdb_link` flow cookie) and
  `GET /video/tmdb/link/callback` (TMDB returns `request_token` + `approved`/`denied`; always a 302
  to `settings/tmdb?tmdb_link=ok|denied|expired|provider_unavailable|failed`, never JSON at a
  browser). The redirect URI is `config.TMDBLinkRedirectURI()`, from `BASE_URL` alone. Both routes
  need the session cookie (`SameSite=Lax` is sent on TMDB's top-level GET back); they are **not** in
  auth's `publicAPI`. `GET /video/tmdb/link` (status, one shape linked or not) is a pure local read;
  `DELETE /video/tmdb/link` unlinks, idempotent.
- **The outbox fills in the writer's transaction; the kick comes AFTER commit.** `EnqueueTMDBSync`
  in `common/store_tmdb_sync.go` takes a `kind` (`SyncKindRating` | `SyncKindWatchlist`) and is called
  beside `UpsertVideoRating`/`deleteVideoRating` in `Rate`, `RatingRemove`, `MarkWatched` (when a
  rating rides along), beside `InsertWatchlist`/`deleteWatchlist` in `WatchlistAdd`/`WatchlistRemove`,
  beside `InsertFavorite`/`deleteFavorite` in `FavoriteAdd`/`FavoriteRemove` (`SyncKindFavorite`,
  D-030), and beside both in the two restore groups. **The link guard AND the kind's switch live in
  the SQL** (`WHERE EXISTS … user_tmdb_accounts … broken_at IS NULL AND (… sync_<kind> = 1)`), so an
  unlinked or broken user, or one who turned that kind off, writes nothing even if a caller forgot
  to ask. `UNIQUE(user_id, kind, target_type, target_id)` + `ON CONFLICT DO UPDATE`
  means one row per (kind, target) holding the current intent. `KickTMDBSync()` is nil-safe and is
  never called inside `InTx`; it signals `Core.TMDBSyncKick`, a buffered channel on the `Core`
  because writers in four features wake a worker that lives in one.
- **The watchlist mirrors automatically while its switch is on, exactly like ratings.** A
  per-action "also on TMDB?" chooser was built and removed in the same change: the setup answers
  the question per kind, once. The
  worker sends a `watchlist` row through `provider.SetWatchlist` → `POST /account/{id}/watchlist`
  (`media_type` `tv` for a show), using the `tmdb_account_id` the link stored. The watch **history**
  is never mirrored. A `favorite` row goes through `provider.SetFavorite` → `POST
  /account/{id}/favorite`, the same shape with the flag renamed.
- **`updated_at` is the replace marker.** `settleTMDBSyncDone` and `deferTMDBSync` are guarded
  `WHERE id = ? AND updated_at = ?`, so a rating rewritten while its row was in flight survives to
  be sent again. Never settle by id alone.
- **The worker is `tmdbSyncRunner` on `Service`**, started by `Run` beside the refresh loop, nil on
  a hand-built test Service. `RunTMDBSyncBatch` is synchronous and report-returning (tests drive it
  without the loop): success deletes the row; an outage defers with backoff (30 s doubling to 1 h,
  no terminal state — an outage is not the row's fault) and counts against a per-batch
  `ProviderBreaker`; `provider.ErrSessionInvalid` sets `broken_at`, discards that user's rows and
  skips them for the rest of the batch; a TMDB 404 or 400 drops the row for good. **The setup's
  Push** queues the backfills of the chosen kinds (`enqueueRatingBackfill` — movie/show/episode
  only, seasons never, D-020 — `enqueueWatchlistBackfill` and `enqueueFavoriteBackfill`),
  deliberately **without** a switch guard: a Push with its switch off still sends once. Re-linking
  the same account clears `broken_at` and keeps the setup; a different account id resets the four
  columns and empties the outbox. Unlinking deletes the link and the user's rows, cancels a running
  pull, and revokes the session; **TMDB's ratings are never deleted**.
- **The setup is `SetupTMDBSync` (`POST /video/tmdb/link/setup`, 202) and the switches are
  `SetTMDBSyncKinds` (`PUT /video/tmdb/link/sync`)**, both answering `TMDBLinkStatus`, which
  gained `setup_done`, `sync` and `pull`. Per kind the body says `pull` | `push` | `skip` plus
  `sync`; switches and push rows land in ONE tx, the kick comes after. A switch turned **on never
  backfills**; one turned **off deletes that kind's pending rows** (`deleteTMDBSyncKind`) in the
  same tx. 404 unlinked, 409 broken / already set up / pull running, 422 bad action. **The pull is
  `tmdbaccount/service_tmdb_pull.go`'s job** — the restore runner's shape copied (`tmdbPullRunner`, one per
  user, in memory, cancelled by `Run` and by `UnlinkTMDB`): it pages the five account lists
  (`provider.AccountRated*` / `AccountWatchlist` / `AccountFavorites`, §5's one read of an
  account), resolves each item OUTSIDE any tx through `ResolveRestoreMovie` / `ResolveRestoreShow`
  (+ `GetEpisodeByShowKey`) with one `ProviderBreaker`, writes one tx per item — `UpsertVideoRating`
  with `roundTMDBRating` (half up, clamped 1..10) OVERWRITING, `InsertWatchlist` / `InsertFavorite`
  insert-if-absent — and **never calls `EnqueueTMDBSync`**. A refused session marks the link
  broken as the worker would; an unreadable list fails the job (`cancelled` | `session_invalid` |
  `provider_unavailable` | `internal`); `setup_done` is written at the job's END (at submit, in the
  setup's own tx, when no kind pulls), so a failed pull — or one cut by a restart — leaves the
  setup panel to be re-run and a re-run converges. A pulled episode the show's snapshot lacks is
  an `episode_not_found` skip, never a guess; nothing local is ever removed by a pull. `TMDBLinkStatus.pull` hides a job
  older than the current link.
- **`provider.send` is the one request helper** (`get` is `send` with the method fixed). It maps a
  401 to the existing key error UNLESS the request carried `session_id` (or was the session
  exchange) and TMDB's `status_code` is not 7 — then it is `ErrSessionInvalid`, which deliberately
  does not wrap `ErrProviderUnavailable`. The authenticate URL is built in `provider`
  (`AuthenticateURL`), because `/verify` forbids `handlers*.go` from naming the TMDB host.
- **The session id is a secret like the key**: stored as issued (no app secret exists), never in a
  DTO, and `redact` has `session_id` / `request_token` arms (query and JSON-body forms). Errors name
  the path, never the session.

SPA: `features/settings/TMDBAccountPage.svelte` (route `settings/tmdb`, reached from Settings → External services, never its own Settings entry; the Link button is a plain
anchor to `tmdbLinkStartUrl()` — a navigation, not a fetch; reads `?tmdb_link=` once for the
banner; inline two-step Unlink; "Link again" when broken). While `linked && !setup_done` it renders
the **setup panel**: per kind a Pull / Push / Skip segmented control (the Trending page's) with a
one-line consequence and a "keep in sync" checkbox (pre-ticked by pull/push, cleared by skip), one
Confirm; a running pull polls `getTMDBLink` every 2 s (the restore page's `$derived.by` pattern)
and shows progress, then the report; a failed pull shows its sentence above the panel again. Once
`setup_done`, a **"Keep in sync" card** holds the three switches — unbound native checkboxes
saving on change through `setTMDBSync`, reverted on failure (the account page's matching-watchlist
pattern). A "TMDB account" section on `SettingsPage.svelte`, and `getTMDBLink` / `unlinkTMDB` /
`setupTMDBSync` / `setTMDBSync` / `tmdbPullErrorMessage` / `tmdbLinkStartUrl` /
`tmdbLinkResultMessage` in `features/settings/api.js`. No provider disclaimer on that page — it
links to Data Sources.
