package ro.mbyte.sofalog.data

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import ro.mbyte.sofalog.data.db.LibraryMarkRow
import ro.mbyte.sofalog.data.db.ForYouSeedRow
import ro.mbyte.sofalog.data.db.AppDatabase
import ro.mbyte.sofalog.data.db.CopyEntity
import ro.mbyte.sofalog.data.db.FavoriteEntity
import ro.mbyte.sofalog.data.db.WatchlistEntity
import ro.mbyte.sofalog.data.db.HistoryRow
import ro.mbyte.sofalog.data.db.ListRow
import ro.mbyte.sofalog.data.db.EpisodeEntity
import ro.mbyte.sofalog.data.db.MovieEntity
import ro.mbyte.sofalog.data.db.RatingEntity
import ro.mbyte.sofalog.data.db.SETTING_COPIES_HIDDEN
import ro.mbyte.sofalog.data.db.SETTING_SERVER_LINKED
import ro.mbyte.sofalog.data.db.SETTING_SERVER_CONFIG
import ro.mbyte.sofalog.data.db.SETTING_SERVER_OMDB_ASKED
import ro.mbyte.sofalog.data.db.SETTING_SERVER_ZONE_MODE
import ro.mbyte.sofalog.data.db.SETTING_TIMEZONE
import ro.mbyte.sofalog.data.db.SETTING_WATCH_REGION
import ro.mbyte.sofalog.data.db.SYNC_DELETE
import ro.mbyte.sofalog.domain.ImportToTmdb
import ro.mbyte.sofalog.data.db.SYNC_FAVORITE
import ro.mbyte.sofalog.data.db.SYNC_RATING
import ro.mbyte.sofalog.data.db.SYNC_SET
import ro.mbyte.sofalog.data.db.SYNC_WATCHLIST
import ro.mbyte.sofalog.data.db.SeasonEntity
import ro.mbyte.sofalog.data.db.SettingEntity
import ro.mbyte.sofalog.data.db.enqueue
import ro.mbyte.sofalog.data.db.EpisodeWatchAddress
import ro.mbyte.sofalog.data.db.enqueueCommand
import ro.mbyte.sofalog.data.db.ShowEntity
import ro.mbyte.sofalog.data.db.ShowStateEntity
import ro.mbyte.sofalog.data.db.StatsPlayRow
import ro.mbyte.sofalog.data.db.StatsTitleRow
import ro.mbyte.sofalog.data.db.TARGET_EPISODE
import ro.mbyte.sofalog.data.db.TARGET_MOVIE
import ro.mbyte.sofalog.data.db.TARGET_SEASON
import ro.mbyte.sofalog.data.db.TARGET_SHOW
import ro.mbyte.sofalog.data.db.WatchEntity
import ro.mbyte.sofalog.data.db.CustomListEntity
import ro.mbyte.sofalog.data.db.CustomListItemEntity
import ro.mbyte.sofalog.data.db.CustomListItemRow
import ro.mbyte.sofalog.domain.CustomList
import ro.mbyte.sofalog.domain.LIST_DIRECTIONS
import ro.mbyte.sofalog.domain.LIST_ORDER_BYS
import ro.mbyte.sofalog.domain.PlannedList
import ro.mbyte.sofalog.domain.PlannedMembership
import ro.mbyte.sofalog.domain.SyncTitle
import ro.mbyte.sofalog.domain.cleanListDescription
import ro.mbyte.sofalog.domain.cleanListName
import ro.mbyte.sofalog.domain.nextListPosition
import ro.mbyte.sofalog.domain.reorderedPositions
import ro.mbyte.sofalog.domain.summarizeCustomList
import ro.mbyte.sofalog.data.server.SnapshotWrites
import ro.mbyte.sofalog.data.tmdb.Fetched
import ro.mbyte.sofalog.data.tmdb.TmdbClient
import ro.mbyte.sofalog.data.tmdb.TmdbException
import ro.mbyte.sofalog.data.tmdb.TmdbMovie
import ro.mbyte.sofalog.data.tmdb.TmdbSearchResult
import ro.mbyte.sofalog.data.tmdb.TmdbSeason
import ro.mbyte.sofalog.data.tmdb.TmdbShow
import ro.mbyte.sofalog.domain.BulkWatchMode
import ro.mbyte.sofalog.domain.DiscoverFilters
import ro.mbyte.sofalog.domain.GenreOption
import ro.mbyte.sofalog.domain.LanguageOption
import ro.mbyte.sofalog.domain.ProviderBreaker
import ro.mbyte.sofalog.domain.RankedRow
import ro.mbyte.sofalog.domain.ACTIVE_REFRESH_INTERVAL
import ro.mbyte.sofalog.domain.RefreshCandidate
import ro.mbyte.sofalog.domain.airedSinceFetch
import ro.mbyte.sofalog.domain.showEnded
import ro.mbyte.sofalog.domain.discoverParams
import ro.mbyte.sofalog.domain.languageOptions
import ro.mbyte.sofalog.domain.mergeByPopularity
import ro.mbyte.sofalog.domain.trendingRowKind
import ro.mbyte.sofalog.domain.Clock
import ro.mbyte.sofalog.domain.UpcomingCard
import ro.mbyte.sofalog.domain.UpcomingEpisode
import ro.mbyte.sofalog.domain.UpcomingMovie
import ro.mbyte.sofalog.domain.UpcomingShow
import ro.mbyte.sofalog.domain.UpcomingType
import ro.mbyte.sofalog.domain.buildUpcomingCards
import ro.mbyte.sofalog.domain.upcomingEntries
import ro.mbyte.sofalog.domain.ClockReading
import ro.mbyte.sofalog.domain.EpisodeKey
import ro.mbyte.sofalog.domain.EpisodeRef
import ro.mbyte.sofalog.domain.EpisodeResolver
import ro.mbyte.sofalog.domain.ListEntry
import ro.mbyte.sofalog.domain.ListItemKind
import ro.mbyte.sofalog.domain.ListSummary
import ro.mbyte.sofalog.domain.summarize
import ro.mbyte.sofalog.domain.MovieGroup
import ro.mbyte.sofalog.domain.BackupRows
import ro.mbyte.sofalog.domain.SofalogBackup
import ro.mbyte.sofalog.domain.buildBackup
import ro.mbyte.sofalog.domain.RESTORE_COPY
import ro.mbyte.sofalog.domain.RESTORE_HISTORY
import ro.mbyte.sofalog.domain.RESTORE_RATING
import ro.mbyte.sofalog.domain.RestoreCounts
import ro.mbyte.sofalog.domain.RestoreSkip
import ro.mbyte.sofalog.domain.SKIP_EPISODE_NOT_FOUND
import ro.mbyte.sofalog.domain.SKIP_SEASON_NOT_FOUND
import ro.mbyte.sofalog.domain.ShowGroup
import ro.mbyte.sofalog.domain.WATCH_REGION
import ro.mbyte.sofalog.domain.WatchRegion
import ro.mbyte.sofalog.domain.ServerConfig
import ro.mbyte.sofalog.domain.ZoneMode
import ro.mbyte.sofalog.domain.decodeServerConfig
import ro.mbyte.sofalog.domain.serverRegionApplies
import ro.mbyte.sofalog.domain.parseZoneMode
import ro.mbyte.sofalog.domain.episodeSkipHint
import ro.mbyte.sofalog.domain.resolveRegion
import ro.mbyte.sofalog.domain.resolveZone
import ro.mbyte.sofalog.domain.ShowProgress
import ro.mbyte.sofalog.domain.ShowStatus
import ro.mbyte.sofalog.domain.UserZone
import ro.mbyte.sofalog.domain.isEligible
import ro.mbyte.sofalog.domain.movieSnapshotIncomplete
import ro.mbyte.sofalog.domain.parseEpisodeScores
import ro.mbyte.sofalog.domain.bulkWatchInstant
import ro.mbyte.sofalog.domain.recomputeShowStatus
import ro.mbyte.sofalog.domain.seasonSnapshotIncomplete
import ro.mbyte.sofalog.domain.showSnapshotIncomplete
import ro.mbyte.sofalog.domain.showProgress
import ro.mbyte.sofalog.domain.storedInstant
import ro.mbyte.sofalog.domain.EpisodeMarker
import ro.mbyte.sofalog.domain.ForYouList
import ro.mbyte.sofalog.domain.ForYouSeed
import ro.mbyte.sofalog.domain.forYouRecommendations
import ro.mbyte.sofalog.domain.rankForYou
import ro.mbyte.sofalog.domain.LibraryMark
import ro.mbyte.sofalog.domain.LibraryMarks
import ro.mbyte.sofalog.domain.PersonDetails
import ro.mbyte.sofalog.domain.parsePerson
import ro.mbyte.sofalog.domain.episodeMarker
import ro.mbyte.sofalog.domain.upNextEpisode
import ro.mbyte.sofalog.domain.STATS_MOVIE
import ro.mbyte.sofalog.domain.STATS_SHOW
import ro.mbyte.sofalog.domain.Stats
import ro.mbyte.sofalog.domain.StatsCompletionRow
import ro.mbyte.sofalog.domain.StatsInput
import ro.mbyte.sofalog.domain.StatsPlay
import ro.mbyte.sofalog.domain.StatsRating
import ro.mbyte.sofalog.domain.StatsTitle
import ro.mbyte.sofalog.domain.StatsTitleKey
import ro.mbyte.sofalog.domain.computeStats
import ro.mbyte.sofalog.domain.parseEpisodeRuntime
import ro.mbyte.sofalog.domain.parseVoteFacts
import ro.mbyte.sofalog.domain.splitGenres
import ro.mbyte.sofalog.domain.statsYear
import ro.mbyte.sofalog.domain.SyncCommand
import ro.mbyte.sofalog.domain.SyncCommands
import ro.mbyte.sofalog.domain.SyncTarget
import java.util.UUID
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

enum class MediaKind { MOVIE, SHOW }

/** The formats a title can be owned on, in the order the page lists them. */
enum class CopyKind(val value: String, val label: String) {
    JELLYFIN("jellyfin", "Jellyfin"),
    DVD("dvd", "DVD"),
    BLURAY("bluray", "Blu-ray"),
    UHD("uhd", "4K Blu-ray"),
    PHYSICAL("physical", "Other Physical"),
    DIGITAL("digital", "Other Digital");

    companion object {
        fun of(value: String): CopyKind? = entries.firstOrNull { it.value == value }
    }
}

data class MovieUserState(
    val rating: Int? = null,
    val watchlisted: Boolean = false,
    val favorited: Boolean = false,
    val copies: Set<CopyKind> = emptySet(),
)

/** The user's own state of one show. A show's copies hang on its seasons (D-021). */
data class ShowUserState(
    val rating: Int? = null,
    val watchlisted: Boolean = false,
    val favorited: Boolean = false,
    /** Owned kinds by season number; a season with none is absent. */
    val seasonCopies: Map<Int, Set<CopyKind>> = emptyMap(),
    /** The user's episode ratings by local episode id. */
    val episodeRatings: Map<Long, Int> = emptyMap(),
)

/**
 * The app's settings as stored. [timeZone] and [watchRegion] are the phone's own — [timeZone]
 * null follows the device; while linked, the server's configuration may stand in for them
 * (D-040): [effectiveZone] and [effectiveRegion] are what the app runs on.
 */
data class AppSettings(
    val timeZone: String? = null,
    val watchRegion: String = WATCH_REGION,
    val linked: Boolean = false,
    /** The first link's zone answer; null until it is given. */
    val zoneMode: ZoneMode? = null,
    /** The linked server's last good configuration read. */
    val serverConfig: ServerConfig? = null,
    /** The first link's OMDb question was answered. */
    val omdbAsked: Boolean = false,
    /** "Your copies" is shown on the detail pages; off hides the tiles and nothing else. */
    val showCopies: Boolean = true,
) {
    /** The zone the day is measured in; null follows the device. */
    val effectiveZone: String? get() = ro.mbyte.sofalog.domain.effectiveZone(timeZone, linked, zoneMode, serverConfig?.timezone)
    val effectiveRegion: String get() = ro.mbyte.sofalog.domain.effectiveRegion(watchRegion, linked, serverConfig?.watchRegion)

    /** The zone is the server's: shown, not editable here. */
    val followsServerZone: Boolean get() = linked && zoneMode == ZoneMode.SERVER && resolveZone(serverConfig?.timezone) != null

    /** The country is the server's: shown, not editable here. */
    val regionFromServer: Boolean get() = serverRegionApplies(linked, serverConfig?.watchRegion)

    /** The server's scan owns the `jellyfin` copy kind: its tile is hidden and its writes refused. */
    val jellyfinManaged: Boolean get() = ro.mbyte.sofalog.domain.jellyfinManaged(linked, serverConfig)

    /** The copy kinds the user sets on this phone, in the page's order. */
    val settableCopyKinds: List<CopyKind> get() = CopyKind.entries.filter { it != CopyKind.JELLYFIN || !jellyfinManaged }
}

/** The settings rows that belong to the server link rather than to the phone. */
private val LINK_SETTINGS = setOf(SETTING_SERVER_CONFIG, SETTING_SERVER_ZONE_MODE, SETTING_SERVER_OMDB_ASKED)

/** What one pulled entry did: whether it fetched a new title, and whether it wrote anything. */
data class PullWrite(val materialised: Boolean, val created: Boolean, val episodeMissing: Boolean = false)

/** A restore group's title, held locally by the time it is returned. */
data class RestoreResolved(val localId: Long, val title: String, val materialised: Boolean)

