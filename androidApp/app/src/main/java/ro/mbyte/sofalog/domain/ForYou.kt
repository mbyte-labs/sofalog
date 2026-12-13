package ro.mbyte.sofalog.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.max
import kotlin.math.pow

/*
 * The Discover page's "For you" tab (SPEC D-046): the titles the user's own movies and shows
 * recommend, ranked by how many recommend them and how much the user liked those. Every candidate
 * comes out of the `recommendations` section already stored in each tracked title's
 * `metadata_json` (D-024), so this is a local read — no TMDB call. A port of the server's
 * `server/features/video/discover/service_foryou.go`; change one, change the other and
 * `fixtures/video-rules/for-you.json`.
 */

/** TMDB serves one page of twenty recommendations; the position factor assumes it. */
private const val FOR_YOU_LIST_MAX = 20

/** The "because" titles one entry names at most. */
const val FOR_YOU_BECAUSE_MAX = 3

/** One entry of a stored recommendation list, in TMDB's (relevance) order. */
data class ForYouRec(
    val tmdbId: Long,
    /** The movie's `title` or the show's `name`. */
    val title: String,
    /** YYYY-MM-DD release or first-air date, or null. */
    val date: String? = null,
    val posterPath: String? = null,
    val voteAverage: Double = 0.0,
)

/**
 * One movie or show the user has touched, with the facts its weight is made of. Every instant is
 * the stored RFC 3339 text, null when the row does not exist.
 */
data class ForYouSeed(
    val movie: Boolean,
    val tmdbId: Long,
    val title: String,
    val recommendations: List<ForYouRec>,
    /** 1..10, or null when not rated. */
    val rating: Int? = null,
    val ratedAt: String? = null,
    /** A movie with any watch; a show with a state row that is not dropped. */
    val inHistory: Boolean = false,
    /** A movie's latest watch; a show's latest episode watch. */
    val lastWatch: String? = null,
    /** A show whose state is dropped. */
    val dropped: Boolean = false,
    val favoritedAt: String? = null,
    val watchlistAt: String? = null,
)

/** One ranked suggestion: the title, its score and the user's titles that put it there. */
data class ForYouPick(
    val movie: Boolean,
    val rec: ForYouRec,
    val score: Double,
    /** The seeds with a positive contribution: the first tie-break. */
    val supporters: Int,
    /** One to three titles of the user's, the strongest first. */
    val because: List<String>,
)

/** The ranked list, and how many titles of each kind it started from — none means "touch some first". */
data class ForYouList(val movieSeeds: Int = 0, val showSeeds: Int = 0, val picks: List<ForYouPick> = emptyList())

/**
 * D-046's weight table: a rating speaks first; without one a dropped show counts against, a
 * watched or started title for, a watchlist-only one half; a favorite lifts whatever it is to at
 * least 2.
 */
fun forYouSeedWeight(seed: ForYouSeed): Double {
    val r = seed.rating ?: 0
    var w = when {
        r >= 9 -> 2.0
        r >= 7 -> 1.5
        r == 6 -> 1.0
        r == 5 -> 0.5
        r >= 1 -> -1.0
        seed.dropped -> -1.0
        seed.inHistory -> 1.0
        seed.watchlistAt != null -> 0.5
        else -> 0.0
    }
    if (seed.favoritedAt != null) w = max(w, 2.0)
    return w
}

/**
 * Fades a seed toward half its weight over about a year: 0.5 + 0.5 × 2^(−days/365). No known
 * instant is half; a future one is now.
 */
fun forYouRecencyFactor(last: Instant?, now: Instant): Double {
    if (last == null) return 0.5
    val days = max(0.0, Duration.between(last, now).toMillis() / 86_400_000.0)
    return 0.5 + 0.5 * 2.0.pow(-days / 365)
}

/** The latest of the seed's own instants, or null when none parses. */
private fun ForYouSeed.lastActivity(): Instant? =
    listOfNotNull(lastWatch, ratedAt, favoritedAt, watchlistAt)
        .mapNotNull { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
        .maxOrNull()

/**
 * Ranks every seed's recommendations: sum each title over the seeds naming it — the seed's
 * weight times its recency times (1 − position/40) — drop what the user already touched and what
 * scored nothing, and order the rest by score, then supporters, TMDB's score, kind (movies
 * first) and TMDB id.
 */
fun rankForYou(seeds: List<ForYouSeed>, now: Instant): List<ForYouPick> {
    val touched = seeds.map { it.movie to it.tmdbId }.toSet()

    class Candidate(val movie: Boolean, val rec: ForYouRec) {
        var score = 0.0
        var supporters = 0
        val contrib = LinkedHashMap<String, Double>()
    }
    val candidates = LinkedHashMap<Pair<Boolean, Long>, Candidate>()

    for (seed in seeds) {
        val w = forYouSeedWeight(seed) * forYouRecencyFactor(seed.lastActivity(), now)
        if (w == 0.0) continue
        val seen = HashSet<Long>() // a list naming a title twice counts once
        for ((pos, rec) in seed.recommendations.take(FOR_YOU_LIST_MAX).withIndex()) {
            val key = seed.movie to rec.tmdbId
            if (rec.tmdbId == 0L || !seen.add(rec.tmdbId) || key in touched) continue
            val c = candidates[key] ?: run {
                if (rec.title.isEmpty()) return@run null
                Candidate(seed.movie, rec).also { candidates[key] = it }
            } ?: continue
            val part = w * (1 - pos / 40.0)
            c.score += part
            if (part > 0) {
                c.supporters++
                c.contrib[seed.title] = (c.contrib[seed.title] ?: 0.0) + part
            }
        }
    }

    return candidates.values
        .filter { it.score > 0 && it.contrib.isNotEmpty() }
        .map { c ->
            val because = c.contrib.entries
                .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
                .take(FOR_YOU_BECAUSE_MAX)
                .map { it.key }
            ForYouPick(c.movie, c.rec, c.score, c.supporters, because)
        }
        .sortedWith(
            compareByDescending<ForYouPick> { it.score }
                .thenByDescending { it.supporters }
                .thenByDescending { it.rec.voteAverage }
                .thenBy { if (it.movie) 0 else 1 }
                .thenBy { it.rec.tmdbId },
        )
}

private val forYouJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class ForYouBody(val recommendations: ForYouRecs? = null)

@Serializable
private data class ForYouRecs(val results: List<ForYouRawRec> = emptyList())

@Serializable
private data class ForYouRawRec(
    val id: Long = 0,
    val title: String? = null,
    val name: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("vote_average") val voteAverage: Double = 0.0,
)

/**
 * The stored body's recommendations, in TMDB's order. A movie body names its entries
 * `title` / `release_date`, a show body `name` / `first_air_date`. A body that does not parse
 * recommends nothing.
 */
fun forYouRecommendations(metadataJson: String, movie: Boolean): List<ForYouRec> = try {
    forYouJson.decodeFromString<ForYouBody>(metadataJson).recommendations?.results.orEmpty().map {
        ForYouRec(
            tmdbId = it.id,
            title = (if (movie) it.title else it.name).orEmpty(),
            date = (if (movie) it.releaseDate else it.firstAirDate)?.takeIf { d -> d.isNotEmpty() },
            posterPath = it.posterPath?.takeIf { p -> p.isNotEmpty() },
            voteAverage = it.voteAverage,
        )
    }
} catch (e: IllegalArgumentException) {
    emptyList() // SerializationException is one
}
