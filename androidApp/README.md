# sofalog for Android

The Android app: a Gradle project of its own, written in Kotlin with Jetpack Compose, for Android
phones and tablets. It works on its own, and can be linked to a sofalog server through `/api/v1` —
the contract is [`api/openapi.yaml`](../api/openapi.yaml). Open **this directory** in Android Studio, not the
repository root.

**It is a plain Android app, not a Kotlin Multiplatform project.** There is no shared/common
module, no iOS or desktop target, and none is planned: code is written against the Android SDK and
AndroidX directly.

**Its scope is [`SPEC.md`](../SPEC.md) D-040**: video only, local-first with its own database and its
own TMDB access, usable standalone or linked to a server (an outbox of commands pushed each time the app
comes on screen and after each write, then the server's snapshot replacing local state). No background work, notifications or widgets.

**What exists today is the first slice of phase 1 (standalone):** Up Next, TMDB search, movie,
show, season and episode pages, tracking a show, marking movies and episodes watched (now), the whole-show
and whole-season bulk marks, removing a watch, and the About screen with the TMDB notice.
An Up Next card opens the episode page on a tap and on a long-press
opens a bottom sheet offering "Mark as watched" and "Check in" (also a placeholder: it writes
nothing). "Mark as watched" there asks for an optional rating (1–10, stored in
`user_video_ratings`) and when the watch happened: now, the release date (midnight that day in the
device's zone) or a picked date and time, never in the future.
Pulling the Up Next grid down re-fetches from TMDB every show on the page and the season of each
card's episode — closed seasons included, since the season's body is where the card's TMDB score
comes from. A failure is said once in a snackbar and the stored list stays.
Pulling the show page down re-fetches the show and every one of its seasons — closed ones and
Specials included — so TMDB's scores for the show, its seasons and its episodes are all current;
a show the library does not hold re-fetches its live preview and still stores nothing.
With nothing in progress, Up Next shows the app's mark (gently animated), a line that tells a
never-used library ("Your sofa is ready") from a caught-up one ("All caught up" — the log holds a
watch), and three cards: Search, Trending on TMDB (the Discover page) and Settings.

**Settings** (`ui/settings/`, in the menu) mirrors the web app's as far as a device can. Like
every page, each one carries the menu button in its top bar; going back is the system gesture:
- **Buy me a coffee** — a donation that unlocks nothing. In the Google Play build it is a page
  backed by Google Play's billing: three monthly options and two one-time ones, priced in the Play
  Console. In the plain APK the same page has no payment in the app: its Support section links to
  Ko-fi and GitHub Sponsors, which open in the browser (SPEC D-049, [Build flavors](#build-flavors)).
- **About** — the logo and version, the story, where your data lives and the community links; the one home of the TMDB notice.
- **External services** — one entry holding the outside services you connect yourself, **IMDb
  ratings**, the **TMDB account** and the **TMDB key** (each described in this list), each card showing where it stands.
- **IMDb ratings** (under External services) — save, replace or remove your own OMDb key; with one saved the movie, show
  and episode pages show IMDb's score (SPEC D-041, below). Linked to a server that has a key, a
  phone with none is offered the server's.
- **TMDB key** (under External services) — save, replace or remove your own TMDB key, used instead
  of the one built into the app (SPEC D-047).
- **Account** — the **time zone** (follows the device until one is picked; it decides where the
  day ends and how every instant is shown) and the **where-to-watch country** (default `RO`; each
  tracked title refetches its listing once, on its next view). Both live in the `settings` table
  and are read everywhere through `domain/UserZone.kt` (`UserZone`, `WatchRegion`). While linked
  the zone may follow the server's, and the country is the server's (below).
  A **"Your copies" switch** (on by default) hides the copy tiles of the movie, show, season and
  episode pages, leaving "Watch now" with streaming alone; it is a display choice of this phone —
  the copies stay stored, in the backup file and on a linked server. The web app has no such switch.
- **TMDB account** (under External services) — link your own account through TMDB's approval page (the browser returns via
  `sofalog://tmdb-link`; if it does not, coming back to the app finishes the link), answer once
  per kind whether to Pull, Push or Skip, and choose which of ratings, watchlist and favorites are
  kept in sync, one way. Changes queue in `user_tmdb_sync` and are sent **only while the app is
  open**. An import is the exception: it sends nothing unless you say so (see Backup & Restore).
  The session id is not in the database: `TmdbSessionStore` keeps it encrypted in
  no-backup storage, so it rides no backup — and the app's own backup file leaves
  `user_tmdb_accounts` and `user_tmdb_sync` out too.
- **Backup & Restore** — two sections. *Restore backup*: import a Ticket Box version-5 export
  picked with the system file picker: a summary, a confirm, live progress, a Stop action and a
  report whose skipped entries open the title they belong to. The import runs in the app's own
  scope, so it survives leaving the page but not the app being closed; running the same file
  again converges. A **sofalog backup** — the app's own file — restores through the same page and
  the same run, with one difference: each movie and show in the file is replaced by the file's
  state (what the file lacks is removed), and titles the file does not name are left alone.
  With a linked TMDB account, the confirm for either file asks **"Also send to my TMDB
  account"** per kind — Ratings, Watchlist, Favorites, each unticked and shown only when the file
  has that kind. A ticked kind queues the ratings the import writes, or the watchlist or favorite
  entries it newly adds, once — whether or not that kind's "keep in sync" switch is on; an
  unticked kind queues nothing. An import never removes anything on TMDB, whatever it removes on
  the device. **While linked to a server, either file is restored there instead** — the server
  keeps the library, and a restore on the phone would be undone by the next snapshot: the file is
  sent as picked to the server's importer, after the queued changes, the page follows the job (it
  runs on the server, so the app may be left) and the phone takes the result with a pull. The TMDB
  question is not asked; the server sends under its own switches.
  A file downloaded from the web app (Settings → Backup & restore, D-043) is the same document
  and restores here the same way; this app's file restores on the web too.
  A **Trakt export** — the zip Trakt's own data export gives you (D-045) — restores from its own
  page, which lists the steps first: export on trakt.tv, download the zip, pick it here without
  unzipping it. It then asks how to restore: *only what is in Trakt* makes every movie and show in
  the export match Trakt and leaves the rest of the library alone (your copies included);
  *replace my whole library* deletes the library first and rebuilds it from the export. Shows
  hidden from progress on Trakt become dropped; season ratings, personal lists, comments and the
  collection are not imported. The app reads the file and never connects to Trakt.
  *Create backup* writes that file: one JSON document (`sofalog-backup-YYYY-MM-DD.json`,
  `"format": "sofalog-backup"`, version 2) with the watch history, ratings, watchlist, favorites,
  dropped shows, copies and custom lists (the lists at the top, each title's places on them with
  the title), grouped per title and TMDB-addressed. A version 1 file — one written before custom
  lists — is still read, and restoring it leaves the lists alone. **Save to device** writes it
  where the system's file picker points; **Share…** writes it to the cache and hands it to
  another app (a drive, mail, a nearby device) through a `FileProvider` read grant. The settings,
  the TMDB link and the catalog are not in it; a restore fetches each title from TMDB again. The
  format and its reader are `domain/Backup.kt`; the writer is `data/BackupRepository.kt`.
- **Delete data** — two actions, each behind a confirm and both refused while a restore or the
  TMDB setup's import is running. *Movies and shows* empties the library in one transaction
  (history, ratings, watchlist, favorites, dropped shows, copies, custom lists, the stored titles and the
  pending TMDB outbox) and keeps the settings and the TMDB link. *Everything* also unlinks the
  TMDB account, clears every table and the image cache, and lands on Up Next as on a first
  launch. Neither deletes anything on TMDB.
- There is no **Log out**: the Server page's **Unlink** removes the link to the server, behind
  one confirm. There is no **Users** page: the server refuses a device's token on every
  account route, so accounts are managed on the web.
The History page lists every watch, one card per watch (a rewatch is another card), in month
sections of the device's zone, with a movies / episodes filter, newest- or oldest-first order and
48 more per "Load more"; a card opens the movie page or the episode page. It shows the
user's rating and TMDB's score — a movie's own, an episode's out of its season's stored body. The card is the search card without its watched tab (every card here is a watch): the
watchlist and favorite tabs top-left (an episode wears its show's), the kind bottom-left. A long-press on a card offers removal, each confirmed first: that one
entry; every entry of the movie or episode (offered when there is more than one); and for an
episode, every watch of its season or of its whole show.
The movie page is the web page's, section for section: a hero over the blurred poster, outbound
links and production facts, the Ratings row — TMDB's score, IMDb's, and the user's own as a third
stack under the app's mark (its caption is the action, "Rate ›" or "Change ›"; tapping it
opens a sheet with the 1–10 bar, Save and, when rated, Remove rating — nothing is written before
one of the two, on the movie, show and episode pages alike, so a thumb scrolling past cannot rate),
owned copies and where it streams (one country, `WATCH_REGION` = RO), the history section, cast, a
media gallery (backdrops, videos, posters) and similar movies. The history section is one block: a
summary (how many watches, how long since the last), a vertical timeline newest-first — each entry
its day, its time unless it was logged "on its release date", and its age in calendar days of the
device's zone; a log of five or more folds to three behind "Show all" — and under it the
"Mark As Watched" / "Log another watch" button with the watchlist and favorite toggles. From 840dp
the summary and the buttons sit beside the timeline. The page is laid out for touch: every
choice is a bottom sheet, the gallery is a full-screen viewer you swipe and pinch, and a tap on a
timeline entry asks before removing it. Everything beyond the row's columns is parsed per view
out of the stored TMDB body (`domain/MovieSnapshot.kt`); a tracked movie refetches after 48 hours
or when its body predates a section the page reads, and keeps rendering the old one when TMDB is
down. Rating, watchlisting, favoriting and adding a copy are tracking actions — they store an
untracked movie first. A cast card is a link to the person's page whenever the stored body names
the person's TMDB id (TMDB always sends it), on all four detail pages, guest stars included.
Its app bar lies over the hero — clear at the top, solid with the title once the hero has scrolled
away — and carries the menu; leaving the page is the system back. Its right end reports the
movie's state in up to three read-only marks — ✓ watched, a bookmark for the watchlist, a heart for
favorites — each drawn only while it holds.
The show page is the movie page's twin and the web show page's, section for section: the same hero
("Created by", years, season and episode counts), links and facts (network, status, air dates,
next episode), TMDB's score beside the user's rating and their episode average, copies with
per-kind season coverage ("2 of 5 seasons" — a show is owned per season, so a show-wide add or
remove fans out over every non-special season), streaming, "Your progress" (status, aired counts,
**Drop show / Resume show**, which a show that was never started does not have), the episode watch timeline with the main button and the two
toggles, the aggregate cast, a season grid (progress, the user's average and TMDB's score on each
poster; as many columns as the window holds), media and similar shows. "Mark As Watched" opens the
bulk form: the remaining episodes or a full rewatch, watched now, at one moment, on each episode's
release date or on each season's premiere (with a fallback date for a season that has none).
Both pages are built from the same sections (`ui/details/parts/`), which take plain values rather
than a movie or a show; `domain/ShowSnapshot.kt` is the show's read of its stored body, sharing
the movie's video, image, streaming and similar-title rules. The ✓ in a show's app bar means
finished — every aired episode — not started.
The season page is the web's (`SeasonDetailsPage.svelte`) in the same sections: the hero with the
show's title above the season's (a way back to the show), a "you dropped this show" banner, TMDB's
season score beside "Your rating" — the average of the user's episode ratings, since a season is
not itself rated — this season's own copies (Specials included) and the show's streaming listing,
the episode grid (stills with ✓, the user's rating, TMDB's score and the premiere / finale marker;
two columns on a phone, as many as fit on a tablet), the season's watch history with removal and
the season-wide "Mark As Watched" (the bulk form, narrowed to the season; not offered for
Specials), and the season's cast with episode counts within it. A tap on an episode opens its
page; a long-press offers "Mark as watched" — the dated form, with a rating — as a shortcut past
it. The cast and the scores come from the season's own TMDB document (`aggregate_credits` and
`credits` appended), kept in `seasons.metadata_json` compacted to what the season and episode
pages read (`domain/SeasonSnapshot.kt`): the full body repeats the crew under every episode, so
that is dropped and each guest star is kept as person id, name, character, photo and billing
order. A season stored before that column existed — or before the regulars and guests, or the
person ids, were kept — fills in on its first view, and refreshes on view after 48h.

The episode page is the web's (`EpisodeDetailsPage.svelte`) in the same sections, and reads only
what the season page already holds — it makes no TMDB call of its own. The episode's still is the
band under the app bar (an episode has no poster), with the show and the season above the title
as two ways back, then `S01E05`, the air date, the runtime and the premiere / finale marker. Below
it: the "you dropped this show" banner, TMDB's episode score and vote count beside the user's
rating (an episode is rated directly, with or without a watch), the season's copies and the show's
streaming listing — both read-only here: a copy tile explains that copies are per season and
leads to the season page — the episode's own watch history with removal and "Mark As Watched" /
"Log another watch" (the dated form, with a rating), the season's regular cast, and the episode's
guest stars. Rating or marking an episode of an untracked show tracks the whole show first.
The Lists page (`ui/lists/`, in the menu) shows one compact card per list — Watchlist, Favorites
and Dropped, always all three — with its movie and show counts and a fan of up to five posters
from its newest entries (Ticket Box's hub card, deliberately not the web's backdrop banner). Each card opens that list's page: a poster grid with a kind
filter (not on Dropped, which holds shows alone), a sort (date added / title / release date) and
its direction; a card shows the watched tick (a show: finished), the user's rating and TMDB's
score, and opens the movie or show page. The lists are read whole from the device's database and
ordered by `domain/ListOrder.kt`; Dropped is a view over the dropped show states, not a table.
Under the three come the user's **custom lists** (D-048), the same card without the glyph, its
posters the first of the list's own order, and a **New list** button: a name (1–100 characters),
an optional description (up to 1000) and the one order the list is stored with — by title, by
the user's own rating (unrated titles last in both directions), by date added, or custom — each
ascending or descending. A custom list's page (`ui/lists/CustomListScreen.kt`) is the same poster
grid under the description and the order in words ("Sorted by your rating, descending"); it has
no filter and no sort of its own. Its menu edits the list, deletes it behind a confirm, and opens
a plain column of its titles where each can be taken off and — when the order is custom — moved
up or down. The movie and show pages carry an **Add to list** button beside the watchlist and
favorite toggles; its sheet (`ui/lists/AddToListSheet.kt`) lists the custom lists with a check
where the title is on one (a tap adds or removes) and a **New list** entry that makes a list and
puts the title on it. Adding an untracked title tracks it first, as watchlisting does. A place on
a custom list is never sent to TMDB and changes neither the refresh cadence, the upcoming
calendar, For you nor the statistics. While linked every list write queues its command, and the
snapshot makes the device's lists the server's.
The Search page shows its results in that same poster grid, under a type filter (All / Movies /
Shows — TMDB does the filtering, so one kind fills its own page). A poster carries the kind badge
bottom-left and TMDB's score bottom-right, plus marks read from the device's database: the
user's rating top-right and, top-left, a row of small tabs for watched (a movie: any watch; a
show: at least one episode — started, unlike the Lists pages' finished — and never beside
dropped), dropped (a show), on the watchlist and in the favorites.

