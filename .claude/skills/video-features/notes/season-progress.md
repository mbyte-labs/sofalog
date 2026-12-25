# Per-season progress and episode-rating averages

**Per-season progress and the episode-rating average on the show page's season grid shipped
too** — pulled forward on request. `ShowSeason` gained two derived, additive per-user fields:
`progress` (the show's three counts narrowed to one season, from `SeasonUserStatsByShow` in
`common/store_shows.go` — one `GROUP BY season_number` round trip beside `ShowProgress`, same
`SUM(CASE …)` + `EXISTS` shape; **Specials count their own episodes** here, because this is display,
not D-012's completion rule) and `user_rating` (the mean of the user's EPISODE ratings in the
season — a float, and a derived read, since a season is not itself rateable, D-020). Both are
**null for an untracked show**, which has no episode rows. The SPA hides the progress badge until
`watched > 0`; whether to show it is the client's call, the server always answers. `ShowDetails`
carries the show-wide pair too — `user_episode_rating` and `user_rated_episodes`, two scalar
subqueries in `UserShowFlags` — **server-computed** because a mean of the seasons' means would
weight seasons, not episodes; null / 0 when untracked. The display is `EpisodeAverage.svelte`,
shared by the season page's "Your rating" slot and the show page's "Your average" card beside
its scores (the show's own rating is the third stack of that row, `details/YourScore.svelte`).

`RateableTargets` (`movie`, `show`, `episode`) is in `common/service_tracking.go`; a season rating
is a 422. `EpisodeAverage` renders the mean with a rated-of-total count ("7 of 13 episodes rated")
and a note that seasons aren't rated directly — recomputed from `user_video_ratings` per request,
never a stored season rating.
