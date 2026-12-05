# IMDb scores on the web app

The **IMDb score lookup** (D-042) is the ninth and last provider call site: `GET /video/imdb-rating` (package `features/video/imdb`), asked by the movie, show and
episode pages **beside** their details request — never inside it — through
`ImdbScore.svelte`. One server-wide `OMDB_API_KEY`, one shared `imdb_ratings` cache
(migration `0002`, no `user_` prefix), refetched on view once a day old. It **never returns a
503**: an outage, a spent daily limit or a refused key serves the cached answer or an
all-null one. The details DTOs carry only `imdb_ratings` (bool, the `jellyfin_synced`
pattern) and, on `EpisodeDetails`, `show_imdb_id` — an episode is looked up by its show's
IMDb id plus season and episode numbers, never for Specials, and not at all while the show
is untracked. Never fetch scores on a schedule, in a list or in a loop: the free key is 1,000
requests a day for the whole server.