The **Discover** page (`ui/discover/`, in the menu) is SPEC D-034's subset on the device: two
lists sharing one All / Movies / Shows filter (in the Filters sheet, with the rest), in the Search grid with the Search card and its marks.
The Trending / Popular tabs slide away as the grid scrolls down and return on any scroll back up.
**Trending** is TMDB's weekly list (both kinds = one `/trending/all/week` call, people dropped).
**Popular** is `/discover/movie` and `/discover/tv` sorted by popularity (both kinds = each kind's
page merged by popularity, uncapped), with a Filters sheet: a minimum TMDB score in half points (one slider, 5.5 by default),
the original language, and genres (all selected must match; the options follow the kind). Both
are fetched live on every view and never stored; "Load more" appends TMDB's next page. The genre
and language lists are read once per process, and their outage leaves the grid and the score
filter working. The rules are pure functions in `domain/Discover.kt`, covered by `DiscoverTest`
— Kotlin tests only, since the server side did not change. Not ported from the web page: the
Today window, the other sorts, the year range, minimum votes and the streaming-service filter.

**For you**, the third tab, is SPEC D-046 on the device: the titles your own movies and shows
recommend, ranked from the recommendations already stored in each title's `metadata_json` — no
TMDB call, so it works offline. `VideoRepository.observeForYou` reads the seeds live from Room
(`observeForYouMovieSeeds` / `observeForYouShowSeeds`), so marking or rating anything re-ranks it,
and `rankForYou` in `domain/ForYou.kt` ranks them — a port of the server's, held to it by
`fixtures/video-rules/for-you.json` (`ForYouFixturesTest` here, `foryou_fixtures_test.go` there).
The whole list shows at once (no Load more: it is local), each card saying "Like {title}"; the
kind filter applies, the Popular filters do not.

