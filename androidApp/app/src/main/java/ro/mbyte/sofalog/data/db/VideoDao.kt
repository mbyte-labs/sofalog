package ro.mbyte.sofalog.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import ro.mbyte.sofalog.domain.BackupEpisodeRatingRow
import ro.mbyte.sofalog.domain.BackupEpisodeWatchRow
import ro.mbyte.sofalog.domain.BackupCustomListRow
import ro.mbyte.sofalog.domain.BackupListItemRow
import ro.mbyte.sofalog.domain.BackupListRow
import ro.mbyte.sofalog.domain.BackupMovieCopyRow
import ro.mbyte.sofalog.domain.BackupMovieWatchRow
import ro.mbyte.sofalog.domain.BackupRatingRow
import ro.mbyte.sofalog.domain.BackupSeasonCopyRow

data class StartedShow(
    @ColumnInfo(name = "show_id") val showId: Long,
    @ColumnInfo(name = "last_watched_at") val lastWatchedAt: String,
)

/** One episode's rating, read for a whole show at once. */
data class EpisodeRating(
    @ColumnInfo(name = "episode_id") val episodeId: Long,
    val rating: Int,
)

/** One owned copy of one season, by the season's number. */
data class SeasonCopy(
    @ColumnInfo(name = "season_number") val seasonNumber: Int,
    val kind: String,
)

data class EpisodeKeyRow(
    val id: Long,
    @ColumnInfo(name = "season_number") val seasonNumber: Int,
    @ColumnInfo(name = "episode_number") val episodeNumber: Int,
    @ColumnInfo(name = "tmdb_id") val tmdbId: Long?,
)

/**
 * One watch as the history feed lists it. Exactly one of the movie / episode halves is set, by
 * `target_type`; the poster is already the card's (an episode shows its season's poster, else its
 * show's).
 */
data class HistoryRow(
    val id: Long,
    @ColumnInfo(name = "watched_at") val watchedAt: String,
    @ColumnInfo(name = "target_type") val targetType: String,
    @ColumnInfo(name = "target_id") val targetId: Long,
    /** How many entries the whole log holds for this target — this row included. */
    @ColumnInfo(name = "target_watches") val targetWatches: Int,
    /** The episode's show, by local id; null for a movie. */
    @ColumnInfo(name = "show_id") val showId: Long?,
    /** The episode's season, by local id — where its TMDB score is stored; null for a movie. */
    @ColumnInfo(name = "season_id") val seasonId: Long?,
    @ColumnInfo(name = "movie_tmdb_id") val movieTmdbId: Long?,
    @ColumnInfo(name = "movie_title") val movieTitle: String?,
    @ColumnInfo(name = "movie_score") val movieScore: Double?,
    @ColumnInfo(name = "show_tmdb_id") val showTmdbId: Long?,
    @ColumnInfo(name = "show_title") val showTitle: String?,
    @ColumnInfo(name = "season_number") val seasonNumber: Int?,
    @ColumnInfo(name = "episode_number") val episodeNumber: Int?,
    @ColumnInfo(name = "episode_title") val episodeTitle: String?,
    @ColumnInfo(name = "poster_path") val posterPath: String?,
    @ColumnInfo(name = "user_rating") val userRating: Int?,
    /** The movie's own marks; an episode's are its show's. */
    val watchlisted: Boolean,
    val favorited: Boolean,
)

/*
 * The history feed. The log is the LEFT side, so nothing multiplies it: one row per watch. Each
 * catalog join is guarded by its own target type (movie 5 and episode 5 both exist), and a watch
 * whose target is gone is dropped before LIMIT. The order is the only thing the two queries
 * differ in — a sort direction cannot be bound.
 */
private const val HISTORY_SELECT =
    "SELECT w.id AS id, w.watched_at AS watched_at, w.target_type AS target_type, " +
        "w.target_id AS target_id, e.show_id AS show_id, e.season_id AS season_id, " +
        "(SELECT COUNT(*) FROM user_watch_history c " +
        "WHERE c.target_type = w.target_type AND c.target_id = w.target_id) AS target_watches, " +
        "m.tmdb_id AS movie_tmdb_id, m.title AS movie_title, m.vote_average AS movie_score, " +
        "s.tmdb_id AS show_tmdb_id, s.title AS show_title, " +
        "e.season_number AS season_number, e.episode_number AS episode_number, e.title AS episode_title, " +
        "CASE WHEN w.target_type = 'movie' THEN m.poster_path " +
        "ELSE COALESCE(se.poster_path, s.poster_path) END AS poster_path, " +
        "(SELECT r.rating FROM user_video_ratings r " +
        "WHERE r.target_type = w.target_type AND r.target_id = w.target_id) AS user_rating, " +
        // An episode is never itself listed: it borrows its show's marks.
        "CASE WHEN w.target_type = 'movie' THEN EXISTS(SELECT 1 FROM user_video_watchlist wl " +
        "WHERE wl.target_type = 'movie' AND wl.target_id = w.target_id) " +
        "ELSE EXISTS(SELECT 1 FROM user_video_watchlist wl " +
        "WHERE wl.target_type = 'show' AND wl.target_id = e.show_id) END AS watchlisted, " +
        "CASE WHEN w.target_type = 'movie' THEN EXISTS(SELECT 1 FROM user_video_favorites f " +
        "WHERE f.target_type = 'movie' AND f.target_id = w.target_id) " +
        "ELSE EXISTS(SELECT 1 FROM user_video_favorites f " +
        "WHERE f.target_type = 'show' AND f.target_id = e.show_id) END AS favorited " +
        "FROM user_watch_history w " +
        "LEFT JOIN movies m ON w.target_type = 'movie' AND m.id = w.target_id " +
        "LEFT JOIN episodes e ON w.target_type = 'episode' AND e.id = w.target_id " +
        "LEFT JOIN shows s ON s.id = e.show_id " +
        "LEFT JOIN seasons se ON se.id = e.season_id " +
        "WHERE (m.id IS NOT NULL OR s.id IS NOT NULL) " +
        "AND (:type IS NULL OR w.target_type = :type) "

/** One season's stored TMDB body, for a read that wants several at once. */
data class SeasonBodyRow(
    val id: Long,
    @ColumnInfo(name = "metadata_json") val metadataJson: String?,
)

/**
 * A dated, non-special episode inside the upcoming window, with the facts `upcomingEntries`
 * decides on. The watch log, the watchlist and the state row are probed, never joined.
 */
data class UpcomingEpisodeRow(
    val id: Long,
    @ColumnInfo(name = "show_id") val showId: Long,
    @ColumnInfo(name = "show_tmdb_id") val showTmdbId: Long,
    @ColumnInfo(name = "show_title") val showTitle: String,
    @ColumnInfo(name = "season_number") val seasonNumber: Int,
    @ColumnInfo(name = "episode_number") val episodeNumber: Int,
    val title: String?,
    @ColumnInfo(name = "air_date") val airDate: String,
    @ColumnInfo(name = "episode_type") val episodeType: String?,
    /** The season's poster, else the show's. */
    @ColumnInfo(name = "poster_path") val posterPath: String?,
    /** The show's stored status; null when it has no state row. */
    val status: String?,
    val watchlisted: Boolean,
    val watched: Boolean,
)

