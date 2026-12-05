# Watchlist page, favorites, Lists hub, Dropped list

The **watchlist page** (`GET /video/watchlist`, `WatchlistPage.svelte`) lists **movies and shows
interleaved**, and three rules hold it together:

- **Ordering and paging have one definition, in SQL.** `listWatchlistTargets` LEFT JOINs both
  catalog tables — each join guarded by its own `target_type`, so the arms cannot cross — and
  `COALESCE`s the sort keys, `first_air_date` standing in for a show's release date. The
  `IS NOT NULL` pair drops a dangling `target_id` **before** `LIMIT`. Never merge two per-kind
  pages in Go: `LIMIT`/`OFFSET` cannot be redone after the fact.
- **The tie-break is the pair, never the id.** Both the `ORDER BY` tail and the SPA's `{#each}` key
  carry `target_type` alongside the id, because movie 5 and show 5 both exist (D-013) — a bare id
  is a duplicate key the moment both kinds are listed.
- **`watched` means something different per arm.** A movie: any watch in the log. A show:
  **completed** — the stored status reached `watched`, i.e. every aired non-special episode (D-012).
  A ✓ on a show card is "finished", not "started".

**Favorites shipped too** — pulled forward on request; they belonged to no milestone (D-030).
`user_video_favorites` is a **third independent axis** for movies and shows, the watchlist's table
byte for byte, and it carries the watchlist's weight everywhere the watchlist is read. Five rules
hold it:

- **It is a tracking action and a D-008 reference.** `FavoriteAdd` goes through
  `ResolveTrackedTarget` with `FavoriteTargets` (`movie`, `show`), so an untracked `tmdb_id`
  materialises the movie or the whole show and syncs its asset set; `MovieReferenced` and
  `ShowReferenced` carry a favorites arm (a show is referenced **ten** ways). `FavoriteRemove` is
  idempotent, never a provider call, and keeps the row.
- **It is the ACTIVE refresh cadence (D-025).** `DueMovies`/`DueShows`' active arms are
  `EXISTS watchlist OR EXISTS favorites`; the archive arms carry `NOT EXISTS` on both, so the two
  classes stay disjoint. Favorites do **not** feed the upcoming calendar.
- **It mirrors to TMDB (D-029).** `SyncKindFavorite` is the outbox's third kind; `EnqueueTMDBSync`
  is called beside `InsertFavorite`/`deleteFavorite`, the worker sends it through
  `provider.SetFavorite` (`POST /account/{id}/favorite`), and the setup's Push backfills favorites
  beside ratings and listings (D-036). The `user_tmdb_sync.kind` CHECK admits `favorite`.
- **The list shares the watchlist's code, not a copy of its rules.** `GET /video/favorites` takes
  `order_by`/`order`/`type`/`limit`/`offset` (no `match_user`), parsed by `parseListPage` — the
  one parser both `Watchlist` and `Favorites` call — and projected by `projectListEntries` through
  the same two card helpers; `FavoriteEntry` is a type alias of `WatchlistEntry`. Only
  `listFavoriteTargets` in `lists/store_favorites.go` is the watchlist query's twin. Routes:
  `GET`/`POST /video/favorites`, `DELETE /video/favorites/{target_type}/{target_id}`.
- **`favorited` rides `MovieDetails` and `ShowDetails`** (additive bool, out of `UserMovieFlags` /
  `UserShowFlags`), which is what the pages' heart initialises from.

SPA: `FavoritesPage.svelte` (route `video/lists/favorites`) is `WatchlistPage.svelte`
without the matching picker, reusing `WatchlistCard`; the movie and show pages gained a heart
toggle beside the bookmark, both wearing `detail-page.css`'s `.icon-toggle` (the class the bookmark
used to own as `.watchlist-btn`). The movie toggle is optimistic, the show toggle awaited, exactly as
their watchlist toggles are and for the same reason.

**The hero carries read-only status badges** (the Android top bar's `StatusBadges`, same order,
glyphs and colours): `DetailHero` takes `watched` / `dropped` / `watchlisted` / `favorited`
booleans and draws one small disc each in the info column's top-right corner — in the flow, never
absolutely placed, so a long title cannot run under them. They are marks, not controls: the toggles
above stay the only way to change the state. The hero derives nothing — each page passes what it
already holds (show: `watched` is `status === 'watched'`, so a dropped show shows the dropped disc
and no check; season: `seasonWatched` + `show_dropped`; episode: `watched` + `show_dropped`; the
season and episode pages keep `DroppedNotice`, which carries the link back). The person page passes
none.

**A Lists hub shipped too**, on request: the nav's Watchlist and Favorites entries folded into one
**"Lists"** entry (prefix-active, like Settings). `ListsPage.svelte` (route `video/lists`) renders
one banner card per list from `GET /video/lists` — `ListSummary{key, movies, shows, backdrops}`,
both lists always present in fixed order, counts from `countListTargets` in `lists/store_lists.go` (one
`UNION ALL` carrying the list queries' dangling-row guard, so a count agrees with its page), and up
to four backdrops at both sizes (`backdrops` / `backdrops_full`, parallel arrays) picked off the
newest dozen entries through the details views' linker. A pure local read. The two pages moved to `video/lists/watchlist` and `video/lists/favorites` and
carry a "← Lists" back link; the card's title, glyph and link are the SPA's, keyed by `key`.

**The hub gained a third card, "Dropped"**, on request. `GET /video/dropped` lists the user's
dropped shows and is **a view over `user_show_states` rows with `status = 'dropped'`, not a
table** — un-dropping takes a show off, and nothing new writes. Shows only (a movie cannot be
dropped). `listDroppedShows` in `lists/store_dropped.go` returns `watchlistTarget` rows with `AddedAt`
= the state row's `updated_at`, which IS the drop instant (`SetShowDropped` stamps it and no
recompute touches a dropped row), so the service reuses `parseListPage` (no `type` param) and
`projectListEntries`; `DroppedEntry` is another alias of `WatchlistEntry`, `watched` always
false. `countListTargets` gained a `dropped` arm and `ListSummary.key` the value. SPA:
`DroppedPage.svelte` (route `video/lists/dropped`) is `FavoritesPage.svelte` without the kind
filter; `WatchlistCard`'s optional `addedVerb` prop makes its sub-line read "Dropped …".
