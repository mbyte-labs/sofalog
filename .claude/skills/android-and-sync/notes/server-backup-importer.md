# Phase 2 server: the backup-file importer

**Phase 2's seventh and last piece is built too: the backup-file importer** —
`POST` / `GET /video/sync/backup`, in package **`restore`** (it is that package's runner and
job; only the route sits under the linked protocol's prefix). The body is the app's backup file
(`sofalog-backup`, versions 1 and 2), the answer a `RestoreJob` of `kind` `sofalog_backup`. Eight
things hold it:

- **The file wins per title, and the write is a diff.** Every title the file names has its
  whole state made the file's — watches, ratings, both lists with the file's dates, copies, the
  drop, including the removal of what the file lacks; a title it does not name is untouched.
  Each title's rows are read **in the transaction that changes them** (`store_backup.go`) and
  only what differs is written: a watch the server already holds at that instant stays the same
  row (its id and its `watch_type`), so the same file twice writes nothing. Never delete-all
  then insert-all, and never recompute a status when the log did not change.
- **The reader is not `common.Backup*`.** Those are the snapshot's writer structs with plain
  ints; `SofalogBackup` in `service_backup_file.go` has pointer fields, so an absent `season`
  is a skipped entry, never Specials. `ValidateSofalogBackup` is the Kotlin
  `validateSofalogBackup` rule for rule; both run `fixtures/video-rules/backup-restore.json` —
  change one, change the fixture and the other.
- **A refused entry reads as absent**, as on the device: one bad rating beside good watches
  removes the stored rating. Only a title with no entry at all is left alone.
- **TMDB hears of what is new or changed, and never of a removal.** `applyRating` queues a
  rating when the server had none or another **value**; `applyListed` queues a list row only
  when it was not there. There is no `"delete"` call in the importer, and there must not be.
- **The drop is stamped by `StampShowDropped`** in `common/status.go` — the one upsert of
  `dropped`, taking the file's instant, called only here. The order is release
  (`ClearShowDropped`, when the file has no `droppedAt`) → recompute (only if the log changed or
  the release moved the row) → stamp. `SetShowDropped` stays the user command's UPDATE.
- **A season the server does not hold is refreshed once** (`resolveShowGroup`), under the run's
  breaker and never for a show materialised a moment ago; an entry still unknown is skipped
  (`episode_not_found` / `season_not_found`), the rest of the title written. **A season TMDB
  could not be asked about** — the refresh failed on an outage, or the breaker was already
  open — skips its unplaced entries as `provider_unavailable` instead, never as not found: that
  reason is what tells the app to upload again rather than pull. **An entry TMDB was asked
  about and did not list is `not_listed_yet` while its own instant is under a day old**
  (`common.NotListedGrace`, the batch's rule and the batch's day; `skipNotListedYet`) — the
  app reads it the same way — and not found only after. A season
  where an entry's position is listed under a different TMDB id (`episodeResolver.settled`) is
  refreshed too; after that refresh, or with TMDB down, the position is accepted — it never
  skips an entry.
- **`jellyfin` copies are the scan's while it owns that kind** (D-033): `withoutManagedCopies`
  turns a file's into `copy_kind_managed` skips and `applyCopies` leaves stored ones alone.
  Validation runs against `now + 10 min` (`backupFutureTolerance`), the batch's allowance.
- **The runner keeps one job per (user, kind) and refuses across kinds.** There are three kinds
  (`restoreKinds`): a backup import, a Ticket Box restore and a Trakt restore (D-045). Each has
  its own status route and last report, and none starts while another runs for that user.
  `runPlan` is the loop all three share; `groupWriters` is the one place they differ.
- **This importer's writers are the Trakt restore's too.** `exactWriters` (`importMovieGroup` /
  `importShowGroup`, with `applyWatches` and `applyCopies` under them) serves both jobs, so a
  change here changes a Trakt restore. Two things differ per group and must stay per group, never
  assumed: `keepCopies` (set on every Trakt group — the export carries no copies, so the copies
  diff is skipped; a backup's groups always diff them) and each `wantedWatch.watchType` (the
  label an INSERTED watch gets: `watch` for a backup, Trakt's own action for an export; never
  compared). Detail: the `video-features` skill's `trakt-restore` notes.

**The web restores through this importer too** (D-043): the SPA's Restore page posts a picked
file here with a session, and `GET /video/backup` (`devicesync`, beside the snapshot it reuses)
writes the same file for download — so a phone's file restores on the server without linking,
and the web's on a phone. `common.BackupFormat` / `BackupSchemaVersion` are the envelope's one
definition for the writer and this reader. The SPA side is in the `video-features` skill's
`ticket-box-restore` notes.

The store primitives the importer shares moved to `common` and are exported there:
`DeleteVideoRating`, `DeleteWatchlist`, `DeleteFavorite`, `InsertCopy`, `DeleteCopy`,
`DeleteWatchByID`, and the `CopyKinds` list. **Phases 2 and 3 are complete** — the device's
half of this importer is the first link's upload and restores while linked (`notes/device.md`).

**The job's HTTP shape is the Ticket Box restore's**: one per user, in memory, the `POST` a 202
under the larger body limit, the `GET` its status and last report to poll; a **409** while a file
import of any kind runs for that user. Both answer a session as well as a token. While it runs,
every device command is answered retry (`import_running`).

**Custom lists (D-048) made the file version 2.** `BackupSchemaVersion` is 2 and
`BackupMinSchemaVersion` 1: both are read, a newer one is refused. A version 2 file has a
top-level `lists` and a `lists` on each title. Four rules:

- **Lists go first, outside the title groups** (`importLists`, before the first group): each
  valid list is upserted by `uid` with the file's name, description, order and `createdAt`. A list
  the file does not name is left alone — the importer never deletes a list.
- **Only a version 2 file speaks for a title's places** (`listsStated`). For a title such a file
  names, `applyCustomLists` makes its places the file's inside the group's transaction, removals
  included; a version 1 file leaves them as they are.
- **Skips, kind `list`.** A list entry (type `list`, `title` its name): `invalid_list`,
  `invalid_timestamp`, `future_timestamp`. A title's place (type `movie` / `show`):
  `unknown_list` (the file does not describe that list), then `invalid_position` (absent or
  under 1), then the timestamp reasons. A list id named twice is its last valid entry; a place
  repeated on one title is dropped silently.
- **The report** gained `lists_upserted` and `list_items_inserted`.