/** A watchlisted movie released inside the upcoming window. */
data class UpcomingMovieRow(
    val id: Long,
    @ColumnInfo(name = "tmdb_id") val tmdbId: Long,
    val title: String,
    @ColumnInfo(name = "release_date") val releaseDate: String,
    @ColumnInfo(name = "poster_path") val posterPath: String?,
    val watched: Boolean,
)

/**
 * One entry of a list page (watchlist, favorites, dropped): a movie or a show, by `target_type`.
 * [addedAt] is when it joined the list — for a dropped show, the instant it was dropped.
 */
data class ListRow(
    @ColumnInfo(name = "target_type") val targetType: String,
    @ColumnInfo(name = "local_id") val localId: Long,
    @ColumnInfo(name = "tmdb_id") val tmdbId: Long,
    val title: String,
    /** A movie's release date, a show's first air date. */
    val date: String?,
    @ColumnInfo(name = "poster_path") val posterPath: String?,
    @ColumnInfo(name = "backdrop_path") val backdropPath: String?,
    @ColumnInfo(name = "vote_average") val voteAverage: Double?,
    @ColumnInfo(name = "user_rating") val userRating: Int?,
    /** A movie: any watch in the log. A show: finished — its status reached `watched`. */
    val watched: Boolean,
    @ColumnInfo(name = "added_at") val addedAt: String,
)

/*
 * The watchlist and favorites pages, which differ in their table alone. Each catalog join is
 * guarded by its own target type (movie 5 and show 5 both exist), so exactly one side is set and
 * COALESCE picks it; a row whose target is gone is dropped. The watch log is probed, never joined.
 * No ORDER BY: the lists are read whole and ordered by `orderList`.
 */
private const val LIST_COLUMNS =
    "SELECT l.target_type AS target_type, l.target_id AS local_id, l.added_at AS added_at, " +
        "COALESCE(m.tmdb_id, sh.tmdb_id) AS tmdb_id, COALESCE(m.title, sh.title) AS title, " +
        "COALESCE(m.release_date, sh.first_air_date) AS date, " +
        "COALESCE(m.poster_path, sh.poster_path) AS poster_path, " +
        "COALESCE(m.backdrop_path, sh.backdrop_path) AS backdrop_path, " +
        "COALESCE(m.vote_average, sh.vote_average) AS vote_average, " +
        "(SELECT r.rating FROM user_video_ratings r " +
        "WHERE r.target_type = l.target_type AND r.target_id = l.target_id) AS user_rating, " +
        "CASE WHEN l.target_type = 'movie' THEN EXISTS(SELECT 1 FROM user_watch_history w " +
        "WHERE w.target_type = 'movie' AND w.target_id = l.target_id) " +
        "ELSE EXISTS(SELECT 1 FROM user_show_states st " +
        "WHERE st.show_id = l.target_id AND st.status = 'watched') END AS watched "

private const val LIST_JOINS =
    "LEFT JOIN movies m ON l.target_type = 'movie' AND m.id = l.target_id " +
        "LEFT JOIN shows sh ON l.target_type = 'show' AND sh.id = l.target_id " +
        "WHERE (m.id IS NOT NULL OR sh.id IS NOT NULL)"

/** One item of a custom list (D-048): a [ListRow] with the list it is on and its place there. */
data class CustomListItemRow(
    @ColumnInfo(name = "list_id") val listId: Long,
    @ColumnInfo(name = "target_type") val targetType: String,
    @ColumnInfo(name = "local_id") val localId: Long,
    @ColumnInfo(name = "tmdb_id") val tmdbId: Long,
    val title: String,
    val date: String?,
    @ColumnInfo(name = "poster_path") val posterPath: String?,
    @ColumnInfo(name = "backdrop_path") val backdropPath: String?,
    @ColumnInfo(name = "vote_average") val voteAverage: Double?,
    @ColumnInfo(name = "user_rating") val userRating: Int?,
    val watched: Boolean,
    @ColumnInfo(name = "added_at") val addedAt: String,
    val position: Int,
)

/** The list pages' columns plus a custom list item's own two. */
private const val CUSTOM_LIST_COLUMNS = LIST_COLUMNS + ", l.list_id AS list_id, l.position AS position "

/** One item of a custom list by both of its keys: what a reorder renumbers. */
data class CustomListItemKey(
    @ColumnInfo(name = "target_type") val targetType: String,
    @ColumnInfo(name = "target_id") val targetId: Long,
    @ColumnInfo(name = "tmdb_id") val tmdbId: Long,
    val position: Int,
)

/** One tracked movie as the catalog refresh sees it (`domain/CatalogRefresh.kt`). */
data class RefreshMovieRow(
    @ColumnInfo(name = "tmdb_id") val tmdbId: Long,
    @ColumnInfo(name = "fetched_at") val fetchedAt: String,
    /** On the watchlist or a favorite. */
    val listed: Boolean,
    val watched: Boolean,
)

/** One tracked show as the catalog refresh sees it. */
data class RefreshShowRow(
    @ColumnInfo(name = "tmdb_id") val tmdbId: Long,
    @ColumnInfo(name = "fetched_at") val fetchedAt: String,
    @ColumnInfo(name = "show_status") val showStatus: String?,
    val listed: Boolean,
    /** A state row that is not dropped: the log holds an episode watch and the user did not give up. */
    val followed: Boolean,
)

/** A season of a followed show holding an episode that aired inside a recent window. */
data class AiredSeasonRow(
    @ColumnInfo(name = "tmdb_id") val tmdbId: Long,
    @ColumnInfo(name = "fetched_at") val fetchedAt: String,
    /** The latest air date in the window, YYYY-MM-DD. */
    @ColumnInfo(name = "last_aired") val lastAired: String,
)

/** What the library holds about one title, by its TMDB id: a search card's marks. */
data class LibraryMarkRow(
    @ColumnInfo(name = "tmdb_id") val tmdbId: Long,
    @ColumnInfo(name = "user_rating") val userRating: Int?,
    /**
     * A movie: any watch in the log. A show: STARTED — any episode watch, specials included —
     * unless it was dropped, which shows alone. Looser than the Lists pages' "finished".
     */
    val watched: Boolean,
    val watchlisted: Boolean,
    val favorited: Boolean,
    /** A show the user gave up on. Never a movie: only a show can be dropped. */
    val dropped: Boolean,
    /** A movie: the same as [watched]. A show: FINISHED (status 'watched', D-012). */
    val finished: Boolean,
)

/**
 * One movie or show the user has touched, as the "For you" ranking reads it (D-046): its stored
 * body, which carries TMDB's recommendations, and the facts its weight is made of. Every instant
 * is the stored text, null when the row does not exist.
 */
data class ForYouSeedRow(
    @ColumnInfo(name = "tmdb_id") val tmdbId: Long,
    val title: String,
    @ColumnInfo(name = "metadata_json") val metadataJson: String,
    /** A movie's latest watch; a show's latest episode watch. */
    @ColumnInfo(name = "last_watch") val lastWatch: String?,
    /** A show's stored status; always null for a movie. */
    val status: String?,
    val rating: Int?,
    @ColumnInfo(name = "rated_at") val ratedAt: String?,
    @ColumnInfo(name = "favorited_at") val favoritedAt: String?,
    @ColumnInfo(name = "watchlist_at") val watchlistAt: String?,
)

