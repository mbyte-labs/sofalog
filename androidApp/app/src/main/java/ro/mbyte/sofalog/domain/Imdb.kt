package ro.mbyte.sofalog.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Duration
import java.time.Instant

/**
 * IMDb's score for a title, as OMDb reports it (SPEC D-041). Both are null when IMDb has no score
 * for it — an unreleased title, or one OMDb does not know.
 */
data class ImdbRating(val rating: Double?, val votes: Long?)

/**
 * What a details page shows in its IMDb stack. A page with no slot at all (no key saved, or a
 * title TMDB gives no IMDb id for) passes null instead; [loaded] false is a score not answered
 * yet — still being asked for, or OMDb out of reach.
 */
data class ImdbSlot(val rating: Double?, val votes: Long?, val loaded: Boolean)

/** Why OMDb did not answer with a title. */
enum class OmdbFailure { BAD_KEY, LIMIT, NOT_FOUND, UNAVAILABLE }

sealed interface OmdbAnswer {
    data class Rated(val rating: ImdbRating) : OmdbAnswer
    data class Failed(val failure: OmdbFailure) : OmdbAnswer
}

@Serializable
private data class OmdbBody(
    @SerialName("Response") val response: String? = null,
    @SerialName("Error") val error: String? = null,
    val imdbRating: String? = null,
    val imdbVotes: String? = null,
)

private val omdbJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }

/**
 * Reads one OMDb answer. OMDb says most failures in the body, not the status: an unknown id is a
 * 200 with `Response: "False"`, while a refused key and a spent daily limit are both a 401 told
 * apart only by their `Error` text.
 */
fun readOmdbAnswer(http: Int, body: String): OmdbAnswer {
    val parsed = runCatching { omdbJson.decodeFromString(OmdbBody.serializer(), body) }.getOrNull()
    val error = parsed?.error.orEmpty().lowercase()
    return when {
        "limit" in error -> OmdbAnswer.Failed(OmdbFailure.LIMIT)
        "api key" in error || http == 401 || http == 403 -> OmdbAnswer.Failed(OmdbFailure.BAD_KEY)
        http !in 200..299 || parsed == null -> OmdbAnswer.Failed(OmdbFailure.UNAVAILABLE)
        parsed.response.equals("True", ignoreCase = true) -> OmdbAnswer.Rated(
            ImdbRating(
                rating = parsed.imdbRating?.trim()?.toDoubleOrNull()?.takeIf { it > 0 },
                votes = parsed.imdbVotes?.replace(",", "")?.trim()?.toLongOrNull()?.takeIf { it > 0 },
            ),
        )
        parsed.response.equals("False", ignoreCase = true) -> OmdbAnswer.Failed(OmdbFailure.NOT_FOUND)
        else -> OmdbAnswer.Failed(OmdbFailure.UNAVAILABLE)
    }
}

private val imdbTitleId = Regex("tt\\d{5,12}")

/** An IMDb title id as TMDB hands it on ("tt0133093"); anything else is never sent to OMDb. */
fun isImdbTitleId(id: String?): Boolean = id != null && imdbTitleId.matches(id)

/**
 * One score to look up: a movie or a show by its own IMDb id, or an episode by its SHOW's id and
 * its position — the app holds no IMDb id for an episode, and OMDb resolves the pair itself.
 */
data class ImdbLookup(val imdbId: String, val season: Int? = null, val episode: Int? = null) {
    /** The cache row's name. */
    val cacheKey: String get() = if (season != null && episode != null) "$imdbId/$season/$episode" else imdbId
}

fun imdbTitleLookup(imdbId: String?): ImdbLookup? = imdbId?.takeIf(::isImdbTitleId)?.let { ImdbLookup(it) }

/** Specials are out: IMDb has no season 0, so OMDb would answer for nothing or for the wrong episode. */
fun imdbEpisodeLookup(showImdbId: String?, season: Int, episode: Int): ImdbLookup? =
    showImdbId?.takeIf { isImdbTitleId(it) && season > 0 && episode > 0 }?.let { ImdbLookup(it, season, episode) }

/** How long a stored score — or a stored "IMDb has none" — is served before it is asked for again. */
val IMDB_STALE_AFTER: Duration = Duration.ofDays(1)

fun imdbRatingStale(fetchedAt: String, now: String): Boolean = runCatching {
    Duration.between(Instant.parse(fetchedAt), Instant.parse(now)) >= IMDB_STALE_AFTER
}.getOrDefault(true)

/** A key as the user pasted it: surrounding whitespace is never part of one. Null when nothing is left. */
fun cleanOmdbKey(raw: String): String? = raw.trim().takeIf { it.isNotEmpty() && it.none(Char::isWhitespace) }

/** What the settings page shows of a saved key: its last four characters, the rest masked. */
fun maskOmdbKey(key: String): String = "••••" + key.takeLast(4).takeIf { key.length > 4 }.orEmpty()
