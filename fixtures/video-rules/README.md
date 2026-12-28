# Shared rule fixtures

The video domain rules exist twice — in Go (`server/features/video`) and in Kotlin
(`androidApp`), because the Android app computes them on the device (SPEC D-040). These JSON files
are the cases **both** test suites run, so a rule changed on one side fails the other.

- `show-status.json` — `RecomputeShowStatus` (D-010, D-012): a stored status, the show's episodes
  and which are watched in; the status afterwards out (`null` = no state row).
- `next-episode.json` — the Up Next pick: the first non-special episode strictly after the highest
  watched position; `null` = the show is not listed.

- `tmdb-sync.json` — the TMDB account's two numeric rules (D-029, D-036): how a pulled rating is
  rounded (half up, clamped 1..10) and how a failed send backs off (30 s doubling to an hour).
- `ticket-box-restore.json` — the Ticket Box restore (D-023): how one of the file's instants is
  normalised or refused against `now`, which entries of a file are skipped (kind and reason, in
  order) and which movie and show groups remain, and the hint an unresolved episode gets from the
  numbers held for its season.
- `trakt-restore.json` — the Trakt export restore (D-045): which file names of an archive are
  read (`names`), and per case the archive's files (`files`: bare name → JSON) with either the
  code it is refused by (`refused`) or the account name, the skips in order (kind, reason, type,
  title) and the movie and show groups in full — watches, ratings, list dates and `droppedAt`.
  A watch's `type` is the server's `watch_type`; the app stores none and ignores the key.

- `stats.json` — the Stats page's fold (D-039): a small library (movies, shows with their
  episodes and state, plays, ratings), a zone, a clock and a period in; the sections the case cares
  about out, as the page's own JSON. The comparison is a **subset** — only the keys a case names —
  with a title compared by kind, name and year (ids are local to each side) and the year-long
  heatmap stated as its non-empty days (`want_heatmap`: day → `[plays, level]`). The expected
  values are the server's answers; the Kotlin port must reproduce them.

- `upcoming.json` — the upcoming calendar (D-026): shows (state, watchlisted, episodes) and
  movies in, with an optional `days` and `type`; `want` is the listed entries in order, as
  `<date> episode <show> S<n>E<n>` or `<date> movie <title>`. Ids follow file order on both sides.
  `want_cards` is the clients' fold into cards (and an episode's `title` / `type` feed only that),
  so the Go runner ignores it. Titles stay ASCII: SQL and Kotlin case-fold differently beyond it.

- `backup-document.json` — the backup document's fold (D-040): the flat rows of a user's state
  in (each already joined to its title's TMDB id), the `movies` and `shows` title groups out,
  compared as JSON. The server's device snapshot and the app's backup file are the same document
  for the same rows: titles by TMDB id, episodes by position, watches oldest first, copies by
  kind, and a field with nothing to say left out — never `null`, never `[]` (only the two
  top-level lists are always named, which the Kotlin runner allows for). Custom lists (D-048)
  come in as `rows.lists` and `rows.list_items` and go out as a top-level `want.lists` (by
  `createdAt`, then id) plus a `lists` on each title that is on one (by list id).

- `backup-restore.json` — reading a backup file back (D-040), on the device and in the server's
  backup-file importer: which documents are a backup at all (`files`: each `file` with the
  `refused` code it earns — `not_json` | `format` | `version` | `shape` — or none), and which
  entries of one are skipped (`validate`: kind, type and reason, in order) with the title groups
  that remain, each with the number of entries it carries. `copy_kinds` is the kinds both sides
  know; each runner also asserts it is its own list. Cases stay clear of what the two JSON
  decoders judge differently — a `null` where a list belongs is a refused file in Kotlin and an
  empty list in Go. One `files` case is the shape the server's own download writes
  (`GET /video/backup`, D-043: no `appVersion`, every list named), so the app's strict reader is
  held to accept the web's file. Versions 1 and 2 are both a backup; a `validate` case with a
  `lists` key covers custom lists (D-048) — the lists that remain, and each title's count
  including its places.

- `sync-commands.json` — the command batch's wire shape (D-040): the commands a linked app
  queues and `POST /video/sync/commands` reads. Each case is one `command` as sent, with
  `supported` (the server knows its `type`) and `valid` (its envelope is well-formed, so it goes
  on to be located and written). There is at least one valid command of every type, so a field
  renamed on either side fails the other. There is no bulk type: the app sends a bulk mark as
  one `watch` per episode it marked, and the `watchBulk` case is there as a type the server does
  not know. A show-wide copy is likewise one `copyAdd` / `copyRemove` per season, and the two
  `show`-target copy cases are there as envelopes the server refuses. What only the write itself can refuse — a rating out of
  range, an unknown copy kind, an instant too far ahead — is not here: it depends on the server.

- `sync-config.json` — the configuration read's wire shape (D-040): for each state a user's
  TMDB link can be in, the `document` `GET /video/sync/config` serves. A case's `zone` (the
  user's own; absent = the server default, UTC in the tests), `omdbKey` (absent = the server has
  none; the document says only whether one exists, as `omdbAvailable`), `jellyfin` (true = the server's library scan owns the `jellyfin` copy kind) and `link`
  (absent = not linked) are what the Go runner seeds; the Kotlin side parses
  each `document`. `watchRegion` is the test servers' `US`, and `serverTime` their fixed clock.

Every case is evaluated with `today` as the user's day. Go: `status_fixtures_test.go` in
`video/common` and `fixtures_test.go` in `video/upnext`. Kotlin: `RuleFixturesTest`. The TMDB and
Ticket Box cases: `rule_fixtures_test.go` in `video/tmdbaccount` and `ticketbox_fixtures_test.go`
in `video/restore`; Kotlin: `TmdbSyncTest` and `TicketBoxRestoreTest`. The Trakt cases:
`trakt_fixtures_test.go` in `video/restore`; Kotlin: `TraktRestoreTest`. The Stats cases:
`stats_fixtures_test.go` in `video/stats`; Kotlin: `StatsFixturesTest`. The upcoming cases:
`upcoming_fixtures_test.go` in `video/upcoming`; Kotlin: `UpcomingFixturesTest`. The backup
document cases: `snapshot_fixtures_test.go` in `video/devicesync`; Kotlin: `BackupFixturesTest`. The
backup-restore cases: `backup_fixtures_test.go` in `video/restore`; Kotlin:
`BackupRestoreFixturesTest`. The
command cases: `command_fixtures_test.go` in `video/devicesync`; Kotlin: `SyncCommandsTest`, which
also builds each valid case through the outbox's own builders. The configuration cases: `config_fixtures_test.go` in
`video/devicesync`; Kotlin: `ServerLinkTest`, over `parseServerConfig`.

- `for-you.json` — the "For you" ranking (D-046): the seeds in (kind, TMDB id, title, the
  user's rating and its date, dropped, watched and the last watch, favorite and watchlist dates,
  and the stored recommendations as `{id, title, vote}` in TMDB's order), a clock, and the ranked
  list out as `kind:tmdb_id` with its score and `because`. A recommendation's `title` is the
  movie's `title` or the show's `name`; each runner builds the body its kind stores.
