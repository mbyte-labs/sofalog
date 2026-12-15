# Statistics

**Statistics shipped too** — pulled forward on request; they belonged to no milestone and reverse
one word of SPEC §9 (D-039). `GET /video/stats?period=all|YYYY` answers the whole Stats page
(`StatsPage.svelte`, route `video/stats`, nav "Stats") as ONE object; the package is
`features/video/stats`. Eight rules hold it:

- **Your own numbers only.** Every query filters on the user; nothing is compared across accounts
  (§9's rule stands, D-028's carve-out is not widened). A pure local read — never a provider call,
  never a 503. "You vs the crowd" reads `vote_average` / `vote_count` out of the stored
  `metadata_json` (≥ 50 votes to compare, ≥ 5 compared to show), never TMDB.
- **The server computes, the SPA renders.** Six queries in `stats/store_stats.go` — bounds
  (first play / first rating / plays this year), ONE bulk read of the period's plays with the
  movie / episode / show facts joined per row (the log is the LEFT side; the fan-out rule is about
  joining the log onto something), the show bodies for the episode-runtime fallback, the ratings,
  the rated titles' bodies, and the followed shows' derived progress (`EligibleEpisode` spliced
  verbatim, driven from `user_show_states` so a show with 0 aired episodes is still "tracked") —
  then everything is folded in Go. No table, no counters (D-010 holds).
- **Every bucket is in the user's zone (D-038).** The period is the user's calendar year,
  `tz.Midnight` on 1 January, half-open; months, heatmap days, weekdays, hours and streaks come
  from the instant read in `ClockFor`'s zone; day arithmetic runs on the named days in UTC so DST
  cannot stretch one. A play at EXACTLY local midnight is excluded from the time-of-day chart —
  the bulk `episode_air` / `season_air` modes stamp that instant.
- **All time charts the whole history, never the last twelve months.** "Ratings over time" and
  "plays per month" are twelve bars either way: a year's own January–December (`months`), and for
  all time each **calendar month over every year at once** (`calendar_months`, `month` 1–12) plus
  a second chart with **one bar per year that holds something** (`years`, oldest first, an empty
  year left out — ratings count movies and shows only, like the rest of the trend). Both are null
  in a year, which is how the SPA and the app pick the chart. `months` is still the trailing
  twelve for all time (the shape is never broken) and nothing renders it there; the heatmap stays
  the last 365 days. The year axis drops the labels that do not fit (`autoSkip` on
  `StatsBarChart.svelte`; measured in the Android chart).
- **No `period` = the server's default**: the current year if it holds ≥ 1 play (ratings never
  decide), else `all`; the applied period is echoed with `years` (first play or first rating
  through the current year, newest first, `[]` when nothing). A year outside the list is computed
  and empty, never a 422; a malformed value is one.
- **Null means hidden.** Every section is always present; the SPA hides a null section or an
  empty list and decides nothing else (`completion` is null in a year — the state table has no
  dates; `current_streak` null in a past year; `tracking_days` all time only; `active_days` a year
  only). Every title reference is one `StatsTitle` (`kind`, local `id`, title, year, poster and
  backdrop at both sizes through the asset linker's `Poster` / `Backdrop` pair methods); an episode
  refers to its show.
- **Ticket Box deviations are deliberate**: every history row is a play (no check-ins);
  "episodes" = distinct episodes played in the period in both modes; per-kind rating averages are
  movie / show / episode (D-020); genres count movies AND shows over the period's distinct played
  titles; the trend delta is rounded to one decimal BEFORE its verdict so the number and the
  sentence agree.
- **Chart.js is the SPA's one chart dependency** (`stats/chartjs.js` is its only importer,
  dynamically imported by `StatsBarChart.svelte`), themed purely through its options from the app's
  CSS variables read at mount; the heatmap, the TV/movies split and the genre and completion
  meters are plain CSS. The "Rate" action in "Waiting for your rating" is the shared
  `common/components/RateDialog.svelte` (the one the detail pages open from their own score)
  over the existing `rateMovie`, then a silent refetch of the page.

A "mark all previous watched" bulk action was dropped by decision and is out of scope (SPEC §9); do
not build it.
