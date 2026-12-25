# Trakt export restore (D-045)

Settings → Backup & restore → **Trakt export** (`/settings/restore/trakt`): the zip Trakt's own
data export gives a user, uploaded as it is. sofalog reads the FILE — nothing calls Trakt, and it
gains no provider. Added on request; it belongs to no milestone.

Routes (session **or** device token):

- `POST /api/v1/video/restore/trakt/preview` — body is the zip; 200 `TraktPreview` (account name,
  movies, shows, watches, ratings, watchlist, favorites, dropped, skipped). Writes nothing, starts
  no job, is not refused while an import runs.
- `POST /api/v1/video/restore/trakt?mode=merge|overwrite` — body is the zip; 202 the job, `kind`
  `trakt`. `GET` the same path polls it. `mode` is required (anything else is a 422); the SPA
  preselects `merge`, the mode that cannot lose what Trakt does not know. `merge` leaves every
  title the export does not name untouched.

## Server — `server/features/video/restore`

- **`service_trakt_file.go` is the pure half** (no clock, no DB): `traktRecognised`,
  `readTraktExport(files map[name]bytes)`, `ValidateTraktExport(export, now)`. It is mirrored in
  Kotlin (`domain/TraktExport.kt`) and both run `fixtures/video-rules/trakt-restore.json` —
  change a rule on one side, change the fixture and the other side.
- **Files are matched by bare name + numeric page** (`traktDataFile`, anchored): families
  `watched-history`, `ratings-movies|shows|seasons|episodes`, `lists-watchlist`,
  `lists-favorites`, `hidden-progress-watched`, plus `user-profile.json`. Page 10 follows page 9;
  the unnumbered file is page 0. `hidden-progress-watched-reset.json` is NOT a page of the hidden
  family — keep the regexp anchored. Everything else is never inflated.
- **The decode is lenient, on purpose** — Trakt's format, no version number. A field not read is
  ignored; an entry missing one it needs is a skip. But **a recognised file that is not a JSON list
  refuses the whole export** (`unreadable`): titles are made to match the file, so an unread
  history page would read as "never watched". A zip with none of the families is `not_trakt`.
- **The entries are counted as they are decoded** — `traktMaxRecords` (500,000) across every file
  read, a `null` entry included; one more is `too_large`. `readTraktFamily` streams each page
  (`json.Decoder`, one entry at a time, appended straight onto the family's list) instead of
  `json.Unmarshal`: the unzipped budget bounds the bytes, not what they decode into — a list of
  `{}` is three bytes an entry and 72 once decoded. **Never go back to decoding a page whole.**
  The stream reads what `Unmarshal` read: a `null` page is empty, anything after the list is
  `unreadable`. `readTraktExportWithin(files, maxRecords)` is the test seam, and a fixture case
  may carry `maxRecords`.
- **Every title the export names is one exact group with `keepCopies`.** The run is the backup
  importer's (`exactWriters` → `importMovieGroup` / `importShowGroup`): a diff per title, what the
  export lacks for the title is removed, the same file twice writes nothing. `keepCopies` skips
  the copies diff — the export carries none, and an exact group would otherwise delete them.
  A group also carries the file's `title`, which names a skip the catalog cannot (a title TMDB
  does not know).
- **`action` → `watch_type`** (`watch` | `checkin` | `scrobble`; anything else is
  `invalid_watch_type`). `applyWatches` takes `wantedWatch{watchKey, watchType}`; matching stays
  by `watchKey`, so a backup (always `watch`) never rewrites a row over its type.
- **Skips, first failing check wins, in file order** (history, ratings: movies → shows → seasons →
  episodes, watchlist, favorites, hidden): season rating → `season_rating_unsupported`;
  season/episode on the watchlist → `watchlist_target_unsupported`, on the favorites →
  `unknown_type`; rating range is checked BEFORE the id; no positive TMDB id →
  `missing_tmdb_id`.
- **Hidden from progress = dropped, judged LAST** against the export's own watches: hidden season
  → `dropped_target_unsupported`; hidden show with no planned watch (or no group) →
  `dropped_not_started`, **and no group is created for it** — an exact group with no entry would
  only empty the title. Otherwise `droppedAt = hidden_at`, stamped by the importer's
  `StampShowDropped` after the recompute.