The **person page** (`ui/person/`, reached from any cast or guest-star card) is SPEC D-027 on the
device: the portrait (a tap opens it full screen, at TMDB's `h632`), the craft, the dates and place
of birth, the biography folded behind "Read more", links to TMDB, IMDb and the person's site, then
two grids of the Search card — **"Seen with"**, the credits the library has a watch for (a movie:
any watch; a show: any episode, a dropped one included), and the **Filmography** with an All /
Movies / Shows filter when both kinds exist. It is fetched live on every view
(`/person/{id}` with `combined_credits,external_ids`) and never stored — there is no people table,
so with TMDB unreachable the page is an error with a Retry, and the library is untouched. The
rules are `domain/Person.kt`, a port of the server's `features/video/people`: cast credits only,
one card per title with the parts joined " / ", a show's episode count the largest part's, undated
first then newest first. Covered by `PersonTest`, which mirrors the Go test's cases. Unlike the
web page, a card wears the device's own marks (Search's: a show's ✓ is started, not finished)
rather than the server's "In library" chip.

The **Stats** page (`ui/stats/`, in the menu) is SPEC D-039 on the device: every section of the
web page — the headline numbers and the TV / movies split, the most watched show, the rating
distribution, the highest rated rail, ratings over time, you vs the crowd, the movies waiting for
a rating (rated in place, in a sheet), watch activity (plays per month, the day heatmap, weekdays,
time of day, streaks, the first play), decades, most rewatched, show completion and top genres —
for all time or one calendar year in the user's zone, picked from a row of chips. For all time
the ratings and plays charts cover the whole history: each calendar month over every year at
once, and one bar per year. Nothing is
fetched and nothing is stored: `VideoRepository.observeStats` reads the log and the ratings whole
and `computeStats` in `domain/Stats.kt` folds them, a port of the server's
`features/video/stats` held to it by `fixtures/video-rules/stats.json`
(`StatsFixturesTest` here, `stats_fixtures_test.go` there). The page is live, so rating a movie
or coming back from a title refreshes it. The charts are drawn with Compose — no chart library —
and a tap on a bar or a heatmap day writes its number underneath, where the web shows a tooltip.
On a phone the sections stack; from 840dp the cards pair up, and the content stops growing at
1100dp. Different from the web by design: the period applies on tap (no Filters panel), a title
opens by its TMDB id, and genres are read from the device's comma-joined genre column.

**Upcoming** (`ui/upcoming/`, drawer entry "Upcoming") is the web's calendar (D-026) on the device:
every unwatched, dated, non-special episode of a show that is followed or watchlisted and not
dropped, plus every unwatched watchlisted movie, for the next two weeks, month, three months
(the default) or year from the user's today. `VideoRepository.observeUpcoming` reads the window's
rows live and `domain/Upcoming.kt` decides the rest — `upcomingEntries` is the server's selection
and order, `buildUpcomingCards` the web's fold of a season released in one day into one card —
held to the server by `fixtures/video-rules/upcoming.json` (`UpcomingFixturesTest` here,
`upcoming_fixtures_test.go` there). One poster grid, each poster wearing its kind bottom-left and its date bottom-right ("Today" and
"Tomorrow" in the theme's colour) in one row where a long kind ellipsizes, no day headings; a card opens the episode, the season (a
folded run) or the movie. On a phone the filters sit behind the top bar's toggle; from 840dp they
stay on screen in one row.

**Snapshots stay fresh without opening a page** (`data/CatalogRefresher.kt`, the server's
scheduled refresh — SPEC D-025 — on the device). When the app comes on screen, and every six hours
while it stays there, a tick re-fetches the titles `domain/CatalogRefresh.kt` picks by their own
`fetched_at`: weekly for anything on the watchlist or a favorite and for followed shows still in
production, every ninety days for watched movies and followed shows that ended — and, whatever
its age, a followed show with an episode that aired since its season was last fetched, so a moved
date or a newly announced episode arrives on air day. A show's refresh
brings in any new season, which is what puts a finished show back on Up Next when the next season
is announced. Every tick ends with the local status sweep, a tick that finished is not repeated
for fifteen minutes, three outages in a row abandon fetching until the next one, and leaving the
app cancels it — this is not background work. Until the app is opened, nothing is fetched.

**IMDb ratings** (Settings → External services → IMDb ratings, SPEC D-041) are optional and need the user's own free
OMDb key — the app is built with none. The page explains how to get one, checks it with OMDb when
it is saved, and can remove it. With a key saved, the movie, show and episode pages show IMDb's
score and vote count beside TMDB's; without one that stack is hidden and OMDb is never contacted.
A score is fetched only when its page is opened and kept for a day (`imdb_ratings`), because the
free key allows 1,000 requests a day; an episode is looked up by its show's IMDb id and its season
and episode numbers, so a show IMDb numbers differently can show no score for an episode. The key
is stored encrypted in the no-backup directory (`data/SecretKeyStore.kt`) and is in no backup;
removing it also forgets the fetched scores. The rules are `domain/Imdb.kt`, covered by `ImdbTest`.

Pairing with a server is built (Settings → Server, SPEC D-040): type the address you open sofalog
at, sign in on it in the browser and tap Allow; the page sends the app back a one-time code that
only this app's own verifier can exchange for its token, which is kept encrypted in the no-backup
directory (`data/server/ServerLinkStore.kt`) and sent as `Authorization: Bearer …`. The screen
reads the server's configuration, warns when the clocks differ, and unlinks by revoking its own
token. Where the browser cannot hand the app its code, the same screen takes an access code
created on the server's Devices page ("Enter an access code by hand instead"): it is tried
against the server and kept only once accepted. The app follows no redirect from the server — an
address that redirects (http to https, say) is reported as such, and the address the browser ends
up at is the one to pair with. The app scans nothing, and the plain APK depends on no Google service: it is for phones
without them (SPEC D-049).

Once linked, every change made on the phone is also queued for the server, in the same
transaction as the change itself, and sent in order when the app comes on screen and a few
seconds after each change (`data/server/ServerSyncService.kt`, the commands in
`domain/SyncCommands.kt`). The Server screen shows what is still waiting, with a "Sync now". An
unreachable server is normal: nothing is lost, and the queue goes out the next time. While linked
the phone's own TMDB account link is paused — the server sends to TMDB instead — and linking
empties what the phone had queued for TMDB. The TMDB account screen then shows the server's
account and its three "keep in sync" switches; a tap changes the server's setting at once (it
needs the server reachable, and is never queued). Linking a TMDB account to the server, and its
setup, stay in the web app. Unlinking sends once more, then drops what the server
never received.

