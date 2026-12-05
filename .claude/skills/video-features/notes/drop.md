# Dropping / un-dropping a show

**Dropping a show shipped too** — the user-set **drop / un-drop** path, pulled forward from M2 on
request, because a show page that could mark and watchlist but never say "I gave up on this" left
`dropped` as a value the whole app could read and nothing could write. It is
`POST`/`DELETE /video/shows/{id}/drop`, and four rules hold it:

- **A state row exists if and only if the log holds an episode watch for the show, or the user
  already dropped it** — `common/status.go`'s `ensure` creates it on any episode watch (specials included)
  and its `collapse` removes it when the last one goes. So a **non-null `status` IS "at least one
  episode in the history"**, which is what gates the SPA's button and what the service's 422
  refuses. `progress.watched > 0` is the tempting wrong gate: it counts aired non-specials only
  (D-012), so a watched special or a marked unaired episode leaves it at 0 with a non-empty history.
- **The two writers live in `common/status.go`**, `SetShowDropped` and `ClearShowDropped` beside the
  recomputes — D-010's single-writer rule is about the **column**, not about the recompute, and
  `/verify` greps for it. `SetShowDropped` is an **UPDATE, never an upsert**: dropping must not
  fabricate a status for a show that was never started. `ClearShowDropped` lands on `watching`
  deliberately — a **landing value, not the answer** — because the un-drop then runs
  `RecomputeShowStatus` in the same transaction, and only `watching` is a status it acts on. That is
  what makes a show dropped after finishing come back as `watched`, and one whose watches were since
  deleted collapse to no row.
- **Neither direction is a tracking action** (contrast the watchlist and copies, D-015): you can
  only drop a show you already started, so the row is always local. Both routes are therefore
  **id-addressed with no `tmdb_id` form**, never call TMDB, and cannot 503.
- **The `DELETE` answers 200 with a `DropResult`**, not the 204 the watchlist, rating and copy
  removals use — the recomputed status is not derivable on the client, so it travels back. Both
  directions are idempotent and report `changed`. Up Next needed **no change**: `listUpNext` already
  ended with a `NOT EXISTS` on a `dropped` state row.
- **The state reads one rung down, as `show_dropped` on `SeasonDetails` and `EpisodeDetails`** —
  borrowed downward exactly as `streaming` and `season_copies` are, out of `seasonRenderState`'s
  one `ShowDroppedFor` read, so the two pages can never disagree. A **bool, not the status
  string**: those views deliberately report no show status and no show progress (that is the show
  page's job), and `dropped` is the one value that changes how they should read. Not to be confused
  with `ShowDetails.show_status`, TMDB's production status. `DroppedNotice.svelte` renders it
  read-only on both pages — drop/un-drop stays a show-page action, since both routes are
  id-addressed and neither page holds the show's local id — and it cannot go stale: `dropped` is
  sticky, so the one action reachable there (marking) leaves it set.
