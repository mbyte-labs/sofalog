# Trending and Discover

**Trending and Discover lists shipped too** — pulled forward on request; they belonged to no
milestone and are the **eighth provider call site** (D-034; the IMDb score lookup, D-042, is the ninth): `GET /video/trending`
(`window=day|week`, `type`, `page`), `GET /video/discover` (`type`, `sort`, `page` and the
filters `vote_min`, `vote_max`, `votes_min`, `language`, `year_from`, `year_to`, repeated `genre`
and `provider`) and `GET /video/discover/options`, behind the Trending page (`TrendingPage.svelte`,
route `video/trending`, nav "Discover", tabs Trending / Popular / For you — the third is D-046, in `for-you.md`). Seven rules hold it:

- **Live on every view, stores nothing, 503 on any outage** — D-027's rule applied to a list. No
  table, no snapshot, no scheduler, no list cache; `discover/service_trending.go` is validate → fetch → two
  local reads → project, and nothing in it writes. A trending list has no local data to be over,
  which is why it is not a render-path violation. Up Next stays a pure local page; do not put a
  rail there.
- **`TrendingEntry` is `SearchResult` embedded plus `id`, `watched`, `in_history`, `watchlisted`,
  `favorited`, `dropped`** — the person
  page's library marks out of `LibraryMovieFlags` / `LibraryShowFlags` (`common/store_library_flags.go`), joined
  by `tmdb_id`, never a second call. `id` non-null means the catalog holds it and the card links by
  local id. **No new SQL** was added for this. Both routes answer **`TrendingPage`**
  (`entries`, `page`, `total_pages`) — TMDB's own paging envelope, the spec's one paged object;
  the SPA's "Load more" asks for `page + 1` and appends. `page` is 1..500 on both routes
  (`parsePage`; TMDB serves no page past 500) — anything else is a 422. A request is one TMDB
  call (two for Discover's `all`), then the two local reads.
- **Trending `all` is ONE call to `/trending/all`** and keeps TMDB's cross-type order, dropping
  `person` rows (so a page can be short of 20); a single kind calls its own list, and the kind
  asked for is the fact, not the row's discriminator. **Trending takes no filters** — TMDB offers
  none there, and filtering after the fetch would thin every page; do not add them.
- **Discover is `/discover/{movie|tv}` with TMDB doing the filtering.** `provider.DiscoverQuery`
  is kind-neutral; `provider.Discover` owns TMDB's per-kind parameter names
  (`primary_release_date.*` vs `first_air_date.*`, the `newest` sort likewise). `sort` is
  `popularity` (the default, TMDB's popular order) | `rating` | `newest` | `votes`. Genres are
  comma-joined (AND), providers pipe-joined (OR). `discoverQuery` in the service owns every 422 and
  two defaults: `sort=rating` without `votes_min` sends `vote_count.gte=200`, and `sort=newest`
  caps the date at the user's today (D-038). **`all` is both kinds' page merged by the sort's own key
  (`discoverKey`) and NOT capped** — up to 40 — through `mergeByKey`, the helper Search's `all`
  also uses before applying its own `searchResultCap`.
- **The streaming filter is the ONE request that sends `TMDB_WATCH_REGION` to TMDB**, as
  `watch_region`, exactly when a `provider` is given (and the option list's own
  `/watch/providers` read). D-022's rule is about item fetches and still holds there.
- **Option lists are cached in the provider like `/configuration`** (`Genres`, `Languages`,
  `WatchProviders`, success only, under `c.mu`) and projected by `DiscoverOptions`: languages
  sorted by name with `xx` dropped, providers movie ∪ tv by id in display order, logos through the
  poster proxy (cache, never `data/assets`). Nothing expires them — a restart is the refresh.
  Their 503 leaves the grid working; the SPA says so.
- **No disclaimer on the page** — a footnote links to Data Sources, whose TMDB article names the
  lists and the region-carrying request. No `rank` field, and the cards wear no rank badge (removed on request).

SPA: `getTrending` / `getDiscover` / `getDiscoverOptions` in `features/video/common/api.js` (repeated ids
via `qs.append`, the `match_user` idiom); the card is `CreditCard.svelte` widened to
`PersonCredit | TrendingEntry` — the person page's card
was already the contract (local-id link, library marks), so it gained a second caller rather
than a twin. **The card's marks are the Android `TitleCard`'s tabs**, same glyphs, labels and
colours, in a row top-left (the kind chip sits bottom-left as on Android): Watched (`--accent`), Dropped (neutral), On your watchlist
(`--cta`), In your favorites (heart red) — one per state that holds, none for a title held some
other way. `LibraryFlag` carries `Watchlisted` / `Favorited` / `Dropped` (the DTOs' `watchlisted`,
`favorited`, `dropped`) for it. The Watched tab is Android's looser rule, `in_history` and not
dropped — a started show wears it. The DTO's `watched` (completed) picks its colour: a show with
`in_history` but not `watched` gets the tab on `--warn` yellow with a dark glyph ("Partly
watched"), as Android's `TitleCard` does with a white glyph on its Airs amber (`StartedItemColor`).
**Search shares the card**: `GET /video/search`
returns `TrendingEntry` (`Service.Search` takes the user and runs `markResults`, the join
`markPage` wraps), and `SearchPage` renders `CreditCard` — `SearchResultCard` is gone. The filter panel is WatchlistPage's (`filters-toggle` with a count badge, full-width
checkbox pickers); the Load more row is HistoryPage's (`seq` capture, scroll pin, `overflow-anchor:
none`). Genre options follow the type filter, the union by id under `all`.