After each push the app pulls the server's library (`GET /video/sync/snapshot`) and makes the
phone's match it, title by title, with the changes still waiting re-applied on top
(`data/server/SnapshotApply.kt`, the rules in `domain/Snapshot.kt`). A title that already matches
costs nothing; one the phone has never seen is fetched from TMDB, with progress on the Server
screen. A pull removes what the server does not hold, so none is applied until the link's first
pull is settled: a phone with nothing of its own takes the server's library at once, and a phone
with a library is offered the choice on the Server screen: "Send this phone's library" (the
server's backup importer makes every title the phone holds the phone's, and the pull then brings
the server's other titles over) or "Use the server's library".

Each time the app comes on screen it also reads the server's configuration and keeps it. Linking
asks two more questions on the Server screen: which time zone the phone measures its day in — the
server's (set on the web, shown read-only) or the phone's own — and, when the server has an OMDb
key and the phone none, whether to use it (saved as the phone's own key). The zone stays
changeable under Settings → Account; while linked the where-to-watch country is the server's.

While linked, a Ticket Box export or a sofalog backup picked under Backup & Restore is restored on
the server, not on the phone (see Backup & Restore above).

While the server's Jellyfin scan decides which titles are on Jellyfin, the Jellyfin tile is hidden
on the detail pages: the scan's answer stays in the web app, and the phone can't set the kind.
It comes back as an ordinary copy kind after unlinking.

## TMDB key

The app calls TMDB itself, with the key it was built with or one the user saves in Settings. For
your own builds, put a key in the gitignored `local.properties`:

```
tmdb.apiKey=<a TMDB v3 API key, or a v4 read access token>
```

or set `SOFALOG_TMDB_API_KEY` in the environment. With neither, the build uses
`sofalog.publicTmdbApiKey` from the committed `gradle.properties`: a public key made only for builds
from source, such as F-Droid's (SPEC D-047). Never put another key there. A build with no key at
all still runs; it asks for the user's own key wherever it would call TMDB.

## Layout

```
androidApp/
  settings.gradle.kts        the Gradle project (rootProject "Sofalog"), one module: :app
  build.gradle.kts           root build file: plugin declarations only
  gradle/libs.versions.toml  every dependency and plugin version, in one place
  app/                       the application module — the whole app lives here
    build.gradle.kts         applicationId ro.sofalog, namespace ro.mbyte.sofalog, SDK levels
    src/main/                AndroidManifest.xml, Kotlin sources (ro.mbyte.sofalog), resources
      …/domain/              the rules ported from the server: pure Kotlin, no Android
      …/data/db/             the Room database (catalog tables + user_ state)
      …/data/tmdb/           the TMDB client
      …/data/                VideoRepository: every read and write the UI makes
      …/ui/                  Compose screens, one package per screen, and navigation
    src/test/                JVM unit tests, including the shared rule fixtures
    src/androidTest/         instrumented tests (need a device or an emulator)
```

## Stack

- Kotlin, built with the Android Gradle Plugin's built-in Kotlin support plus the Compose compiler
  plugin.
- Jetpack Compose with Material 3 for all UI, versions pinned by the Compose BOM. No XML layouts
  and no Fragments.
- A single activity (`MainActivity`), edge to edge, with navigation-compose.
- Room (KSP) for the database, OkHttp + kotlinx.serialization for TMDB, Coil for images.
  ViewModels are wired by hand; there is no DI framework.
- `minSdk` 31 (Android 12), `targetSdk` 37, `compileSdk` 37.1 (Compose 1.13 requires it).

## Rules

- The app works with no server at all; when linked, it depends on the server only through
  `/api/v1`. It never reads the database, the `data/`
  volume, or the Go or Svelte sources, and nothing under `server/` or `frontend/` depends on it.
- The rules in `domain/` are ports of the server's (status, the aired predicate, the Up Next
  pick). They are held to the Go implementation by the JSON cases in
  [`fixtures/video-rules/`](../fixtures/video-rules/), which `RuleFixturesTest` and the server's Go
  tests both run: change a rule on one side, change the fixture and the other side with it.
  The Up Next card's episode marker (`domain/EpisodeMarker.kt`, the server's `EpisodeMarker`) is
  a display rule with only Kotlin tests.
