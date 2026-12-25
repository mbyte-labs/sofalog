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

**The details views' request shapes and edge cases (D-015).** All four answer one DTO contract
whether the item is untracked, fresh or stale-served.

- **Movie.** `/movie/{id}` with `credits,external_ids,videos,images,watch/providers,recommendations`
  appended. An untracked `tmdb_id` view builds the same DTO the snapshot path builds (never a raw
  provider body) with `id: null` and `tracked: false`, stores nothing, downloads nothing eagerly —
  artwork comes through the `data/cache` proxy only as the browser asks — and 503s when TMDB is
  down. A row is served from its snapshot and refreshed synchronously past **48 h**
  (`movieStaleAfter`; `common.ShowStaleAfter` and `seasonStaleAfter` are the same value); a failed
  refresh serves the stale snapshot and logs. A lookup by local `id` never falls through to TMDB —
  a miss is a plain 404. The refresh's write is an idempotent catalog upsert (`ON CONFLICT
  (tmdb_id) DO UPDATE`) touching no per-user state, so two concurrent refreshes collapse on it. A
  row that lost its last reference keeps serving from its snapshot.
- **What tracking downloads.** The whole details-page media set: poster and backdrop (both
  variants), both galleries capped at `MediaGalleryMax` = 30 images each (both variants), cast
  photos, video thumbnails — into `data/assets/video/movies/<id>/`, cache hits promoted. Until the
  queue drains, each image URL falls back **per file** to the cache proxy (`AssetLinker.Pick`; a
  nil file set means every URL is the proxy's). With TMDB down a tracking action on an untracked
  item fails and writes nothing.
- **Show.** `/tv/{id}` with `aggregate_credits` — never `credits`, which on TV is the latest
  season's regulars only; the aggregate is everyone credited, with a per-actor episode count. The
  seasons array rides the show root, so the seasons grid costs no extra call. Untracked: `id` null,
  tracking flags false, 503 on an outage. A view never re-fetches the seasons and episodes the show
  already has — only a season it did not have.
- **Season.** One call: `/tv/{id}?append_to_response=season/{n},season/{n}/aggregate_credits,season/{n}/credits`;
  the root supplies the denormalised `show_title`, because the season document does not name its
  show. Untracked: addressed by (show `tmdb_id`, `season`), `id` null and its episodes' ids null,
  503 on an outage. A local-`id` miss is a plain 404, never a TMDB call.
- **Episode.** `GET /video/episodes/details` takes `season_id`, or the show's `tmdb_id` + `season`
  (exactly one form), plus `episode`; it resolves the season through the season view's own function
  and returns one entry of that snapshot with its season and show context denormalised in — no
  provider call, table or stored state of its own. A `season_id` with no row is a 404 with no TMDB
  call; an untracked show's season answers `season_id` null; an `episode` the season does not list
  is a 404; a season with a row never 503s. Its cast is the season's regulars (`credits`) plus the
  episode's own `guest_stars`.
