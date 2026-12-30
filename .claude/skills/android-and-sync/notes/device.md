# What the Android app has built (phase 1, and phase 3: pairing, the outbox with its push, the snapshot pull, the first link's upload, the configuration applied, restores on the server, the TMDB screen's server link and the Jellyfin-owned copy kind)

The Up Next / status / aired / upcoming / stats rules exist in
Go **and** Kotlin and are held together by shared JSON fixtures both test suites run: change a
rule on one side, change the fixture and the other side. **No background work, notifications or
widgets; no games; no Jellyfin or matching screens.** **The catalog refresh runs in the
foreground** (`data/CatalogRefresher.kt`, started and stopped by `MainActivity.onStart` /
`onStop`): D-025's two classes picked by `domain/CatalogRefresh.kt` from each row's `fetched_at`,
ticked on coming on screen and every six hours while there — the aired-since arm included, in the
user's zone — each tick ending with the local status sweep — it is what returns a finished show to Up Next when a new season is announced. **An Up Next card's tap opens the episode; a long press opens the mark sheet** (`UpNextScreen.kt`,
`combinedClickable`): "Mark as watched" swaps in `WatchLogForm`, beside a placeholder "Check in".
The long press is a **requirement** of the app, and it differs on purpose from the SPA, whose Up Next
page is read-only (desktop-first, no long press) — never remove it to match the web. **Up Next has a pull-to-refresh** (`VideoRepository.refreshUpNext`): user-triggered, foreground only, it re-fetches every listed show whatever its age plus the season of each card's episode — closed or not, because the card's TMDB score is read from that season's body. **The show page has one too** (`VideoRepository.refreshShowFully`): the root and EVERY season, closed ones and Specials included, so the show's, the seasons' and the episodes' TMDB scores all move; an untracked show re-fetches its live preview and still stores nothing. **Settings is built** (`ui/settings/`, drawer
entry "Settings"): About (the app's Data Sources: logo and version, the story, where the data lives, community links, and the one home of the TMDB notice), the time zone and the where-to-watch country (a `settings` table;
`domain/UserZone.kt`'s `UserZone` and `WatchRegion` are the ONE place the rest of the app reads
them — never `ZoneId.systemDefault()` or the `WATCH_REGION` default directly), and **no Log out entry** —
unlinking is only the Server page's Unlink button and its private `UnlinkSheet` confirm
(`ui/settings/ServerScreen.kt`), ending in `ServerLinkService.unlink`; the Settings Server card's
description says so while linked. There
is **no Users card**: a device token is refused on every `/auth/` route (D-040), so it could never
work on a phone. **The TMDB account, IMDb ratings and the TMDB key share one Settings entry, "External services"**
(`ui/settings/ExternalServicesScreen.kt`, route `settings/services`): a hub with the three cards and
their state badges; the Settings card itself badges only a broken TMDB link. **IMDb scores are built** (D-041, `ui/settings/ImdbRatingsScreen.kt`, External services entry
"IMDb ratings"): the app's one call to a service other than TMDB, and only with an OMDb key **the
user supplies** (a linked app with no key is offered its server's and, on a yes, saves it as
its own — D-040, below under "the configuration applied") — kept encrypted outside Room in `data/SecretKeyStore.kt` (the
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
All / Movies / Shows filter over both, live on every view and never stored — plus a third tab,
**For you** (D-046), the opposite: ranked on the device out of the stored recommendations by
`rankForYou` in `domain/ForYou.kt` (a port of the server's; change one, change the other and
`fixtures/video-rules/for-you.json`), read live from Room by `VideoRepository.observeForYou`, the
whole list at once with no Load more, `DiscoverViewModel.load` returning early for it; the rules are
`domain/Discover.kt`, and the card is `ui/common/TitleCard.kt`, shared with Search. Its watched tab is
"started and not dropped" for a show, read off the state row (`SHOW_MARKS` in `VideoDao.kt`: a
non-dropped status exists exactly while the show has an episode watch, so no walk of the watch log
per show); `LibraryMark.finished` (status `watched`; a movie's equals `watched`) picks its colour —
`WatchedItemColor` when finished, `StartedItemColor` (the Airs amber) labelled "Partly watched"
when only started, matching the SPA's yellow tab. **The person page is built**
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
in Compose (no chart dependency) and `domain/StatsLabels.kt` holds the web page's copy. For all time the two month charts fold every year into the calendar month and a per-year chart follows each (`calendarMonths` / `years`, null in a year — the `video-features` stats notes); `StatsBarChart` draws a label only where it fits, so a long run of years never overlaps. **The Upcoming page is built** (`ui/upcoming/`, drawer entry "Upcoming"): D-026 on the device —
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
unticked, only with a working set-up link, never while linked to a server, and only for kinds the
file holds), the answer travels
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
show's, read-only, and it rates and logs the episode itself). **The user's rating is the third
score of the Ratings row, and the page never takes a touch that writes it**: `RatingsSection`
draws `YourScore` — the provider stack's shape under `AppLogo`, with no tile or accent colour: its
"Rate ›" / "Change ›" caption is what marks it as pressable — beside TMDB's and IMDb's, only where `onRate` is set (not on a
season). The stack opens `ui/common/RateSheet.kt`: `RatingBar(clearable = false)`, then Save, and
Remove rating when one exists; nothing is written before one of the two. `RatingBar` answers the
first touch, so it sits only behind a confirm button (the rate sheet, `WatchLogForm`) — never
put it back in a scrolling page, where a scroll rates. Stats' "Waiting for your rating" uses the
same sheet. What is and is not
there yet is listed in `androidApp/README.md`. The shared cases live in `fixtures/video-rules/`
and are run by `RuleFixturesTest` (Kotlin) and by `status_fixtures_test.go` /
`upnext/fixtures_test.go` (Go); the Stats cases by `StatsFixturesTest` and
`stats/stats_fixtures_test.go`. **The TMDB key** (D-047) is resolved per request by
`data/tmdb/TmdbKeys.kt`: the user's own (`SecretKeyStore.tmdb`, saved on
`ui/settings/TmdbKeyScreen.kt`, checked once with `TmdbClient.checkKey`), else the build's
`BuildConfig.TMDB_API_KEY` — `tmdb.apiKey` in the gitignored `androidApp/local.properties`, then
`SOFALOG_TMDB_API_KEY`, then the committed, public `sofalog.publicTmdbApiKey` in
`gradle.properties`. A refused own key never falls back silently. `SecretKeyStore`'s file names and
keystore aliases are on users' phones: never rename them. The pure rules are `domain/ApiKey.kt`
(`ApiKeyTest`). Adding a Gradle dependency requires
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
holds none.