- The database's baseline is Room version 1, created from the entities with no migration history.
  A schema change from now on bumps the version with a real `Migration` — never a destructive
  fallback. Version 2 added `imdb_ratings`, version 3 `user_server_outbox`.
- The UI reads only the local database, through `VideoRepository`. TMDB is called for search, for the
  Discover lists, for a person's page, for previews of untracked titles and to materialise a title when it is first tracked.
- `user_show_states` has one system writer: `VideoRepository.recompute`, in the same transaction
  as the watch-log change it follows. The only other write is the user's own drop / un-drop
  (`setShowDropped`): an UPDATE that never creates a row, and an un-drop that recomputes at once.
- Phones and tablets are both first-class: a screen adapts to the window size it is given rather
  than assuming a phone in portrait.
- Every dependency version lives in `gradle/libs.versions.toml`; adding a dependency requires
  asking first, like a Go module or an npm package.
- The server image never builds this directory (`.dockerignore`), and `/verify` does not build it.
- Signing keystores are never committed.

## Commands

```
Build               cd androidApp && ./gradlew assembleFossDebug   # or assemblePlayDebug
Unit tests          cd androidApp && ./gradlew test
Instrumented tests  cd androidApp && ./gradlew connectedAndroidTest
Lint                cd androidApp && ./gradlew lint
Release             cd androidApp && ./gradlew test assembleFossRelease bundlePlayRelease
```

