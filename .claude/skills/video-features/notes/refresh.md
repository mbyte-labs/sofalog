# Scheduled TMDB refresh and status sweep

The scheduled TMDB refresh is D-006's one
scheduler and SPEC §5's fourth call site, and it carries **two jobs** (D-025). There is **no last-run
state**: every hour (`refreshTick`, first tick a minute after boot) `runRefreshTick` in
`refresh/service_refresh.go` selects the items of each class whose `fetched_at` predates now minus that job's
interval — the row timestamp IS the schedule, so a restart self-heals and a page view that refreshed
an item merely postpones it. The **active** job (`TMDB_REFRESH_INTERVAL`, default `7d`) covers every
movie and show on **anyone's** watchlist or among anyone's favorites (D-030) plus followed shows TMDB still lists as in production
(`NULL` counts as in production); the **archive** job (`TMDB_ARCHIVE_REFRESH_INTERVAL`, default
`90d`) covers watched movies and followed shows marked `Ended`/`Canceled`, **neither on any
watchlist nor among anyone's favorites** — the two selections are disjoint, and a watchlist row or a
favorite always means the faster cadence.
`0` disables a job. Per movie it is the details view's own pair (`RefreshMovie` + `SyncMovieAssets`);
per show `RefreshShow` (root + NEW seasons) and then the show's **open seasons** only — the
highest-numbered one plus any non-special season with an undated or future episode, computed AFTER
the root refresh so a season it just materialised is not fetched twice; a closed season is never
re-fetched by the job. **The active job has one arm that is not a cutoff**: a followed show with a
non-special episode that aired since its season's snapshot (`recentlyAiredSeasons` +
`airedSinceFetch`, the day compared in Go in the server's default zone) joins the pass whatever its
age and that season is refetched with it; a snapshot from the air day counts as current, so one
refetch ends it. Selection SQL lives in `refresh/store_refresh.go`; a class picks a compile-time query,
never a spliced fragment. Every tick ends with the **status sweep** (`runStatusSweep`):
`RecomputeShowStatus` for every non-dropped (user, show) pair holding a state row or an episode watch
— D-010's whole-table pass, done as a loop over the scoped single writer so there is still exactly
one recompute. It is local, runs whatever the intervals say (both `0`, no TMDB credential), and is
what flips `watched → watching` when an episode aired overnight with nothing fetched. Guards: one
`ProviderBreaker` per tick shared by both passes (3 consecutive outages abandon fetching until the
next tick); a TMDB 404 keeps the row, never deletes, and silences that item for one interval in
memory; `Service.Run` starts the loop and waits for it at shutdown. No route, no table, no OpenAPI
change.

More selection detail: a **favorite** row counts exactly like a watchlist row in both classes
(active `EXISTS`, archive `NOT EXISTS` — D-030). "Followed" is any non-dropped state row, read
across **all** users. An open season is re-fetched only when its **own** snapshot is also due
(`dueOpenSeasons` takes the cutoff); Specials are left out of the undated arm. The aired-since arm
rides the active job only (`TMDB_REFRESH_INTERVAL=0` turns it off) and is the one case an `Ended`
show is fetched outside the archive cadence; its refetch moves `fetched_at`, so it restarts the
interval.