/**
 * One watch as the Stats fold reads it (D-039): the log row with its movie's or its episode's
 * facts carried along. [present] is false when the target row is gone.
 */
data class StatsPlayRow(
    val id: Long,
    @ColumnInfo(name = "target_type") val targetType: String,
    @ColumnInfo(name = "target_id") val targetId: Long,
    @ColumnInfo(name = "watched_at") val watchedAt: String,
    @ColumnInfo(name = "movie_runtime") val movieRuntime: Int?,
    @ColumnInfo(name = "movie_release") val movieRelease: String?,
    @ColumnInfo(name = "movie_genres") val movieGenres: String?,
    @ColumnInfo(name = "show_id") val showId: Long?,
    @ColumnInfo(name = "season_number") val seasonNumber: Int?,
    @ColumnInfo(name = "episode_number") val episodeNumber: Int?,
    @ColumnInfo(name = "episode_runtime") val episodeRuntime: Int?,
    @ColumnInfo(name = "show_first_air") val showFirstAir: String?,
    @ColumnInfo(name = "show_genres") val showGenres: String?,
    val present: Boolean,
)

/** One rating as the Stats fold reads it; [present] is false when what it rates is gone. */
data class StatsRatingRow(
    @ColumnInfo(name = "target_type") val targetType: String,
    @ColumnInfo(name = "target_id") val targetId: Long,
    val rating: Int,
    @ColumnInfo(name = "updated_at") val updatedAt: String,
    val present: Boolean,
)

/** A movie or a show as a Stats card names it. */
data class StatsTitleRow(
    val id: Long,
    @ColumnInfo(name = "tmdb_id") val tmdbId: Long,
    val title: String,
    /** A movie's release date, a show's first air date. */
    val date: String?,
    @ColumnInfo(name = "poster_path") val posterPath: String?,
    @ColumnInfo(name = "backdrop_path") val backdropPath: String?,
)

/** One title's stored TMDB body, for a read that wants only that. */
data class TitleBodyRow(
    val id: Long,
    @ColumnInfo(name = "metadata_json") val metadataJson: String,
)

/*
 * The Stats page's bulk read of the watch log. The log is the LEFT side, so nothing multiplies it:
 * one row per watch. Each catalog join is guarded by its own target type (movie 5 and episode 5
 * both exist). No period: the fold applies it, and a row whose target is gone stays in — flagged —
 * because it still dates the first play.
 */
private const val STATS_PLAYS =
    "SELECT w.id AS id, w.target_type AS target_type, w.target_id AS target_id, w.watched_at AS watched_at, " +
        "m.runtime AS movie_runtime, m.release_date AS movie_release, m.genres AS movie_genres, " +
        "e.show_id AS show_id, e.season_number AS season_number, e.episode_number AS episode_number, " +
        "e.runtime AS episode_runtime, sh.first_air_date AS show_first_air, sh.genres AS show_genres, " +
        "(m.id IS NOT NULL OR e.id IS NOT NULL) AS present " +
        "FROM user_watch_history w " +
        "LEFT JOIN movies m ON w.target_type = 'movie' AND m.id = w.target_id " +
        "LEFT JOIN episodes e ON w.target_type = 'episode' AND e.id = w.target_id " +
        "LEFT JOIN shows sh ON sh.id = e.show_id " +
        "ORDER BY w.watched_at, w.id"

/* Every rating of a movie, a show or an episode — a season is not rateable (D-020). */
private const val STATS_RATINGS =
    "SELECT r.target_type AS target_type, r.target_id AS target_id, r.rating AS rating, r.updated_at AS updated_at, " +
        "((r.target_type = 'movie' AND EXISTS(SELECT 1 FROM movies m WHERE m.id = r.target_id)) " +
        "OR (r.target_type = 'show' AND EXISTS(SELECT 1 FROM shows sh WHERE sh.id = r.target_id)) " +
        "OR (r.target_type = 'episode' AND EXISTS(SELECT 1 FROM episodes e WHERE e.id = r.target_id))) AS present " +
        "FROM user_video_ratings r " +
        "ORDER BY r.updated_at, r.target_type, r.target_id"

// The library-mark queries without their WHERE: one text for the id-list and whole-catalog reads.
private const val MOVIE_MARKS =
    "SELECT m.tmdb_id AS tmdb_id, " +
        "(SELECT r.rating FROM user_video_ratings r " +
        "WHERE r.target_type = 'movie' AND r.target_id = m.id) AS user_rating, " +
        "EXISTS(SELECT 1 FROM user_watch_history w " +
        "WHERE w.target_type = 'movie' AND w.target_id = m.id) AS watched, " +
        "EXISTS(SELECT 1 FROM user_video_watchlist wl " +
        "WHERE wl.target_type = 'movie' AND wl.target_id = m.id) AS watchlisted, " +
        "EXISTS(SELECT 1 FROM user_video_favorites f " +
        "WHERE f.target_type = 'movie' AND f.target_id = m.id) AS favorited, " +
        "0 AS dropped, " +
        "EXISTS(SELECT 1 FROM user_watch_history w " +
        "WHERE w.target_type = 'movie' AND w.target_id = m.id) AS finished " +
        "FROM movies m"

private const val SHOW_MARKS =
    "SELECT sh.tmdb_id AS tmdb_id, " +
        "(SELECT r.rating FROM user_video_ratings r " +
        "WHERE r.target_type = 'show' AND r.target_id = sh.id) AS user_rating, " +
        // Started and not dropped, read off the state row: a status other than dropped exists
        // exactly while the show has an episode watch (recomputeShowStatus's ensure and collapse),
        // so one keyed probe stands in for walking the whole watch log once per show.
        "EXISTS(SELECT 1 FROM user_show_states st " +
        "WHERE st.show_id = sh.id AND st.status IN ('watching', 'watched')) AS watched, " +
        "EXISTS(SELECT 1 FROM user_video_watchlist wl " +
        "WHERE wl.target_type = 'show' AND wl.target_id = sh.id) AS watchlisted, " +
        "EXISTS(SELECT 1 FROM user_video_favorites f " +
        "WHERE f.target_type = 'show' AND f.target_id = sh.id) AS favorited, " +
        "EXISTS(SELECT 1 FROM user_show_states st " +
        "WHERE st.show_id = sh.id AND st.status = 'dropped') AS dropped, " +
        "EXISTS(SELECT 1 FROM user_show_states st " +
        "WHERE st.show_id = sh.id AND st.status = 'watched') AS finished " +
        "FROM shows sh"

/*
 * The "For you" seeds (D-046): every movie with a watch, rating, favorite or watchlist row, and
 * every show with a state row (dropped included), show rating, favorite or watchlist row. The
 * rating, favorite, watchlist and state tables hold one row per target, so they join; the watch
 * log fans out (a rewatch is a new row), so it is only ever asked through a subquery.
 */