## Build flavors

The app is built two ways from one source (SPEC D-049):

- **`foss`** — the plain APK on GitHub, and the flavor a build from source (F-Droid) uses. It has
  no Google dependency and must never get one.
- **`play`** — the bundle for Google Play. Its one permitted Google dependency is the Play Billing
  Library, as `playImplementation`, for the donation. No other Google service is added to either
  flavor.

Code both share is in `src/main` and imports no Google class. What differs is in `src/foss` and
`src/play`, as classes with the same name and members (today only `donate/Donations.kt` and the
`DonateScreen` behind it, both built from the shared `src/main/…/donate/DonateParts.kt`). In
Android Studio pick the variant (`fossDebug` or `playDebug`) in Build Variants.

## Releasing

A release is one signed APK for GitHub (the `foss` flavor) and one AAB for Google Play (the `play`
flavor), both built locally and both
signed with the same local key. On Play that key is only the **upload key**: Play App Signing
re-signs what it delivers with an app signing key Google generated (certificate `CN=Android,
O=Google Inc.`). A Play install and a GitHub install therefore **cannot update each other** —
switching between them means uninstalling, which deletes the library, so write a backup file first.

The keystore lives outside the repository. Name it in the gitignored `local.properties`:

```
release.storeFile=/absolute/path/to/sofalog-release.jks
release.storePassword=…
release.keyAlias=sofalog
release.keyPassword=…
```