/** The writes a restore needs — the seam its runner is tested through. */
interface RestoreWrites {
    /**
     * Creates or overwrites the custom lists a file or a snapshot states (D-048), by their wire
     * id, in one transaction. [exact] — a snapshot — also removes every list not among them, with
     * its items; a file leaves the lists it does not name alone. Returns how many it wrote.
     */
    suspend fun writeRestoreLists(lists: List<PlannedList>, exact: Boolean): Int

    suspend fun resolveRestoreMovie(tmdbId: Long, mayFetch: Boolean): RestoreResolved?
    suspend fun resolveRestoreShow(tmdbId: Long, mayFetch: Boolean): RestoreResolved?

    /**
     * [toTmdb] is the user's answer for this import, per kind: the ratings the group writes and
     * the watchlist and favorite rows it newly adds are queued for the linked TMDB account when
     * their kind was picked — whatever that kind's "keep in sync" switch says — and not otherwise.
     * An import never queues a removal there.
     */
    suspend fun writeRestoreMovie(target: RestoreResolved, group: MovieGroup, toTmdb: ImportToTmdb): RestoreCounts
    suspend fun writeRestoreShow(target: RestoreResolved, group: ShowGroup, toTmdb: ImportToTmdb): Pair<RestoreCounts, List<RestoreSkip>>
    suspend fun restoreTitle(movie: Boolean, tmdbId: Long): String?

    /**
     * Empties the library ahead of a restore that replaces all of it — a Trakt export in its
     * "replace my whole library" mode (D-045): what Delete data's "movies and shows" removes.
     */
    suspend fun deleteLibraryForRestore()
}

/** One page of a trending or popular list, in TMDB's own paging. */
data class DiscoverPage(val hits: List<SearchHit>, val page: Int, val totalPages: Int)

/** What the Discover filters offer: TMDB's genres per kind and its languages. */
data class DiscoverOptions(
    val movieGenres: List<GenreOption>,
    val showGenres: List<GenreOption>,
    val languages: List<LanguageOption>,
)

data class SearchHit(
    val kind: MediaKind,
    val tmdbId: Long,
    val title: String,
    val year: String?,
    val posterPath: String?,
    val voteAverage: Double?,
)

/**
 * One show as a screen needs it. For a tracked show it is read from the database; for an
 * untracked one it is a live preview that was never stored (`show.id == 0`), and its episodes are
 * only those of the season being looked at.
 */
data class ShowBundle(
    val show: ShowEntity,
    val seasons: List<SeasonEntity>,
    val episodes: List<EpisodeEntity>,
    /** Watches by local episode id, newest first. Empty for a preview. */
    val watches: Map<Long, List<WatchEntity>>,
    val status: ShowStatus?,
    val progress: ShowProgress,
    val today: String,
) {
    val tracked: Boolean get() = show.id != 0L
}

data class UpNextItem(
    val show: ShowEntity,
    val episode: EpisodeEntity,
    val posterPath: String?,
    val lastWatchedAt: String,
    val aired: Boolean,
    /** Premiere / mid-season finale / season finale, or null for a plain episode. */
    val marker: EpisodeMarker?,
    val progress: ShowProgress,
    /** TMDB's community score of the episode; null when it has no votes or its season no stored body. */
    val score: Double? = null,
    /** This user's own rating of the episode, 1..10 — it can be rated before it is watched. */
    val userRating: Int? = null,
)

/** What a pull-to-refresh on Up Next did; [reason] is the first failure's, for the message. */
data class UpNextRefreshReport(val refreshed: Int, val failed: Int, val reason: TmdbException.Reason?)

enum class HistoryType(val target: String?) { ALL(null), MOVIES(TARGET_MOVIE), EPISODES(TARGET_EPISODE) }

/** One watch in the history feed. [id] is the watch row's — a rewatch repeats the title, never the id. */
sealed interface HistoryItem {
    val id: Long
    /** The watched movie's or episode's local id. */
    val targetId: Long
    /** How many entries the whole log holds for this target, this one included. */
    val entries: Int
    val watchedAt: String
    val posterPath: String?
    /** This user's rating of the target, the same on every rewatch of it. */
    val userRating: Int?
    /** TMDB's community score of the movie or of the episode itself; null when it has no votes. */
    val score: Double?
    /** The movie's own watchlist and favorite marks; an episode borrows its show's. */
    val watchlisted: Boolean
    val favorited: Boolean

    data class Movie(
        override val id: Long,
        override val targetId: Long,
        override val entries: Int,
        override val watchedAt: String,
        override val posterPath: String?,
        override val userRating: Int?,
        override val score: Double?,
        override val watchlisted: Boolean,
        override val favorited: Boolean,
        val tmdbId: Long,
        val title: String,
    ) : HistoryItem

    data class Episode(
        override val id: Long,
        override val targetId: Long,
        override val entries: Int,
        override val watchedAt: String,
        override val posterPath: String?,
        override val userRating: Int?,
        override val score: Double?,
        override val watchlisted: Boolean,
        override val favorited: Boolean,
        /** The show's local id — what the season- and show-wide removals address. */
        val showId: Long,
        val showTmdbId: Long,
        val showTitle: String,
        val season: Int,
        val number: Int,
        val title: String?,
    ) : HistoryItem
}

data class HistoryPage(val items: List<HistoryItem>, val hasMore: Boolean)

/** The built-in lists the Lists page offers, in its order; the custom lists (D-048) come after them. */
enum class ListKey { WATCHLIST, FAVORITES, DROPPED }

/** One custom list as its card on the Lists page shows it. */
data class CustomListCard(val list: CustomList, val summary: ListSummary)

/** One custom list as its own page shows it: [entries] are whole and unordered — `orderCustomList` is the page's order. */
data class CustomListPage(val list: CustomList, val entries: List<ListEntry>)

/**
 * The single home of the app's reads and writes (SPEC D-040). The UI reads only the local
 * database through this class; TMDB is called for search, for previews of untracked titles and
 * for materialising a title when it is first tracked — never to render something already held.
 *
 * Every write to the watch log recomputes the show's status in the same transaction, and
 * [recompute] is the only writer of `user_show_states` beside the user's own drop / un-drop
 * (`setShowDropped`).
 */
