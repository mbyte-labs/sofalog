# Similar titles

**Similar titles shipped too** — pulled forward on request; they belonged to no milestone (D-024).
The movie and show pages' "Similar movies" / "Similar shows" rails render TMDB's **`recommendations`**
(not its keyword-matched `similar` list; the label stays "Similar"). Four rules hold it:

- **It rides the existing calls.** `recommendations` is appended to `/movie/{id}` and `/tv/{id}`
  beside `watch/providers` and parsed out of the stored body by `SimilarTitles` in
  `common/service_similar.go` — so it is **not** a sixth provider call site, and a tracked item's rail
  renders with TMDB down. `TVSeasonDetails` does NOT append it: seasons and episodes have no rail,
  and unlike `streaming` it is not borrowed downward.
- **Stored verbatim.** One page of at most 20 compact entries, kept byte for byte like `credits` —
  the season fold and the region prune stay the only two deviations from TMDB's body.
- **Every entry is a foreign title with no local row.** `SimilarTitle` carries `tmdb_id`, title,
  year, TMDB's rating and the two poster variants — no `media_type`, since a movie's list holds
  movies and a show's holds shows. Cards link by `tmdb_id` and posters go through the poster proxy
  into `data/cache`, **never** `data/assets`: they are not the item's artwork, and the reconciler
  would delete them.
- **`similar` is never null** (`[]` for "no section yet" and for "TMDB lists nobody" alike — the
  D-022 null distinction is deliberately not reproduced, since a rail reads the same either way).
  `movieSnapshotMissingSections` and `showSnapshotMissingSections` gained a `recommendations`
  clause instead, so every existing row refetches once on its next view. A test fixture that must
  count as complete now needs a `recommendations` key — `SeedHistoryMovie` has one.

The SPA side is `SimilarRow.svelte`, shared by both pages (props `items`, `kind`, `emptyNote`), the
cast rail's shape with the search card's link-and-badge contract; no "+N more" expander, since one
page is one rail.