or set `SOFALOG_KEYSTORE_FILE`, `SOFALOG_KEYSTORE_PASSWORD`, `SOFALOG_KEYSTORE_KEY_ALIAS` and
`SOFALOG_KEYSTORE_KEY_PASSWORD`. A relative `release.storeFile` is resolved against `androidApp/`.
Without a keystore the release build still succeeds and is left unsigned
(`app-foss-release-unsigned.apk`) — never publish that one.

1. In `app/build.gradle.kts`, set `versionName` and **raise `versionCode`** — Play refuses a code
   it has already seen, and Android refuses to install a lower one over a higher one.
2. Build: `./gradlew test assembleFossRelease bundlePlayRelease`. The APK is
   `app/build/outputs/apk/foss/release/app-foss-release.apk`, the bundle
   `app/build/outputs/bundle/playRelease/app-play-release.aab`.
3. Check the signature: `apksigner verify --print-certs app/build/outputs/apk/foss/release/app-foss-release.apk`.
4. Install the APK on a device and walk the app. The release build is shrunk and optimised by R8
   and the debug build is not, so only this build shows what R8 broke. It cannot be installed over
   a debug build (different signature): use a device without one, or uninstall first, which
   deletes the library — write a backup file before.
5. The app ships in the **same GitHub release as the server** (from 1.3.0 on): one `v<version>`
   tag, with the web app's `package.json` and this `versionName` at the same version. Attach the
   APK to that release as `sofalog-<version>.apk` and give the notes a section per app, with the
   APK's version code and SHA-256; mark a beta as a pre-release. (Releases up to 1.2.0 used a
   separate `android-v*` tag.)
6. Upload the AAB to Play Console, internal testing first.

The TMDB key is compiled into the app and can be read out of a published APK. Build releases
with a key used for nothing else.