- **`service_trakt.go`**: `openTraktArchive` (zip → files; `traktMaxEntries` 5000,
  `traktMaxUnzippedBytes` 256 MiB via `io.LimitReader`, first file of a name wins, matched by
  `path.Base` so a re-zipped folder still reads), `PreviewTraktExport`, `StartTraktRestore`,
  `RunTraktRestore`. Refusals reuse `refuseBackup` (422, codes `not_zip` / `too_large` /
  `not_trakt` / `unreadable`).
- **Overwrite = `common.DeleteLibrary` in its own transaction, then the same run.** The delete is
  D-044's, moved to `common/store_library.go` so `erase` and `restore` share it without a sibling
  import. Not atomic with the import: a run cut short after it leaves the library partly
  restored, and the same archive again finishes it. Refused (before the job starts, nothing
  deleted) with 422 when the plan has no group, and with 409 while a TMDB setup pull runs —
  `restore.Service.GatePulls(tmdbSvc)` in `video.go`, the gate `erase` has. A token may overwrite
  (unlike `DELETE /video/library`): one confirmed request, not a queued command.
- **The job kind `trakt` is in `restoreKinds`**: one file import per user across all three kinds,
  and `ImportRunning` (the command batch's and Delete data's gate) sees it.
- **The handler reads the raw body** (`readTraktArchive`: `io.ReadAll` under `MaxBytesReader`,
  32 MiB) — the one upload that is neither JSON nor a form. Content type is not checked.
- Tests: `trakt_fixtures_test.go` (the shared fixture), `service_trakt_test.go` (both modes,
  convergence, copies kept / gone, the drop rules, archive limits, the pull gate),
  `handlers_trakt_test.go`.

## SPA — `frontend/src/features/settings`

- `RestoreFilePage.svelte` is still **one page for every source** (`source` prop: `ticket-box` |
  `sofalog` | `trakt`); the `SOURCES` table is the whole difference. A source now has `load(file)`
  → `{payload, rows, skipped}`: the two JSON sources parse in the browser (`loadJson`), Trakt
  checks the `PK` signature and asks the server's preview (`loadTrakt`) — **the browser never
  unzips**, so the card cannot promise what the import will not do.
- The view gained `reading` (the preview round trip) and `mode` on `ready` / `starting`. The mode
  chooser (`MODES`, two radio cards) renders only for a source with `modes`; picking one withdraws
  a pending confirmation (`setMode`). Overwrite shows "This cannot be undone" with a link to the
  backup download, and a red confirm button.
- **A refused start (409) does not say which import is running**, and the page can show only its
  own kind's job. `ready.conflict` is `none` | `running` | `elsewhere`: "Show its progress"
  (`showProgress`) asks `src.get()` and switches to the job view **only for a job in state
  `running`**; on a 404 or a finished job it keeps the picked file and the mode and points at
  Backup & restore and the TMDB account page instead — an overwrite's 409 can be the TMDB setup
  pull, which no restore page shows. Never wire that button to `probe()`: it drops the file.
  A Trakt start's `validation` message goes through `sentence()`, as the preview's does.
- The steps panel ("How to restore your Trakt account") is the `.steps` ordered list; it links to
  `trakt.tv/settings/data`. Its wording names the Trakt menu path only loosely — Trakt moves it.
- `lib/api/client.js` has `api.upload(path, blob, contentType)` beside the JSON helpers; both go
  through `send`, still the one `fetch`.
- The report shows `Shows dropped` for `sofalog_backup` and `trakt`, `Copies added` for
  `sofalog_backup` only.
- The card's mark, and the story header's, is `public/icons/trakt.svg`: Trakt's own mark, flat
  purple, served from this app like the Ticket Box one — never fetched from Trakt.
  No provider disclaimer on the page; it links to Data Sources like the other two.

## Android

`TraktRestoreScreen` (`ui/settings/RestoreScreen.kt`, route `settings/restore/trakt`) over the
shared `RestoreFlow`: steps, zip picker, the same two-way choice (`RestoreModeCard`), confirm.
Standalone it reads the zip on the device (`openTraktArchive`, `java.util.zip`) and runs exact
groups; overwrite calls `RestoreWrites.deleteLibraryForRestore` as `runRestore`'s `before`. Linked,
the bytes go to this route with the mode (`ServerRestoreKind.TRAKT`). Detail: the
`android-and-sync` skill's `device.md`.
