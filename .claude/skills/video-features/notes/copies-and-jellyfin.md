# Owned copies and the Jellyfin library scan

**Owned copies shipped too** — pulled forward on request; they belonged to no milestone (D-021).
`user_video_copies` records which formats/services a user holds an item on (`jellyfin`, `dvd`,
`bluray`, `uhd`, `physical`, `digital`) — another independent axis like the watchlist, never a
status. Copies live **per movie and per season**: a show is never itself "owned on DVD", so the
writable targets are `movie` and `season`, and `target_type: show` on `POST /video/copies` /
`DELETE /video/copies/{target_type}/{target_id}/{kind}` is a **bulk fan-out scope** — one row per
NON-SPECIAL season, Specials managed only from their own page — with `CopyResult.created` a COUNT,
not `TrackResult`'s bool. Adding a copy is a tracking action (materialises an untracked item,
D-015) and a copy row alone is a D-008 reference — `MovieReferenced`/`ShowReferenced` carry copy
arms, the show check defensively covering the CHECK-admitted-but-unwritable `show`/`episode`
targets like the season-rating arm. The details DTOs gained `copies` (`MovieDetails`,
`SeasonDetails`, per-season on `ShowSeason` — the first per-user field on both season shapes, `[]`
on live untracked views), and `EpisodeDetails` gained **`season_copies`**: an episode is never
itself owned, so its page BORROWS the owning season's, read-only. That fetch lives in
`seasonRenderState`, which both season-shaped views share, so the two can never disagree about it.
In the SPA, `WatchNowSection`'s "Your copies" tiles stopped being a demo: every tap opens
`ChoiceDialog.svelte` (WatchLogDialog's modal mechanics, parent owns the request), the season
page gained the section (streaming half hidden), and the show page's tiles show per-kind coverage
("3 of 5 seasons") with partial coverage offering both add-remaining and remove-all. The **episode
page** has the section too, in the component's `readonly` mode — sub-label "Your copies of this
season", no `aria-pressed` (the tiles toggle nothing), and a tap opens the same dialog in its INFO
shape: no confirm, just a link to the season page and a Close. That link is why an `actions` entry
may carry an `href`, rendered as an anchor with the router action — the SPA has no programmatic
navigation anywhere. `ChoiceDialog.svelte` is named for the general contract, not for copies: it
serves a confirmation, that info panel, and the show page's partly-covered-copy fork (the one
caller that sets `secondary`). An entry's `secondary` flag —
set by the **caller**, since only the caller knows which of its actions is the lesser one — outlines
it instead of filling it, so a fork reads as a choice rather than two equal commands.

**The Jellyfin library scan shipped too** — pulled forward on request; it belonged to no milestone
and reverses one line of D-021's "shelf label, not an integration" (D-033). When `JELLYFIN_URL` +
`JELLYFIN_API_KEY` are set (both or neither), the `jellyfin` copy kind stops being hand-set and
mirrors what the household's Jellyfin server holds. Six rules hold it:

- **The answer is stored ONCE, in the shared `jellyfin_library` table** (`target_type` movie |
  season, `target_id`, `jellyfin_id`, `seen_at`, no `user_` prefix) — a fact about the server,
  identical for every account, the `streaming` posture rather than the copies shelf. It is **not**
  a D-008 reference and **never** a `user_video_copies` row: `MovieReferenced` / `ShowReferenced`
  are unchanged.
- **The scan owns the kind while a server is configured.** `CopiesFor` / `SeasonCopiesFor` in
  `common/service_jellyfin.go` are what every details projection calls: the user's own kinds, a hand-set
  `jellyfin` row dropped, the scan's answer merged in (`MergeJellyfin` is the one rule).
  `AssertAllowedCopyKind` is a `Core` method (the copies writes and the device command batch both
  apply it, D-040) and refuses `jellyfin` with a 422 when synced, on
  add and remove, movie/season/show scopes alike. Unconfigured, nothing here runs and the label
  works exactly as before.
- **`jellyfin_synced` (bool) rides `MovieDetails`, `ShowDetails`, `SeasonDetails` and
  `EpisodeDetails`** — server config on the DTO like `streaming.region`; it is what makes the SPA
  render the tile read-only. `WatchNowSection`'s `managedKinds` prop: no `aria-pressed`, a "synced"
  caption, and a tap opens `ChoiceDialog` in its INFO shape with a link to `settings/jellyfin`.
- **A pure Jellyfin read plus a local join — never TMDB, never a tracking action.**
  `runJellyfinScan` pings, pages `/Items` for movies, series and episode FILES (`isMissing=false`,
  `Virtual` placeholders dropped), matches movies on `movies.tmdb_id` and seasons on
  `(show_tmdb_id, season_number)` through two compile-time whole-catalog maps in
  `jellyfin/store_jellyfin.go` (the `LibraryMovieFlags` pattern), and `replaceJellyfinLibrary` rewrites the
  table in ONE transaction — a failed scan leaves the previous answer standing. An untracked movie
  on the server is simply not matched until tracked ("Scan now" after tracking covers the gap), and
  a file Jellyfin never identified (no TMDB id) is invisible — there is nothing to match it on. **A season is present once ANY of its
  episodes is**, Specials included, and the row's `episodes` column counts the DISTINCT episode
  files found, surfaced as `jellyfin_episodes` (nullable) on `ShowSeason` and `SeasonDetails`.
  The pages compare it with the season's **aired** episodes (the season page's `airedEps`, the
  show page's per-season `progress.aired_total`) and pass `incompleteKinds` to
  `WatchNowSection`: a lit tile is **amber** (`--warn`) when the season is partial, or when any
  non-special season of a show is absent or partial, and the accent only when everything is
  there. The server never decides "complete" — only the client knows the aired denominator it
  already renders.
- **Scheduled and on demand.** `jellyfinRunner` on `Service` (`jellyfinLoop`, the `tmdbSyncLoop`
  shape: timer + kick, started by `Run` only when configured, nil-safe on a hand-built test
  Service); `JELLYFIN_SCAN_INTERVAL` default `6h`, `0` = button only, parsed by the refresh jobs'
  parser. `GET /video/jellyfin` (status + last report, in memory like the restore job) and
  `POST /video/jellyfin/scan` (202 with the status; 409 while running; 404 unconfigured; any
  signed-in user). The report (`JellyfinScanReport`) is what the server holds
  (`jellyfin_movies` / `jellyfin_series` / `jellyfin_episodes`), what matched (`matched_movies` /
  `matched_seasons`) and a stable `error` code. Presence, never playback — §9's scrobbling exclusion stands.
- **`provider.Jellyfin` in `server/provider/jellyfin.go`** is §5's seventh call site: the key rides
  the `Authorization: MediaBrowser Token="…"` header, never a URL; `redact` gained the
  `Token="…"` / `X-Emby-Token` arms; a 401/403 is `provider.ErrJellyfinAuth`, which deliberately
  does not wrap `ErrProviderUnavailable`.

SPA: `features/settings/JellyfinPage.svelte` (route `settings/jellyfin`, reached from a card on
`ExternalServicesPage.svelte` — no Settings entry of its own; the card badges not configured /
connected / last scan failed from the same status read): not-configured hint naming the env vars, server name, schedule, the last
report, "Scan now" with 2 s polling while scanning. `DataSourcesPage.svelte` gained a Jellyfin
article (it is where every outside connection is disclosed, even to your own hardware).