class VideoRepository(
    private val db: AppDatabase,
    private val tmdb: TmdbClient,
    private val clock: Clock,
) : SnapshotWrites, CatalogRefreshWrites {
    private val dao = db.videoDao()
    private val settings = db.settingsDao()
    private val sync = db.tmdbSyncDao()
    private val outbox = db.serverOutboxDao()
    private val commands = SyncCommands { UUID.randomUUID().toString() }

    /**
     * Called after a write that may have queued something for TMDB has committed — never inside
     * its transaction. The TMDB account service hangs its worker's kick here.
     */
    var onSyncWrite: () -> Unit = {}

    /**
     * Called after a write that may have queued a command for the linked server has committed —
     * never inside its transaction. The server sync hangs its push's kick here.
     */
    var onServerWrite: () -> Unit = {}

    /** Both kicks, after a user's write has committed. */
    private fun afterWrite() {
        onSyncWrite()
        onServerWrite()
    }

    val hasTmdbKey: Boolean get() = tmdb.hasKey

    // ------------------------------------------------------------------ settings

    fun observeSettings(): Flow<AppSettings> = settings.observeAll().map { it.toSettings() }

    /**
     * Reads the stored settings into [UserZone] and [WatchRegion], the two places the rest of the
     * app reads them from. Run once at startup, before anything is shown.
     */
    suspend fun loadSettings() = applySettings(settings.all().toSettings())

    /**
     * The settings as [loadSettings] last read them — at startup and after every change, the
     * link's included. A page's first frame starts from this, so it never draws a value the stored
     * rows' flow would take back a frame later.
     */
    @Volatile var loadedSettings: AppSettings = AppSettings()
        private set

    // ------------------------------------------------------------------ delete data

    /**
     * Empties the video library — history, ratings, watchlist, favorites, dropped shows, copies
     * and the stored titles. The settings and the TMDB link stay; what was still waiting to be
     * sent to TMDB is dropped with it, and nothing on TMDB is touched. While linked, the server's
     * snapshot revision is forgotten with it: the server's state did not change, so the next pull
     * would otherwise be answered "nothing changed" and the phone would stay empty.
     */
    suspend fun deleteLibrary() = db.withTransaction {
        sync.deleteAllSync()
        dao.deleteLibrary()
        outbox.clearRevision()
    }

    override suspend fun deleteLibraryForRestore() {
        deleteLibrary()
    }

    /**
     * Back to a first launch: every table, then the zone and country the app holds in memory.
     * The TMDB link's secret lives outside the database; the caller unlinks first. The server link
     * is not this action's to end: its shadow row is put back, so a write made next still queues,
     * and so are the commands still waiting to be pushed — writes already made reach the server.
     * So are the link's configuration and the first link's answers: they are the link's, not the
     * phone's, and the zone and the country they decide keep holding.
     */
    suspend fun deleteEverything() {
        val stored = settings.all()
        val serverLinkedSince = stored.firstOrNull { it.name == SETTING_SERVER_LINKED }?.value
        val pending = if (serverLinkedSince != null) outbox.queue() else emptyList()
        // An upload in flight stays followed: the commands it covers keep their seq, and are held back on its account.
        val upload = if (serverLinkedSince != null) outbox.upload() else null
        // So does a restore running on the server: its end is still followed by a pull.
        val serverRestore = if (serverLinkedSince != null) outbox.restore() else null
        val linkRows = if (serverLinkedSince != null) stored.filter { it.name in LINK_SETTINGS } else emptyList()
        withContext(Dispatchers.IO) { db.clearAllTables() }
        if (serverLinkedSince != null) {
            db.withTransaction {
                settings.set(SettingEntity(SETTING_SERVER_LINKED, serverLinkedSince))
                pending.forEach { outbox.insert(it) }
                upload?.let { outbox.setUpload(it) }
                serverRestore?.let { outbox.setRestore(it) }
                linkRows.forEach { settings.set(it) }
            }
        }
        loadSettings()
        if (pending.isNotEmpty()) onServerWrite()
    }

    /** [name] null follows the device's zone again. An unknown zone is refused. */
    suspend fun setTimeZone(name: String?) {
        if (name == null) {
            settings.clear(SETTING_TIMEZONE)
        } else {
            requireNotNull(resolveZone(name)) { "unknown time zone" }
            settings.set(SettingEntity(SETTING_TIMEZONE, name))
        }
        loadSettings()
    }

    /** The where-to-watch country. Each tracked title refetches once, on its next view. */
    suspend fun setWatchRegion(code: String) {
        val region = code.trim().uppercase()
        require(region.length == 2 && region.all(Char::isLetter)) { "a country is two letters" }
        settings.set(SettingEntity(SETTING_WATCH_REGION, region))
        loadSettings()
    }

    /**
     * Whether the detail pages show "Your copies". Display only: the copies themselves are kept,
     * and still travel in a backup and to a linked server.
     */
    suspend fun setShowCopies(show: Boolean) {
        if (show) settings.clear(SETTING_COPIES_HIDDEN) else settings.set(SettingEntity(SETTING_COPIES_HIDDEN, "1"))
        loadSettings()
    }

    /**
     * The first link's zone answer (D-040). Refused while not linked: the answer belongs to a link,
     * and is cleared with it.
     */
    suspend fun setServerZoneMode(mode: ZoneMode) {
        val written = db.withTransaction {
            if (!outbox.linked()) return@withTransaction false
            outbox.setZoneMode(mode.stored)
            true
        }
        check(written) { "not linked" }
        loadSettings()
    }

    /** The first link's OMDb question was answered, whichever way; a no-op while not linked. */
    suspend fun markServerOmdbAsked() = db.withTransaction {
        if (outbox.linked()) outbox.setOmdbAsked(clock.read().now)
    }

    private fun applySettings(value: AppSettings) {
        loadedSettings = value
        UserZone.set(value.effectiveZone)
        WatchRegion.current = value.effectiveRegion
    }

    private fun List<SettingEntity>.toSettings(): AppSettings {
        val byName = associate { it.name to it.value }
        return AppSettings(
            timeZone = byName[SETTING_TIMEZONE]?.takeIf { resolveZone(it) != null },
            watchRegion = resolveRegion(byName[SETTING_WATCH_REGION]),
            linked = SETTING_SERVER_LINKED in byName,
            zoneMode = parseZoneMode(byName[SETTING_SERVER_ZONE_MODE]),
            serverConfig = decodeServerConfig(byName[SETTING_SERVER_CONFIG]),
            omdbAsked = SETTING_SERVER_OMDB_ASKED in byName,
            showCopies = SETTING_COPIES_HIDDEN !in byName,
        )
    }

    /**
     * Queues one change for the linked TMDB account. Must run inside the local write's transaction.
     * [force] skips the kind's switch: an import's own per-kind choice.
     */
    private suspend fun mirror(
        kind: String, type: String, tmdbId: Long, op: String, rating: Int?, now: String,
        season: Int = 0, episode: Int = 0, force: Boolean = false,
    ) = sync.enqueue(kind, type, tmdbId, season, episode, op, rating, now, force)

    /**
     * Queues one command for the linked server (D-040). Must run inside the local write's
     * transaction; queues nothing while the app is not linked. A user's write only — an import
     * and a snapshot never send commands.
     */
    private suspend fun send(command: SyncCommand, now: String) = outbox.enqueueCommand(command, now)

    /**
     * A copy write of a kind the linked server's Jellyfin scan owns (D-033) does nothing: checked
     * before anything is tracked, as the server refuses it before it looks the title up. The tile
     * is hidden ([AppSettings.settableCopyKinds]), so this only catches a tap the page had not yet
     * redrawn away.
     */
    private suspend fun copyKindManaged(kind: CopyKind): Boolean =
        kind == CopyKind.JELLYFIN && settings.all().toSettings().jellyfinManaged

    private fun EpisodeEntity.target(showTmdbId: Long) = SyncTarget.Episode(showTmdbId, seasonNumber, episodeNumber, tmdbId)

    private fun EpisodeWatchAddress.target(showTmdbId: Long) = SyncTarget.Episode(showTmdbId, seasonNumber, episodeNumber, episodeTmdbId)

    // ------------------------------------------------------------------ search

    /** [kind] null searches movies and shows together; a kind asks TMDB for that kind alone. */
    suspend fun search(query: String, kind: MediaKind? = null): List<SearchHit> = when (kind) {
        null -> tmdb.search(query)
        MediaKind.MOVIE -> tmdb.searchMovies(query)
        MediaKind.SHOW -> tmdb.searchShows(query)
    }.map { it.toHit(it.mediaType == "movie") }

    private fun TmdbSearchResult.toHit(movie: Boolean) = SearchHit(
        kind = if (movie) MediaKind.MOVIE else MediaKind.SHOW,
        tmdbId = id,
        title = (if (movie) title else name).orEmpty(),
        year = (if (movie) releaseDate else firstAirDate).clean()?.take(4),
        posterPath = posterPath,
        voteAverage = voteAverage,
    )

    // ------------------------------------------------------------------ discover (D-034)
    // Live on every view and never stored: a list has no local data to be over.

    /**
     * One page of this week's trending list. [kind] null is TMDB's own cross-type ranking in one
     * call, people dropped — so a page can come up short of twenty.
     */
    suspend fun trending(kind: MediaKind?, page: Int): DiscoverPage {
        val media = kind.tmdbMedia() ?: "all"
        val fetched = tmdb.trending(media, page)
        val hits = fetched.results.mapNotNull { row ->
            trendingRowKind(media, row.mediaType, row.id)?.let { row.toHit(it == "movie") }
        }
        return DiscoverPage(hits, page, fetched.totalPages)
    }

    /**
     * One page of TMDB's popular list under [filters]. [kind] null fetches both kinds' page and
     * merges them by popularity, uncapped; the page count is the longer list's.
     */
    suspend fun popular(kind: MediaKind?, filters: DiscoverFilters, page: Int): DiscoverPage {
        if (kind != null) {
            val movie = kind == MediaKind.MOVIE
            val fetched = tmdb.discover(kind.tmdbMedia()!!, discoverParams(!movie, filters, page))
            return DiscoverPage(fetched.results.filter { it.id != 0L }.map { it.toHit(movie) }, page, fetched.totalPages)
        }
        return coroutineScope {
            val movies = async { tmdb.discover("movie", discoverParams(false, filters, page)) }
            val shows = async { tmdb.discover("tv", discoverParams(true, filters, page)) }
            val rows = listOf(movies.await() to true, shows.await() to false).flatMap { (fetched, movie) ->
                fetched.results.filter { it.id != 0L }.map {
                    val hit = it.toHit(movie)
                    RankedRow(hit, it.popularity ?: 0.0, hit.title, hit.tmdbId)
                }
            }
            DiscoverPage(mergeByPopularity(rows), page, maxOf(movies.await().totalPages, shows.await().totalPages))
        }
    }

    @Volatile
    private var discoverOptionsCache: DiscoverOptions? = null

    /**
     * The filter panel's genre and language lists. They change about never, so one successful
     * read serves the process; a failure is not remembered.
     */
    suspend fun discoverOptions(): DiscoverOptions = discoverOptionsCache ?: coroutineScope {
        val movieGenres = async { tmdb.genres("movie") }
        val showGenres = async { tmdb.genres("tv") }
        val languages = async { tmdb.languages() }
        DiscoverOptions(
            movieGenres = movieGenres.await().map { GenreOption(it.id, it.name) },
            showGenres = showGenres.await().map { GenreOption(it.id, it.name) },
            languages = languageOptions(languages.await().map { it.code to it.englishName }),
        ).also { discoverOptionsCache = it }
    }

    private fun MediaKind?.tmdbMedia(): String? = when (this) {
        MediaKind.MOVIE -> "movie"
        MediaKind.SHOW -> "tv"
        null -> null
    }

    /**
     * What the library says about these search results — the user's rating and the watched,
     * watchlist and favorite marks — read from the device alone. Live: a change updates its card. A title the
     * library does not hold is simply absent.
     */
    fun observeLibraryMarks(hits: List<SearchHit>): Flow<LibraryMarks> = combine(
        dao.observeMovieMarks(hits.filter { it.kind == MediaKind.MOVIE }.map { it.tmdbId }),
        dao.observeShowMarks(hits.filter { it.kind == MediaKind.SHOW }.map { it.tmdbId }),
    ) { movies, shows ->
        LibraryMarks(movies.associate { it.tmdbId to it.toMark() }, shows.associate { it.tmdbId to it.toMark() })
    }

    /**
     * The same marks for titles of ONE kind, keyed by TMDB id — the details pages' "Similar" rail,
     * whose entries are all the page's own kind. Live, like the search cards'.
     */
    fun observeLibraryMarks(movie: Boolean, tmdbIds: List<Long>): Flow<Map<Long, LibraryMark>> =
        (if (movie) dao.observeMovieMarks(tmdbIds) else dao.observeShowMarks(tmdbIds))
            .map { rows -> rows.associate { it.tmdbId to it.toMark() } }

    private fun LibraryMarkRow.toMark() = LibraryMark(userRating, watched, watchlisted, favorited, dropped, finished)

    /** The marks of every title the library holds — the person page's read, whose list is too long to name. */
    fun observeAllLibraryMarks(): Flow<LibraryMarks> = combine(dao.observeAllMovieMarks(), dao.observeAllShowMarks()) { movies, shows ->
        LibraryMarks(movies.associate { it.tmdbId to it.toMark() }, shows.associate { it.tmdbId to it.toMark() })
    }

    // ------------------------------------------------------------------ for you (D-046)

    /**
     * The Discover page's "For you" list: every touched title's stored recommendations ranked by
     * [rankForYou]. A local read, never a TMDB call; live, so a mark anywhere re-ranks it.
     */
    fun observeForYou(): Flow<ForYouList> =
        combine(dao.observeForYouMovieSeeds(), dao.observeForYouShowSeeds()) { movies, shows ->
            val seeds = movies.map { it.toForYouSeed(movie = true) } + shows.map { it.toForYouSeed(movie = false) }
            ForYouList(movies.size, shows.size, rankForYou(seeds, Instant.parse(clock.read().now)))
        }.flowOn(Dispatchers.Default)

    private fun ForYouSeedRow.toForYouSeed(movie: Boolean) = ForYouSeed(
        movie = movie,
        tmdbId = tmdbId,
        title = title,
        recommendations = forYouRecommendations(metadataJson, movie),
        rating = rating,
        ratedAt = ratedAt,
        // A movie: any watch. A show: a non-dropped state row IS "an episode watched" (D-010).
        inHistory = if (movie) lastWatch != null else status != null && status != "dropped",
        lastWatch = lastWatch,
        dropped = status == "dropped",
        favoritedAt = favoritedAt,
        watchlistAt = watchlistAt,
    )

    // ------------------------------------------------------------------ people (D-027)

    /**
     * A person's page, live on every view and never stored: there is no people table, so there is
     * nothing to refresh and nothing to fall back to — TMDB being unreachable is the page's error.
     */
    suspend fun person(tmdbId: Long): PersonDetails {
        val body = tmdb.person(tmdbId)
        return try {
            withContext(Dispatchers.Default) { parsePerson(body) }
        } catch (e: SerializationException) {
            throw TmdbException(TmdbException.Reason.UNAVAILABLE, e)
        }
    }

    // ------------------------------------------------------------------ movies

    fun observeMovie(tmdbId: Long): Flow<MovieEntity?> = dao.observeMovieByTmdbId(tmdbId)

    fun observeMovieWatches(tmdbId: Long): Flow<List<WatchEntity>> = dao.observeMovieWatches(tmdbId)

    /** A live view of an untracked movie. Stores nothing. */
    suspend fun previewMovie(tmdbId: Long): MovieEntity =
        tmdb.movie(tmdbId).toEntity(id = 0, now = clock.read().now)

    /** The user's own state of one movie. All empty while the movie is untracked. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeMovieUserState(tmdbId: Long): Flow<MovieUserState> =
        dao.observeMovieByTmdbId(tmdbId).map { it?.id }.distinctUntilChanged().flatMapLatest { id ->
            if (id == null) {
                flowOf(MovieUserState())
            } else {
                combine(
                    dao.observeRating(TARGET_MOVIE, id),
                    dao.observeWatchlisted(TARGET_MOVIE, id),
                    dao.observeFavorited(TARGET_MOVIE, id),
                    dao.observeCopies(TARGET_MOVIE, id),
                ) { rating, watchlisted, favorited, copies ->
                    MovieUserState(rating, watchlisted, favorited, copies.mapNotNull(CopyKind::of).toSet())
                }
            }
        }

    /**
     * The tracking gate for a movie: a first reference fetches it — outside any transaction, so
     * an outage leaves nothing half-written — and the returned writer inserts it inside the
     * caller's own. Every add (a watch, a rating, a listing, a copy) goes through here.
     */
    private suspend fun movieGate(tmdbId: Long): suspend (now: String) -> Long {
        val fetched = if (dao.movieByTmdbId(tmdbId) == null) tmdb.movie(tmdbId) else null
        return { now ->
            dao.movieByTmdbId(tmdbId)?.id ?: dao.insertMovie(checkNotNull(fetched).toEntity(id = 0, now = now))
        }
    }

    /**
     * Logs a watch, materialising the movie first when this is its first reference. [watchedAt]
     * null means now; a past instant backdates the watch and nothing else, a future one is
     * refused. [rating] (1..10) lands in the same transaction; null leaves the rating alone.
     */
    suspend fun markMovieWatched(tmdbId: Long, watchedAt: Instant? = null, rating: Int? = null) {
        require(rating == null || rating in 1..10) { "rating must be 1..10" }
        val ensure = movieGate(tmdbId)
        val reading = clock.read()
        require(watchedAt == null || !watchedAt.isAfter(Instant.parse(reading.now))) { "watched_at is in the future" }
        val at = watchedAt?.let(::storedInstant) ?: reading.now
        db.withTransaction {
            val movieId = ensure(reading.now)
            dao.insertWatch(WatchEntity(targetType = TARGET_MOVIE, targetId = movieId, watchedAt = at))
            send(commands.watch(SyncTarget.Movie(tmdbId), at), reading.now)
            rating?.let {
                dao.upsertRating(RatingEntity(TARGET_MOVIE, movieId, it, reading.now))
                mirror(SYNC_RATING, TARGET_MOVIE, tmdbId, SYNC_SET, it, reading.now)
                send(commands.rate(SyncTarget.Movie(tmdbId), it, reading.now), reading.now)
            }
        }
        afterWrite()
    }

    /** Sets or — with null — clears the rating. Rating is a tracking action; clearing is not. */
    suspend fun rateMovie(tmdbId: Long, rating: Int?) {
        require(rating == null || rating in 1..10) { "rating must be 1..10" }
        if (rating == null) {
            removeFromMovie(tmdbId) { id, now ->
                dao.deleteRating(TARGET_MOVIE, id)
                mirror(SYNC_RATING, TARGET_MOVIE, tmdbId, SYNC_DELETE, null, now)
                send(commands.unrate(SyncTarget.Movie(tmdbId)), now)
            }
        } else {
            addToMovie(tmdbId) { id, now ->
                dao.upsertRating(RatingEntity(TARGET_MOVIE, id, rating, now))
                mirror(SYNC_RATING, TARGET_MOVIE, tmdbId, SYNC_SET, rating, now)
                send(commands.rate(SyncTarget.Movie(tmdbId), rating, now), now)
            }
        }
    }

    suspend fun setMovieWatchlisted(tmdbId: Long, on: Boolean) = if (on) {
        addToMovie(tmdbId) { id, now ->
            dao.insertWatchlist(WatchlistEntity(TARGET_MOVIE, id, now))
            mirror(SYNC_WATCHLIST, TARGET_MOVIE, tmdbId, SYNC_SET, null, now)
            send(commands.watchlist(SyncTarget.Movie(tmdbId), true, now), now)
        }
    } else {
        removeFromMovie(tmdbId) { id, now ->
            dao.deleteWatchlist(TARGET_MOVIE, id)
            mirror(SYNC_WATCHLIST, TARGET_MOVIE, tmdbId, SYNC_DELETE, null, now)
            send(commands.watchlist(SyncTarget.Movie(tmdbId), false, now), now)
        }
    }

    suspend fun setMovieFavorited(tmdbId: Long, on: Boolean) = if (on) {
        addToMovie(tmdbId) { id, now ->
            dao.insertFavorite(FavoriteEntity(TARGET_MOVIE, id, now))
            mirror(SYNC_FAVORITE, TARGET_MOVIE, tmdbId, SYNC_SET, null, now)
            send(commands.favorite(SyncTarget.Movie(tmdbId), true, now), now)
        }
    } else {
        removeFromMovie(tmdbId) { id, now ->
            dao.deleteFavorite(TARGET_MOVIE, id)
            mirror(SYNC_FAVORITE, TARGET_MOVIE, tmdbId, SYNC_DELETE, null, now)
            send(commands.favorite(SyncTarget.Movie(tmdbId), false, now), now)
        }
    }

    suspend fun setMovieCopy(tmdbId: Long, kind: CopyKind, owned: Boolean) = if (copyKindManaged(kind)) Unit else if (owned) {
        addToMovie(tmdbId) { id, now ->
            dao.insertCopy(CopyEntity(TARGET_MOVIE, id, kind.value, now))
            send(commands.copy(SyncTarget.Movie(tmdbId), kind.value, true, now), now)
        }
    } else {
        removeFromMovie(tmdbId) { id, now ->
            dao.deleteCopy(TARGET_MOVIE, id, kind.value)
            send(commands.copy(SyncTarget.Movie(tmdbId), kind.value, false, now), now)
        }
    }

    private suspend fun addToMovie(tmdbId: Long, write: suspend (movieId: Long, now: String) -> Unit) {
        val ensure = movieGate(tmdbId)
        val now = clock.read().now
        db.withTransaction { write(ensure(now), now) }
        afterWrite()
    }

    /** A removal never fetches: an untracked movie has nothing to remove. The catalog row stays. */
    private suspend fun removeFromMovie(tmdbId: Long, write: suspend (movieId: Long, now: String) -> Unit) {
        val now = clock.read().now
        db.withTransaction { dao.movieByTmdbId(tmdbId)?.let { write(it.id, now) } }
        afterWrite()
    }

    /**
     * Refreshes a tracked movie whose snapshot is older than [STALE_AFTER], or predates a section
     * the page reads (which is how a movie tracked by an older build fills in, once). An outage
     * is the caller's to swallow: the stored snapshot keeps rendering.
     */
    suspend fun refreshMovieIfStale(tmdbId: Long) {
        val movie = dao.movieByTmdbId(tmdbId) ?: return
        val age = runCatching { Duration.between(Instant.parse(movie.fetchedAt), Instant.now()) }.getOrNull()
        if (age != null && age < STALE_AFTER && !movieSnapshotIncomplete(movie.metadataJson)) return
        refreshMovie(tmdbId)
    }

    /** Re-fetches a tracked movie whatever its age: the catalog refresh's per-movie step. */
    override suspend fun refreshMovie(tmdbId: Long) {
        val movie = dao.movieByTmdbId(tmdbId) ?: return
        val fetched = tmdb.movie(tmdbId)
        dao.updateMovie(fetched.toEntity(id = movie.id, now = clock.read().now))
    }

    // ------------------------------------------------------------------ shows

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeShow(tmdbId: Long): Flow<ShowBundle?> =
        dao.observeShowByTmdbId(tmdbId).flatMapLatest { show ->
            if (show == null) {
                flowOf(null)
            } else {
                combine(
                    dao.observeSeasons(show.id),
                    dao.observeEpisodes(show.id),
                    dao.observeShowWatches(show.id),
                    dao.observeShowState(show.id),
                ) { seasons, episodes, watches, state ->
                    val today = clock.read().today
                    val byEpisode = watches.groupBy { it.targetId }
                    ShowBundle(
                        show = show,
                        seasons = seasons,
                        episodes = episodes,
                        watches = byEpisode,
                        status = ShowStatus.of(state?.status),
                        progress = showProgress(episodes.map { it.ref() }, byEpisode.keys, today),
                        today = today,
                    )
                }
            }
        }

    /**
     * A live view of an untracked show: the root document, plus one season's episodes when a
     * season page is asking. Stores nothing — tracking is what materialises a show.
     */
    suspend fun previewShow(tmdbId: Long, seasonNumber: Int?): ShowBundle {
        val reading = clock.read()
        val root = tmdb.show(tmdbId)
        val season = seasonNumber?.let { tmdb.season(tmdbId, it) }
        return ShowBundle(
            show = root.toEntity(id = 0, now = reading.now),
            // The season being looked at carries its own snapshot, as a stored one would.
            seasons = root.value.seasons.map {
                val row = it.toEntity(showId = 0, id = 0)
                if (season != null && it.seasonNumber == seasonNumber) {
                    row.copy(metadataJson = season.body, fetchedAt = reading.now)
                } else {
                    row
                }
            },
            episodes = season?.value?.episodes.orEmpty().map { it.toEntity(0, 0, seasonNumber ?: 0, 0) },
            watches = emptyMap(),
            status = null,
            progress = ShowProgress(0, 0),
            today = reading.today,
        )
    }

    /**
     * The tracking gate: returns the local id of a show, materialising the show, every season
     * and every episode on first reference. All fetching happens before the one transaction, so
     * an outage leaves nothing half-written.
     */
    suspend fun trackShow(tmdbId: Long): Long {
        dao.showByTmdbId(tmdbId)?.let { return it.id }
        val root = tmdb.show(tmdbId)
        val seasons = root.value.seasons.map { tmdb.season(tmdbId, it.seasonNumber) }
        val now = clock.read().now
        return db.withTransaction {
            dao.showByTmdbId(tmdbId)?.id ?: run {
                val showId = dao.insertShow(root.toEntity(id = 0, now = now))
                seasons.forEach { writeSeason(showId, it, root.value, now) }
                showId
            }
        }
    }

    /** The user's own state of one show. All empty while the show is untracked. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeShowUserState(tmdbId: Long): Flow<ShowUserState> =
        dao.observeShowByTmdbId(tmdbId).map { it?.id }.distinctUntilChanged().flatMapLatest { id ->
            if (id == null) {
                flowOf(ShowUserState())
            } else {
                combine(
                    dao.observeRating(TARGET_SHOW, id),
                    dao.observeWatchlisted(TARGET_SHOW, id),
                    dao.observeFavorited(TARGET_SHOW, id),
                    dao.observeSeasonCopies(id),
                    dao.observeEpisodeRatings(id),
                ) { rating, watchlisted, favorited, copies, episodeRatings ->
                    ShowUserState(
                        rating = rating,
                        watchlisted = watchlisted,
                        favorited = favorited,
                        seasonCopies = copies.groupBy({ it.seasonNumber }, { CopyKind.of(it.kind) })
                            .mapValues { (_, kinds) -> kinds.filterNotNull().toSet() },
                        episodeRatings = episodeRatings.associate { it.episodeId to it.rating },
                    )
                }
            }
        }

    /** Sets or — with null — clears the show's rating. Rating is a tracking action; clearing is not. */
    suspend fun rateShow(tmdbId: Long, rating: Int?) {
        require(rating == null || rating in 1..10) { "rating must be 1..10" }
        if (rating == null) {
            removeFromShow(tmdbId) { id, now ->
                dao.deleteRating(TARGET_SHOW, id)
                mirror(SYNC_RATING, TARGET_SHOW, tmdbId, SYNC_DELETE, null, now)
                send(commands.unrate(SyncTarget.Show(tmdbId)), now)
            }
        } else {
            addToShow(tmdbId) { id, now ->
                dao.upsertRating(RatingEntity(TARGET_SHOW, id, rating, now))
                mirror(SYNC_RATING, TARGET_SHOW, tmdbId, SYNC_SET, rating, now)
                send(commands.rate(SyncTarget.Show(tmdbId), rating, now), now)
            }
        }
    }

    /**
     * Sets or — with null — clears one episode's rating without logging a watch. Rating is a
     * tracking action, so an untracked show is fetched first; clearing never fetches.
     */
    suspend fun rateEpisode(showTmdbId: Long, seasonNumber: Int, number: Int, rating: Int?) {
        require(rating == null || rating in 1..10) { "rating must be 1..10" }
        if (rating == null) {
            removeFromShow(showTmdbId) { id, now ->
                dao.episodeByKey(id, seasonNumber, number)?.let {
                    dao.deleteRating(TARGET_EPISODE, it.id)
                    mirror(SYNC_RATING, TARGET_EPISODE, showTmdbId, SYNC_DELETE, null, now, seasonNumber, number)
                    send(commands.unrate(it.target(showTmdbId)), now)
                }
            }
        } else {
            addToShow(showTmdbId) { id, now ->
                val episode = dao.episodeByKey(id, seasonNumber, number)
                    ?: throw NoSuchElementException("episode $seasonNumber x $number")
                dao.upsertRating(RatingEntity(TARGET_EPISODE, episode.id, rating, now))
                mirror(SYNC_RATING, TARGET_EPISODE, showTmdbId, SYNC_SET, rating, now, seasonNumber, number)
                send(commands.rate(episode.target(showTmdbId), rating, now), now)
            }
        }
    }

    suspend fun setShowWatchlisted(tmdbId: Long, on: Boolean) = if (on) {
        addToShow(tmdbId) { id, now ->
            dao.insertWatchlist(WatchlistEntity(TARGET_SHOW, id, now))
            mirror(SYNC_WATCHLIST, TARGET_SHOW, tmdbId, SYNC_SET, null, now)
            send(commands.watchlist(SyncTarget.Show(tmdbId), true, now), now)
        }
    } else {
        removeFromShow(tmdbId) { id, now ->
            dao.deleteWatchlist(TARGET_SHOW, id)
            mirror(SYNC_WATCHLIST, TARGET_SHOW, tmdbId, SYNC_DELETE, null, now)
            send(commands.watchlist(SyncTarget.Show(tmdbId), false, now), now)
        }
    }

    suspend fun setShowFavorited(tmdbId: Long, on: Boolean) = if (on) {
        addToShow(tmdbId) { id, now ->
            dao.insertFavorite(FavoriteEntity(TARGET_SHOW, id, now))
            mirror(SYNC_FAVORITE, TARGET_SHOW, tmdbId, SYNC_SET, null, now)
            send(commands.favorite(SyncTarget.Show(tmdbId), true, now), now)
        }
    } else {
        removeFromShow(tmdbId) { id, now ->
            dao.deleteFavorite(TARGET_SHOW, id)
            mirror(SYNC_FAVORITE, TARGET_SHOW, tmdbId, SYNC_DELETE, null, now)
            send(commands.favorite(SyncTarget.Show(tmdbId), false, now), now)
        }
    }

    /**
     * The show-wide copy action: a fan-out over every NON-SPECIAL season, since a show is never
     * itself owned. Specials are managed from their own season.
     */
    suspend fun setShowCopy(tmdbId: Long, kind: CopyKind, owned: Boolean) = if (copyKindManaged(kind)) Unit else if (owned) {
        addToShow(tmdbId) { id, now ->
            // The server takes no show-wide copy: it would fan out over the seasons IT holds. The
            // rows written here go as one command per season (D-040).
            dao.seasons(id).filter { it.seasonNumber > 0 }.forEach {
                dao.insertCopy(CopyEntity(TARGET_SEASON, it.id, kind.value, now))
                send(commands.copy(SyncTarget.Season(tmdbId, it.seasonNumber), kind.value, true, now), now)
            }
        }
    } else {
        removeFromShow(tmdbId) { id, now ->
            dao.seasons(id).filter { it.seasonNumber > 0 }.forEach {
                dao.deleteCopy(TARGET_SEASON, it.id, kind.value)
                send(commands.copy(SyncTarget.Season(tmdbId, it.seasonNumber), kind.value, false, now), now)
            }
        }
    }

    /** An add tracks the show first ([trackShow] fetches outside the transaction). */
    private suspend fun addToShow(tmdbId: Long, write: suspend (showId: Long, now: String) -> Unit) {
        val showId = trackShow(tmdbId)
        val now = clock.read().now
        db.withTransaction { write(showId, now) }
        afterWrite()
    }

    /** A removal never fetches: an untracked show has nothing to remove. The catalog rows stay. */
    private suspend fun removeFromShow(tmdbId: Long, write: suspend (showId: Long, now: String) -> Unit) {
        val now = clock.read().now
        db.withTransaction { dao.showByTmdbId(tmdbId)?.let { write(it.id, now) } }
        afterWrite()
    }

    /**
     * Drops a show, or takes the drop back. Neither is a tracking action: only a started show —
     * one with a state row — can be dropped, so nothing is fetched. Dropping is sticky through
     * every recompute. Un-dropping lands on `watching` and recomputes in the same transaction,
     * which is what brings a finished show back as watched and collapses one whose watches are gone.
     */
    suspend fun setShowDropped(tmdbId: Long, dropped: Boolean) {
        val reading = clock.read()
        db.withTransaction {
            val show = dao.showByTmdbId(tmdbId) ?: return@withTransaction
            val state = dao.showState(show.id)
            check(state != null) { "a show that was never started cannot be dropped" }
            val isDropped = state.status == ShowStatus.DROPPED.value
            if (dropped && !isDropped) {
                dao.updateShowStateStatus(show.id, ShowStatus.DROPPED.value, reading.now)
                send(commands.drop(tmdbId, true, reading.now), reading.now)
            } else if (!dropped && isDropped) {
                dao.updateShowStateStatus(show.id, ShowStatus.WATCHING.value, reading.now)
                recompute(show.id, reading)
                send(commands.drop(tmdbId, false, reading.now), reading.now)
            }
        }
        afterWrite()
    }

    /**
     * Refreshes a tracked show whose snapshot is older than [STALE_AFTER], or predates a section
     * the page reads (which is how a show tracked by an older build fills in, once): the root, any season
     * it did not have, and its open seasons (the latest, plus any with an undated or future
     * episode). A closed season is not re-fetched. Episodes TMDB no longer lists are kept — they
     * may carry watches. Then the status is recomputed, which is what notices a newly aired
     * episode.
     */
    suspend fun refreshShowIfStale(tmdbId: Long) {
        val show = dao.showByTmdbId(tmdbId) ?: return
        val age = runCatching { Duration.between(Instant.parse(show.fetchedAt), Instant.now()) }.getOrNull()
        if (age != null && age < STALE_AFTER && !showSnapshotIncomplete(show.metadataJson)) {
            db.withTransaction { recompute(show.id, clock.read()) }
            return
        }
        refreshShow(tmdbId)
    }

    /**
     * Re-fetches a tracked show whatever its age — the catalog refresh's per-show step, and what
     * a stale page view runs: the root, any season the device did not have, and the open seasons.
     * A new season materialised here is what brings a finished show back to Up Next.
     */
    override suspend fun refreshShow(tmdbId: Long) = refreshShow(tmdbId, alsoSeasons = emptySet())

    /**
     * The show page's pull-to-refresh: the root — the show's own score and each season's live in
     * its body — and EVERY season TMDB lists, closed ones and Specials included, since an
     * episode's score and votes live in its season's body. Everything is fetched before anything
     * is written, so a failure leaves the stored snapshot whole. An untracked show is a no-op.
     */
    suspend fun refreshShowFully(tmdbId: Long) = refreshShow(tmdbId, alsoSeasons = emptySet(), everySeason = true)

    /**
     * [alsoSeasons] are re-fetched whether open or not: Up Next's pull-to-refresh names the season
     * each card's episode is in, which is where the card's score lives. [everySeason] re-fetches
     * them all.
     */
    private suspend fun refreshShow(tmdbId: Long, alsoSeasons: Set<Int>, everySeason: Boolean = false) {
        val show = dao.showByTmdbId(tmdbId) ?: return
        val root = tmdb.show(tmdbId)
        val reading = clock.read()
        val fetchedBySeason = dao.seasons(show.id).associate { it.seasonNumber to it.fetchedAt }
        val held = fetchedBySeason.keys
        val episodes = dao.episodes(show.id)
        val latest = root.value.seasons.maxOfOrNull { it.seasonNumber }
        // Open: an undated or future episode — or one that aired since the season's own snapshot,
        // the day its dates and what follows it are most likely to have moved.
        val open = episodes
            .filter { episode ->
                val fetched = fetchedBySeason[episode.seasonNumber]
                episode.seasonNumber > 0 && (
                    episode.airDate == null || episode.airDate > reading.today ||
                        (fetched != null && airedSinceFetch(fetched, episode.airDate, UserZone.current))
                    )
            }
            .map { it.seasonNumber }.toSet()
        val wanted = root.value.seasons.map { it.seasonNumber }
            .filter { everySeason || it !in held || it == latest || it in open || it in alsoSeasons }
        val seasons = wanted.map { tmdb.season(tmdbId, it) }
        db.withTransaction {
            dao.updateShow(root.toEntity(id = show.id, now = reading.now))
            seasons.forEach { writeSeason(show.id, it, root.value, reading.now) }
            recompute(show.id, reading)
        }
    }

    /**
     * Refreshes one season of a tracked show when its own snapshot is missing — every season
     * stored before the body was kept, which is how those fill in, once — predates a section the
     * pages read ([seasonSnapshotIncomplete]), or is older than [STALE_AFTER]. It is the season page's refresh: the show's own leaves a closed season alone.
     * An outage is the caller's to swallow; the stored season keeps rendering.
     */
    suspend fun refreshSeasonIfStale(tmdbId: Long, seasonNumber: Int) {
        val show = dao.showByTmdbId(tmdbId) ?: return
        val season = dao.seasons(show.id).firstOrNull { it.seasonNumber == seasonNumber } ?: return
        val age = season.fetchedAt?.let { runCatching { Duration.between(Instant.parse(it), Instant.now()) }.getOrNull() }
        val body = season.metadataJson
        if (body != null && age != null && age < STALE_AFTER && !seasonSnapshotIncomplete(body)) return
        val fetched = tmdb.season(tmdbId, seasonNumber)
        val reading = clock.read()
        db.withTransaction {
            writeSeason(show.id, fetched, root = null, now = reading.now)
            recompute(show.id, reading)
        }
    }

    /**
     * One season's copy (D-021) — Specials included, which the show-wide action leaves out.
     * Adding is a tracking action; removing never fetches.
     */
    suspend fun setSeasonCopy(tmdbId: Long, seasonNumber: Int, kind: CopyKind, owned: Boolean) = if (copyKindManaged(kind)) Unit else if (owned) {
        addToShow(tmdbId) { id, now ->
            val season = dao.seasons(id).firstOrNull { it.seasonNumber == seasonNumber }
                ?: throw NoSuchElementException("season $seasonNumber")
            dao.insertCopy(CopyEntity(TARGET_SEASON, season.id, kind.value, now))
            send(commands.copy(SyncTarget.Season(tmdbId, seasonNumber), kind.value, true, now), now)
        }
    } else {
        removeFromShow(tmdbId) { id, now ->
            dao.seasons(id).firstOrNull { it.seasonNumber == seasonNumber }?.let {
                dao.deleteCopy(TARGET_SEASON, it.id, kind.value)
                send(commands.copy(SyncTarget.Season(tmdbId, seasonNumber), kind.value, false, now), now)
            }
        }
    }

    /**
     * Upserts one season and its episodes by their natural keys, keeping local ids stable.
     * [root] lends the show's own poster for a season whose document has none; without it the
     * stored one is kept.
     */
    private suspend fun writeSeason(showId: Long, fetched: Fetched<TmdbSeason>, root: TmdbShow?, now: String) {
        val season = fetched.value
        val summary = root?.seasons?.firstOrNull { it.seasonNumber == season.seasonNumber }
        val existing = dao.seasons(showId).firstOrNull { it.seasonNumber == season.seasonNumber }
        val row = SeasonEntity(
            id = existing?.id ?: 0,
            showId = showId,
            seasonNumber = season.seasonNumber,
            name = season.name.clean(),
            airDate = season.airDate.clean(),
            overview = season.overview.clean(),
            posterPath = season.posterPath ?: summary?.posterPath ?: existing?.posterPath,
            episodeCount = season.episodes.size,
            metadataJson = fetched.body,
            fetchedAt = now,
        )
        val seasonId = if (existing == null) dao.insertSeason(row) else row.id.also { dao.updateSeason(row) }
        for (episode in season.episodes) {
            val held = dao.episodeByKey(showId, season.seasonNumber, episode.episodeNumber)
            val entity = episode.toEntity(showId, seasonId, season.seasonNumber, held?.id ?: 0)
            if (held == null) dao.insertEpisode(entity) else dao.updateEpisode(entity)
        }
    }

    // ------------------------------------------------------------------ watches

    /**
     * Logs one episode watch. Tracks the show first when it is not yet held.
     *
     * [watchedAt] null means now; a past instant backdates the watch and nothing else — the
     * rating's timestamp and the recompute keep the real clock, or "aired" would be decided as of
     * then. A future instant is refused. [rating] (1..10), when given, lands in the same
     * transaction and overwrites the episode's rating; null leaves it alone.
     */
    suspend fun markEpisodeWatched(
        showTmdbId: Long,
        season: Int,
        number: Int,
        watchedAt: Instant? = null,
        rating: Int? = null,
    ) {
        require(rating == null || rating in 1..10) { "rating must be 1..10" }
        val showId = trackShow(showTmdbId)
        val reading = clock.read()
        require(watchedAt == null || !watchedAt.isAfter(Instant.parse(reading.now))) { "watched_at is in the future" }
        val at = watchedAt?.let(::storedInstant) ?: reading.now
        db.withTransaction {
            val episode = dao.episodeByKey(showId, season, number)
                ?: throw NoSuchElementException("episode S${season}E$number")
            dao.insertWatch(WatchEntity(targetType = TARGET_EPISODE, targetId = episode.id, watchedAt = at))
            send(commands.watch(episode.target(showTmdbId), at), reading.now)
            rating?.let {
                dao.upsertRating(RatingEntity(TARGET_EPISODE, episode.id, it, reading.now))
                mirror(SYNC_RATING, TARGET_EPISODE, showTmdbId, SYNC_SET, it, reading.now, season, number)
                send(commands.rate(episode.target(showTmdbId), it, reading.now), reading.now)
            }
            recompute(showId, reading)
        }
        afterWrite()
    }

    /**
     * The bulk mark: every aired, non-special episode of the show — or of one season — gets a
     * watch, and the status is recomputed once. Returns how many were marked. The eligibility is
     * D-012's predicate, the same one the recompute uses.
     *
     * [rewatch] false marks only the episodes not watched yet; true gives every eligible episode
     * a NEW entry. [mode] says when they were watched; it moves `watched_at` and nothing else —
     * "aired" is still decided by the real clock. A mode that cannot date every episode (a season
     * premiere mode with an unusable premiere and no fallback) is refused before anything is written.
     */
    suspend fun markAiredWatched(
        showTmdbId: Long,
        season: Int?,
        rewatch: Boolean = false,
        mode: BulkWatchMode = BulkWatchMode.Now,
    ): Int {
        val showId = trackShow(showTmdbId)
        val reading = clock.read()
        val now = Instant.parse(reading.now)
        val picked = when (mode) {
            is BulkWatchMode.Fixed -> mode.at
            is BulkWatchMode.SeasonAir -> mode.fallback
            else -> null
        }
        require(picked == null || !picked.isAfter(now)) { "watched_at is in the future" }
        val zone = UserZone.current
        val marked = db.withTransaction {
            val watched = dao.watchedEpisodeIds(showId).toSet()
            val premieres = dao.seasons(showId).associate { it.seasonNumber to it.airDate }
            val targets = dao.episodes(showId).filter {
                (season == null || it.seasonNumber == season) &&
                    it.ref().isEligible(reading.today) && (rewatch || it.id !in watched)
            }
            val watches = targets.map {
                val at = bulkWatchInstant(mode, it.airDate, premieres[it.seasonNumber], reading.today, zone, reading.now)
                requireNotNull(at) { "season ${it.seasonNumber} has no premiere date and no fallback was given" }
                WatchEntity(targetType = TARGET_EPISODE, targetId = it.id, watchedAt = at)
            }
            dao.insertWatches(watches)
            // A bulk mark is not a command: the server would judge "every aired episode" by its own
            // catalog and its own today. It is sent as the rows written here, each with its instant.
            targets.zip(watches).forEach { (episode, watch) ->
                send(commands.watch(episode.target(showTmdbId), watch.watchedAt), reading.now)
            }
            recompute(showId, reading)
            targets.size
        }
        afterWrite()
        return marked
    }

    /** Removes one watch entry and recomputes in the same transaction, as marking does. */
    suspend fun deleteWatch(watchId: Long) {
        val reading = clock.read()
        db.withTransaction {
            val watch = dao.watchById(watchId) ?: return@withTransaction
            dao.deleteWatch(watchId)
            if (watch.targetType == TARGET_EPISODE) {
                dao.episodeById(watch.targetId)?.let { episode ->
                    recompute(episode.showId, reading)
                    dao.showById(episode.showId)?.let {
                        send(commands.watchDelete(episode.target(it.tmdbId), watch.watchedAt), reading.now)
                    }
                }
            } else {
                dao.movieById(watch.targetId)?.let {
                    send(commands.watchDelete(SyncTarget.Movie(it.tmdbId), watch.watchedAt), reading.now)
                }
            }
        }
        afterWrite()
    }

    /*
     * The history page's wider removals. Each takes local ids, removes every matching entry and —
     * for episodes — recomputes the show once in the same transaction, as [deleteWatch] does. The
     * catalog rows stay. A movie has no stored state, so its removal has nothing to recompute.
     */

    /*
     * The server has no "remove every watch of" command: each removed entry is one watchDelete,
     * naming its instant, so both logs lose the same rows. They are read before the delete.
     */

    suspend fun removeMovieFromHistory(movieId: Long) {
        val now = clock.read().now
        db.withTransaction {
            val removed = dao.targetWatches(TARGET_MOVIE, movieId)
            dao.deleteTargetWatches(TARGET_MOVIE, movieId)
            dao.movieById(movieId)?.let { movie ->
                removed.forEach { send(commands.watchDelete(SyncTarget.Movie(movie.tmdbId), it.watchedAt), now) }
            }
        }
        afterWrite()
    }

    suspend fun removeEpisodeFromHistory(episodeId: Long) {
        val reading = clock.read()
        db.withTransaction {
            val removed = dao.targetWatches(TARGET_EPISODE, episodeId)
            dao.deleteTargetWatches(TARGET_EPISODE, episodeId)
            dao.episodeById(episodeId)?.let { episode ->
                recompute(episode.showId, reading)
                dao.showById(episode.showId)?.let { show ->
                    removed.forEach { send(commands.watchDelete(episode.target(show.tmdbId), it.watchedAt), reading.now) }
                }
            }
        }
        afterWrite()
    }

    /** Every watch of every episode of one season of the show. */
    suspend fun removeSeasonFromHistory(showId: Long, season: Int) {
        val reading = clock.read()
        db.withTransaction {
            val removed = dao.episodeWatchAddresses(showId, season)
            dao.deleteSeasonWatches(showId, season)
            recompute(showId, reading)
            sendWatchDeletes(showId, removed, reading.now)
        }
        afterWrite()
    }

    /** Every episode watch of the show, specials included. */
    suspend fun removeShowFromHistory(showId: Long) {
        val reading = clock.read()
        db.withTransaction {
            val removed = dao.episodeWatchAddresses(showId, season = null)
            dao.deleteShowWatches(showId)
            recompute(showId, reading)
            sendWatchDeletes(showId, removed, reading.now)
        }
        afterWrite()
    }

    private suspend fun sendWatchDeletes(showId: Long, removed: List<EpisodeWatchAddress>, now: String) {
        val show = dao.showById(showId) ?: return
        removed.forEach { send(commands.watchDelete(it.target(show.tmdbId), it.watchedAt), now) }
    }

    /** The single writer of `user_show_states` (D-010). Must run inside a transaction. */
    private suspend fun recompute(showId: Long, reading: ClockReading) {
        val current = dao.showState(showId)
        val next = recomputeShowStatus(
            current = ShowStatus.of(current?.status),
            episodes = dao.episodes(showId).map { it.ref() },
            watched = dao.watchedEpisodeIds(showId).toSet(),
            today = reading.today,
        )
        when {
            next == null -> if (current != null) dao.deleteShowState(showId)
            next.value != current?.status ->
                dao.upsertShowState(ShowStateEntity(showId, next.value, reading.now))
        }
    }

    /** Every tracked title with what refers to it: the catalog refresh picks the due ones. */
    override suspend fun refreshCandidates(): RefreshCandidates {
        // Older than the active interval is the cutoff's own business; the window only has to
        // reach back that far.
        val today = clock.read().today
        val since = LocalDate.parse(today).minusDays(ACTIVE_REFRESH_INTERVAL.toDays()).toString()
        val aired = dao.recentlyAiredSeasons(since, today)
            .filter { airedSinceFetch(it.fetchedAt, it.lastAired, UserZone.current) }
            .map { it.tmdbId }.toSet()
        return RefreshCandidates(
            movies = dao.refreshMovieRows().map {
                RefreshCandidate(it.tmdbId, it.fetchedAt, listed = it.listed, held = it.watched, ended = true)
            },
            shows = dao.refreshShowRows().map {
                RefreshCandidate(
                    tmdbId = it.tmdbId,
                    fetchedAt = it.fetchedAt,
                    listed = it.listed,
                    held = it.followed,
                    ended = showEnded(it.showStatus),
                    airedSinceFetch = it.tmdbId in aired,
                )
            },
        )
    }

    /**
     * The status sweep: recomputes every followed show against today. It needs no network, and is
     * what flips `watched` back to `watching` when an episode aired with nothing fetched.
     */
    override suspend fun recomputeFollowedShows() {
        for (showId in dao.followedShowIds()) {
            db.withTransaction { recompute(showId, clock.read()) }
        }
    }

    // ------------------------------------------------------------------ up next

    /**
     * Up Next's pull-to-refresh: re-fetches every listed show whatever its age — the root, its new
     * and open seasons, and the season of the card's own episode, closed or not, since that
     * season's body is where the card's TMDB score is read from. One show at a time, with the
     * catalog refresh's guards: three outages in a row abandon the rest, and a missing or refused
     * key stops at once. A failed show keeps its stored snapshot.
     */
    suspend fun refreshUpNext(items: List<UpNextItem>): UpNextRefreshReport {
        val breaker = ProviderBreaker()
        var refreshed = 0
        var failed = 0
        var reason: TmdbException.Reason? = null
        for (item in items) {
            try {
                refreshShow(item.show.tmdbId, alsoSeasons = setOf(item.episode.seasonNumber))
                breaker.observe(false)
                refreshed++
            } catch (e: TmdbException) {
                failed++
                if (reason == null) reason = e.reason
                when (e.reason) {
                    TmdbException.Reason.UNAVAILABLE -> breaker.observe(true)
                    TmdbException.Reason.NO_KEY, TmdbException.Reason.BAD_KEY ->
                        return UpNextRefreshReport(refreshed, failed, reason)
                    else -> breaker.observe(false)
                }
                if (breaker.open) break
            }
        }
        return UpNextRefreshReport(refreshed, failed, reason)
    }

    /**
     * One entry per started, not-dropped show with an episode after its highest watched one,
     * most recently watched first. A pure local read.
     */
    fun observeUpNext(): Flow<List<UpNextItem>> =
        combine(
            dao.observeStartedShows(),
            dao.observeShowStates(),
            dao.observeAllEpisodeRatings(),
        ) { started, states, ratings ->
            val rated = ratings.associate { it.episodeId to it.rating }
            val today = clock.read().today
            val ids = started.map { it.showId }
            val shows = dao.showsByIds(ids).associateBy { it.id }
            val episodes = dao.episodesForShows(ids).groupBy { it.showId }
            val seasons = dao.seasonsForShows(ids).associateBy { it.id }
            val watched = dao.allWatchedEpisodeIds().toSet()
            val status = states.associate { it.showId to ShowStatus.of(it.status) }
            started.mapNotNull { row ->
                val show = shows[row.showId] ?: return@mapNotNull null
                val all = episodes[row.showId].orEmpty()
                val refs = all.map { it.ref() }
                val pick = upNextEpisode(status[row.showId], refs, watched) ?: return@mapNotNull null
                val episode = all.first { it.id == pick.id }
                UpNextItem(
                    show = show,
                    episode = episode,
                    posterPath = seasons[episode.seasonId]?.posterPath ?: show.posterPath,
                    lastWatchedAt = row.lastWatchedAt,
                    aired = pick.isEligible(today),
                    marker = episodeMarker(episode.episodeType, episode.episodeNumber),
                    progress = showProgress(refs, watched, today),
                    // Out of the season's stored body, as the episode page and the history feed read it.
                    score = parseEpisodeScores(seasons[episode.seasonId]?.metadataJson)[episode.episodeNumber],
                    userRating = rated[episode.id],
                )
            }.sortedWith(
                compareByDescending<UpNextItem> { it.lastWatchedAt }
                    .thenByDescending { it.show.title.lowercase() }
                    .thenByDescending { it.show.id },
            )
        }

    // ------------------------------------------------------------------ history

    /**
     * The first [limit] watches of the feed, live: a watch logged or removed anywhere re-emits.
     * One row more than asked is read, which is how [HistoryPage.hasMore] is known without a count.
     */
    fun observeHistory(type: HistoryType, newestFirst: Boolean, limit: Int): Flow<HistoryPage> {
        val rows = if (newestFirst) {
            dao.observeHistoryNewest(type.target, limit + 1)
        } else {
            dao.observeHistoryOldest(type.target, limit + 1)
        }
        return rows.map { list ->
            val shown = list.take(limit)
            // An episode's score lives in its season's stored body, as the episode page reads it:
            // one read and one parse per season on the page.
            val scores = dao.seasonBodies(shown.mapNotNull { it.seasonId }.distinct())
                .associate { it.id to parseEpisodeScores(it.metadataJson) }
            HistoryPage(shown.mapNotNull { it.toItem(scores) }, hasMore = list.size > limit)
        }
    }

    // ------------------------------------------------------------------ lists

    /**
     * One list, whole and unordered — `orderList` is its page's order. Live: a title added,
     * removed, dropped or watched anywhere re-emits. A pure local read.
     */
    fun observeList(key: ListKey): Flow<List<ListEntry>> = when (key) {
        ListKey.WATCHLIST -> dao.observeWatchlistRows()
        ListKey.FAVORITES -> dao.observeFavoriteRows()
        ListKey.DROPPED -> dao.observeDroppedRows()
    }.map { rows -> rows.map { it.toEntry() } }

    /** Every list's card for the Lists page: all three, always, in [ListKey]'s order. */
    fun observeListSummaries(): Flow<List<Pair<ListKey, ListSummary>>> =
        combine(ListKey.entries.map { key -> observeList(key).map { key to summarize(it) } }) { it.toList() }

    // ------------------------------------------------------------------ custom lists (D-048)
    // The user's own named lists. A place on one is a reference like a watchlist row — adding an
    // untracked title materialises it through the same gate — but it is never mirrored to TMDB
    // and changes neither the refresh cadence nor the upcoming calendar, For you or Stats. While
    // linked every write queues its command in the same transaction.

    private fun CustomListEntity.toDomain() = CustomList(uid, name, description, orderBy, orderDir, createdAt)

    /** Every custom list's card, by creation date then id — the snapshot's and the backup file's order. Live. */
    fun observeCustomLists(): Flow<List<CustomListCard>> =
        combine(dao.observeCustomLists(), dao.observeAllCustomListRows()) { lists, rows ->
            val items = rows.groupBy { it.listId }
            lists.map { l ->
                val list = l.toDomain()
                CustomListCard(list, summarizeCustomList(items[l.id].orEmpty().map { it.toEntry() }, list.orderBy, list.descending))
            }
        }

    /** One custom list with its items; null once the list is gone. Live. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeCustomList(uid: String): Flow<CustomListPage?> =
        dao.observeCustomListByUid(uid).distinctUntilChanged().flatMapLatest { l ->
            if (l == null) flowOf(null) else dao.observeCustomListRows(l.id).map { rows -> CustomListPage(l.toDomain(), rows.map { it.toEntry() }) }
        }

    /** The wire ids of the custom lists a movie or a show is on. Empty while the title is untracked. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeTitleLists(kind: MediaKind, tmdbId: Long): Flow<Set<String>> {
        val type = if (kind == MediaKind.MOVIE) TARGET_MOVIE else TARGET_SHOW
        val localId = if (kind == MediaKind.MOVIE) dao.observeMovieByTmdbId(tmdbId).map { it?.id } else dao.observeShowByTmdbId(tmdbId).map { it?.id }
        return localId.distinctUntilChanged().flatMapLatest { id ->
            if (id == null) flowOf(emptySet()) else dao.observeTargetListUids(type, id).map { it.toSet() }
        }
    }

    /** A list's four stated fields as stored, or an [IllegalArgumentException] naming the one that is not allowed. */
    private fun customListOf(uid: String, name: String, description: String, orderBy: String, order: String, createdAt: String) = CustomList(
        uid = uid,
        name = requireNotNull(cleanListName(name)) { "a list's name is 1 to 100 characters" },
        description = requireNotNull(cleanListDescription(description)) { "a list's description is at most 1000 characters" },
        orderBy = orderBy.also { require(it in LIST_ORDER_BYS) { "unknown order" } },
        order = order.also { require(it in LIST_DIRECTIONS) { "unknown direction" } },
        createdAt = createdAt,
    )

    /** Creates a custom list and returns its wire id, made up here (a UUID). */
    suspend fun createCustomList(name: String, description: String, orderBy: String, order: String): String {
        val now = clock.read().now
        val list = customListOf(UUID.randomUUID().toString(), name, description, orderBy, order, now)
        db.withTransaction {
            dao.insertCustomList(CustomListEntity(0, list.uid, list.name, list.description, list.orderBy, list.order, list.createdAt))
            send(commands.listCreate(list), now)
        }
        onServerWrite()
        return list.uid
    }

    /** Changes a list's name, description and order — all four are stated. A list that is gone is left gone. */
    suspend fun updateCustomList(uid: String, name: String, description: String, orderBy: String, order: String) {
        val now = clock.read().now
        db.withTransaction {
            val held = dao.customListByUid(uid) ?: return@withTransaction
            val list = customListOf(uid, name, description, orderBy, order, held.createdAt)
            dao.updateCustomList(held.id, list.name, list.description, list.orderBy, list.order)
            send(commands.listUpdate(list), now)
        }
        onServerWrite()
    }

    /** Deletes a list with its items. The titles stay in the catalog, as after any removal. */
    suspend fun deleteCustomList(uid: String) {
        val now = clock.read().now
        db.withTransaction {
            val held = dao.customListByUid(uid) ?: return@withTransaction
            dao.deleteCustomListItems(held.id)
            dao.deleteCustomList(held.id)
            send(commands.listDelete(uid), now)
        }
        onServerWrite()
    }

    /**
     * Puts a movie or a show on a custom list, or takes it off. Adding is a tracking action: an
     * untracked title is fetched first, as watchlisting it would. A new item goes last — the
     * highest position on the list plus one — and that position travels in the command. A title
     * already on the list, or not on it, changes nothing and queues nothing.
     */
    suspend fun setOnCustomList(uid: String, kind: MediaKind, tmdbId: Long, on: Boolean) {
        val movie = kind == MediaKind.MOVIE
        val type = if (movie) TARGET_MOVIE else TARGET_SHOW
        val target = if (movie) SyncTarget.Movie(tmdbId) else SyncTarget.Show(tmdbId)
        val add: suspend (Long, String) -> Unit = add@{ id, now ->
            val list = dao.customListByUid(uid) ?: return@add
            val position = nextListPosition(listOfNotNull(dao.maxCustomListPosition(list.id)))
            if (dao.insertCustomListItem(CustomListItemEntity(list.id, type, id, now, position)) != -1L) {
                send(commands.listAdd(uid, target, now, position), now)
            }
        }
        val remove: suspend (Long, String) -> Unit = remove@{ id, now ->
            val list = dao.customListByUid(uid) ?: return@remove
            if (dao.deleteCustomListItem(list.id, type, id) > 0) send(commands.listRemove(uid, target), now)
        }
        when {
            on && movie -> addToMovie(tmdbId, add)
            on -> addToShow(tmdbId, add)
            movie -> removeFromMovie(tmdbId, remove)
            else -> removeFromShow(tmdbId, remove)
        }
    }

    /**
     * Rewrites a list's custom order: [items] in their new order get 1..n, and every item of the
     * list they do not name gets n plus its old position (`reorderedPositions`). An item that is
     * not on the list is passed over, here and in the command, so both sides count the same n.
     */
    suspend fun reorderCustomList(uid: String, items: List<SyncTitle>) {
        val now = clock.read().now
        db.withTransaction {
            val list = dao.customListByUid(uid) ?: return@withTransaction
            val held = dao.customListItemKeys(list.id).associateBy { SyncTitle(show = it.targetType == TARGET_SHOW, tmdbId = it.tmdbId) }
            val named = items.distinct().filter { it in held }
            if (named.isEmpty()) return@withTransaction
            for ((title, position) in reorderedPositions(named, held.mapValues { it.value.position })) {
                val item = held.getValue(title)
                if (item.position != position) dao.setCustomListPosition(list.id, item.targetType, item.targetId, position)
            }
            send(commands.listReorder(uid, named), now)
        }
        onServerWrite()
    }

    // ------------------------------------------------------------------ upcoming

    /**
     * The upcoming calendar (D-026) as its cards, for the [days] from the user's today. Live: a
     * watch, a watchlist change, a drop or a refreshed air date re-emits. A pure local read —
     * [upcomingEntries] decides what is listed and in what order, [buildUpcomingCards] folds it.
     */
    fun observeUpcoming(days: Int, type: UpcomingType): Flow<List<UpcomingCard>> {
        val today = clock.read().today
        val until = LocalDate.parse(today).plusDays(days.toLong()).toString()
        return combine(
            dao.observeUpcomingEpisodeRows(today, until),
            dao.observeUpcomingMovieRows(today, until),
        ) { episodeRows, movieRows ->
            val episodes = episodeRows.map { row ->
                UpcomingEpisode(
                    id = row.id,
                    show = UpcomingShow(row.showId, row.showTmdbId, row.showTitle, ShowStatus.of(row.status), row.watchlisted),
                    season = row.seasonNumber,
                    number = row.episodeNumber,
                    title = row.title,
                    airDate = row.airDate,
                    marker = episodeMarker(row.episodeType, row.episodeNumber),
                    watched = row.watched,
                    posterPath = row.posterPath,
                )
            }
            val movies = movieRows.map { row ->
                UpcomingMovie(row.id, row.tmdbId, row.title, row.releaseDate, watchlisted = true, row.watched, row.posterPath)
            }
            buildUpcomingCards(upcomingEntries(episodes, movies, today, days, type), today)
        }.flowOn(Dispatchers.Default)
    }

    // ------------------------------------------------------------------ stats

    /**
     * The whole Stats page for one [period] (D-039) — null for the default, "all", or a four-digit
     * year. Live: a watch, a rating or a drop anywhere re-emits. A pure local read: the log and
     * the ratings are read whole and folded by [computeStats] in the user's zone, off the main
     * thread; the stored TMDB bodies answer what TMDB's averages and regular runtimes are.
     */
    fun observeStats(period: String?): Flow<Stats> =
        combine(
            dao.observeStatsPlays(),
            dao.observeStatsRatings(),
            dao.observeShowStates(),
        ) { plays, ratings, states ->
            val reading = clock.read()
            val titles = HashMap<StatsTitleKey, StatsTitle>()
            dao.statsMovieTitles().forEach { titles[StatsTitleKey(STATS_MOVIE, it.id)] = it.toStatsTitle(STATS_MOVIE) }
            dao.statsShowTitles().forEach { titles[StatsTitleKey(STATS_SHOW, it.id)] = it.toStatsTitle(STATS_SHOW) }

            val showBodies = dao.statsShowBodies()
            val votes = HashMap<StatsTitleKey, ro.mbyte.sofalog.domain.StatsVoteFacts>()
            dao.statsRatedMovieBodies().forEach { row ->
                parseVoteFacts(row.metadataJson)?.let { votes[StatsTitleKey(STATS_MOVIE, row.id)] = it }
            }
            showBodies.forEach { row ->
                parseVoteFacts(row.metadataJson)?.let { votes[StatsTitleKey(STATS_SHOW, row.id)] = it }
            }
            val fallbacks = showBodies.mapNotNull { row -> parseEpisodeRuntime(row.metadataJson)?.let { row.id to it } }.toMap()

            // Followed, non-dropped shows: progress is derived, as everywhere (D-010, D-012).
            val followed = states.filter { ShowStatus.of(it.status) != ShowStatus.DROPPED }.map { it.showId }
            val episodes = dao.episodesForShows(followed).groupBy { it.showId }
            val watched = dao.allWatchedEpisodeIds().toSet()
            val completion = followed.map { showId ->
                val progress = showProgress(episodes[showId].orEmpty().map { it.ref() }, watched, reading.today)
                StatsCompletionRow(showId, aired = progress.airedTotal, watched = progress.watched)
            }

            computeStats(
                StatsInput(
                    plays = plays.map { it.toStatsPlay() },
                    ratings = ratings.map { StatsRating(it.targetType, it.targetId, it.rating, it.updatedAt, it.present) },
                    titles = titles,
                    showRuntimeFallback = fallbacks,
                    voteFacts = votes,
                    completion = completion,
                ),
                period,
                Instant.parse(reading.now),
                UserZone.current,
            )
        }.flowOn(Dispatchers.Default)

    // ------------------------------------------------------------------ the TMDB account's pull
    // (D-036). What the setup imports from the account lands through the ordinary tracking gate —
    // and is NEVER queued back: none of these calls `mirror`, so a pull cannot echo to TMDB.

    /** Overwrites the rating of a movie or show with the account's. */
    suspend fun pullRating(kind: MediaKind, tmdbId: Long, rating: Int): PullWrite {
        require(rating in 1..10) { "rating must be 1..10" }
        if (kind == MediaKind.MOVIE) {
            val held = dao.movieByTmdbId(tmdbId) != null
            val ensure = movieGate(tmdbId)
            val now = clock.read().now
            db.withTransaction { dao.upsertRating(RatingEntity(TARGET_MOVIE, ensure(now), rating, now)) }
            return PullWrite(materialised = !held, created = true)
        }
        val held = dao.showByTmdbId(tmdbId) != null
        val showId = trackShow(tmdbId)
        val now = clock.read().now
        db.withTransaction { dao.upsertRating(RatingEntity(TARGET_SHOW, showId, rating, now)) }
        return PullWrite(materialised = !held, created = true)
    }

    /** An episode TMDB no longer lists at that position is reported, not failed. */
    suspend fun pullEpisodeRating(showTmdbId: Long, season: Int, number: Int, rating: Int): PullWrite {
        require(rating in 1..10) { "rating must be 1..10" }
        val held = dao.showByTmdbId(showTmdbId) != null
        val showId = trackShow(showTmdbId)
        val now = clock.read().now
        val written = db.withTransaction {
            val episode = dao.episodeByKey(showId, season, number) ?: return@withTransaction false
            dao.upsertRating(RatingEntity(TARGET_EPISODE, episode.id, rating, now))
            true
        }
        return PullWrite(materialised = !held, created = written, episodeMissing = !written)
    }

    /** Adds a movie or show to the watchlist ([favorite] false) or the favorites, if absent. */
    suspend fun pullListed(favorite: Boolean, kind: MediaKind, tmdbId: Long): PullWrite {
        val movie = kind == MediaKind.MOVIE
        val type = if (movie) TARGET_MOVIE else TARGET_SHOW
        val held = if (movie) dao.movieByTmdbId(tmdbId) != null else dao.showByTmdbId(tmdbId) != null
        val ensure = if (movie) movieGate(tmdbId) else null
        val showId = if (movie) null else trackShow(tmdbId)
        val now = clock.read().now
        val created = db.withTransaction {
            val id = showId ?: checkNotNull(ensure)(now)
            val row = if (favorite) {
                dao.insertFavorite(FavoriteEntity(type, id, now))
            } else {
                dao.insertWatchlist(WatchlistEntity(type, id, now))
            }
            row != -1L
        }
        return PullWrite(materialised = !held, created = created)
    }

    // ------------------------------------------------------------------ restore (D-023)
    // One Ticket Box group at a time: resolve outside any transaction, then one transaction and at
    // most one recompute. The file's instants move `watched_at` and a rating's `updated_at`;
    // everything else keeps the real clock.

    /**
     * The movie a restore group names. Null when it is not held and [mayFetch] is false (TMDB has
     * been failing); throws [ro.mbyte.sofalog.data.tmdb.TmdbException] when the fetch fails.
     */
    override suspend fun writeRestoreLists(lists: List<PlannedList>, exact: Boolean): Int = db.withTransaction {
        if (exact) {
            val keep = lists.map { it.id }.toSet()
            for (old in dao.customLists()) {
                if (old.uid in keep) continue
                dao.deleteCustomListItems(old.id)
                dao.deleteCustomList(old.id)
            }
        }
        for (l in lists) {
            val held = dao.customListByUid(l.id)
            if (held == null) {
                dao.insertCustomList(CustomListEntity(0, l.id, l.name, l.description, l.orderBy, l.order, l.createdAt))
            } else {
                dao.overwriteCustomList(held.id, l.name, l.description, l.orderBy, l.order, l.createdAt)
            }
        }
        lists.size
    }

    /**
     * One title's places on the custom lists, in an exact group that states them (D-048): what the
     * device holds for the title goes, the group's come in with their dates and positions. A list
     * the device does not hold is passed over. Null — a file that carries no lists — leaves the
     * title's places alone. Returns how many it wrote. Must run inside the group's transaction.
     */
    private suspend fun restoreMemberships(type: String, localId: Long, lists: List<PlannedMembership>?, exact: Boolean): Int {
        if (lists == null || !exact) return 0
        dao.deleteTargetListItems(type, localId)
        var written = 0
        for (m in lists) {
            val list = dao.customListByUid(m.listId) ?: continue
            if (dao.insertCustomListItem(CustomListItemEntity(list.id, type, localId, m.at, m.position)) != -1L) written++
        }
        return written
    }

    override suspend fun resolveRestoreMovie(tmdbId: Long, mayFetch: Boolean): RestoreResolved? {
        dao.movieByTmdbId(tmdbId)?.let { return RestoreResolved(it.id, it.title, materialised = false) }
        if (!mayFetch) return null
        val fetched = tmdb.movie(tmdbId)
        val now = clock.read().now
        // Its own small transaction, as the show's materialisation is: the group's writes follow.
        val id = db.withTransaction {
            dao.movieByTmdbId(tmdbId)?.id ?: dao.insertMovie(fetched.toEntity(id = 0, now = now))
        }
        return RestoreResolved(id, fetched.value.title, materialised = true)
    }

    override suspend fun resolveRestoreShow(tmdbId: Long, mayFetch: Boolean): RestoreResolved? {
        dao.showByTmdbId(tmdbId)?.let { return RestoreResolved(it.id, it.title, materialised = false) }
        if (!mayFetch) return null
        val id = trackShow(tmdbId)
        return RestoreResolved(id, dao.showById(id)?.title.orEmpty(), materialised = true)
    }

    /**
     * One list row of a restore group. A Ticket Box group adds the row when absent. An exact group
     * replaces it — the file's date wins — and removes one the file does not have. TMDB is told
     * only when [toTmdb] — the import's choice for this list — says so, and then only about a row the group newly added: never about one
     * that was there before and after, and never about a removal — that stays on the device.
     * Returns whether the group wrote a row. Must run inside the group's transaction.
     */
    private suspend fun restoreListed(
        favorite: Boolean, type: String, localId: Long, tmdbId: Long, at: String?, exact: Boolean, now: String, toTmdb: Boolean,
    ): Boolean {
        val kind = if (favorite) SYNC_FAVORITE else SYNC_WATCHLIST
        val had = exact && (if (favorite) dao.deleteFavorite(type, localId) else dao.deleteWatchlist(type, localId)) > 0
        if (at == null) return false
        val inserted = if (favorite) {
            dao.insertFavorite(FavoriteEntity(type, localId, at))
        } else {
            dao.insertWatchlist(WatchlistEntity(type, localId, at))
        } != -1L
        if (toTmdb && inserted && !had) mirror(kind, type, tmdbId, SYNC_SET, null, now, force = true)
        return inserted
    }

    override suspend fun writeRestoreMovie(target: RestoreResolved, group: MovieGroup, toTmdb: ImportToTmdb): RestoreCounts {
        val now = clock.read().now
        val movieId = target.localId
        val counts = db.withTransaction {
            var c = RestoreCounts()
            // Replace: a Ticket Box group loses its existing watches only when the file has some
            // for it; an exact group states the whole title, so it always does.
            if (group.exact || group.watches.isNotEmpty()) {
                val replaced = dao.deleteTargetWatches(TARGET_MOVIE, movieId)
                dao.insertWatches(group.watches.map { WatchEntity(targetType = TARGET_MOVIE, targetId = movieId, watchedAt = it) })
                c = c.copy(historyInserted = group.watches.size, historyReplaced = replaced)
            }
            val rating = group.rating
            if (rating != null) {
                dao.upsertRating(RatingEntity(TARGET_MOVIE, movieId, rating.value, rating.at))
                if (toTmdb.ratings) mirror(SYNC_RATING, TARGET_MOVIE, group.tmdbId, SYNC_SET, rating.value, now, force = true)
                c = c.copy(ratingsUpserted = 1)
            } else if (group.exact) {
                // Gone from the device only: an import never removes a rating on TMDB.
                dao.deleteRating(TARGET_MOVIE, movieId)
            }
            if (restoreListed(false, TARGET_MOVIE, movieId, group.tmdbId, group.watchlistAt, group.exact, now, toTmdb.watchlist)) {
                c = c.copy(watchlistInserted = 1)
            }
            if (restoreListed(true, TARGET_MOVIE, movieId, group.tmdbId, group.favoriteAt, group.exact, now, toTmdb.favorites)) {
                c = c.copy(favoritesInserted = 1)
            }
            // Copies are a shelf label of this device's library: never mirrored anywhere. A file
            // that carries none (a Trakt export) leaves the title's as they are.
            if (group.exact && !group.keepCopies) dao.deleteTargetCopies(TARGET_MOVIE, movieId)
            group.copies.forEach { dao.insertCopy(CopyEntity(TARGET_MOVIE, movieId, it.kind, it.at)) }
            c.copy(
                copiesInserted = group.copies.size,
                listItemsInserted = restoreMemberships(TARGET_MOVIE, movieId, group.lists, group.exact),
            )
        }
        if (toTmdb.any) onSyncWrite()
        return counts
    }

    override suspend fun writeRestoreShow(target: RestoreResolved, group: ShowGroup, toTmdb: ImportToTmdb): Pair<RestoreCounts, List<RestoreSkip>> {
        val showId = target.localId
        val resolver = EpisodeResolver(dao.episodeKeys(showId).map { EpisodeKey(it.id, it.seasonNumber, it.episodeNumber, it.tmdbId) })
        val skips = mutableListOf<RestoreSkip>()
        fun missing(kind: String, season: Int, episode: Int) {
            val (hint, last) = episodeSkipHint(resolver.numbers(season), season, episode)
            skips += RestoreSkip(kind, "episode", null, group.tmdbId, season, episode, SKIP_EPISODE_NOT_FOUND, target.title, hint, last)
        }
        val watches = group.watches.mapNotNull { w ->
            val id = resolver.resolve(w.tmdbId, w.season, w.episode)
            if (id == null) missing(RESTORE_HISTORY, w.season, w.episode)
            id?.let { WatchEntity(targetType = TARGET_EPISODE, targetId = it, watchedAt = w.at) }
        }
        val ratings = group.episodeRatings.mapNotNull { r ->
            val id = resolver.resolve(r.tmdbId, r.season, r.episode)
            if (id == null) missing(RESTORE_RATING, r.season, r.episode)
            id?.let { RatingEntity(TARGET_EPISODE, it, r.rating.value, r.rating.at) to r }
        }
        // A copy hangs on a season row; one TMDB no longer lists has nowhere to go.
        val seasonIds = if (group.seasonCopies.isEmpty()) emptyMap() else dao.seasons(showId).associate { it.seasonNumber to it.id }
        val copies = group.seasonCopies.mapNotNull { copy ->
            val seasonId = seasonIds[copy.season]
            if (seasonId == null) {
                skips += RestoreSkip(RESTORE_COPY, "season", null, group.tmdbId, copy.season, null, SKIP_SEASON_NOT_FOUND, target.title)
            }
            seasonId?.let { CopyEntity(TARGET_SEASON, it, copy.kind, copy.at) }
        }
        // Read per group: a long import can cross midnight.
        val reading = clock.read()
        val counts = db.withTransaction {
            var c = RestoreCounts()
            // The gate is that the FILE had watches for the show, not that any resolved — or that
            // the group is exact, and so states the show's whole history.
            if (group.exact || group.watches.isNotEmpty()) {
                val replaced = dao.deleteShowWatches(showId)
                dao.insertWatches(watches)
                c = c.copy(historyInserted = watches.size, historyReplaced = replaced)
            }
            val showRating = group.showRating
            if (showRating != null) {
                dao.upsertRating(RatingEntity(TARGET_SHOW, showId, showRating.value, showRating.at))
                if (toTmdb.ratings) mirror(SYNC_RATING, TARGET_SHOW, group.tmdbId, SYNC_SET, showRating.value, reading.now, force = true)
                c = c.copy(ratingsUpserted = c.ratingsUpserted + 1)
            } else if (group.exact) {
                // Gone from the device only: an import never removes a rating on TMDB.
                dao.deleteRating(TARGET_SHOW, showId)
            }
            if (group.exact) {
                // Episode ratings the file does not have go — from the device, not from TMDB.
                val kept = ratings.map { it.first.targetId }.toSet()
                for (old in dao.ratedEpisodeKeys(showId)) {
                    if (old.id !in kept) dao.deleteRating(TARGET_EPISODE, old.id)
                }
            }
            for ((row, planned) in ratings) {
                dao.upsertRating(row)
                if (toTmdb.ratings) {
                    mirror(SYNC_RATING, TARGET_EPISODE, group.tmdbId, SYNC_SET, row.rating, reading.now, planned.season, planned.episode, force = true)
                }
            }
            c = c.copy(ratingsUpserted = c.ratingsUpserted + ratings.size)
            if (restoreListed(false, TARGET_SHOW, showId, group.tmdbId, group.watchlistAt, group.exact, reading.now, toTmdb.watchlist)) {
                c = c.copy(watchlistInserted = 1)
            }
            if (restoreListed(true, TARGET_SHOW, showId, group.tmdbId, group.favoriteAt, group.exact, reading.now, toTmdb.favorites)) {
                c = c.copy(favoritesInserted = 1)
            }
            if (group.exact && !group.keepCopies) dao.deleteShowCopies(showId)
            copies.forEach { dao.insertCopy(it) }
            c = c.copy(
                copiesInserted = copies.size,
                listItemsInserted = restoreMemberships(TARGET_SHOW, showId, group.lists, group.exact),
            )
            if (group.exact) {
                // The status is rebuilt from the log the group just wrote: a drop the file does not
                // have is taken back first (the un-drop's landing value), then the one recompute,
                // then the file's own drop with its instant. A dropped show may hold no watch at
                // all, so that last write is an upsert.
                val dropped = dao.showState(showId)?.status == ShowStatus.DROPPED.value
                if (dropped) dao.updateShowStateStatus(showId, ShowStatus.WATCHING.value, reading.now)
                recompute(showId, reading)
                group.droppedAt?.let {
                    dao.upsertShowState(ShowStateEntity(showId, ShowStatus.DROPPED.value, it))
                    c = c.copy(showsDropped = 1)
                }
            } else if (group.watches.isNotEmpty()) {
                // A rating is not a watch (D-010): only a group with watches recomputes.
                recompute(showId, reading)
            }
            c
        }
        if (toTmdb.any) onSyncWrite()
        return counts to skips
    }

    // ------------------------------------------------------------------ backup (D-040)

    /** Everything the backup file holds, read in one transaction so the file is one moment of the library. */
    suspend fun backupRows(): BackupRows = db.withTransaction {
        BackupRows(
            movieWatches = dao.backupMovieWatches(),
            episodeWatches = dao.backupEpisodeWatches(),
            ratings = dao.backupRatings(),
            episodeRatings = dao.backupEpisodeRatings(),
            watchlist = dao.backupWatchlist(),
            favorites = dao.backupFavorites(),
            dropped = dao.backupDropped(),
            movieCopies = dao.backupMovieCopies(),
            seasonCopies = dao.backupSeasonCopies(),
            lists = dao.backupCustomLists(),
            listItems = dao.backupListItems(),
        )
    }

    // ------------------------------------------------------------------ the server's snapshot (D-040)

    /** The device's user state in the snapshot's shape — the backup file's fold, read in one transaction. */
    override suspend fun localLibrary(): SofalogBackup = buildBackup(backupRows(), exportedAt = clock.read().now, appVersion = null)

    /**
     * The seasons a snapshot group names an entry of that this show's catalog cannot place: an
     * episode neither its TMDB id nor its position finds, or a season copy on a season not held.
     */
    override suspend fun unresolvedSeasons(showId: Long, group: ShowGroup): Set<Int> {
        val resolver = EpisodeResolver(dao.episodeKeys(showId).map { EpisodeKey(it.id, it.seasonNumber, it.episodeNumber, it.tmdbId) })
        val missing = mutableSetOf<Int>()
        group.watches.forEach { if (resolver.resolve(it.tmdbId, it.season, it.episode) == null) missing += it.season }
        group.episodeRatings.forEach { if (resolver.resolve(it.tmdbId, it.season, it.episode) == null) missing += it.season }
        if (group.seasonCopies.isNotEmpty()) {
            val held = dao.seasons(showId).map { it.seasonNumber }.toSet()
            group.seasonCopies.forEach { if (it.season !in held) missing += it.season }
        }
        return missing
    }

    /** The show's refresh with [seasons] re-fetched whether open or not: a season the server has and the device lacks. */
    override suspend fun refreshShowSeasons(tmdbId: Long, seasons: Set<Int>) = refreshShow(tmdbId, alsoSeasons = seasons)

    override suspend fun <T> inTransaction(block: suspend () -> T): T = db.withTransaction(block)

    /** A skip's title, read locally at the end of a run; null when the title is not held. */
    override suspend fun restoreTitle(movie: Boolean, tmdbId: Long): String? =
        if (movie) dao.movieByTmdbId(tmdbId)?.title else dao.showByTmdbId(tmdbId)?.title

    private companion object {
        val STALE_AFTER: Duration = Duration.ofHours(48)
    }
}