private const val FOR_YOU_MOVIE_SEEDS =
    "SELECT m.tmdb_id AS tmdb_id, m.title AS title, m.metadata_json AS metadata_json, " +
        "(SELECT MAX(w.watched_at) FROM user_watch_history w " +
        "WHERE w.target_type = 'movie' AND w.target_id = m.id) AS last_watch, " +
        "NULL AS status, r.rating AS rating, r.updated_at AS rated_at, " +
        "f.added_at AS favorited_at, wl.added_at AS watchlist_at " +
        "FROM movies m " +
        "LEFT JOIN user_video_ratings r ON r.target_type = 'movie' AND r.target_id = m.id " +
        "LEFT JOIN user_video_favorites f ON f.target_type = 'movie' AND f.target_id = m.id " +
        "LEFT JOIN user_video_watchlist wl ON wl.target_type = 'movie' AND wl.target_id = m.id " +
        "WHERE r.rating IS NOT NULL OR f.added_at IS NOT NULL OR wl.added_at IS NOT NULL " +
        "OR EXISTS(SELECT 1 FROM user_watch_history w WHERE w.target_type = 'movie' AND w.target_id = m.id)"

private const val FOR_YOU_SHOW_SEEDS =
    "SELECT sh.tmdb_id AS tmdb_id, sh.title AS title, sh.metadata_json AS metadata_json, " +
        "(SELECT MAX(w.watched_at) FROM user_watch_history w JOIN episodes e ON e.id = w.target_id " +
        "WHERE w.target_type = 'episode' AND e.show_id = sh.id) AS last_watch, " +
        "st.status AS status, r.rating AS rating, r.updated_at AS rated_at, " +
        "f.added_at AS favorited_at, wl.added_at AS watchlist_at " +
        "FROM shows sh " +
        "LEFT JOIN user_show_states st ON st.show_id = sh.id " +
        "LEFT JOIN user_video_ratings r ON r.target_type = 'show' AND r.target_id = sh.id " +
        "LEFT JOIN user_video_favorites f ON f.target_type = 'show' AND f.target_id = sh.id " +
        "LEFT JOIN user_video_watchlist wl ON wl.target_type = 'show' AND wl.target_id = sh.id " +
        "WHERE st.status IS NOT NULL OR r.rating IS NOT NULL " +
        "OR f.added_at IS NOT NULL OR wl.added_at IS NOT NULL"

@Dao
interface VideoDao {
    // ---- the "For you" seeds (D-046), live so the tab follows every mark.
    @Query(FOR_YOU_MOVIE_SEEDS)
    fun observeForYouMovieSeeds(): Flow<List<ForYouSeedRow>>

    @Query(FOR_YOU_SHOW_SEEDS)
    fun observeForYouShowSeeds(): Flow<List<ForYouSeedRow>>

    // ---- movies
    @Query("SELECT * FROM movies WHERE tmdb_id = :tmdbId")
    suspend fun movieByTmdbId(tmdbId: Long): MovieEntity?

    @Query("SELECT * FROM movies WHERE tmdb_id = :tmdbId")
    fun observeMovieByTmdbId(tmdbId: Long): Flow<MovieEntity?>

    @Insert
    suspend fun insertMovie(movie: MovieEntity): Long

    @Update
    suspend fun updateMovie(movie: MovieEntity)

    // ---- shows
    @Query("SELECT * FROM shows WHERE tmdb_id = :tmdbId")
    suspend fun showByTmdbId(tmdbId: Long): ShowEntity?

    @Query("SELECT * FROM shows WHERE id = :id")
    suspend fun showById(id: Long): ShowEntity?

    @Query("SELECT * FROM movies WHERE id = :id")
    suspend fun movieById(id: Long): MovieEntity?

    @Query("SELECT * FROM shows WHERE tmdb_id = :tmdbId")
    fun observeShowByTmdbId(tmdbId: Long): Flow<ShowEntity?>

    @Query("SELECT * FROM shows WHERE id IN (:ids)")
    suspend fun showsByIds(ids: List<Long>): List<ShowEntity>

    @Insert
    suspend fun insertShow(show: ShowEntity): Long

    // ---- library marks, for titles named by TMDB id (search results). The watch log is probed,
    // never joined, and every probe carries its target type: movie 5 and show 5 both exist.
    @Query("$MOVIE_MARKS WHERE m.tmdb_id IN (:tmdbIds)")
    fun observeMovieMarks(tmdbIds: List<Long>): Flow<List<LibraryMarkRow>>

    @Query("$SHOW_MARKS WHERE sh.tmdb_id IN (:tmdbIds)")
    fun observeShowMarks(tmdbIds: List<Long>): Flow<List<LibraryMarkRow>>

    // ---- the same marks for the whole catalog: the person page's read. A filmography runs to
    // hundreds of titles, more than a bound list may hold, and the library is the smaller side.
    @Query(MOVIE_MARKS)
    fun observeAllMovieMarks(): Flow<List<LibraryMarkRow>>

    @Query(SHOW_MARKS)
    fun observeAllShowMarks(): Flow<List<LibraryMarkRow>>

    // ---- the catalog refresh's work list: every tracked title with what refers to it. The rule
    // that picks from it is Kotlin's (`dueForRefresh`); every probe carries its target type.
    @Query(
        "SELECT m.tmdb_id AS tmdb_id, m.fetched_at AS fetched_at, " +
            "(EXISTS(SELECT 1 FROM user_video_watchlist wl " +
            "WHERE wl.target_type = 'movie' AND wl.target_id = m.id) " +
            "OR EXISTS(SELECT 1 FROM user_video_favorites f " +
            "WHERE f.target_type = 'movie' AND f.target_id = m.id)) AS listed, " +
            "EXISTS(SELECT 1 FROM user_watch_history w " +
            "WHERE w.target_type = 'movie' AND w.target_id = m.id) AS watched " +
            "FROM movies m ORDER BY m.id",
    )
    suspend fun refreshMovieRows(): List<RefreshMovieRow>

    @Query(
        "SELECT sh.tmdb_id AS tmdb_id, sh.fetched_at AS fetched_at, sh.show_status AS show_status, " +
            "(EXISTS(SELECT 1 FROM user_video_watchlist wl " +
            "WHERE wl.target_type = 'show' AND wl.target_id = sh.id) " +
            "OR EXISTS(SELECT 1 FROM user_video_favorites f " +
            "WHERE f.target_type = 'show' AND f.target_id = sh.id)) AS listed, " +
            "EXISTS(SELECT 1 FROM user_show_states st " +
            "WHERE st.show_id = sh.id AND st.status <> 'dropped') AS followed " +
            "FROM shows sh ORDER BY sh.id",
    )
    suspend fun refreshShowRows(): List<RefreshShowRow>

    /**
     * The seasons of followed shows with an episode dated within [since, today]. Whether that
     * episode aired since the season's snapshot is Kotlin's to say (`airedSinceFetch`): it takes
     * the day `fetched_at` falls on in the user's zone. Specials are out, and so is a season
     * that was never fetched on its own — nothing here would ever date it.
     */
    @Query(
        "SELECT sh.tmdb_id AS tmdb_id, s.fetched_at AS fetched_at, MAX(e.air_date) AS last_aired " +
            "FROM seasons s JOIN shows sh ON sh.id = s.show_id JOIN episodes e ON e.season_id = s.id " +
            "WHERE s.season_number > 0 AND s.fetched_at IS NOT NULL " +
            "AND e.air_date >= :since AND e.air_date <= :today " +
            "AND EXISTS(SELECT 1 FROM user_show_states st " +
            "WHERE st.show_id = s.show_id AND st.status <> 'dropped') " +
            "GROUP BY s.id ORDER BY s.id",
    )
    suspend fun recentlyAiredSeasons(since: String, today: String): List<AiredSeasonRow>

