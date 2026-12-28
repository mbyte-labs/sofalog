# Ticket Box restore

**Restoring a Ticket Box backup shipped too** — pulled forward on request; it belonged to no
milestone (D-023). Ticket Box is the user's own Trakt client; `POST /video/restore/ticket-box` takes
its **version-5** JSON export (history, ratings, watchlist, favorites, TMDB-addressed) and `GET`
the same path reports the job. sofalog reads the FILE — it never calls Trakt, and gains no provider. Seven rules
hold it:

- **Version 5 only, and the version probe comes BEFORE the strict decode.** `parseTicketBoxDump`
  reads `schemaVersion` leniently first so a v1 file gets "not supported, export again", then decodes
  with `DisallowUnknownFields` so an undefined field is a 422 naming it. Ticket Box and sofalog
  bump together (v3 dropped Trakt ids, v4 added `favorites`, v5 an ignored `imdbId`). Version 1 named episodes by
  the episode's own TMDB id, which nothing can resolve to a show; the restore reads **no episode TMDB
  id column** (the nullable `episodes.tmdb_id` exists for the Android track, D-040, and the restore
  does not use it) — an episode entry is scoped by `showTmdbId`, then resolved by its own `tmdbId` FIRST through
  the show's stored season documents (`seasonDocumentsByShow` + `episodeResolver`, restore-only) and
  by `season` + `episode` only as the fallback: Ticket Box's positions are what it cached, and TMDB
  renumbers (Top Gear's specials moved 0x1 → 0x401). Every other path still addresses by position.
- **Replace = items the file has WATCHES for.** `deleteMovieWatches` / `deleteShowEpisodeWatches`
  (whole show, Specials included) run only for a group with history rows; a movie or show the file
  only rates, watchlists or favorites keeps its watches. Ratings upsert with the file's `ratedAt` as
  `updated_at` (a restore reproduces the source's record, unlike `MarkWatched`'s fresh-opinion
  `now`); watchlist and favorite rows insert-if-absent (favorites enqueue `SyncKindFavorite`). Re-running the same file converges.
- **Skip and report, never fail.** Season ratings (D-020), season/episode watchlist entries, missing
  ids, unparsable or future instants, unknown episodes, unknown or unreachable shows all become one
  `RestoreSkip` each with a stable reason; the list is capped at 200, the counts never are. Each
  skip carries the catalog `title` (movie's, else the show's — `enrichRestoreSkips`, local point
  reads once at finish, never a failure) and an `episode_not_found` a `hint` code +
  `tmdb_last_episode` from `episodeSkipHint` over the season's local numbering
  (`specials_numbering` | `season_missing` | `past_season_end` | `numbering_gap` — TMDB lists a
  two-parter as one episode). The SPA owns the sentences (`skipReasonExplanation`) and links each
  row by TMDB id to the movie / show / season page. A
  **breaker** trips after 3 consecutive provider outages: later groups needing a fetch skip as
  `provider_unavailable` with no call, groups already local still import.
- **Materialise outside the tx, one tx + at most one recompute per group, clock read per group.**
  `ResolveRestoreMovie`/`ResolveRestoreShow` go through `RefreshMovie` / `ResolveTrackedShow` (the
  ordinary tracking gate); the recompute runs iff the group had watches (a rating is not a watch,
  D-010); `today`/`now` come from `s.ClockFor` per group because a run can cross midnight. The
  file's instants move `watched_at` and nothing else; `NormaliseInstant` (shared with
  `resolveWatchedAt`) is the one rule for them.
- **The job is in memory, one per user, and outlives its request.** `restoreRunner` on `Service`;
  a second start while one runs is a 409; the goroutine runs on
  `context.WithoutCancel(r.Context())` (the request's cancel fires at the 202) under the runner's own
  cancel, which `Service.Run` pulls at shutdown (`failed` / `cancelled`). A restart forgets the job;
  committed groups stay; re-running is the recovery. No cancel route.
- **`httpx.DecodeJSONLimit` exists for this one body** (32 MiB, `restoreMaxBodyBytes` in the
  handler); every other route keeps `DecodeJSON`'s 1 MiB.
- **The SPA side is `features/settings`**: `RestorePage.svelte` (Settings → **Backup & restore**:
  the backup file's download, then the chooser — Sofalog backup, Ticket Box, Trakt export
  (D-045, its own notes: `trakt-restore.md`); no placeholder card for the M5 export archive) and `RestoreFilePage.svelte` (file input,
  client-side pre-check, two-step confirm, 2 s polling, report). No provider disclaimer there; it
  links to Data Sources.
- **One page restores every file** (D-043, D-045): `RestoreFilePage` takes a `source` route prop
  (`ticket-box` | `sofalog` | `trakt`, set in `App.svelte`), and its `SOURCES` table is the whole
  difference — routes (`/video/restore/ticket-box`, `/video/sync/backup`, `/video/restore/trakt`),
  how the file is read (`load`: the two JSON files parse in the browser with a pre-check — the
  Kotlin reader's refusal sentences for a sofalog file — and count themselves, the app's
  `BackupSummary`; a Trakt zip is counted by the server's preview), the confirm sentence and the
  explanation panels. The report shows `Copies added` only for a `sofalog_backup` job and `Shows
  dropped` for every kind but `ticket_box`. Keep the flows in one component: a fix to polling,
  the stale-response `seq` guard or the skip table belongs to all three.
- **The backup file's download is `GET /video/backup`** (`devicesync`'s `BackupFile`): the
  snapshot's `titleGroups` (`movies`, `shows`) and its `lists` (D-048) under the
  `common.BackupFormat` envelope (`format` `sofalog-backup`, `schemaVersion` 2 — version 1 is
  still read; the list rules are in the `android-and-sync` skill's `server-backup-importer`
  notes — `exportedAt`), a pure local read, `Content-Disposition:
  attachment` named for the user's day (`ClockFor`). The SPA reaches it by a plain `<a download>`
  to `backupDownloadUrl()` — a navigation, not a fetch. No `revision`, no `appVersion`: the
  Android reader is strict and would refuse either. The file holds user state only — no catalog,
  images, games, settings, TMDB session or key; it is not the M5 export archive. `restore`'s
  `TestBackupFileRestoresIntoAnotherAccount` restores one user's download into another and
  compares the two downloads; the importer itself is in the `android-and-sync` skill.