private fun EpisodeEntity.ref() = EpisodeRef(id, seasonNumber, episodeNumber, airDate)

private fun StatsTitleRow.toStatsTitle(kind: String) = StatsTitle(
    kind = kind,
    id = id,
    tmdbId = tmdbId,
    title = title,
    year = statsYear(date),
    posterPath = posterPath.clean(),
    backdropPath = backdropPath.clean(),
)

private fun StatsPlayRow.toStatsPlay() = StatsPlay(
    id = id,
    targetType = targetType,
    targetId = targetId,
    watchedAt = watchedAt,
    movieRuntime = movieRuntime,
    movieRelease = movieRelease,
    movieGenres = splitGenres(movieGenres),
    showId = showId,
    season = seasonNumber,
    number = episodeNumber,
    episodeRuntime = episodeRuntime,
    showFirstAir = showFirstAir,
    showGenres = splitGenres(showGenres),
    present = present,
)

private fun ListRow.toEntry() = ListEntry(
    kind = if (targetType == TARGET_MOVIE) ListItemKind.MOVIE else ListItemKind.SHOW,
    localId = localId,
    tmdbId = tmdbId,
    title = title,
    date = date,
    posterPath = posterPath,
    backdropPath = backdropPath,
    score = voteAverage?.takeIf { it > 0 },
    userRating = userRating,
    watched = watched,
    addedAt = addedAt,
)