    /** The shows the status sweep recomputes: a state row exists iff the log holds an episode watch. */
    @Query("SELECT show_id FROM user_show_states WHERE status <> 'dropped' ORDER BY show_id")
    suspend fun followedShowIds(): List<Long>

    @Update
    suspend fun updateShow(show: ShowEntity)

    // ---- seasons
    @Query("SELECT * FROM seasons WHERE show_id = :showId ORDER BY season_number")
    fun observeSeasons(showId: Long): Flow<List<SeasonEntity>>

    @Query("SELECT * FROM seasons WHERE show_id = :showId")
    suspend fun seasons(showId: Long): List<SeasonEntity>

    @Query("SELECT * FROM seasons WHERE show_id IN (:showIds)")
    suspend fun seasonsForShows(showIds: List<Long>): List<SeasonEntity>

    @Query("SELECT id, metadata_json FROM seasons WHERE id IN (:ids)")
    suspend fun seasonBodies(ids: List<Long>): List<SeasonBodyRow>

    @Insert
    suspend fun insertSeason(season: SeasonEntity): Long

    @Update
    suspend fun updateSeason(season: SeasonEntity)

    // ---- episodes
    @Query("SELECT * FROM episodes WHERE show_id = :showId ORDER BY season_number, episode_number")
    fun observeEpisodes(showId: Long): Flow<List<EpisodeEntity>>

    @Query("SELECT * FROM episodes WHERE show_id = :showId")
    suspend fun episodes(showId: Long): List<EpisodeEntity>

    @Query("SELECT * FROM episodes WHERE show_id IN (:showIds)")
    suspend fun episodesForShows(showIds: List<Long>): List<EpisodeEntity>

    @Query("SELECT * FROM episodes WHERE id = :id")
    suspend fun episodeById(id: Long): EpisodeEntity?

    @Query(
        "SELECT * FROM episodes WHERE show_id = :showId " +
            "AND season_number = :season AND episode_number = :number",
    )
    suspend fun episodeByKey(showId: Long, season: Int, number: Int): EpisodeEntity?

    /** Every episode of a show by both of its keys — what a restore resolves the file's entries against. */
    @Query("SELECT id, season_number, episode_number, tmdb_id FROM episodes WHERE show_id = :showId ORDER BY id")
    suspend fun episodeKeys(showId: Long): List<EpisodeKeyRow>

    @Insert
    suspend fun insertEpisode(episode: EpisodeEntity): Long

    @Update
    suspend fun updateEpisode(episode: EpisodeEntity)

    // ---- the watch log. It fans out (a rewatch is another row), so it is probed with
    // EXISTS / DISTINCT and never joined onto a list it could multiply.
    @Insert
    suspend fun insertWatch(watch: WatchEntity): Long

    @Insert
    suspend fun insertWatches(watches: List<WatchEntity>)

    @Query("SELECT * FROM user_watch_history WHERE id = :id")
    suspend fun watchById(id: Long): WatchEntity?

    /** Every entry of one target — what a removal names to the server, one watch at a time. */
    @Query("SELECT * FROM user_watch_history WHERE target_type = :type AND target_id = :targetId")
    suspend fun targetWatches(type: String, targetId: Long): List<WatchEntity>

    /**
     * Every episode watch of a show — or of one [season] of it — with the episode's position and
     * TMDB id: one row per watch, which is the point (each is a command when it is removed).
     */
    @Query(
        "SELECT w.watched_at AS watchedAt, e.season_number AS seasonNumber, e.episode_number AS episodeNumber, " +
            "e.tmdb_id AS episodeTmdbId FROM user_watch_history w JOIN episodes e ON e.id = w.target_id " +
            "WHERE w.target_type = 'episode' AND e.show_id = :showId AND (:season IS NULL OR e.season_number = :season)",
    )
    suspend fun episodeWatchAddresses(showId: Long, season: Int?): List<EpisodeWatchAddress>

    @Query("DELETE FROM user_watch_history WHERE id = :id")
    suspend fun deleteWatch(id: Long)

    /** Every entry of one target. The pair names it: the id alone would reach the other kind. */
    @Query("DELETE FROM user_watch_history WHERE target_type = :type AND target_id = :targetId")
    suspend fun deleteTargetWatches(type: String, targetId: Long): Int

    @Query(
        "DELETE FROM user_watch_history WHERE target_type = 'episode' AND target_id IN " +
            "(SELECT id FROM episodes WHERE show_id = :showId AND season_number = :season)",
    )
    suspend fun deleteSeasonWatches(showId: Long, season: Int)

    @Query(
        "DELETE FROM user_watch_history WHERE target_type = 'episode' AND target_id IN " +
            "(SELECT id FROM episodes WHERE show_id = :showId)",
    )
    suspend fun deleteShowWatches(showId: Long): Int

    @Query(
        "SELECT w.* FROM user_watch_history w JOIN movies m ON m.id = w.target_id " +
            "WHERE w.target_type = 'movie' AND m.tmdb_id = :tmdbId ORDER BY w.watched_at DESC, w.id DESC",
    )
    fun observeMovieWatches(tmdbId: Long): Flow<List<WatchEntity>>

    @Query(
        "SELECT w.* FROM user_watch_history w JOIN episodes e ON e.id = w.target_id " +
            "WHERE w.target_type = 'episode' AND e.show_id = :showId ORDER BY w.watched_at DESC, w.id DESC",
    )
    fun observeShowWatches(showId: Long): Flow<List<WatchEntity>>

    @Query(
        "SELECT DISTINCT w.target_id FROM user_watch_history w JOIN episodes e ON e.id = w.target_id " +
            "WHERE w.target_type = 'episode' AND e.show_id = :showId",
    )
    suspend fun watchedEpisodeIds(showId: Long): List<Long>

    @Query("SELECT DISTINCT target_id FROM user_watch_history WHERE target_type = 'episode'")
    suspend fun allWatchedEpisodeIds(): List<Long>

    /** One row per started show: the log alone defines the set, as on the server. */
    @Query(
        "SELECT e.show_id AS show_id, MAX(w.watched_at) AS last_watched_at " +
            "FROM user_watch_history w JOIN episodes e ON e.id = w.target_id " +
            "WHERE w.target_type = 'episode' GROUP BY e.show_id",
    )
    fun observeStartedShows(): Flow<List<StartedShow>>

    /** [type] null lists movies and episodes together. The id breaks ties: a bulk mark stamps one instant on many rows. */
    @Query(HISTORY_SELECT + "ORDER BY w.watched_at DESC, w.id DESC LIMIT :limit")
    fun observeHistoryNewest(type: String?, limit: Int): Flow<List<HistoryRow>>

    @Query(HISTORY_SELECT + "ORDER BY w.watched_at ASC, w.id ASC LIMIT :limit")
    fun observeHistoryOldest(type: String?, limit: Int): Flow<List<HistoryRow>>

    // ---- ratings: one row per target, overwritten on re-rating.
    @Upsert
    suspend fun upsertRating(rating: RatingEntity)

    @Query("SELECT rating FROM user_video_ratings WHERE target_type = :type AND target_id = :targetId")
    fun observeRating(type: String, targetId: Long): Flow<Int?>

    @Query("DELETE FROM user_video_ratings WHERE target_type = :type AND target_id = :targetId")
    suspend fun deleteRating(type: String, targetId: Long): Int

