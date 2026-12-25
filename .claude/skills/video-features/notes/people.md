# Person details page

**A person details page shipped too** — pulled forward on request; it belonged to no milestone
(D-027). Every cast card whose `CastMember.tmdb_id` is non-null — on all four detail pages, guest
stars included — is a link to `video/person-details?tmdb_id=`; a null id (a stored body without one;
TMDB always sends it) renders the same card as a plain block. The hero's byline links there too: a
movie's "Directed by" name by `director_tmdb_id`, each of a show's "Created by" names by its entry
in `creators` (`created_by` with ids, same order) — a null id is plain text, and the link keeps the
byline's own colour (underline on hover only). Android does the same through `Byline.onOpenPerson`. `GET /video/people/details` is the
details views' rule with **no tracked half**: no table, no snapshot, no per-user state, so every view
is live from TMDB (`/person/{id}` + `combined_credits,external_ids`), stores nothing, and 503s on
any outage — the one read route that always can. The filmography is marked against the library by
`LibraryMovieFlags` / `LibraryShowFlags` in `common/store_library_flags.go`: two **compile-time** whole-catalog
queries mapped in Go by `tmdb_id`, never a spliced `IN` list; `watched` keeps the watchlist page's
per-kind meaning (movie: any watch; show: status `watched`), and `in_history` is the looser "any
watch in the log" (show: any episode watch, answered by one keyed probe of the **state row** — a
non-dropped row IS "at least one episode watch" — and, for a `dropped` row alone, which the
collapse keeps after the last watch goes and `StampShowDropped` can write with none, by the log
through `episodes`; probing the log for every show was shows × watches) — what the page's **"Seen with"** grid above the filmography filters on, client-side,
same order. Credits dedupe on
(`media_type`, `tmdb_id`) with parts joined " / ", `episodes` is MAX not SUM, cast only, undated
first then newest first. The portrait is `w185` / `h632` (TMDB's profile ladder — `h632` joined
`proxySizes`) through the cache proxy only; a person owns no `data/assets` directory. SPA:
`PersonDetailsPage.svelte` on `DetailHero`, `CreditCard.svelte` for the grid (kind chip, the
library mark tabs, link by local id when held else by `tmdb_id`), the Movies/Shows filter client-side.

`known_for_department` (nullable, TMDB's "Acting", "Directing", …) names the person's craft on the
hero, so a director who also acts is not described as an actor. There is no `crew` array.