private fun CustomListItemRow.toEntry() = ListEntry(
    kind = if (targetType == TARGET_MOVIE) ListItemKind.MOVIE else ListItemKind.SHOW,
    localId = localId,
    tmdbId = tmdbId,
    title = title,
    date = date,
    posterPath = posterPath,
    backdropPath = backdropPath,
    score = voteAverage?.takeIf { it > 0 },
    userRating = userRating,
    watched = watched,
    addedAt = addedAt,
    position = position,
)

/** Null only for a row the query's own guard should already have dropped. */
private fun HistoryRow.toItem(episodeScores: Map<Long, Map<Int, Double>>): HistoryItem? = if (targetType == TARGET_MOVIE) {
    movieTmdbId?.let {
        HistoryItem.Movie(
            id, targetId, targetWatches, watchedAt, posterPath, userRating,
            movieScore?.takeIf { s -> s > 0 }, watchlisted, favorited, it, movieTitle.orEmpty(),
        )
    }
} else {
    val season = seasonNumber
    val number = episodeNumber
    if (showId == null || showTmdbId == null || season == null || number == null) {
        null
    } else {
        HistoryItem.Episode(
            id, targetId, targetWatches, watchedAt, posterPath, userRating,
            episodeScores[seasonId]?.get(number), watchlisted, favorited,
            showId, showTmdbId, showTitle.orEmpty(), season, number, episodeTitle,
        )
    }
}