**The outbox and its push are built** (phase 3's second piece). Five things hold them:

- **The link has a shadow in the database**: the `settings` row `server_linked`
  (`SETTING_SERVER_LINKED`), because the link itself lives outside Room (`ServerLinkStore`) and
  the guards must run in the write's own transaction. `ServerSyncService.linked` writes it — and
  in the same transaction empties the device's TMDB outbox — when pairing (browser or by hand)
  stores a link; `unlinked` clears it with the queue; `reconcile` puts it back in step at launch,
  which is how a link paired by an older build is marked. `deleteEverything` puts the row back
  after `clearAllTables`, together with the outbox rows still waiting to be pushed (one
  transaction, then a push kick): that action does not end the server link, nor drop writes
  already made under it.
- **Every user write queues its command in its own transaction** (`VideoRepository.send` →
  `ServerOutboxDao.enqueueCommand`, a no-op unless the shadow row is there; table
  `user_server_outbox`, Room v3, `MIGRATION_2_3`). The body is fixed at queue time
  (`domain/SyncCommands.kt`: `SyncCommand`, `SyncCommands` builders, `syncEnvelopeError` — the
  server's `checkEnvelope`). A bulk mark queues one `watch` per row it inserted, each with its
  own instant; a show-wide copy one `copyAdd` / `copyRemove` per non-special season; a history
  removal (one watch, a movie, an episode, a season, a show) one `watchDelete` per removed row,
  read before the delete (`targetWatches`, `episodeWatchAddresses`). `at` is the watch's
  `watched_at` for a watch and its deletion, the write's `now` for everything else; removals other
  than `watchDelete` carry none. **An import and a snapshot never queue commands** — the restore
  paths do not call `send`; while linked a file is never restored on the phone at all — it goes
  to the server's importer (see "Restores go to the server while linked" below).
- **The push** (`data/server/ServerSyncService.kt`) runs on `MainActivity.onStart` and three
  seconds after each write while on screen (`VideoRepository.onServerWrite` → `kick`), never in
  the background; one `Mutex` keeps it single and is the lock the pull's fetch shares. It sends the
  queue oldest first in requests of at most 100 (`nextPushChunk`), **skipping every title a
  previous request of the same push answered retry or unsupported** — the server holds titles
  back within one request, the device across requests. `settlePush` deletes applied, already
  applied and refused rows, keeps the rest with their reason in `last_reason`, and treats an
  unanswered id as a retry. The request and its settling run under `NonCancellable`. A push that
  gets no answer stops silently; the next write or foreground tries again.
- **The device's TMDB link is inert while linked**: `syncEnabled` / `syncLinked` carry
  `NOT EXISTS(... 'server_linked')` in SQL, `runBatch` sends nothing, `setup` answers
  `SERVER_LINKED`, and the TMDB account screen shows `ServerLinkedCard` instead of the link —
  checked before whether the phone has any TMDB key (the build's or the user's, D-047), which the
  server's link does not need.
- **The TMDB screen shows the server's link while linked.** `ServerLinkedCard` reads
  `AppSettings.serverConfig.tmdbLink` (the stored configuration read, so it holds offline) and
  `serverTmdbCard` (`domain/ServerLink.kt`) picks one of five states: UNKNOWN (no read yet), NONE
  ("link one in the web app's settings"), BROKEN, SETUP_PENDING — both name the account and
  send the user to the web — and READY, the only one that offers the three switches. A tap is
  `ServerSyncService.setTmdbSync`: a direct `PUT /video/tmdb/link/sync` (`ServerClient.setTmdbSync`),
  **never a queued command**, all three switches in the body (one left out is read as off). Its
  answer is the web's snake_case `TMDBLinkStatus`, read by `parseServerTmdbLinkStatus` into the
  configuration's `ServerTmdbLink` and written into the stored configuration in a transaction
  that checks the link (an answer for a link since replaced is dropped); a 404 reads the
  configuration again. A configuration read already out when the answer is stored must not put
  the older switches back: both writers store under `configLock`, `setTmdbSync` counts each answer
  (`tmdbLinkSets`), and a read sent before the count moved (`acceptConfig`'s `seen`) keeps the
  stored `tmdbLink` and takes the rest of its answer. The view model shows the tapped state (`serverPending`) while the request
  is out, holds it until the stored configuration carries the answer (so the switch does not
  flick back), and on a failure drops it — the switch goes back — with a sentence. The device's
  own switches are not touched and show again once unlinked. A token reaches the route because
  it is under `/api/v1/video/` (`auth.TestTokenMayReachTheDeviceRoutes`).
- **Unlinking pushes once more, then drops what is still queued**, and its message counts the
  changes the server never received. The Server screen shows what is waiting, a "Sync now" (the configuration read, a push, then a pull — coming on screen's order; without the
  read a "Couldn't reach the server" it had left stayed up after a push and pull that got through), an
  unsupported count (the server needs updating) and the last refusal's message; refusals are kept
  in memory only.

**The snapshot pull is built** (phase 3's third piece). Six things hold it:

- **Push, then pull, on every `MainActivity.onStart`** — and once at linking
  (`ServerSyncService.linked` starts it). `pull()` takes the push's `Mutex` only for the fetch
  (`ServerClient.snapshot`, `?revision=`, a 204 is null), so a push is never sent while a snapshot
  is being fetched; the apply runs outside it, one at a time (`pullBusy`), in its own job
  (`puller`) that `stop()` cancels with the push's worker. `fetch()` forgets the stored revision
  as soon as it has a snapshot to apply, before the first write, so a cut-short apply holds no
  revision and is pulled again in full. **A pull starts only between `start()` and `stop()`** (`onScreen`):
  a "Sync now" or a first-pull choice whose push outlives leaving the screen starts none. A new
  pull **joins the cancelled one** first — an apply blocked in a TMDB call ends only when the call
  returns — rather than finding `pullBusy` taken and giving up. **`linked` and `unlinked` cancel
  and join the pull in progress** before touching the outbox or the pull rows, so an apply never
  goes on writing a server's groups into a phone that is standalone, or linked elsewhere.
- **The gate: no snapshot is applied until the first pull is settled** — the `settings` row
  `server_first_pull` (`SETTING_SERVER_FIRST_PULL`), because a pull removes every title the server
  does not name and the push only carries writes made since linking. `fetch()` settles it by
  itself when `localLibrary()` is empty; otherwise it sets `awaitingFirstPull` and the Server
  screen shows `FirstPullCard` — the first link's two halves, "Send this phone's library"
  (`uploadLibrary`, below) and "Use the server's library" (`takeServerLibrary`), each behind a
  confirm. `linked` and `unlinked` clear both pull rows and the upload row (`clearPullState`); "Delete everything" clears them with every table, so
  the next pull finds an empty phone and takes the server's library back. "Delete movies and
  shows" (`deleteLibrary`) forgets the revision (`clearRevision`) in its transaction: **any local
  wipe the server knows nothing of forgets it**, or the next pull is a 204 and the phone stays
  empty.
- **The revision** is the `settings` row `server_snapshot_revision` (`SETTING_SERVER_REVISION`),
  opaque, and names only a snapshot the phone holds **exactly**: it is written only when
  `applySnapshot` reports the whole snapshot applied (`complete`), no pending command changed a
  title's target (`exact` — a command folded on top may be one the server already holds, its
  answer lost to a timeout, and a watch would then count twice), and no push settled a refusal
  during the apply (`ApplyWindow.refused`, read inside the same transaction). Otherwise it is
  **forgotten** (`clearRevision`) and the next pull fetches in full; leaving the screen mid-apply
  leaves it forgotten, because `fetch()` already cleared it before the apply's first write (a
  half-applied phone must never answer to the old revision should the server's hash return to it). **A push that settles a refusal forgets it too**, in its settle
  transaction: a refused write changes nothing on the server, so its hash does not move and only
  a full snapshot takes the write back off the phone. A title TMDB answers 404 for (or an
  episode still unplaced after its season was refetched) is reported in `pullSkipped` and does
  not hold it back.
- **The apply** (`data/server/SnapshotApply.kt`, `applySnapshot` over `SnapshotWrites`, which
  `VideoRepository` implements beside `RestoreWrites`) is the restore's run with exact groups.
  Pass one folds each title's pending commands onto its snapshot group (`domain/Snapshot.kt`:
  `foldMovie` / `foldShow`, the server's write rules in miniature — an add keeps an existing
  date, a rating overwrites, `watchDelete` removes one watch at that instant compared as an
  instant) and compares it with `localLibrary()` (`sameMovieState` / `sameShowState`, which
  ignore the display title, order, an instant's spelling and an episode's own TMDB id): a match
  opens no transaction and makes no call. Pass two writes the rest — titles on the device that the
  snapshot does not name included, as empty exact groups — each in `inTransaction`, inside which
  the commands are **read again** so a write made since the comparison is not lost.
  `snapshotMovieGroup` / `snapshotShowGroup` never refuse an instant for being ahead of the
  phone's clock: the server took it. Progress (`SnapshotProgress`) is published only for titles
  the catalog lacks, since only they cost TMDB calls.
- **A held show whose snapshot names an episode or season copy the device cannot place** has
  those seasons refetched once (`unresolvedSeasons` → `refreshShowSeasons`, the show refresh with
  `alsoSeasons`) before it is written; an outage there leaves the show untouched and the pull
  incomplete. A show the apply materialised is fetched whole and needs none.
- **An acknowledged command outlives a stale snapshot** (`ApplyWindow`): while an apply runs, the
  push hands it every command the server applied or already had — **before** the settle
  transaction deletes them, so a title is never read with its command in neither place — and the
  apply folds them in with the queue (deduplicated by id, in `seq` order) until it has written
  that title (`PendingCommands.written`). Refused commands are not kept: their correction is the
  next full snapshot, which forgetting the revision guarantees. Nothing in the apply calls `send` or mirrors to TMDB (`ImportToTmdb.NONE`).

**The first link's upload is built** (phase 3's fourth piece; `data/server/ServerSyncService.kt`,
the rules in `domain/ServerUpload.kt`). Six things hold it:

- **The file is `localLibrary()`, posted to `POST /video/sync/backup`** (`ServerClient.startBackupImport`,
  body `encodeSofalogBackup`) and polled at `GET` every two seconds (`backupImport`, a 404 is
  null) — only while on screen: `stop()` cancels the poll, `start()` resumes it whenever the
  `server_upload` row is there. The server's job is read into the device's own `RestoreJob`
  (`parseServerRestoreJob`, snake_case → the restore's types; `RestoreReport.skippedByReason` is
  the server's count by reason, empty on device runs), so the report uses the restore's labels.
- **The clocks first.** `sendLibrary` reads the configuration again and does not start while
  `uploadClockBlocks(skew)` — more than `UPLOAD_CLOCK_TOLERANCE` (ten minutes, the server's
  `backupFutureTolerance`) either way — and says which clock is ahead (`clockSkewMessage`).
  Nor while an on-device restore runs (`restoreRunning`, `RestoreRepository.isRunning`).
- **The file supersedes the commands it covers.** The import answers every command
  `import_running` until it ends, so a `watch` queued before the upload would apply after it — a
  second row, a dated watch always inserting. In one transaction with the read, the commands on
  titles the file names (`coveredCommands` over `syncTitles()`; a title the file does not name —
  every watch removed — keeps its commands) are recorded in the `settings` row `server_upload`
  (`SETTING_SERVER_UPLOAD`, a `PendingUpload`), and **the push skips them** (`sendable()` over
  `sendableDuringUpload`) while `accepted` is false — **and every later command on a covered
  title with them**: should the file prove never to have arrived, the covered ones go after all,
  and a `watchDelete` queued since must not have overtaken its `watch`. Build and POST run under the push's `lock`. On the 202 they are deleted
  (`deleteSeqs`) and the row becomes `accepted`; on an answer that refused the file the row goes
  and they are sendable again. **No answer leaves the row**: the poll decides — a job whose
  `started_at` differs from `priorJob` (the newest job before the POST, so the two clocks are
  never compared; `uploadReachedServer`) means it landed; a 404 or the old job means it did not.
  "Delete everything" keeps the row with the outbox it re-inserts (the rows keep their `seq`).
- **The report decides the gate** (`uploadVerdict`): `done` with no skip in
  `UPLOAD_RESEND_REASONS` (`movie_unavailable`, `show_unavailable`, `provider_unavailable`,
  `not_listed_yet`) clears the row and settles the first pull in one transaction, then pulls;
  any of them, a `failed` job, or a 404 after the 202 (the server restarted) clears the row and
  leaves the gate shut — the card offers "Send this phone's library again", which converges.
  Other skips (`episode_not_found`, `copy_kind_managed`, …) do not hold the pull back.
- **While the row is there no snapshot is pulled** (`fetch()` returns before the gate's
  self-settle, setting `awaitingFirstPull`), and `takeServerLibrary` does nothing: the commands it
  covers are held on its account. A tap on Send while the row is there only polls — the file is
  never sent twice on an unknown outcome.
- **The Server screen**: `FirstPullCard` shows the import's progress (`restoreProgressLine`)
  while `uploading`, otherwise both choices, the last report (`UploadReportLines`) and the
  error; once settled the report stays on `LinkedCard`. A 409 is `ServerException.Reason.CONFLICT`
  (a file import already runs for the account).

**The configuration applied is built** (phase 3's fifth piece; `data/server/ServerSyncService.kt`'s
configuration read, the rules in `domain/LinkedSettings.kt`, covered by `LinkedSettingsTest`).
Five things hold it:

- **The configuration is read on every foreground and kept.** `ServerSyncService.readConfig` runs
  first in `start()`'s worker (before the push), and from the Server screen's resume and "Check
  the connection" (`ServerLinkService.refresh` delegates to it); the upload's clock check and
  linking by hand hand their answer to `acceptConfig` too. A good answer is published on
  `ServerSyncService.config` (`ConfigRead`: answer, last error, clock skew — `ServerLinkService.status`
  combines it in) and stored as JSON in the `settings` row `server_config`
  (`SETTING_SERVER_CONFIG`) **only while the shadow row is there, checked in the write's
  transaction**; a read that comes back after an unlink or a relink (the token changed) is
  dropped. A failed read keeps the last good one. The stored copy is why the zone and the country
  hold away from the server, which is where the phone mostly is.
- **The link's settings rows belong to the link.** `server_config`, `server_zone_mode`
  (`SETTING_SERVER_ZONE_MODE`, a `ZoneMode`) and `server_omdb_asked` (`SETTING_SERVER_OMDB_ASKED`)
  are cleared by `linked` (a new link — maybe another server — asks again) and `unlinked` (the
  zone and the country go back to the phone's own), both through `clearLinkSettings`, after
  which `settingsChanged` (`VideoRepository.loadSettings`) re-reads them. "Delete everything" puts
  them back with the shadow row (`LINK_SETTINGS`).
- **`AppSettings` keeps the phone's own values and derives what runs.** `timeZone` and
  `watchRegion` stay the phone's own settings, untouched by linking; `effectiveZone` /
  `effectiveRegion` (`domain/LinkedSettings.kt`) are what `applySettings` puts in `UserZone` and
  `WatchRegion`. **The zone is the server's only while linked, `ZoneMode.SERVER` was chosen and
  the phone knows the name** — an unanswered question keeps the phone's own, so linking moves no
  day by itself. **The country is the server's whenever linked with a configuration read**
  (`serverRegionApplies`); a tracked title then refetches its listing on its next view, as after
  an edit on the phone. Settings → Account shows the two zone choices as radio rows (the server's
  read-only, "set in the web app"; the phone's own with its picker) and the country read-only.
- **The first link's questions** (`linkQuestions`): asked on the Server screen in
  `LinkQuestionsCard`, above the upload/discard card and independent of it — a phone with an
  empty library settles its first pull by itself but is still asked. Only once a configuration
  is stored, since the zone question names the server's zone. The zone question is open while
  `server_zone_mode` is absent (`VideoRepository.setServerZoneMode`, refused unless linked); the
  OMDb question while `serverOmdbKeyOffered` (linked, `omdbAvailable`, no key on the phone) and
  `server_omdb_asked` is absent — "Not now" and a saved key both write it
  (`markServerOmdbAsked`).
- **The server's OMDb key is offered, never imposed.** `ServerLinkService.useServerOmdbKey` reads
  `GET /video/sync/omdb-key` (`ServerClient.omdbKey`, a 404 is null) under the link's lock, then
  hands it to `ImdbRepository.saveKey` — the typed key's path: checked with OMDb once, saved
  encrypted in `SecretKeyStore.omdb`, masked, removable — outside the lock. The key is never logged,
  never in a message, never in Room. Settings → External services → IMDb ratings offers it too
  (`ImdbRatingsViewModel.serverKeyOffered`, false until both flows have answered so it never
  flashes over a saved key), whatever the first link's answer was. Unlinking leaves it.

**Restores go to the server while linked** (phase 3's sixth piece; `ServerSyncService.restoreOnServer`,
the rules in `domain/ServerRestore.kt`, covered by `ServerRestoreTest`). Six things hold it:

- **Linked, a file is never restored on the phone**: the next snapshot would undo it.
  `RestoreRepository.start` refuses while `linked()` (the link store holds a token) and the page
  calls `handOver()` instead, which gives up the ready file's **bytes as read** (`heldBytes`, kept
  only for a file that parsed) and its `RestoreSource`. The phone still parses and validates the
  file, for the preview's counts; the server's importer reads the same bytes, so one file gives
  one result. A Ticket Box export goes to `POST /video/restore/ticket-box` (the web's route, job
  `kind` `ticket_box`), the app's backup file to `POST /video/sync/backup` (`sofalog_backup`), a
  Trakt export archive to `POST /video/restore/trakt?mode=merge|overwrite` (`trakt`, the body
  `application/zip`; `restoreOnServer(kind, file, overwrite)` carries the page's answer) —
  `ServerClient.startImport` / `importJob` over `ServerRestoreKind`; `parseServerRestoreJob` takes
  the expected kind. Creating a backup stays available.
- **When it may start** (`serverRestoreBlock`, in this order): linked; no first-link upload in
  flight; the first pull settled (`FIRST_PULL_UNSETTLED` points to Settings → Server, and the page's
  `OnServerCard` says so before a file is picked); no restore already followed; no restore running
  on the phone. Refused, the sentence is `serverRestoreBlockMessage`.
- **The push goes first, under the same lock as the POST** (`pushLocked`, which now reports whether
  every request was answered): every write made before the restore reaches the server before it,
  as a restore on the phone applies on top of what is there. An unanswered push means the restore
  does not start, and the page gives the push's own reason (`restoreErrorMessage` over the
  `lastError` it left — a revoked token says "Unlink and pair again", not "couldn't reach"). What the push leaves queued (unknown to the server, or answered retry) goes after
  the import, as it would have anyway; a write made while the import runs is answered
  `import_running` and stays queued. **Unlike the first-link upload, no command is held back**: the
  file is not the phone's library, so it does not carry them. The backup file also gets the upload's
  clock check (`uploadClockBlocks`); a Ticket Box file, stamped by another app, does not.
- **The `server_restore` row** (`SETTING_SERVER_RESTORE`, a `PendingServerRestore`: kind,
  `priorJob`, `accepted`) is written before the POST, so the poll resumes after the process dies
  (`start()` polls when it is there) and an unanswered POST is never sent again blind —
  `serverRestoreReached` compares `started_at` with the job seen before the POST, as the upload
  does. `clearPullState` clears it with the link; "Delete everything" puts it back.
- **While the row is there no snapshot is pulled** (`fetch()` returns first): the snapshot would be
  half the file's. **The job's end is followed by a pull whatever the report says** — the phone holds
  only the server's state and what it pushed, so nothing the server skipped is lost by pulling.
  That pull is `restartPull`, not `startPull`: a pull still applying fetched before the restore
  (its row made every later fetch return first), so it is cancelled — it stops between two titles,
  as on `stop` — and a fresh one fetches; `startPull` would see it active and drop the request.
  A 404 after the server took the file (it restarted) clears the row, says the same file again is
  safe, and pulls what was written.
- **The page** (`RestoreFlow`): linked, a restore under way, its report or why it failed
  (`ServerRestoreStatus.active`) replaces the picker on both restore pages, as a phone job does;
  the report uses the restore's labels, has no Stop (the server's job cannot be stopped from here)
  and says the app may be left; "Import another file" / "Back" calls `dismissServerRestore`.
  The confirm names the server and never asks "Also send to my TMDB account" — the server mirrors
  under its own switches. `ServerRestoreStatus` is in memory; `sent` tells "not finished" from
  "not started" when only an error is known.

**The Jellyfin-owned copy kind is built** (phase 3's eighth and last piece; the rule is
`domain/LinkedSettings.kt`'s `jellyfinManaged`, covered by `LinkedSettingsTest`). While the
server's Jellyfin scan owns the `jellyfin` kind (D-033 — the configuration read's
`jellyfinSynced`), the server refuses that kind's `copyAdd` / `copyRemove` and its snapshot leaves
it out, and the scan's own answer (`jellyfin_library`) is never sent to a device. Three things hold
it:

- **The tile is hidden, not shown read-only.** The phone never learns which titles the scan found,
  so a dark tile would read "not on Jellyfin" for a title the web shows lit. `WatchNowSection`
  (`ui/details/parts/DetailSections.kt`) — the one place the movie, show, season and episode pages
  draw their tiles — keeps only `AppSettings.settableCopyKinds`, read from the stored settings, so
  it holds offline. Its first frame starts from `VideoRepository.loadedSettings` (what
  `loadSettings` last read — at startup and on every link-owned change), never from every kind:
  the section is a lazy item that recomposes from that initial value each time it scrolls back
  into view, so starting from `CopyKind.entries` drew the tile and took it back a frame later. The show page's per-kind coverage is per tile, so it needs nothing more.
- **"Your copies" can be turned off, on the phone only** (Settings → Account, a switch, on by
  default; the web has none and must not gain one). The `settings` row `copies_hidden`
  (`SETTING_COPIES_HIDDEN`, absent = shown) becomes `AppSettings.showCopies`, set by
  `VideoRepository.setShowCopies`. It is read in ONE place, `WatchNowSection`, which then draws
  streaming alone — and nothing at all where the page has no streaming listing. It is display
  only: copies stay stored, in the backup file, in the snapshot and the first link's upload, and
  no copy write is refused. The row is the phone's, not the link's (not in `LINK_SETTINGS`), so
  linking and unlinking leave it and "Delete everything" resets it to shown. The Account page's
  first frame starts from `loadedSettings`, so the switch is never drawn on and then taken back.
- **Managed means linked with a stored configuration that says so** (`AppSettings.jellyfinManaged`).
  No configuration read yet is not managed: a write then is refused by the server, settled like any
  refusal, and undone by the next pull.
- **The copy writes do nothing for a managed kind** (`VideoRepository.copyKindManaged`, first in
  `setMovieCopy`, `setShowCopy` and `setSeasonCopy`): checked before anything is tracked, as the
  server refuses the command before it looks the title up — a tap the page had not yet redrawn
  away. Hand-set `jellyfin` rows already on the phone go with the next pull (the snapshot does not
  name them); commands queued before the flag turned on are refused and settled. A first-link
  upload's `copy_kind_managed` skip does not make the upload incomplete. Unlinking brings the tile
  back as an ordinary hand-set kind, with no Jellyfin copies left on the phone.

**The Trakt export restore is built** (D-045; `domain/TraktExport.kt`, `TraktRestoreTest` over
`fixtures/video-rules/trakt-restore.json`, the server's notes in the `video-features` skill's
`trakt-restore.md`). What is the device's own:

- **`openTraktArchive(bytes, budget)`** unzips with `java.util.zip.ZipInputStream` (no Gradle
  dependency): the `PK` signature decides `not_zip`, entries are matched by bare name, the first
  of a name wins, recognised files count against `TRAKT_MAX_UNZIPPED_BYTES`, everything else is
  read past and dropped (bounded too). Then `readTraktExport` → `validateTraktExport`, the Go
  rules line for line. The decode is lenient (`ignoreUnknownKeys`), and a `null` list or entry
  reads as the server reads it — empty, or an entry with nothing in it. Entries are counted
  **before** each is decoded (`CountedEntry` wraps the element serializer; `TRAKT_MAX_RECORDS`,
  500,000 across every file, the server's number): one more is `too_large`, and the page is not
  decoded past it.
- **Groups are `exact` with `keepCopies`** — `VideoRepository`'s exact writes skip the copies
  delete for them — and carry the file's `title`, which `MovieGroup.skips` / `ShowGroup.skips`
  put on a whole-group refusal. The app stores no watch type, so `action` is validated and dropped.
- **`RestoreSource.TRAKT`**; `RestoreState.Ready` gained `account`, `movies`, `shows`, `skipped`,
  counted from the PLAN (`RestorePlan.traktSummary`), as the server's preview counts the same
  file. `RestoreState.Active` now carries its `source`, so the report's counters follow the file
  that is running and not the page that shows it.
- **Overwrite**: `RestoreRepository.start(toTmdb, overwrite = true)` is refused for any other
  source and for a plan with no group, and runs `RestoreWrites.deleteLibraryForRestore` (→
  `VideoRepository.deleteLibrary`, Delete data's own) as `runRestore`'s `before`, inside the
  run's guard: a delete that throws ends the job failed with nothing written. On the device that
  delete also drops the stored titles, so every title is fetched again.
- **The page** is `TraktRestoreScreen` over `RestoreFlow` (`modes = true`, zip mime types,
  `goLabel` "Restore"): `TraktStory`, `TraktStepsCard` (the seven steps and a button to
  `trakt.tv/settings/data`), `TraktImportedCard`, then the picked file's facts,
  `RestoreModeCard` (two radio rows; the destructive one disabled for an export that names no
  title) and a confirm whose title, text and button follow the answer. The card on Backup &
  Restore wears Trakt's own mark (`R.drawable.trakt_logo`: bundled, flat purple, the web's
  `trakt.svg` as a vector drawable). All three restore cards, and the two story headers ("From Trakt / Ticket Box to Sofalog"), show
  logos bare, with no tinted disc: `Mark` for Trakt's and Ticket Box's drawables, `SofalogMark`
  for the app's own, which is `AppLogo` (the launcher tile) — there is no separate tile-less
  sofalog drawable on the device any more.
- **Linked**, the bytes are handed over as for the other files and no clock check runs (the
  instants are Trakt's, not the phone's). A server from before the route answers 404, which the
  page reports as "Is it up to date?".

**Smaller rules of the app, kept from SPEC D-040 / D-041 / D-047:**

- **What needs the internet**: Search, Discover, Trending, person pages and the first view of an
  untracked title — everything else is computed from Room. **Artwork comes from TMDB's image
  CDN into the app's own cache** (Coil): a tracked item's posters are kept, the rest fetched on
  demand; the app never reads `data/assets` from a server, and the server's snapshots of catalog
  data are never served to it, linked or not.
- **The catalog refresh's classes** (`domain/CatalogRefresh.kt`): active, 7 days
  (`ACTIVE_REFRESH_INTERVAL`) — anything on the watchlist or a favorite, plus followed shows
  still in production; archive, 90 days (`ARCHIVE_REFRESH_INTERVAL`) — watched movies and
  followed shows that ended. The tick's period is `CatalogRefresher.PERIOD` (six hours). All
  three are constants, not settings.
- **Standalone settings**: the zone follows the device until the user picks one; the
  where-to-watch country defaults to `RO`, and changing it costs each tracked title one refetch
  on its next view, by the stored body's `sofalog_region` marker (`REGION_MARKER`).
- **Pairing**: the Server screen takes the address and a name for the phone; the verifier, the
  state and the token are kept encrypted in no-backup storage, never logged. `PAIRING_TTL` is
  thirty minutes. The `http://` confirm is shown once, before the browser opens; declining links
  nothing, and `https://` shows none. With single sign-on the typed address must be `BASE_URL`'s
  (the one the provider returns to), or the sign-in's flow cookie is on the wrong host. The
  clock warning is for a difference of more than three minutes.
- **Unlinking** calls `DELETE /api/v1/token`; a 401 there reads as "already gone". With the
  server unreachable the app forgets the token anyway and says the device is still listed on the
  web's Devices page, to be revoked there. The local copy is kept and the app goes on standalone.
- **A refused command** is dropped and the user told; the next pull corrects what the screen
  showed optimistically. An unsupported one stays queued.
- **The device's TMDB account link** differs from the server's in three ways: the approval
  returns through `sofalog://tmdb-link` (no callback route), with the pending token persisted in
  `TmdbSessionStore` and the exchange retried when the app comes back on screen, because a
  browser may not follow a custom scheme; the outbox is TMDB-addressed (a movie's or show's id,
  plus a position for an episode); and the setup's import dies with the process — its end is
  what marks the setup done, so one cut short is offered again and converges. A library restored
  without the session id shows the link as broken and asks to link again.
- **The backup file's shape**: `"format": "sofalog-backup"`, `"schemaVersion": 2` (1 is still read; see Custom lists); `movies[]`
  each with `watches`, `rating {value, at}`, `watchlistAt`, `favoriteAt`, `copies[]`; `shows[]`
  with `rating`, `watchlistAt`, `favoriteAt`, `droppedAt`, `episodes[]` (the episode's own TMDB
  id **and** its season + number, each with `watches` and `rating`) and `seasonCopies[]` by
  season number. `title` is for a human reader and never trusted. Absent means "not there": no
  nulls, no empty lists. Writing one is a consistent read in one transaction. Reading one is a
  lenient probe of `format` and `schemaVersion`, then a strict decode. After a restore the
  show's status is rebuilt from the log by the single writer, then the file's drop is stamped
  with its own instant.
- **The on-device Ticket Box restore** keeps the server's rules: version 5 only (lenient probe,
  then strict decode), replace only for a group the file has watches for, skips reported up to
  `RESTORE_SKIP_CAP` (200), the breaker after three outages, one transaction and at most one
  recompute per group, the episode resolved by its own TMDB id first (`episodes.tmdb_id`). It
  adds **Stop** (`RestoreRepository.stop`): the job ends as cancelled and committed groups stay.
- **IMDb scores** (D-041): saving checks the key with one request — a key OMDb refuses, or one
  that could not be checked, is not saved; a key whose daily limit is spent is a working key.
  Errors carry a reason and nothing else: the key rides in OMDb's URL, so a transport error is
  never chained. A movie and a show are looked up by their own IMDb id from the stored TMDB body
  (`external_ids`). "IMDb has no score" is cached too; an outage or a spent limit stores nothing
  and the stored score keeps showing. The season page and every card show none. The cache is
  catalog data: in no backup file and no outbox, never sent to a linked server. "Delete
  everything" removes the key file and the `imdb_ratings` rows.
- **Custom lists** (D-048; the wire contract is "Custom lists on the wire" in
  `server-snapshot-and-batch.md`):
  - **Tables** (`MIGRATION_3_4`, database version 4): `user_video_lists` (`id`, unique `uid` = the
    wire id, a UUID made in `createCustomList`; `name`, `description` — `''` for none —
    `order_by`, `order_dir`, `created_at`) and `user_video_list_items` (PK `list_id`,
    `target_type`, `target_id`; `added_at`, `position`). The same migration adds
    `user_server_outbox.list_id`. `deleteLibrary()` empties both tables.
  - **Pure rules** in `domain/CustomLists.kt`: `cleanListName` / `cleanListDescription` /
    `validListId`, `listOrderLabel`, `orderCustomList` (the server's `ORDER BY`: title case-folded
    and reversed whole; rating with unrated last both ways, ties by title ascending and never
    reversed; added by instant; custom by position then `addedAt`; every tie ends in the pair, movie before
    show, then local id), `nextListPosition` (max + 1), `reorderedPositions` (named 1..n, the rest
    n + old). `summarizeCustomList` (`ListOrder.kt`) is the hub card.
  - **Writes** (`VideoRepository`, "custom lists" section): `createCustomList`,
    `updateCustomList`, `deleteCustomList`, `setOnCustomList` (through `addToMovie` / `addToShow`,
    so an untracked title is materialised like a watchlisted one; a no-op queues nothing),
    `reorderCustomList` (drops named items that are not on the list before numbering, so the
    command's n is the device's). Each queues its command in the same transaction. Nothing
    enqueues a TMDB sync row; the refresh work list, the upcoming calendar, For you and Stats do
    not read the tables.
  - **Commands** (`SyncCommands`): `listCreate`, `listUpdate`, `listDelete`, `listAdd`
    (`position`), `listRemove`, `listReorder` (`items: [{target, tmdbId}]`). The four that name no
    title (`SyncCommand.listWide`) are filed in the outbox under `NO_TITLE` (`title_show = 0`,
    `tmdb_id = 0`) with `list_id`; `listAdd` / `listRemove` under their title, also with
    `list_id`. A hold is a `SyncHold` — a `SyncTitle` or a `SyncList` — and `QueuedCommand.holds`
    is both of a command's. `nextPushChunk` holds transitively: a command passed over adds its own
    holds, so a held list keeps its later commands in order, and an add waiting on its list keeps
    the title's later commands behind it. `coveredCommands` (first-link upload) judges a list
    command by its title when it has one, else by its list (`SofalogBackup.syncCovers`); a
    `listDelete` is never covered.
  - **Folds** (`domain/Snapshot.kt`): `foldLists` (create of a held id and update of an unknown
    one change nothing; null — an old server — stays null) and, inside `foldMovie` / `foldShow`,
    `foldMemberships` for `listAdd` / `listRemove` on the title and `listReorder` / `listDelete`
    on any list. `PendingCommands.all()` is the flat queue; `forTitle` returns the title's
    commands with every list-wide one in queue order (`ServerOutboxDao.queueFor` reads
    `OR tmdb_id = 0`), and `SyncCommand.concerns` is that rule in Kotlin.
  - **Snapshot apply** (`applySnapshot`): the lists first — `foldLists(snapshot.lists, queue)` →
    `snapshotLists` → `writeRestoreLists(…, exact = true)` in one transaction, skipped when
    `sameLists` already holds — then each title, whose canonical form now includes its places
    (list id, `addedAt` as an instant, position). A place on a list the device will not hold is
    left out of the comparison, since the write passes it over. `snapshot.lists == null` (a
    server that predates D-048): the lists are not touched, each title's target takes the places
    the device holds, and groups are built `withLists = false` (`group.lists == null` = leave
    alone). `SYNC_PROTOCOL_VERSION` is 2.
  - **Backup file**: `BACKUP_SCHEMA_VERSION` 2, the reader takes 1..2. `buildBackup` always names
    top-level `lists` (by `createdAt`, then id; no `description` when empty) and a title's `lists`
    only when it has some (by id). `validateSofalogBackup` reads the lists first (skip kind
    `list`, type `list`: `invalid_list`, then the timestamp reasons; an id named twice is its
    last valid entry), then each title's places (`unknown_list`, `invalid_position`, timestamp;
    a repeat of one list dropped silently). `runRestore` writes `plan.lists` with
    `writeRestoreLists(…, exact = false)` before the first group; `restoreMemberships` replaces a
    title's places inside its group's transaction. A version 1 file states no places
    (`group.lists == null`), so restoring one leaves them alone — the server's `listsStated`.
  - **UI**: `ListsScreen` (cards without a glyph, "New list"), `CustomListEditor` (the one
    dialog for create and edit), `CustomListScreen` (route `lists/custom/{uid}`; header, menu,
    the arrange column with up / down — sent in ascending position order whatever the list's
    direction), `AddToListSheet` (its own view model, so a show's download outlives the sheet; it shows the
    five newest lists and a search over all of them by name — `shownLists`; the web's dialog
    shows ten),
    and `HistorySection`'s `onLists` / `listed` on the movie and show pages.
- **The TMDB key** (D-047): an empty build value is valid — the build carries no key and the app
  asks for the user's. The check on save is `GET /authentication`; a key TMDB refuses, or one
  that could not be checked, is not saved; a v3 key and a v4 read token are both accepted. When
  TMDB refuses the user's key the error says so and names the page; removing it returns to the
  built-in key. It is shown masked, is in no backup, is never sent to a linked server, and
  "Delete everything" removes it. The committed key is one made for the app alone — never the
  server's or any other private key.

## Build flavors and "Buy me a coffee" (D-049)

One flavor dimension, `distribution`, in `app/build.gradle.kts`: **`foss`** (the GitHub APK, and
what F-Droid builds: no Google dependency, ever) and **`play`** (the Google Play bundle). **The
Play Billing Library is the only Google dependency allowed, and only as `playImplementation`** —
no other Google service in either flavor — and `src/main` never imports a Google
class — what differs is one object per flavor with the same name and members,
`donate/Donations.kt` in `src/foss` and in `src/play`, and the page behind it.

Settings has a "Buy me a coffee" card (`ui/settings/SettingsScreen.kt`, above About), a donation
that unlocks nothing. **`main` knows one member, `Donations.screen`**: a composable page taking the
menu action, which `SofalogNav` registers as `settings/donate`. Each flavor has its own
`DonateScreen`. The web app has no such entry.

**Both pages are built from `src/main/…/donate/DonateParts.kt`**, which is why they look the same:
`DonateIntro` (the coffee glyph under three animated strands of steam drawn on a `Canvas`, the
title, the card that says why), `DonateSection`, `DonateRowsCard`, `DonateRow` (glyph in a tinted
disc, title, subtitle, a trailing slot), `DonateFooter`, `donateGlyph`, `OpenExternalIcon` and
`APP_NAME`. Change the look there, never in one flavor.

**The `foss` page** (`src/foss/…/donate/DonateScreen.kt`) takes no payment in the app: its
"Support" section is two rows that open in the browser, `SupportLink.KO_FI`
(`ko-fi.com/bmihai`) and `SupportLink.GITHUB_SPONSORS` (`github.com/sponsors/Mihai-B`) — the same
two accounts as `.github/FUNDING.yml`; change one, change the other. Each row carries the
service's own mark (`SupportLogos`: Simple Icons' single-path drawings, tinted with the accent
like every other row, but with no disc behind them — `DonateRow`'s `disc = false`). Nothing is asked back and nothing is stored.

**The `play` page** (`src/play/…/donate/`), on `com.android.billingclient:billing`
(`playImplementation`; it brings its own Google transitive libraries and the
`com.android.vending.BILLING` permission, in the `play` build only):

- `DonateModel.kt` — no Google import, so `src/testPlay` runs it: `DonateProduct` (the five
  **Play Console product ids**: subscriptions `coffee_monthly_espresso`, `coffee_monthly_big`,
  `coffee_monthly_pastry`, each with one auto-renewing monthly base plan; one-time products
  `coffee_once_round`, `coffee_once_month`), `StoreState` (loading / unavailable / no response /
  empty / ready), `storeStateOf`, the page's texts.
- `DonateViewModel.kt` — the one file that imports a Google class. **Nothing is stored**: the
  options, the active subscription and a pending payment are asked from Google Play on every open
  and every resume, which is how a subscription survives a reinstall. `thanks` is set only by
  `onPurchasesUpdated` with a paid purchase, so an old purchase never brings the card back.
  **Every read settles what it finds** (`settle`): a subscription is acknowledged, a one-time
  payment **consumed** — that is what lets it be bought again, and Google Play refunds a purchase
  left unsettled for three days. A pending payment that completes while the page is closed is
  therefore settled the next time the page opens, not before: the app does no background work.
  Prices are always the store's formatted text; a subscription sells its base plan (the offer
  with no offer id) and shows its last pricing phase. There is no upgrade or downgrade: with an
  active subscription the other monthly rows are disabled (a cancelled one says they come back
  when it ends). **An unknown subscription is not "none"**: `load` reads the purchases before it
  publishes the options, and `DonateState.canSubscribe` (which `buy` also checks) keeps the
  monthly rows disabled until a subscriptions read has succeeded — a failed read says Google Play
  is unreachable and the next resume asks again — because a second subscription would be charged
  beside the first. A resume clears the in-flight spinner,
  since the purchase sheet is then closed whatever it answered.
- `DonateScreen.kt` — the page, on `SettingsPage`; failures go to its message bar. "Manage or
  cancel" and the footer link open `play.google.com/store/account/subscriptions`.
- `DonateIcons.kt` — the Material glyphs only this flavor's rows use.

No Play Store on the device (most emulators) shows the "not available" notice; the options need a
build uploaded to a Play test track, the five products created, and a licence-tester account.

Variant names carry the flavor: `assembleFossDebug`, `assembleFossRelease`, `bundlePlayRelease`;
`./gradlew test` runs both flavors' unit tests.
