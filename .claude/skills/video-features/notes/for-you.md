# For you

**A "For you" list shipped** — added on request; it belonged to no milestone (D-046). The web's
Trending page is now titled **Discover** (nav label too; the route stays `video/trending` so old
links work), matching the Android app's screen, with three tabs: **Trending**, **Popular** (the
D-034 discover listing, internally still `list === 'discover'`) and **For you**, over
`GET /video/for-you` (`type`, `page`). Rules that hold it:

- **No provider call, nothing written.** `discover/service_foryou.go` reads two store queries
  (`forYouMovieSeeds` / `forYouShowSeeds` in `discover/store_foryou.go`), parses only the
  `recommendations` section of each seed's `metadata_json` (D-024's stored list), ranks in Go and
  marks the page through `markResults` — the same local join as Trending and Search. The handler
  test asserts the TMDB stub saw zero calls; keep it that way. It is not a §5 call site.
- **Seeds** are a user's movies with any watch / rating / favorite / watchlist row, and shows with
  a state row (any status, dropped included) / show rating / favorite / watchlist row. Season and
  episode ratings are not seeds (TMDB publishes no recommendations for them), and a candidate's
  kind is its seed's kind — a movie's list holds movies, a show's shows. The watch log
  is only reached through `MAX(watched_at)` and `EXISTS` subqueries — never a `LEFT JOIN` (it fans
  out); the rating, favorite, watchlist and state tables are one row per (user, target) and do join.
- **Weights** (`seedWeight`): rating first (9–10: 2, 7–8: 1.5, 6: 1, 5: 0.5, 1–4: −1); else dropped
  −1, watched/started 1, watchlist-only 0.5; a favorite lifts to at least 2. Times
  `recencyFactor` = 0.5 + 0.5 × 2^(−days/365) of the latest of the seed's timestamps (zero time →
  0.5, future → 1). A candidate scores Σ weight × (1 − position/40) over the seeds listing it;
  only `> 0` is listed. Ties: supporters (positive seeds), TMDB score, kind, tmdb_id.
- **Exclusion is by the `(kind, tmdb_id)` pair of every seed** — which is everything watched, rated,
  favorited, watchlisted or dropped. A catalog row someone ELSE touched is still a candidate; it
  then carries its local `id` and links by it.
- **DTO**: `ForYouEntry` = `TrendingEntry` + `because` (1–3 seed titles, strongest positive
  contribution first); `ForYouPage` = Trending's envelope + `seeds` (0 → the page says "watch, rate
  or watchlist a few titles"). Twenty a page; `total_pages` is computed locally; a page past the end
  is `entries: []`.
- **Cost**: every request decodes the snapshot of every seed (the whole body, since
  `encoding/json` has no partial parse). Fine for a household library; if it ever shows up in a
  profile, cache per user keyed on the latest write, not a table.

SPA: `getForYou` in `features/video/common/api.js`; `TrendingPage.svelte` gains the third tab
(the Show filter applies; the Discover filters and sort do not), its own heading, empty states and
footnote. `CreditCard.svelte` renders `because[0]` as "Like {title}" with every title in the
tooltip. Data Sources says the tab asks TMDB nothing.

**The rule exists in Go and Kotlin** (`androidApp/.../domain/ForYou.kt`, the Android Discover
screen's third tab — see the `android-and-sync` skill), held together by
`fixtures/video-rules/for-you.json`, which `foryou_fixtures_test.go` runs against `rankForYou`.
Change a weight, the fade, the position factor, the tie-breaks or the `because` rule on one side:
change the fixture and the other side.
