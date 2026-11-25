package ro.mbyte.sofalog.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.Period
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * The person page's read of TMDB's `/person/{id}` body (D-027) — a port of the server's
 * server/features/video/people/service_people.go; change one, change the other. A person has no
 * row and no snapshot: the body is fetched on every view, projected here and thrown away. Image
 * fields are TMDB paths ("/abc.jpg"), turned into URLs by the UI.
 */

/** One title the person acted in. TMDB lists a title once per character; here it is one entry. */
data class PersonCredit(
    val movie: Boolean,
    val tmdbId: Long,
    val title: String,
    /** "1999"; null for an undated title. */
    val year: String?,
    /** The parts played, joined " / "; null when TMDB names none. */
    val character: String?,
    val posterPath: String?,
    /** TMDB's community score; null when it has no votes. */
    val voteAverage: Double?,
    /** A show's episode count — the largest among the parts, never their sum. Null for a movie. */
    val episodes: Int?,
)

data class PersonDetails(
    val tmdbId: Long,
    val name: String,
    val biography: String?,
    /** The person's craft as TMDB names it: "Acting", "Directing". */
    val department: String?,
    /** YYYY-MM-DD. */
    val birthday: String?,
    val deathday: String?,
    val placeOfBirth: String?,
    val alsoKnownAs: List<String>,
    val homepage: String?,
    val imdbId: String?,
    val profilePath: String?,
    /** Acting credits, one per title: undated first, then newest first. */
    val credits: List<PersonCredit>,
)

/** Projects a `/person/{id}` body. Throws SerializationException when it is not one. */
fun parsePerson(body: String): PersonDetails {
    val snap = snapshotJson.decodeFromString<SnapPerson>(body)
    return PersonDetails(
        tmdbId = snap.id,
        name = snap.name.trim(),
        biography = snap.biography.clean(),
        department = snap.knownForDepartment.clean(),
        birthday = snap.birthday.clean(),
        deathday = snap.deathday.clean(),
        placeOfBirth = snap.placeOfBirth.clean(),
        alsoKnownAs = snap.alsoKnownAs.mapNotNull { it.clean() },
        homepage = snap.homepage.clean(),
        imdbId = snap.externalIds?.imdbId.clean(),
        profilePath = snap.profilePath.clean(),
        credits = personCredits(snap.combinedCredits?.cast.orEmpty()),
    )
}

/**
 * Cast credits only, one per title. A `media_type` that is neither a movie nor a show, an entry
 * with no id and one with no title are dropped. The first occurrence of a title sets its date,
 * score and poster; every occurrence adds its part, and a show keeps the largest episode count —
 * a sum would exceed the show. Order: undated first, then newest first, ties on title.
 */
internal fun personCredits(cast: List<SnapPersonCredit>): List<PersonCredit> {
    class Acc(val movie: Boolean, val id: Long, val title: String, val date: String, val poster: String?, val score: Double?) {
        val parts = mutableListOf<String>()
        var episodes: Int? = null
    }
    val byTitle = LinkedHashMap<Pair<Boolean, Long>, Acc>()
    for (c in cast) {
        val movie = when (c.mediaType) {
            "movie" -> true
            "tv" -> false
            else -> continue
        }
        val title = (c.title.clean() ?: c.name.clean()) ?: continue
        if (c.id <= 0) continue
        val acc = byTitle.getOrPut(movie to c.id) {
            Acc(
                movie, c.id, title,
                date = (c.releaseDate.clean() ?: c.firstAirDate.clean()).orEmpty(),
                poster = c.posterPath.clean(),
                score = c.voteAverage.takeIf { it > 0 },
            )
        }
        c.character.clean()?.let { if (it !in acc.parts) acc.parts += it }
        if (!movie && c.episodeCount > 0 && c.episodeCount > (acc.episodes ?: 0)) acc.episodes = c.episodeCount
    }
    return byTitle.values
        .sortedWith(
            compareBy<Acc> { it.date.isNotEmpty() }
                .thenByDescending { it.date }
                .thenBy { it.title.lowercase() }
                .thenBy { if (it.movie) "movie" else "show" }
                .thenBy { it.id },
        )
        .map {
            PersonCredit(
                movie = it.movie,
                tmdbId = it.id,
                title = it.title,
                year = it.date.takeIf { d -> d.length >= 4 }?.take(4),
                character = it.parts.joinToString(" / ").clean(),
                posterPath = it.poster,
                voteAverage = it.score,
                episodes = it.episodes,
            )
        }
}

private val personDayFormat = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

/** A person's birthday or deathday as shown: "28 Aug 1964". Null when it is not a full date. */
fun formatPersonDay(date: String?): String? =
    date?.let { runCatching { LocalDate.parse(it).format(personDayFormat) }.getOrNull() }

/** Whole years from [birthday] to [end]; null when either is not a full date or the span is negative. */
fun ageAt(birthday: String?, end: LocalDate): Int? {
    val born = birthday?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
    return Period.between(born, end).years.takeIf { !end.isBefore(born) }
}

/**
 * The hero's line about a life: "Born 28 Aug 1964 (age 62)", or "28 Aug 1930 – 5 Jan 2011
 * (aged 80)" once TMDB lists a death. Null without a birthday. [today] is the user's day.
 */
fun lifeLine(birthday: String?, deathday: String?, today: LocalDate): String? {
    val born = formatPersonDay(birthday) ?: return null
    val died = formatPersonDay(deathday)
    return if (died == null) {
        born.let { "Born $it" } + ageAt(birthday, today)?.let { " (age $it)" }.orEmpty()
    } else {
        "$born – $died" + ageAt(birthday, LocalDate.parse(deathday))?.let { " (aged $it)" }.orEmpty()
    }
}

@Serializable
internal data class SnapPerson(
    val id: Long = 0,
    val name: String = "",
    val biography: String? = null,
    @SerialName("known_for_department") val knownForDepartment: String? = null,
    val birthday: String? = null,
    val deathday: String? = null,
    @SerialName("place_of_birth") val placeOfBirth: String? = null,
    @SerialName("also_known_as") val alsoKnownAs: List<String> = emptyList(),
    val homepage: String? = null,
    @SerialName("profile_path") val profilePath: String? = null,
    @SerialName("external_ids") val externalIds: SnapPersonExternalIds? = null,
    @SerialName("combined_credits") val combinedCredits: SnapPersonCredits? = null,
)

@Serializable
internal data class SnapPersonExternalIds(@SerialName("imdb_id") val imdbId: String? = null)

@Serializable
internal data class SnapPersonCredits(val cast: List<SnapPersonCredit> = emptyList())

@Serializable
internal data class SnapPersonCredit(
    val id: Long = 0,
    @SerialName("media_type") val mediaType: String? = null,
    val title: String? = null,
    val name: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    val character: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("vote_average") val voteAverage: Double = 0.0,
    @SerialName("episode_count") val episodeCount: Int = 0,
)
