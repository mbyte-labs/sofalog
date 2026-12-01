package ro.mbyte.sofalog.data.omdb

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import ro.mbyte.sofalog.domain.ImdbLookup
import ro.mbyte.sofalog.domain.ImdbRating
import ro.mbyte.sofalog.domain.OmdbAnswer
import ro.mbyte.sofalog.domain.OmdbFailure
import ro.mbyte.sofalog.domain.readOmdbAnswer
import java.io.IOException

/** Why an OMDb call failed. The message never carries the URL — the user's key rides in it. */
class OmdbException(val reason: OmdbFailure) : Exception(reason.name)

/**
 * OMDb, asked for one thing: a title's IMDb score (SPEC D-041). The key is the user's own, handed
 * in per call — the app is built with none.
 */
class OmdbClient(private val http: OkHttpClient) {
    suspend fun rating(key: String, lookup: ImdbLookup): ImdbRating {
        val url = BASE.toHttpUrl().newBuilder().apply {
            addQueryParameter("i", lookup.imdbId)
            if (lookup.season != null && lookup.episode != null) {
                addQueryParameter("Season", lookup.season.toString())
                addQueryParameter("Episode", lookup.episode.toString())
            }
            addQueryParameter("apikey", key)
        }.build()
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        val answer = withContext(Dispatchers.IO) {
            try {
                http.newCall(request).execute().use { response -> readOmdbAnswer(response.code, response.body.string()) }
            } catch (e: IOException) {
                // Deliberately not chained: an OkHttp transport error names the full URL.
                throw OmdbException(OmdbFailure.UNAVAILABLE)
            }
        }
        return when (answer) {
            is OmdbAnswer.Rated -> answer.rating
            is OmdbAnswer.Failed -> throw OmdbException(answer.failure)
        }
    }

    private companion object {
        const val BASE = "https://www.omdbapi.com/"
    }
}
