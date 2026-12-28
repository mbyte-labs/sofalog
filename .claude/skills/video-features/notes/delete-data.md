# Delete data (D-044)

Settings → Delete data (`frontend/src/features/settings/DeleteDataPage.svelte`, route
`settings/delete`). The Android app's page of the same name, for the account on the server.

## Server — `server/features/video/erase`

- `DELETE /api/v1/video/library` → `Service.DeleteLibrary(ctx, userID, viaToken)` → 204.
- `common/store_library.go` `LibraryTables` is the whole list, emptied by `common.DeleteLibrary`
  in the caller's `InTx` by `user_id` (it lives in `common` because the Trakt restore's overwrite,
  D-045, is its second caller — `erase` has no store file of its own):
  `user_tmdb_sync` (first), `user_watch_history`, `user_movie_states`, `user_show_states`,
  `user_video_ratings`, `user_video_watchlist`, `user_video_favorites`, `user_video_copies`,
  then the custom lists (D-048) — `user_video_list_items` before `user_video_lists`, the one pair
  whose order matters: the items carry a foreign key to their list.
  **A new per-user library table must be added to that list**; the service test fails when a
  listed table is not seeded, not when one is missing from the list.
- **Never enqueue a TMDB `delete` here**, and never call `KickTMDBSync`: the queue is only emptied.
- **No `pending_deletions`, no catalog or asset delete** — D-008's sweep is not built.
- The state rows are deleted with plain `DELETE`s outside `common/status.go`. That is deliberate
  (no value is written); `/verify`'s single-writer grep looks for `UPDATE` / `INTO` only.
- Kept: `user_tmdb_accounts`, `user_sync_commands` (the batch's dedupe ledger), tokens, sessions,
  the `users` columns.
- Refusals, in order: device token → 403; file import running → 409; TMDB setup pull running →
  409. The two gates are `erase.Gates{Imports, Pulls}`, filled in `video.go` with the restore
  service (`ImportRunning`) and the tmdbaccount service (`PullRunning`); nil reads as "not
  running". The check and the delete are not atomic with a job starting in between — accepted.
- A paired phone learns of it from the snapshot's content hash alone
  (`TestDeleteLibraryChangesTheDeviceSnapshot`) and empties itself at its next pull — no new
  protocol, no tombstone. Commands a phone queued before the delete still apply when they arrive.

## SPA

- `deleteLibrary()` in `settings/api.js`.
- **Movies and shows**: that one call. A `conflict` shows the "An import is running…" sentence,
  which says to wait and nothing else: the web has no control that stops a file import.
- **Everything**: `deleteLibrary()` → `unlinkTMDB()` → `setTimezone(id, null)` →
  `setClock24h(id, true)` → `setMatchWatchlist(id, false)` → re-probe the session → an
  "Everything deleted." notice with an anchor to `/video`. The page stays where it is — the SPA
  has no programmatic navigation, so there is no `goto` here.
  **The library call stays first**: it is the only step the server refuses, and nothing may be
  undone before it. The three settings are the columns' migration defaults — a new per-user
  setting needs a line here.
- The Android order is different (unlink first) because its outbox lives beside a secret outside
  the database; here the delete empties the outbox itself.
- One inline confirmation per action, the settings pages' `confirm-text` + `danger` pattern.
- No TMDB disclaimer beyond the one footer sentence; no provider logo.
