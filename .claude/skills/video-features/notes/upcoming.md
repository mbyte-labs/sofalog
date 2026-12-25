# Upcoming calendar

**The upcoming calendar shipped too, which closed M2** (D-026). `GET /video/upcoming` lists, in
calendar order, the dated things a user is waiting for: every unwatched, dated, non-special episode
of a show they **follow** (a non-dropped `user_show_states` row — which exists iff the log holds an
episode watch) **or have on their watchlist**, plus every unwatched movie on their watchlist whose
release date falls in the window. The two watchlist arms are the widening asked for on request;
SPEC §6 used to say "followed shows" alone. Six rules hold it:

- **The window is `[from, from + days)`**, `days` 1..366 (default 90), and **today is in**: today's
  unwatched episode is the most useful entry, and the `NOT EXISTS` on the log is what makes it leave
  once marked. That overlaps D-012's "aired" by one day on purpose — `listUpcoming`'s predicate is
  the **complement** of `EligibleEpisode`, not that constant, and must never be unified with it:
  one decides completion, the other display.
- **`from` is the user's day** (D-038). The server defaults to the user's today in their zone and
  the SPA sends `todayLocal()`, the same day. Completion, the status sweep and Up Next's `aired`
  measure "today" in that same zone, so the calendar's heading and the aired predicate agree.
- **Dropped wins over the watchlist**, as `listUpNext`'s `NOT EXISTS` on a `dropped` row does;
  **undated episodes and specials are out** — a calendar entry needs a date (Up Next surfaces an
  undated next episode with its Upcoming badge), and season 0 never gates completion.
- **One thin `UNION ALL` in `upcoming/store_upcoming.go`**, identity columns only, ordering owned by SQL:
  the case-folded title is emitted as a `sort_name` result column because a compound SELECT may only
  `ORDER BY` result columns on both engines; `type` picks one of three compile-time constants, never
  a spliced fragment. Projection reuses the history feed's `NewHistoryEpisode` (season-poster-then-
  show fallback, `season_id` handle) and the movie asset linker, so a card's poster has one
  definition.
- **The API is flat and the SPA folds** (`history/service_history.go`'s convention): `upcoming.js` keeps
  the server's date order and collapses a same-show, same-season, same-day run (a whole season
  dropped in one day) into one card linking the season page; single episodes link by
  `season_id` + `number`, movies by id. The card is `UpcomingCard.svelte` — the app's poster card
  in the `--poster-min` grid, markers stacked top-left like Up Next's badges, the **kind
  bottom-left** (as on the Android card) and **the date bottom-right** where the History card keeps
  its score ("Today"/"Tomorrow" in the accent) — kind and date share one bottom row, so a long kind
  ellipsizes against the date.
  There are **no day headings**: one grid, every poster wearing its date. The page is
  `UpcomingPage.svelte` (nav "Upcoming", route `video/upcoming`).
- **Never a provider call site**: a pure local read, so it cannot 503. `/verify`'s SQL-location
  grep matches prose too, so `upcoming/service_upcoming.go` and the handler carry no `SELECT … FROM` in
  comments.

`format.js` gained `localDayOf` / `todayLocal`, the one definition of the user's day that the show
page, the season page and `WatchLogDialog` share (each used to hand-roll it), plus
`formatCalendarDay` / `daysFromToday` for the day headings. Both now delegate to `src/lib/time.js`
(D-038, below).

The full order is `on_date, sort_name, kind, show_id, season_number, episode_number, item_id` —
`show_id` precedes season and number so two shows sharing a title never interleave. The page's
window picker offers 14, 30, 90 (default) and 365 days.
