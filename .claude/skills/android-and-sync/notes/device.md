# What the Android app has built (phase 1, device side of pairing)

The Up Next / status / aired / upcoming / stats rules exist in
Go **and** Kotlin and are held together by shared JSON fixtures both test suites run: change a
rule on one side, change the fixture and the other side. **No background work, notifications or
widgets; no games; no Jellyfin or matching screens.** **The catalog refresh runs in the
foreground** (`data/CatalogRefresher.kt`, started and stopped by `MainActivity.onStart` /
`onStop`): D-025's two classes picked by `domain/CatalogRefresh.kt` from each row's `fetched_at`,
ticked on coming on screen and every six hours while there — the aired-since arm included, in the
user's zone — each tick ending with the local status sweep — it is what returns a finished show to Up Next when a new season is announced. **Up Next has a pull-to-refresh** (`VideoRepository.refreshUpNext`): user-triggered, foreground only, it re-fetches every listed show whatever its age plus the season of each card's episode — closed or not, because the card's TMDB score is read from that season's body. **The show page has one too** (`VideoRepository.refreshShowFully`): the root and EVERY season, closed ones and Specials included, so the show's, the seasons' and the episodes' TMDB scores all move; an untracked show re-fetches its live preview and still stores nothing. **Settings is built** (`ui/settings/`, drawer
entry "Settings"): About (the app's Data Sources: logo and version, the story, where the data lives, community links, and the one home of the TMDB notice), the time zone and the where-to-watch country (a `settings` table;
`domain/UserZone.kt`'s `UserZone` and `WatchRegion` are the ONE place the rest of the app reads
them — never `ZoneId.systemDefault()` or the `WATCH_REGION` default directly), with Users and Log
out listed and disabled until linking exists. **IMDb scores are built** (D-041, `ui/settings/ImdbRatingsScreen.kt`, Settings entry
"IMDb ratings"): the app's one call to a service other than TMDB, and only with an OMDb key **the
user supplies** (a linked app will use its server's key first, D-040) — kept encrypted outside Room in `data/omdb/OmdbKeyStore.kt` (the
`TmdbSessionStore` pattern: never logged, never in a backup). `ImdbRepository.slot` feeds the
movie, show and episode pages' `RatingsSection(imdb = …)`; **null hides the stack** (no key, or no
IMDb id). A score is fetched **only while its page is on screen** and cached one day in
`imdb_ratings` (Room v2, `MIGRATION_1_2`) — never from the catalog refresh, a list or a loop, since
the free key allows 1,000 requests a day. An episode is looked up by its SHOW's IMDb id plus its
position; specials never. Removing the key empties the cache. The pure rules are `domain/Imdb.kt`
(`ImdbTest`); the disclosure is on About. The web app's IMDb scores are a different decision
with a different key model (D-042, below in "Local-first"). **The Discover page is built** (`ui/discover/`,
drawer entry "Discover"): D-034's subset — the weekly Trending list and the Popular list
(`/discover/*` by popularity, filtered by a minimum TMDB score (default 5.5), original language and genres), one
All / Movies / Shows filter over both, live on every view and never stored; the rules are
`domain/Discover.kt`, and the card is `ui/common/TitleCard.kt`, shared with Search. **The person page is built**
(`ui/person/`, route `person/{id}`): D-027 on the device — every cast and guest-star card whose
`CastMember.tmdbId` is non-null opens it; live on every view and never stored, the rules are
`domain/Person.kt` (a port of the server's `features/video/people`; change one, change the other),
its credits are `TitleCard`s marked from `VideoRepository.observeAllLibraryMarks`, and a season
body compacted before the person ids were kept reads as incomplete and refetches once
(`seasonSnapshotIncomplete`). **The Stats page is built** (`ui/stats/`, drawer entry "Stats"): D-039 on
the device — every section of the web page, for all time or one year in the user's zone, folded by
`computeStats` in `domain/Stats.kt` (a port of the server's `features/video/stats`; change one,
change the other and `fixtures/video-rules/stats.json`) from `VideoRepository.observeStats`' whole
read of the log and the ratings — live, never stored, never a provider call; its charts are drawn
in Compose (no chart dependency) and `domain/StatsLabels.kt` holds the web page's copy. **The Upcoming page is built** (`ui/upcoming/`, drawer entry "Upcoming"): D-026 on the device —
`VideoRepository.observeUpcoming` reads the window's rows live and `domain/Upcoming.kt` decides
them (`upcomingEntries` is the server's selection and order, `buildUpcomingCards` the web's fold;
change one, change the other and `fixtures/video-rules/upcoming.json`). **The Lists hub is built** (`ui/lists/`, drawer
entry "Lists"): one poster-fan card per list — Watchlist, Favorites, Dropped — and one page per list,
each list read whole from Room and ordered and filtered in Kotlin by `domain/ListOrder.kt`
(`orderList` is the server's list ordering; `summarize` its hub counts, plus the newest five POSTERS for the card's fan — deliberately not the web hub's backdrop pick). **The TMDB account link and the Ticket Box restore
run on the device** (D-040, reversed on request): `data/tmdbaccount/` ports D-029 / D-036 — a
TMDB-addressed outbox filled by `VideoRepository.mirror` inside each write's transaction and sent
only while the app is on screen, the setup's pull through the no-enqueue `pull*` methods, and the
session id kept OUT of Room in `TmdbSessionStore` (encrypted, no-backup storage; never logged) —
and `data/RestoreRepository.kt` ports D-023 over the pure rules in `domain/TicketBoxDump.kt` and
`domain/RestorePlan.kt`. **An import is the one write that does not mirror on its own**: the
restore confirm asks "Also send to my TMDB account" per kind (Ratings / Watchlist / Favorites,
unticked, only with a working set-up link and only for kinds the file holds), the answer travels
as `domain/TmdbSync.kt`'s `ImportToTmdb` through `RestoreRepository.start` → `runRestore` →
`RestoreWrites`, and a ticked kind queues only what the import adds or updates — with
`enqueue(force = true)`, so like the setup's Push it ignores that kind's switch but not the link
guard — and **never a `SYNC_DELETE`**, even where an exact restore removes the row locally. Their shared cases are `tmdb-sync.json` and `ticket-box-restore.json`. **The app's own backup file is built** (D-040): `domain/Backup.kt` is the format
(`sofalog-backup`, version 1 — history, ratings, watchlist, favorites, dropped shows and copies,
grouped per title, TMDB-addressed, never the settings or the TMDB link) with its reader and
`validateSofalogBackup`, and `data/BackupRepository.kt` writes it to a picked document or, for
the share sheet, to `cacheDir/backups` behind the manifest's `FileProvider`. Restoring one is the
Ticket Box run (`RestoreRepository`, `RestoreSource.SOFALOG`) with every group **exact**: a title
in the file is replaced by the file's state, what the file lacks is removed, and a title the file
does not name is untouched — keep `exact = false` meaning today's Ticket Box semantics.

**Phase 1's first slice is built** (Room database, TMDB client, Up Next,
search, movie/show/season/episode pages, marking and bulk marking, watch removal; the movie and show
pages are at parity with the web's — rating, watchlist, favorite, copies, streaming, cast, media,
similar, and for a show the season grid, drop / un-drop and the bulk mark's rewatch and
`watched_at` modes — off the stored TMDB body, `domain/MovieSnapshot.kt` and
`domain/ShowSnapshot.kt`, both built from the shared sections in `ui/details/parts/`; the season
page is at parity too — episode grid, season-wide bulk mark, per-season copies, cast and scores
off the season's own compacted body, `domain/SeasonSnapshot.kt` — and so is the episode page,
which reads that same season body (regulars, guest stars, score and votes) and never fetches an
episode of its own: its still is the hero, its copies and streaming are the season's and the
show's, read-only, and it rates and logs the episode itself); what is and is not
there yet is listed in `androidApp/README.md`. The shared cases live in `fixtures/video-rules/`
and are run by `RuleFixturesTest` (Kotlin) and by `status_fixtures_test.go` /
`upnext/fixtures_test.go` (Go); the Stats cases by `StatsFixturesTest` and
`stats/stats_fixtures_test.go`. The TMDB key comes from `tmdb.apiKey` in the gitignored
`androidApp/local.properties`. Adding a Gradle dependency requires
asking first, like a Go module or an npm package.

On the
device: `domain/ServerLink.kt` (address normalising, the page URL, PKCE, the return's decision,
the configuration's parser — `ServerLinkTest` runs `sync-config.json`), `data/server/`
(`ServerLinkStore` — the `TmdbSessionStore` pattern, encrypted and no-backup; `ServerClient`;
`ServerLinkService`) and `ui/settings/ServerScreen.kt` (Settings → "Server"). Four things hold
the device's half: **`ServerClient` follows no redirect** — followed, a 301 turns the code
exchange into a GET and an http → https hop loses the `Authorization` header, so a redirect is
reported as a wrong address (`REDIRECTED`), never as a refusal or a revoked phone; **a redemption
that got no answer keeps the pending attempt** (the code is unspent; only an answer from the
server ends it — or a certificate the app does not trust, `CERTIFICATE`, which no retry would get past); **an attempt cancelled or replaced while its code was being exchanged does not
link** — the token just minted is revoked; and **"Open the browser again" starts an attempt past
`PAIRING_TTL` over** rather than reopening a page whose return would be refused. **Pairing by
hand is the same screen's other mode**: the address plus the access code from the Devices page
(`normalizeAccessCode`, `ServerLinkService.linkByHand`), tried against the configuration read and
stored only once the server accepts it; the device name is the one given on the web, so the app
holds none. Being linked changes nothing else in the app yet.
