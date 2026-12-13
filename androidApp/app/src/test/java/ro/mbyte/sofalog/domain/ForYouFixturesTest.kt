package ro.mbyte.sofalog.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import kotlin.math.abs

/**
 * Runs the shared "For you" cases (SPEC D-046) — the same JSON the server's
 * `foryou_fixtures_test.go` runs against its `rankForYou`.
 */
class ForYouFixturesTest {
    @Serializable
    private data class FixtureRec(val id: Long, val title: String, val vote: Double = 0.0)

    @Serializable
    private data class FixtureSeed(
        val kind: String,
        @SerialName("tmdb_id") val tmdbId: Long,
        val title: String,
        val rating: Int = 0,
        @SerialName("rated_at") val ratedAt: String? = null,
        val dropped: Boolean = false,
        @SerialName("in_history") val inHistory: Boolean = false,
        @SerialName("last_watch") val lastWatch: String? = null,
        @SerialName("favorited_at") val favoritedAt: String? = null,
        @SerialName("watchlist_at") val watchlistAt: String? = null,
        val recommendations: List<FixtureRec>,
    )

    @Serializable
    private data class Want(val key: String, val score: Double, val because: List<String>)

    @Serializable
    private data class Case(val name: String, val seeds: List<FixtureSeed>, val want: List<Want>)

    @Serializable
    private data class FixtureFile(val now: String, val cases: List<Case>)

    @Test
    fun sharedCases() {
        val source = File("../../fixtures/video-rules/for-you.json")
        assertTrue("fixture file missing at ${source.absolutePath}", source.exists())
        val file = Json { ignoreUnknownKeys = true }.decodeFromString<FixtureFile>(source.readText())
        val now = Instant.parse(file.now)
        for (case in file.cases) {
            val seeds = case.seeds.map { s ->
                val movie = s.kind == "movie"
                // Through the stored body each kind writes, so the parse is under test too.
                val nameKey = if (movie) "title" else "name"
                val results = s.recommendations.joinToString(",") {
                    """{"id":${it.id},"$nameKey":${Json.encodeToString(String.serializer(), it.title)},"vote_average":${it.vote}}"""
                }
                ForYouSeed(
                    movie = movie,
                    tmdbId = s.tmdbId,
                    title = s.title,
                    recommendations = forYouRecommendations("""{"recommendations":{"results":[$results]}}""", movie),
                    rating = s.rating.takeIf { it > 0 },
                    ratedAt = s.ratedAt,
                    inHistory = s.inHistory,
                    lastWatch = s.lastWatch,
                    dropped = s.dropped,
                    favoritedAt = s.favoritedAt,
                    watchlistAt = s.watchlistAt,
                )
            }
            val got = rankForYou(seeds, now)
            assertEquals("${case.name}: count", case.want.size, got.size)
            case.want.zip(got).forEachIndexed { i, (want, pick) ->
                val key = "${if (pick.movie) "movie" else "show"}:${pick.rec.tmdbId}"
                assertEquals("${case.name} #$i key", want.key, key)
                assertTrue("${case.name} #$i score ${pick.score} != ${want.score}", abs(pick.score - want.score) < 1e-9)
                assertEquals("${case.name} #$i because", want.because, pick.because)
            }
        }
    }

    @Test
    fun unparseableBodyRecommendsNothing() {
        assertEquals(emptyList<ForYouRec>(), forYouRecommendations("not json", movie = true))
        assertEquals(emptyList<ForYouRec>(), forYouRecommendations("{}", movie = false))
    }
}