    /** Every episode rating of one show. The join carries the target type: episode 5 is not movie 5. */
    @Query(
        "SELECT r.target_id AS episode_id, r.rating AS rating FROM user_video_ratings r " +
            "JOIN episodes e ON e.id = r.target_id WHERE r.target_type = 'episode' AND e.show_id = :showId",
    )
    fun observeEpisodeRatings(showId: Long): Flow<List<EpisodeRating>>

    /** Every episode rating there is — Up Next's read, which spans every started show. */
    @Query("SELECT target_id AS episode_id, rating FROM user_video_ratings WHERE target_type = 'episode'")
    fun observeAllEpisodeRatings(): Flow<List<EpisodeRating>>

    // ---- watchlist, favorites, owned copies: independent axes, each keyed by the target pair.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertWatchlist(row: WatchlistEntity): Long

    @Query("DELETE FROM user_video_watchlist WHERE target_type = :type AND target_id = :targetId")
    suspend fun deleteWatchlist(type: String, targetId: Long): Int

    @Query("SELECT EXISTS(SELECT 1 FROM user_video_watchlist WHERE target_type = :type AND target_id = :targetId)")
    fun observeWatchlisted(type: String, targetId: Long): Flow<Boolean>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertFavorite(row: FavoriteEntity): Long

    @Query("DELETE FROM user_video_favorites WHERE target_type = :type AND target_id = :targetId")
    suspend fun deleteFavorite(type: String, targetId: Long): Int

    @Query("SELECT EXISTS(SELECT 1 FROM user_video_favorites WHERE target_type = :type AND target_id = :targetId)")
    fun observeFavorited(type: String, targetId: Long): Flow<Boolean>

    // ---- custom lists (D-048): the lists themselves, then their items. An item is keyed by the
    // list and the target pair; the id alone identifies nothing.
    @Insert
    suspend fun insertCustomList(row: CustomListEntity): Long

    @Query("UPDATE user_video_lists SET name = :name, description = :description, order_by = :orderBy, order_dir = :orderDir WHERE id = :id")
    suspend fun updateCustomList(id: Long, name: String, description: String, orderBy: String, orderDir: String)

    /** A restore's or a snapshot's overwrite: the creation date is the document's too. */
    @Query(
        "UPDATE user_video_lists SET name = :name, description = :description, order_by = :orderBy, " +
            "order_dir = :orderDir, created_at = :createdAt WHERE id = :id",
    )
    suspend fun overwriteCustomList(id: Long, name: String, description: String, orderBy: String, orderDir: String, createdAt: String)

    @Query("DELETE FROM user_video_lists WHERE id = :id")
    suspend fun deleteCustomList(id: Long)

    @Query("SELECT * FROM user_video_lists WHERE uid = :uid")
    suspend fun customListByUid(uid: String): CustomListEntity?

    @Query("SELECT * FROM user_video_lists WHERE uid = :uid")
    fun observeCustomListByUid(uid: String): Flow<CustomListEntity?>

    @Query("SELECT * FROM user_video_lists ORDER BY created_at, uid")
    suspend fun customLists(): List<CustomListEntity>

    @Query("SELECT * FROM user_video_lists ORDER BY created_at, uid")
    fun observeCustomLists(): Flow<List<CustomListEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCustomListItem(row: CustomListItemEntity): Long

    @Query("DELETE FROM user_video_list_items WHERE list_id = :listId AND target_type = :type AND target_id = :targetId")
    suspend fun deleteCustomListItem(listId: Long, type: String, targetId: Long): Int

    @Query("DELETE FROM user_video_list_items WHERE list_id = :listId")
    suspend fun deleteCustomListItems(listId: Long)

    /** One title's places on every custom list: what an exact restore group clears before it writes the file's. */
    @Query("DELETE FROM user_video_list_items WHERE target_type = :type AND target_id = :targetId")
    suspend fun deleteTargetListItems(type: String, targetId: Long)

    @Query("SELECT MAX(position) FROM user_video_list_items WHERE list_id = :listId")
    suspend fun maxCustomListPosition(listId: Long): Int?

    @Query("UPDATE user_video_list_items SET position = :position WHERE list_id = :listId AND target_type = :type AND target_id = :targetId")
    suspend fun setCustomListPosition(listId: Long, type: String, targetId: Long, position: Int)

    /** A list's items with their titles' TMDB ids; an item whose title is gone is left out. */
    @Query(
        "SELECT l.target_type AS target_type, l.target_id AS target_id, m.tmdb_id AS tmdb_id, l.position AS position " +
            "FROM user_video_list_items l JOIN movies m ON m.id = l.target_id WHERE l.target_type = 'movie' AND l.list_id = :listId " +
            "UNION ALL " +
            "SELECT l.target_type AS target_type, l.target_id AS target_id, sh.tmdb_id AS tmdb_id, l.position AS position " +
            "FROM user_video_list_items l JOIN shows sh ON sh.id = l.target_id WHERE l.target_type = 'show' AND l.list_id = :listId",
    )
    suspend fun customListItemKeys(listId: Long): List<CustomListItemKey>

    /** The wire ids of the custom lists one title is on. */
    @Query(
        "SELECT cl.uid FROM user_video_list_items l JOIN user_video_lists cl ON cl.id = l.list_id " +
            "WHERE l.target_type = :type AND l.target_id = :targetId",
    )
    fun observeTargetListUids(type: String, targetId: Long): Flow<List<String>>

    /** One custom list's items, read whole and live. No ORDER BY: `orderCustomList` owns the order. */
    @Query(CUSTOM_LIST_COLUMNS + "FROM user_video_list_items l " + LIST_JOINS + " AND l.list_id = :listId")
    fun observeCustomListRows(listId: Long): Flow<List<CustomListItemRow>>

    /** Every custom list's items at once: the Lists page's cards. */
    @Query(CUSTOM_LIST_COLUMNS + "FROM user_video_list_items l " + LIST_JOINS)
    fun observeAllCustomListRows(): Flow<List<CustomListItemRow>>

    // ---- the list pages: each list read whole, live.
    @Query(LIST_COLUMNS + "FROM user_video_watchlist l " + LIST_JOINS)
    fun observeWatchlistRows(): Flow<List<ListRow>>

    @Query(LIST_COLUMNS + "FROM user_video_favorites l " + LIST_JOINS)
    fun observeFavoriteRows(): Flow<List<ListRow>>

    /**
     * Dropped shows: a view over the state rows, not a table. `updated_at` is the drop instant —
     * dropping stamps it and no recompute touches a dropped row.
     */
    @Query(
        "SELECT 'show' AS target_type, sh.id AS local_id, st.updated_at AS added_at, " +
            "sh.tmdb_id AS tmdb_id, sh.title AS title, sh.first_air_date AS date, " +
            "sh.poster_path AS poster_path, sh.backdrop_path AS backdrop_path, " +
            "sh.vote_average AS vote_average, " +
            "(SELECT r.rating FROM user_video_ratings r " +
            "WHERE r.target_type = 'show' AND r.target_id = sh.id) AS user_rating, " +
            "0 AS watched " +
            "FROM user_show_states st JOIN shows sh ON sh.id = st.show_id WHERE st.status = 'dropped'",
    )
    fun observeDroppedRows(): Flow<List<ListRow>>