/** TMDB sends "" for an unknown date or text; the database stores null. */
private fun String?.clean(): String? = this?.trim()?.ifEmpty { null }

private fun Fetched<TmdbMovie>.toEntity(id: Long, now: String) = MovieEntity(
    id = id,
    tmdbId = value.id,
    title = value.title,
    releaseDate = value.releaseDate.clean(),
    runtime = value.runtime?.takeIf { it > 0 },
    overview = value.overview.clean(),
    genres = value.genres.joinToString(", ") { it.name }.clean(),
    posterPath = value.posterPath,
    backdropPath = value.backdropPath,
    voteAverage = value.voteAverage?.takeIf { it > 0 },
    metadataJson = body,
    fetchedAt = now,
)

private fun Fetched<TmdbShow>.toEntity(id: Long, now: String) = ShowEntity(
    id = id,
    tmdbId = value.id,
    title = value.name,
    firstAirDate = value.firstAirDate.clean(),
    showStatus = value.status.clean(),
    overview = value.overview.clean(),
    genres = value.genres.joinToString(", ") { it.name }.clean(),
    posterPath = value.posterPath,
    backdropPath = value.backdropPath,
    voteAverage = value.voteAverage?.takeIf { it > 0 },
    metadataJson = body,
    fetchedAt = now,
)

private fun ro.mbyte.sofalog.data.tmdb.TmdbSeasonSummary.toEntity(showId: Long, id: Long) = SeasonEntity(
    id = id,
    showId = showId,
    seasonNumber = seasonNumber,
    name = name.clean(),
    airDate = airDate.clean(),
    overview = overview.clean(),
    posterPath = posterPath,
    episodeCount = episodeCount,
)

private fun ro.mbyte.sofalog.data.tmdb.TmdbEpisode.toEntity(showId: Long, seasonId: Long, seasonNumber: Int, id: Long) =
    EpisodeEntity(
        id = id,
        showId = showId,
        seasonId = seasonId,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
        tmdbId = this.id,
        title = name.clean(),
        airDate = airDate.clean(),
        runtime = runtime?.takeIf { it > 0 },
        overview = overview.clean(),
        stillPath = stillPath,
        episodeType = episodeType.clean(),
    )
