# Online providers (where to watch) and the ShowDetails gate

**Online providers shipped too** — pulled forward on request; they belonged to no milestone
(D-022). `WatchNowSection`'s streaming half stopped being a demo: it renders TMDB's watch-provider
data (TMDB's own source is JustWatch, which the fine print credits) for **one** country. Four rules
hold it:

- **It rides the existing calls.** `watch/providers` is appended to `/movie/{id}` and `/tv/{id}`
  and parsed back out of the stored body, so it is **not** a sixth provider call site and a tracked
  item lists providers with TMDB down. `TVSeasonDetails` does NOT append `watch/providers` — a
  season has no listing of its own, it borrows the show's. It IS widened for the season's **own**
  `aggregate_credits` (the season page's cast) and `credits` (its regulars — the episode page's
  cast, beside each episode's own `guest_stars`, which the document carries anyway): TMDB returns a
  nested append as a sibling top-level key, which storing the season sub-document alone would
  discard, so the provider folds both into the stored season document (always written, `null` when
  TMDB sent none). That fold and the region prune are the two places a stored body is not TMDB's
  verbatim.
- **The snapshot is pruned to `TMDB_WATCH_REGION` at fetch.** TMDB sends every country — 111 of
  them, ~45% of a movie body — so `PruneWatchProviders` keeps one and writes a `sofalog_region`
  marker beside it. This is the ONE place a stored body is not TMDB's verbatim. The marker is
  load-bearing: an empty `results` cannot tell "nothing here" from "pruned elsewhere", so
  `watchProvidersStale` compares it to the configured region and a region change costs each item
  one automatic refresh on its next view. The region is a **server** setting, never per-user, and
  travels on the DTO (`streaming.region`) so an empty list can say *which* country is empty.
- **Seasons and episodes borrow the show's.** TMDB publishes providers per movie and per show only.
  `seasonRenderState` reads the owning show's row — a local read — and returns it as a **third**
  value beside `seasonUserState`, deliberately not inside it: it is catalog data, identical for
  every user. Both season-shaped views project that one call, so they can never disagree. An
  untracked show's season gets **nil**; fetching there would be a render-path provider call.
- **`StreamingFrom` returns a POINTER, and nil is not an empty list.** Nil = no listing to read
  (untracked show's season, a snapshot with no section, or one pruned to a different country whose
  refresh failed) → the SPA hides the section. Non-nil with `providers: []` = TMDB answered and
  named nobody → the SPA says "This show isn't on any streaming service in RO". Merging the two
  makes the UI either silent when it should speak or confidently wrong.
- **Logos go through the poster proxy into `data/cache`, never `data/assets`.** They are provider
  branding, not item artwork — filing a weekly-changing set under an item directory would put it in
  front of a reconciler that deletes everything its desired set does not name. One variant (`w185`,
  already whitelisted), like the achievement icons and video thumbnails.

`watchProvidersStale` is spliced into `movieSnapshotMissingSections` and — shows' first
missing-section probe, they had only time staleness — into the show details gate, so both a widened
append and a changed region reach existing rows **once**, on their next view, rather than waiting
out 48h.

**`ShowDetails`' two addressing forms fall through to ONE gate**, the shape `MovieDetails` already
had. They used to be separate branches with the staleness check on the `tmdb_id` side only, so a
show reached by its LOCAL id — how the watchlist links it, and how the show page re-reads itself
after every write — never refreshed at all: not on age, not on a widened append, not on a changed
region. Adding a second early return there re-breaks it; the regression tests name the id path
explicitly.

**The Seasons grid is plain ascending by season number, so Specials (season 0) come FIRST.**
`showSeasons` sorts it on the server, and Android's `ShowScreen` sorts the same way; the SPA renders
the server's order. It used to put Specials last; the user wants them leading the grid. Every
"non-special" filter (copies, the date dialog) tests `season_number`, never position.
