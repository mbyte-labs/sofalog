package ro.mbyte.sofalog.domain

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TraktRestoreTest {
    @Serializable
    private data class NameCase(val name: String, val read: Boolean)

    @Serializable
    private data class SkipCase(val kind: String, val reason: String, val type: String = "", val title: String? = null)

    @Serializable
    private data class RatingCase(val value: Int, val at: String)

    @Serializable
    private data class WatchCase(val at: String)

    @Serializable
    private data class MovieCase(
        val tmdbId: Long,
        val title: String? = null,
        val watches: List<WatchCase> = emptyList(),
        val rating: RatingCase? = null,
        val watchlistAt: String? = null,
        val favoriteAt: String? = null,
    )

    @Serializable
    private data class EpisodeWatchCase(val season: Int, val episode: Int, val tmdbId: Long? = null, val at: String)

    @Serializable
    private data class EpisodeRatingCase(val season: Int, val episode: Int, val tmdbId: Long? = null, val value: Int, val at: String)

    @Serializable
    private data class ShowCase(
        val tmdbId: Long,
        val title: String? = null,
        val watches: List<EpisodeWatchCase> = emptyList(),
        val rating: RatingCase? = null,
        val episodeRatings: List<EpisodeRatingCase> = emptyList(),
        val watchlistAt: String? = null,
        val favoriteAt: String? = null,
        val droppedAt: String? = null,
    )

    @Serializable
    private data class Case(
        val name: String,
        val files: Map<String, JsonElement>,
        val refused: String? = null,
        /** The entry limit the case is read under; absent, the real one. */
        val maxRecords: Int = TRAKT_MAX_RECORDS,
        val username: String? = null,
        val skips: List<SkipCase> = emptyList(),
        val movies: List<MovieCase> = emptyList(),
        val shows: List<ShowCase> = emptyList(),
    )

    @Serializable
    private data class Fixture(val now: String, val names: List<NameCase>, val cases: List<Case>)

    // The server's groups carry each watch's type, which the app does not store: the key is ignored.
    private val json = Json { ignoreUnknownKeys = true }

    private fun PlannedRating.case() = RatingCase(value, at)

    /** The shared cases the server's `restore` tests run too (SPEC D-045). */
    @Test
    fun sharedFixtures() {
        val source = File("../../fixtures/video-rules/trakt-restore.json")
        assertTrue("fixture not found at ${source.absolutePath}", source.exists())
        val file = json.decodeFromString<Fixture>(source.readText())
        val now = Instant.parse(file.now)
        assertTrue(file.names.isNotEmpty() && file.cases.isNotEmpty())

        for (n in file.names) assertEquals(n.name, n.read, traktRecognised(n.name))

        for (c in file.cases) {
            val parsed = readTraktExport(c.files.mapValues { it.value.toString().toByteArray() }, c.maxRecords)
            if (c.refused != null) {
                assertEquals(c.name, c.refused, (parsed as TraktParse.Rejected).code)
                continue
            }
            val export = (parsed as TraktParse.Ok).export
            assertEquals(c.name, c.username, export.username)
            val (plan, skips) = validateTraktExport(export, now)
            assertEquals(c.name, c.skips, skips.map { SkipCase(it.kind, it.reason, it.type.orEmpty(), it.title) })
            assertEquals(
                c.name,
                c.movies,
                plan.movies.map { g ->
                    MovieCase(g.tmdbId, g.title, g.watches.map(::WatchCase), g.rating?.case(), g.watchlistAt, g.favoriteAt)
                },
            )
            assertEquals(
                c.name,
                c.shows,
                plan.shows.map { g ->
                    ShowCase(
                        g.tmdbId, g.title,
                        g.watches.map { EpisodeWatchCase(it.season, it.episode, it.tmdbId, it.at) },
                        g.showRating?.case(),
                        g.episodeRatings.map { EpisodeRatingCase(it.season, it.episode, it.tmdbId, it.rating.value, it.rating.at) },
                        g.watchlistAt, g.favoriteAt, g.droppedAt,
                    )
                },
            )
            // Every title states its whole state, bar the copies the export does not carry.
            assertTrue(c.name, plan.movies.all { it.exact && it.keepCopies && it.copies.isEmpty() })
            assertTrue(c.name, plan.shows.all { it.exact && it.keepCopies && it.seasonCopies.isEmpty() })
        }
    }

    private fun zip(vararg files: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, body) in files) {
                z.putNextEntry(ZipEntry(name))
                z.write(body.toByteArray())
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private val watch =
        """[{"type":"movie","watched_at":"2020-01-01T20:00:00.000Z","action":"watch","movie":{"title":"The Matrix","ids":{"tmdb":603}}}]"""

    @Test
    fun anArchiveIsReadByBareFileNameAndTheRestIsPassedOver() {
        val archive = zip(
            "export/" to "",
            "export/user-profile.json" to """{"username":"someone","vip":true}""",
            "export/watched-history-1.json" to watch,
            // A second file of the same name, deeper: the first one wins.
            "export/old/watched-history-1.json" to "[]",
            "export/notes-movies.json" to "this is not even JSON",
        )
        val export = (openTraktArchive(archive) as TraktParse.Ok).export
        assertEquals("someone", export.username)
        assertEquals(1, export.history.size)
        val (plan, skips) = validateTraktExport(export, Instant.parse("2026-11-19T12:00:00Z"))
        assertEquals(listOf(603L), plan.movies.map { it.tmdbId })
        assertEquals(1, plan.traktSummary().watches)
        assertTrue(skips.isEmpty())
    }

    @Test
    fun whatIsNotAnExportIsRefusedByName() {
        fun code(parse: TraktParse) = (parse as TraktParse.Rejected).code
        assertEquals("not_zip", code(openTraktArchive("""{"schemaVersion":5}""".toByteArray())))
        assertEquals("not_zip", code(openTraktArchive(ByteArray(0))))
        // A zip with nothing of Trakt's in it — an empty one included.
        assertEquals("not_trakt", code(openTraktArchive(zip())))
        assertEquals("not_trakt", code(openTraktArchive(zip("holiday.json" to "[]"))))
        assertEquals("unreadable", code(openTraktArchive(zip("watched-history.json" to """{"not":"a list"}"""))))
        // The budget counts what the import reads, not what it passes over.
        assertEquals("too_large", code(openTraktArchive(zip("watched-history.json" to watch), budget = 16)))
        assertTrue(openTraktArchive(zip("notes.json" to watch, "watched-history.json" to "[]"), budget = 16) is TraktParse.Ok)
    }

    /** The byte budget does not bound what decoding allocates, so the entries are counted as they are read. */
    @Test
    fun moreEntriesThanTheLimitAreRefusedHoweverSmallTheFile() {
        val files = mapOf(
            "watched-history-1.json" to ("[" + "{},".repeat(39) + "{}]").toByteArray(),
            "ratings-episodes.json" to ("[" + "null,".repeat(59) + "null]").toByteArray(),
        )
        val export = (readTraktExport(files, maxRecords = 100) as TraktParse.Ok).export
        assertEquals(40, export.history.size)
        assertEquals(60, export.ratings.size)
        assertEquals("too_large", (readTraktExport(files, maxRecords = 99) as TraktParse.Rejected).code)
    }

    @Test
    fun aPageReadsAsAWholeDocumentOrNotAtAll() {
        for (page in listOf("", "[", "[{}", "[{},]", "[{}] []", "[{}] x", "{}", "7", "\"list\"", "[7]")) {
            val parsed = readTraktExport(mapOf("watched-history.json" to page.toByteArray()))
            assertEquals(page, "unreadable", (parsed as? TraktParse.Rejected)?.code)
        }
        // A null page is an empty one, and white space around a list is not content.
        val parsed = readTraktExport(
            mapOf("watched-history-1.json" to "null".toByteArray(), "watched-history-2.json" to " [ {} , null ] \n".toByteArray()),
        )
        assertEquals(2, (parsed as TraktParse.Ok).export.history.size)
    }

    @Test
    fun aProfileThatCannotBeReadCostsOnlyTheName() {
        val export = (openTraktArchive(zip("user-profile.json" to "nope", "lists-watchlist.json" to "[]")) as TraktParse.Ok).export
        assertEquals(null, export.username)
    }
}
