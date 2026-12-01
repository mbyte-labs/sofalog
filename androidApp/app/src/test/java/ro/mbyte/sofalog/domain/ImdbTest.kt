package ro.mbyte.sofalog.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImdbTest {
    private fun failure(http: Int, body: String) = (readOmdbAnswer(http, body) as OmdbAnswer.Failed).failure

    @Test
    fun aRatedTitleIsRead() {
        val body = """{"Title":"The Matrix","imdbRating":"8.7","imdbVotes":"2,134,567","imdbID":"tt0133093","Response":"True"}"""
        assertEquals(OmdbAnswer.Rated(ImdbRating(8.7, 2_134_567)), readOmdbAnswer(200, body))
    }

    @Test
    fun aTitleImdbHasNotScoredHasNoRating() {
        val body = """{"Title":"Soon","imdbRating":"N/A","imdbVotes":"N/A","Response":"True"}"""
        assertEquals(OmdbAnswer.Rated(ImdbRating(null, null)), readOmdbAnswer(200, body))
    }

    @Test
    fun failuresAreToldApartByTheBody() {
        assertEquals(OmdbFailure.BAD_KEY, failure(401, """{"Response":"False","Error":"Invalid API key!"}"""))
        assertEquals(OmdbFailure.BAD_KEY, failure(401, """{"Response":"False","Error":"No API key provided."}"""))
        assertEquals(OmdbFailure.LIMIT, failure(401, """{"Response":"False","Error":"Request limit reached!"}"""))
        assertEquals(OmdbFailure.NOT_FOUND, failure(200, """{"Response":"False","Error":"Incorrect IMDb ID."}"""))
        assertEquals(OmdbFailure.NOT_FOUND, failure(200, """{"Response":"False","Error":"Series or episode not found!"}"""))
        assertEquals(OmdbFailure.UNAVAILABLE, failure(503, "<html>down</html>"))
        assertEquals(OmdbFailure.UNAVAILABLE, failure(200, "not json"))
        assertEquals(OmdbFailure.BAD_KEY, failure(401, ""))
    }

    @Test
    fun onlyImdbTitleIdsAreLookedUp() {
        assertEquals("tt0133093", imdbTitleLookup("tt0133093")?.cacheKey)
        assertNull(imdbTitleLookup(null))
        assertNull(imdbTitleLookup(""))
        assertNull(imdbTitleLookup("nm0000093"))
        assertNull(imdbTitleLookup("tt0133093&apikey=x"))
    }

    @Test
    fun anEpisodeIsLookedUpByItsShowAndPosition() {
        assertEquals("tt0903747/2/5", imdbEpisodeLookup("tt0903747", 2, 5)?.cacheKey)
        assertNull(imdbEpisodeLookup(null, 2, 5))
        // Specials: IMDb has no season 0.
        assertNull(imdbEpisodeLookup("tt0903747", 0, 1))
    }

    @Test
    fun aScoreIsStaleAfterAWeek() {
        assertFalse(imdbRatingStale("2026-12-01T10:00:00Z", "2026-12-08T09:59:59Z"))
        assertTrue(imdbRatingStale("2026-12-01T10:00:00Z", "2026-12-08T10:00:00Z"))
        assertTrue(imdbRatingStale("garbage", "2026-12-08T10:00:00Z"))
    }

    @Test
    fun aPastedKeyIsCleanedAndMasked() {
        assertEquals("abcd1234", cleanOmdbKey("  abcd1234\n"))
        assertNull(cleanOmdbKey("   "))
        assertNull(cleanOmdbKey("abcd 1234"))
        assertEquals("••••1234", maskOmdbKey("abcd1234"))
        assertEquals("••••", maskOmdbKey("abc"))
    }
}