    // ---- the upcoming calendar (D-026): the window's rows, live. SQL narrows by date alone;
    // `upcomingEntries` decides what is listed. No ORDER BY: that function owns the order.
    @Query(
        "SELECT e.id AS id, e.show_id AS show_id, sh.tmdb_id AS show_tmdb_id, sh.title AS show_title, " +
            "e.season_number AS season_number, e.episode_number AS episode_number, e.title AS title, " +
            "e.air_date AS air_date, e.episode_type AS episode_type, " +
            "COALESCE(se.poster_path, sh.poster_path) AS poster_path, " +
            "(SELECT st.status FROM user_show_states st WHERE st.show_id = sh.id) AS status, " +
            "EXISTS(SELECT 1 FROM user_video_watchlist l " +
            "WHERE l.target_type = 'show' AND l.target_id = sh.id) AS watchlisted, " +
            "EXISTS(SELECT 1 FROM user_watch_history w " +
            "WHERE w.target_type = 'episode' AND w.target_id = e.id) AS watched " +
            "FROM episodes e JOIN shows sh ON sh.id = e.show_id " +
            "LEFT JOIN seasons se ON se.id = e.season_id " +
            "WHERE e.season_number > 0 AND e.air_date >= :from AND e.air_date < :until",
    )
    fun observeUpcomingEpisodeRows(from: String, until: String): Flow<List<UpcomingEpisodeRow>>

    @Query(
        "SELECT m.id AS id, m.tmdb_id AS tmdb_id, m.title AS title, m.release_date AS release_date, " +
            "m.poster_path AS poster_path, " +
            "EXISTS(SELECT 1 FROM user_watch_history w " +
            "WHERE w.target_type = 'movie' AND w.target_id = m.id) AS watched " +
            "FROM movies m WHERE m.release_date >= :from AND m.release_date < :until " +
            "AND EXISTS(SELECT 1 FROM user_video_watchlist l " +
            "WHERE l.target_type = 'movie' AND l.target_id = m.id)",
    )
    fun observeUpcomingMovieRows(from: String, until: String): Flow<List<UpcomingMovieRow>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCopy(row: CopyEntity)

    @Query("DELETE FROM user_video_copies WHERE target_type = :type AND target_id = :targetId AND kind = :kind")
    suspend fun deleteCopy(type: String, targetId: Long, kind: String)

    @Query("SELECT kind FROM user_video_copies WHERE target_type = :type AND target_id = :targetId")
    fun observeCopies(type: String, targetId: Long): Flow<List<String>>

    /** A show's copies: they hang on its seasons, one row per season and kind. */
    @Query(
        "SELECT s.season_number AS season_number, c.kind AS kind FROM user_video_copies c " +
            "JOIN seasons s ON s.id = c.target_id WHERE c.target_type = 'season' AND s.show_id = :showId",
    )
    fun observeSeasonCopies(showId: Long): Flow<List<SeasonCopy>>

    // ---- show states (written only by VideoRepository.recompute and its drop / un-drop pair)
    @Query("SELECT * FROM user_show_states WHERE show_id = :showId")
    suspend fun showState(showId: Long): ShowStateEntity?

    @Query("SELECT * FROM user_show_states WHERE show_id = :showId")
    fun observeShowState(showId: Long): Flow<ShowStateEntity?>

    @Query("SELECT * FROM user_show_states")
    fun observeShowStates(): Flow<List<ShowStateEntity>>

    @Upsert
    suspend fun upsertShowState(state: ShowStateEntity)

    /**
     * Drop and un-drop: an UPDATE, never an upsert — dropping must not fabricate a state for a show
     * that was never started. Returns how many rows it touched.
     */
    @Query("UPDATE user_show_states SET status = :status, updated_at = :now WHERE show_id = :showId")
    suspend fun updateShowStateStatus(showId: Long, status: String, now: String): Int

    @Query("DELETE FROM user_show_states WHERE show_id = :showId")
    suspend fun deleteShowState(showId: Long)

    // ------------------------------------------------------------------ stats (D-039)
    // The page's reads. Nothing here is filtered by period: the fold in `domain/Stats.kt` applies
    // it, in the user's zone.

    @Query(STATS_PLAYS)
    fun observeStatsPlays(): Flow<List<StatsPlayRow>>

    @Query(STATS_RATINGS)
    fun observeStatsRatings(): Flow<List<StatsRatingRow>>

    @Query("SELECT id, tmdb_id, title, release_date AS date, poster_path, backdrop_path FROM movies")
    suspend fun statsMovieTitles(): List<StatsTitleRow>

    @Query("SELECT id, tmdb_id, title, first_air_date AS date, poster_path, backdrop_path FROM shows")
    suspend fun statsShowTitles(): List<StatsTitleRow>

    /** The stored body of every movie the user rated: where its TMDB average and vote count are. */
    @Query(
        "SELECT m.id AS id, m.metadata_json AS metadata_json FROM movies m WHERE EXISTS(" +
            "SELECT 1 FROM user_video_ratings r WHERE r.target_type = 'movie' AND r.target_id = m.id)",
    )
    suspend fun statsRatedMovieBodies(): List<TitleBodyRow>

    /**
     * The stored body of every show the user rated, or watched an episode of that has no runtime
     * of its own — the two things the Stats fold reads a show body for.
     */
    @Query(
        "SELECT sh.id AS id, sh.metadata_json AS metadata_json FROM shows sh WHERE EXISTS(" +
            "SELECT 1 FROM user_video_ratings r WHERE r.target_type = 'show' AND r.target_id = sh.id) " +
            "OR EXISTS(SELECT 1 FROM user_watch_history w JOIN episodes e ON e.id = w.target_id " +
            "WHERE w.target_type = 'episode' AND e.show_id = sh.id AND e.runtime IS NULL)",
    )
    suspend fun statsShowBodies(): List<TitleBodyRow>

    // ------------------------------------------------------------------ backup (D-040)
    // The file's reads: every row of the user's state, joined to its title's TMDB id — the local
    // id never leaves the database. Each join carries its target type, and a row whose target is
    // gone is dropped by the join. The columns are aliased to the row classes' field names.

    @Query(
        "SELECT m.tmdb_id AS tmdbId, m.title AS title, w.watched_at AS watchedAt " +
            "FROM user_watch_history w JOIN movies m ON m.id = w.target_id WHERE w.target_type = 'movie'",
    )
    suspend fun backupMovieWatches(): List<BackupMovieWatchRow>

    @Query(
        "SELECT sh.tmdb_id AS showTmdbId, sh.title AS showTitle, e.season_number AS season, " +
            "e.episode_number AS episode, e.tmdb_id AS episodeTmdbId, w.watched_at AS watchedAt " +
            "FROM user_watch_history w JOIN episodes e ON e.id = w.target_id " +
            "JOIN shows sh ON sh.id = e.show_id WHERE w.target_type = 'episode'",
    )
    suspend fun backupEpisodeWatches(): List<BackupEpisodeWatchRow>

    @Query(
        "SELECT 'movie' AS type, m.tmdb_id AS tmdbId, m.title AS title, r.rating AS rating, r.updated_at AS at " +
            "FROM user_video_ratings r JOIN movies m ON m.id = r.target_id WHERE r.target_type = 'movie' " +
            "UNION ALL " +
            "SELECT 'show' AS type, sh.tmdb_id AS tmdbId, sh.title AS title, r.rating AS rating, r.updated_at AS at " +
            "FROM user_video_ratings r JOIN shows sh ON sh.id = r.target_id WHERE r.target_type = 'show'",
    )
    suspend fun backupRatings(): List<BackupRatingRow>

