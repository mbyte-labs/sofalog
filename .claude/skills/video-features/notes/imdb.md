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

- **Request**: `GET /video/imdb-rating?imdb_id=…[&season=&episode=]`, any signed-in account; the
  `imdb_id` comes from the client. 404 when `OMDB_API_KEY` is unset. 422 — before any call — for
  an `imdb_id` that is not `tt` + digits (`imdbTitleID`), a lone `season` or `episode`, or a
  non-positive one (season 0: Specials are never looked up).
- **Addressing**: a movie or show by its own IMDb id, which the details DTOs already carry from
  TMDB's `external_ids` — so an untracked title has a score too. An episode by `show_imdb_id` +
  season + episode numbers (sofalog holds no episode IMDb id); `show_imdb_id` is read from the
  TRACKED show's stored body. Where TMDB and IMDb number a show differently the episode's score
  can be missing or a neighbour's — accepted. The season page and every card show no IMDb score.
- **Cache**: `imdb_ratings.lookup` is the IMDb id, or `<show id>/<season>/<episode>`. Younger than
  `imdbStaleAfter` (24 h) is served with no call; older or missing is fetched on that view. "IMDb
  has no score" and "OMDb does not list it" are cached too, as a null rating. On a failure the
  stale row is served however old, and the failure is logged.
- **Provider**: OMDb takes the key only as the `apikey` query parameter (`redact` strips it); a
  refused key is `provider.ErrOMDbAuth`, which does not wrap `ErrProviderUnavailable`.
- **Disclosure**: an OMDb / IMDb article on Settings → Data Sources, which also says how to turn
  the feature on. No settings page of its own — nothing here is a user's to set.

**Settings → External services** (`ExternalServicesPage.svelte`, route `settings/external`) holds
the TMDB account card (a link to `settings/tmdb`, badged from `GET /video/tmdb/link`), the Jellyfin
card (a link to `settings/jellyfin`, badged from `GET /video/jellyfin`) and an IMDb
ratings card that is **not** a link: it badges active / not active from `GET /video/imdb-status`
(`{enabled}` — `Service.Status`, the same `Core.IMDbRatings()` flag the details DTOs carry, a config
read with no OMDb call) and explains that the key is the server's and how the administrator sets
`OMDB_API_KEY`. The key itself still never reaches the SPA.
