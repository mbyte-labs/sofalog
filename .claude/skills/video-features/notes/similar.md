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
- **Every entry is a foreign title as far as the snapshot goes.** `SimilarTitle` carries `tmdb_id`,
  title, year, TMDB's rating and the two poster variants — no `media_type`, since a movie's list
  holds movies and a show's holds shows. Posters go through the poster proxy into `data/cache`,
  **never** `data/assets`: they are not the item's artwork, and the reconciler would delete them.
- **The rail is marked against the library per request, never in the snapshot.** The public
  `MovieDetails` / `ShowDetails` wrap the unexported `movieDetails` / `showDetails` and, when the
  rail is non-empty, run `common.MarkSimilar` over it with the rail's own kind's whole-catalog map
  (`LibraryMovieFlags` / `LibraryShowFlags`, the person page's join) — one place, so the tracked
  and the untracked returns are both marked. Each entry gains the trending entry's fields (`id`,
  `watched`, `in_history`, `watchlisted`, `favorited`, `dropped`) plus `user_rating`, which
  `LibraryFlag.Rating` carries as each arm's last column (the title's own rating, never an
  episode's). Wrong-kind collisions cannot happen: a movie's rail only ever reads the movie map.
- **`similar` is never null** (`[]` for "no section yet" and for "TMDB lists nobody" alike — the
  D-022 null distinction is deliberately not reproduced, since a rail reads the same either way).
  `movieSnapshotMissingSections` and `showSnapshotMissingSections` gained a `recommendations`
  clause instead, so every existing row refetches once on its next view. A test fixture that must
  count as complete now needs a `recommendations` key — `SeedHistoryMovie` has one.

The SPA side is `SimilarRow.svelte`, shared by both pages (props `items`, `kind`, `emptyNote`), the
cast rail's shape with the search card's link-and-badge contract; no "+N more" expander, since one
page is one rail. A card links by the local `id` when the server sent one, else by `tmdb_id`, and
wears the grid card's mark tabs top-left — `libraryMarks()` in `common/libraryMarks.js`, the one
builder `CreditCard.svelte` uses too — and the user's own rating as the red pill top-right
(`.similar-marks` / `.similar-user-rating` in `detail-page.css`). Nothing is derived in the SPA.

Android: `SimilarSection` takes a `Map<Long, LibraryMark>` that `MovieViewModel.similarMarks` /
`ShowViewModel.similarMarks` observe through `VideoRepository.observeLibraryMarks(movie, tmdbIds)`
— the search card's `MOVIE_MARKS` / `SHOW_MARKS` queries for one kind — so the rail follows a mark
made on another screen. The tabs and the rating badge are the `TitleCard`'s at the rail's size.
