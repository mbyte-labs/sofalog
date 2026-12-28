package ro.mbyte.sofalog.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Runs the shared backup-document cases (SPEC D-040) — the same JSON the server's
 * `snapshot_fixtures_test.go` folds its snapshot from. The server's snapshot is "in the backup
 * file's shape", so the file this app writes and the title groups the server serves must be the
 * same document for the same rows: flat rows in, `movies` and `shows` out, compared as JSON.
 */
class BackupFixturesTest {
    @Serializable
    private data class MovieWatch(
        @SerialName("tmdb_id") val tmdbId: Long,
        val title: String,
        @SerialName("watched_at") val watchedAt: String,
    )

    @Serializable
    private data class EpisodeWatch(
        @SerialName("show_tmdb_id") val showTmdbId: Long,
        @SerialName("show_title") val showTitle: String,
        val season: Int,
        val episode: Int,
        @SerialName("episode_tmdb_id") val episodeTmdbId: Long? = null,
        @SerialName("watched_at") val watchedAt: String,
    )

    @Serializable
    private data class Rating(val type: String, @SerialName("tmdb_id") val tmdbId: Long, val title: String, val rating: Int, val at: String)

    @Serializable
    private data class EpisodeRating(
        @SerialName("show_tmdb_id") val showTmdbId: Long,
        @SerialName("show_title") val showTitle: String,
        val season: Int,
        val episode: Int,
        @SerialName("episode_tmdb_id") val episodeTmdbId: Long? = null,
        val rating: Int,
        val at: String,
    )

    @Serializable
    private data class Listed(val type: String, @SerialName("tmdb_id") val tmdbId: Long, val title: String, val at: String)

    @Serializable
    private data class MovieCopy(@SerialName("tmdb_id") val tmdbId: Long, val title: String, val kind: String, val at: String)

    @Serializable
    private data class SeasonCopy(
        @SerialName("show_tmdb_id") val showTmdbId: Long,
        @SerialName("show_title") val showTitle: String,
        val season: Int,
        val kind: String,
        val at: String,
    )

    @Serializable
    private data class CustomListRow(
        val id: String,
        val name: String,
        val description: String = "",
        @SerialName("order_by") val orderBy: String,
        val order: String,
        @SerialName("created_at") val createdAt: String,
    )

    @Serializable
    private data class ListItem(
        val type: String,
        @SerialName("tmdb_id") val tmdbId: Long,
        val title: String,
        val list: String,
        @SerialName("added_at") val addedAt: String,
        val position: Int,
    )

    @Serializable
    private data class Rows(
        @SerialName("movie_watches") val movieWatches: List<MovieWatch> = emptyList(),
        @SerialName("episode_watches") val episodeWatches: List<EpisodeWatch> = emptyList(),
        val ratings: List<Rating> = emptyList(),
        @SerialName("episode_ratings") val episodeRatings: List<EpisodeRating> = emptyList(),
        val watchlist: List<Listed> = emptyList(),
        val favorites: List<Listed> = emptyList(),
        val dropped: List<Listed> = emptyList(),
        @SerialName("movie_copies") val movieCopies: List<MovieCopy> = emptyList(),
        @SerialName("season_copies") val seasonCopies: List<SeasonCopy> = emptyList(),
        val lists: List<CustomListRow> = emptyList(),
        @SerialName("list_items") val listItems: List<ListItem> = emptyList(),
    )

    @Serializable
    private data class Case(val name: String, val rows: Rows, val want: JsonObject)

    @Serializable
    private data class FixtureFile(val cases: List<Case>)

    private fun Rows.toBackupRows() = BackupRows(
        movieWatches = movieWatches.map { BackupMovieWatchRow(it.tmdbId, it.title, it.watchedAt) },
        episodeWatches = episodeWatches.map {
            BackupEpisodeWatchRow(it.showTmdbId, it.showTitle, it.season, it.episode, it.episodeTmdbId, it.watchedAt)
        },
        ratings = ratings.map { BackupRatingRow(it.type, it.tmdbId, it.title, it.rating, it.at) },
        episodeRatings = episodeRatings.map {
            BackupEpisodeRatingRow(it.showTmdbId, it.showTitle, it.season, it.episode, it.episodeTmdbId, it.rating, it.at)
        },
        watchlist = watchlist.map { BackupListRow(it.type, it.tmdbId, it.title, it.at) },
        favorites = favorites.map { BackupListRow(it.type, it.tmdbId, it.title, it.at) },
        dropped = dropped.map { BackupListRow(it.type, it.tmdbId, it.title, it.at) },
        movieCopies = movieCopies.map { BackupMovieCopyRow(it.tmdbId, it.title, it.kind, it.at) },
        seasonCopies = seasonCopies.map { BackupSeasonCopyRow(it.showTmdbId, it.showTitle, it.season, it.kind, it.at) },
        lists = lists.map { BackupCustomListRow(it.id, it.name, it.description, it.orderBy, it.order, it.createdAt) },
        listItems = listItems.map { BackupListItemRow(it.type, it.tmdbId, it.title, it.list, it.addedAt, it.position) },
    )

    @Test
    fun backupDocument() {
        // Gradle runs unit tests from the module directory (androidApp/app).
        val source = File("../../fixtures/video-rules/backup-document.json")
        assertTrue("fixture not found at ${source.absolutePath}", source.exists())
        val file = Json.decodeFromString<FixtureFile>(source.readText())
        assertTrue(file.cases.isNotEmpty())

        for (c in file.cases) {
            // Through the real writer, so "absent, not null or empty" is the file's own rule.
            val backup = buildBackup(c.rows.toBackupRows(), "2026-11-23T09:00:00Z", "test")
            val written = ByteArrayOutputStream().also { writeSofalogBackup(backup, it) }.toString(Charsets.UTF_8)
            val document = Json.parseToJsonElement(written).jsonObject

            // The file leaves an empty list out; the server's snapshot always names both.
            fun titles(key: String): JsonElement = document[key] ?: JsonArray(emptyList())
            assertEquals("${c.name}: movies", c.want["movies"], titles("movies"))
            assertEquals("${c.name}: shows", c.want["shows"], titles("shows"))
            // The custom lists (D-048): the writer always names the key, so the document's is
            // compared whole; a case that says nothing of them has none.
            assertTrue("${c.name}: the file names its lists", "lists" in document)
            assertEquals("${c.name}: lists", c.want["lists"] ?: JsonArray(emptyList()), document["lists"])
            assertEquals("${c.name}: version", BACKUP_SCHEMA_VERSION, backup.schemaVersion)
        }
    }
}
