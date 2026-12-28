---
name: video-features
description: Use before changing, reviewing or planning any shipped sofalog video feature, on the server (server/features/video/*) or in the SPA (frontend/src/features/video, features/settings) — watch marking and dated logging, bulk marks, watch deletion, Up Next, owned copies, the Jellyfin scan, where-to-watch providers, show/season/episode details, drop / un-drop, Ticket Box restore, the Trakt export restore, the web's backup file download and restore, delete data, season progress, similar titles, the scheduled TMDB refresh and status sweep, the upcoming calendar, time zones, the person page, matching watchlists, the TMDB account link and outbox, favorites, the Lists hub and dropped list, the watchlist page, Trending / Discover, For you, statistics, and IMDb scores. Holds the per-feature implementation notes: function and file names, edge cases, and the rules each feature was built on.
---

# sofalog video features — implementation notes

CLAUDE.md keeps only the rules that apply everywhere. The detail of each shipped feature lives
here, one file per feature, so it is read when that feature is touched and not on every turn.
The product reasoning stays in `SPEC.md` (§6 and the D-0xx entries in Appendix A); these notes
are how it was built.

**Read the notes for every feature a change touches before editing**, including features you
reach indirectly (a change to `common/status.go` touches watches, drop, up-next, refresh and
stats). When a feature changes, update its notes file in the same commit — and `SPEC.md` if a
rule changed. Do not grow CLAUDE.md with feature history: at most a one-line invariant there.

| Feature | Notes | Decision | Packages / pages |
|---|---|---|---|
| Watch marking, dated logging (`watched_at`), bulk show / season marks, watch deletion, history timeline | [notes/watches.md](notes/watches.md) | D-009, D-012, D-038 | `watches`, `history`, `common/status.go`; `WatchLogDialog.svelte`, `HistoryTimeline.svelte` |
| Up Next (read-only cards linking to the episode) | [notes/up-next.md](notes/up-next.md) | D-012 | `upnext` |
| Owned copies, Jellyfin library scan | [notes/copies-and-jellyfin.md](notes/copies-and-jellyfin.md) | D-021, D-033 | `copies`, `jellyfin`, `common/service_jellyfin.go`; `WatchNowSection`, `JellyfinPage.svelte` |
| Where to watch (streaming providers), the `ShowDetails` one-gate rule | [notes/streaming-and-show-details.md](notes/streaming-and-show-details.md) | D-022, D-015 | `details`, `seasonRenderState` |
| Drop / un-drop a show | [notes/drop.md](notes/drop.md) | D-010 | `common/status.go`, `DroppedNotice.svelte` |
| Ticket Box restore; the Backup & restore page (the backup file's download and restore on the web) | [notes/ticket-box-restore.md](notes/ticket-box-restore.md) | D-023, D-043 | `restore`, `devicesync` (`GET /video/backup`); `RestorePage`, `RestoreFilePage` |
| Per-season progress, episode-rating average | [notes/season-progress.md](notes/season-progress.md) | D-020 | `common/store_shows.go`, `EpisodeAverage.svelte` |
| Similar titles | [notes/similar.md](notes/similar.md) | D-024 | `common/service_similar.go`, `SimilarRow.svelte` |
| Scheduled TMDB refresh, status sweep | [notes/refresh.md](notes/refresh.md) | D-006, D-025 | `refresh` |
| Upcoming calendar | [notes/upcoming.md](notes/upcoming.md) | D-026 | `upcoming`; `UpcomingPage`, `UpcomingCard`, `upcoming.js` |
| Per-user time zones | [notes/time-zones.md](notes/time-zones.md) | D-038 | `common/service_zone.go`, `server/tz`, `src/lib/time.js` |
| Person page | [notes/people.md](notes/people.md) | D-027 | `people`, `common/store_library_flags.go`; `PersonDetailsPage`, `CreditCard` |
| Matching watchlists | [notes/matching.md](notes/matching.md) | D-028 | `lists`, auth's consent route |
| TMDB account link, outbox worker, setup pull / push | [notes/tmdb-account.md](notes/tmdb-account.md) | D-029, D-036 | `tmdbaccount`, `common/store_tmdb_sync.go`; `TMDBAccountPage.svelte` |
| Watchlist page, favorites, Lists hub, Dropped list, custom lists | [notes/lists.md](notes/lists.md) | D-011, D-030, D-048 | `lists`, `common/*_custom_lists.go`; `WatchlistPage`, `FavoritesPage`, `ListsPage`, `DroppedPage`, `CustomListPage`, `AddToListDialog` |
| Trending and Discover | [notes/trending-discover.md](notes/trending-discover.md) | D-034 | `discover`; `TrendingPage.svelte` |
| For you (ranked recommendations from your own titles) | [notes/for-you.md](notes/for-you.md) | D-046 | `discover` (`service_foryou.go`, `store_foryou.go`); `TrendingPage.svelte`, `CreditCard.svelte` |
| Statistics | [notes/stats.md](notes/stats.md) | D-039 | `stats`; `StatsPage.svelte` |
| IMDb scores (web) | [notes/imdb.md](notes/imdb.md) | D-042 | `imdb`; `ImdbScore.svelte` |
| Delete data (the library, or everything) | [notes/delete-data.md](notes/delete-data.md) | D-044 | `erase`, `common/store_library.go`; `DeleteDataPage.svelte` |
| Trakt export restore (the zip, the two modes, hidden → dropped) | [notes/trakt-restore.md](notes/trakt-restore.md) | D-045 | `restore` (`service_trakt*.go`), `common/store_library.go`; `RestoreFilePage.svelte`; Android `TraktExport.kt` |

The Android app and the linked-device protocol (snapshot, command batch, configuration read,
tokens, pairing, backup importer) are in the `android-and-sync` skill.