    @Query(
        "SELECT sh.tmdb_id AS showTmdbId, sh.title AS showTitle, e.season_number AS season, " +
            "e.episode_number AS episode, e.tmdb_id AS episodeTmdbId, r.rating AS rating, r.updated_at AS at " +
            "FROM user_video_ratings r JOIN episodes e ON e.id = r.target_id " +
            "JOIN shows sh ON sh.id = e.show_id WHERE r.target_type = 'episode'",
    )
    suspend fun backupEpisodeRatings(): List<BackupEpisodeRatingRow>

    @Query(
        "SELECT 'movie' AS type, m.tmdb_id AS tmdbId, m.title AS title, l.added_at AS at " +
            "FROM user_video_watchlist l JOIN movies m ON m.id = l.target_id WHERE l.target_type = 'movie' " +
            "UNION ALL " +
            "SELECT 'show' AS type, sh.tmdb_id AS tmdbId, sh.title AS title, l.added_at AS at " +
            "FROM user_video_watchlist l JOIN shows sh ON sh.id = l.target_id WHERE l.target_type = 'show'",
    )
    suspend fun backupWatchlist(): List<BackupListRow>

    @Query(
        "SELECT 'movie' AS type, m.tmdb_id AS tmdbId, m.title AS title, l.added_at AS at " +
            "FROM user_video_favorites l JOIN movies m ON m.id = l.target_id WHERE l.target_type = 'movie' " +
            "UNION ALL " +
            "SELECT 'show' AS type, sh.tmdb_id AS tmdbId, sh.title AS title, l.added_at AS at " +
            "FROM user_video_favorites l JOIN shows sh ON sh.id = l.target_id WHERE l.target_type = 'show'",
    )
    suspend fun backupFavorites(): List<BackupListRow>

    /** Dropped shows; `updated_at` is the drop instant. */
    @Query(
        "SELECT 'show' AS type, sh.tmdb_id AS tmdbId, sh.title AS title, st.updated_at AS at " +
            "FROM user_show_states st JOIN shows sh ON sh.id = st.show_id WHERE st.status = 'dropped'",
    )
    suspend fun backupDropped(): List<BackupListRow>

    @Query(
        "SELECT m.tmdb_id AS tmdbId, m.title AS title, c.kind AS kind, c.added_at AS at " +
            "FROM user_video_copies c JOIN movies m ON m.id = c.target_id WHERE c.target_type = 'movie'",
    )
    suspend fun backupMovieCopies(): List<BackupMovieCopyRow>

    @Query(
        "SELECT sh.tmdb_id AS showTmdbId, sh.title AS showTitle, se.season_number AS season, " +
            "c.kind AS kind, c.added_at AS at " +
            "FROM user_video_copies c JOIN seasons se ON se.id = c.target_id " +
            "JOIN shows sh ON sh.id = se.show_id WHERE c.target_type = 'season'",
    )
    suspend fun backupSeasonCopies(): List<BackupSeasonCopyRow>

    @Query("SELECT uid AS id, name, description, order_by AS orderBy, order_dir AS direction, created_at AS createdAt FROM user_video_lists")
    suspend fun backupCustomLists(): List<BackupCustomListRow>

    @Query(
        "SELECT 'movie' AS type, m.tmdb_id AS tmdbId, m.title AS title, cl.uid AS list, l.added_at AS addedAt, l.position AS position " +
            "FROM user_video_list_items l JOIN user_video_lists cl ON cl.id = l.list_id " +
            "JOIN movies m ON m.id = l.target_id WHERE l.target_type = 'movie' " +
            "UNION ALL " +
            "SELECT 'show' AS type, sh.tmdb_id AS tmdbId, sh.title AS title, cl.uid AS list, l.added_at AS addedAt, l.position AS position " +
            "FROM user_video_list_items l JOIN user_video_lists cl ON cl.id = l.list_id " +
            "JOIN shows sh ON sh.id = l.target_id WHERE l.target_type = 'show'",
    )
    suspend fun backupListItems(): List<BackupListItemRow>

    // What an exact restore group clears before it writes the file's rows for one title.

    @Query("DELETE FROM user_video_copies WHERE target_type = :type AND target_id = :targetId")
    suspend fun deleteTargetCopies(type: String, targetId: Long)

    @Query(
        "DELETE FROM user_video_copies WHERE target_type = 'season' " +
            "AND target_id IN (SELECT id FROM seasons WHERE show_id = :showId)",
    )
    suspend fun deleteShowCopies(showId: Long)

    /** The episodes of one show the user has rated, by both keys. */
    @Query(
        "SELECT e.id AS id, e.season_number AS season_number, e.episode_number AS episode_number, e.tmdb_id AS tmdb_id " +
            "FROM user_video_ratings r JOIN episodes e ON e.id = r.target_id " +
            "WHERE r.target_type = 'episode' AND e.show_id = :showId",
    )
    suspend fun ratedEpisodeKeys(showId: Long): List<EpisodeKeyRow>

    // ------------------------------------------------------------------ delete data

    @Query("DELETE FROM user_watch_history")
    suspend fun deleteAllWatches()

    @Query("DELETE FROM user_show_states")
    suspend fun deleteAllShowStates()

    @Query("DELETE FROM user_video_ratings")
    suspend fun deleteAllRatings()

    @Query("DELETE FROM user_video_watchlist")
    suspend fun deleteAllWatchlist()

    @Query("DELETE FROM user_video_favorites")
    suspend fun deleteAllFavorites()

    @Query("DELETE FROM user_video_copies")
    suspend fun deleteAllCopies()

    @Query("DELETE FROM user_video_list_items")
    suspend fun deleteAllCustomListItems()

    @Query("DELETE FROM user_video_lists")
    suspend fun deleteAllCustomLists()

    @Query("DELETE FROM episodes")
    suspend fun deleteAllEpisodes()

    @Query("DELETE FROM seasons")
    suspend fun deleteAllSeasons()

    @Query("DELETE FROM shows")
    suspend fun deleteAllShows()

    @Query("DELETE FROM movies")
    suspend fun deleteAllMovies()

    /**
     * Empties the video library: every per-user table and the catalog rows they hang off, which
     * exist on a device only because something tracked them. One transaction, so a reader never
     * sees half a library.
     */
    @Transaction
    suspend fun deleteLibrary() {
        deleteAllWatches()
        deleteAllShowStates()
        deleteAllRatings()
        deleteAllWatchlist()
        deleteAllFavorites()
        deleteAllCopies()
        // The custom lists are part of the library (D-048): their items, then the lists.
        deleteAllCustomListItems()
        deleteAllCustomLists()
        deleteAllEpisodes()
        deleteAllSeasons()
        deleteAllShows()
        deleteAllMovies()
    }
}

/** One episode watch, addressed as the server addresses it: by position and TMDB id, never a local id. */
data class EpisodeWatchAddress(
    val watchedAt: String,
    val seasonNumber: Int,
    val episodeNumber: Int,
    val episodeTmdbId: Long?,
)
