package ro.mbyte.sofalog.domain

import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The person page's rules — the cases of the server's people/service_people_test.go. */
class PersonTest {
    // Fight Club twice, once per character; show 1399 with 3 and 5 episodes; an undated title; two
    // titles sharing a date; an entry with no id, one with no title and one that is a person.
    private val body = """
        {
          "id": 287, "name": " Brad Pitt ", "biography": "An actor.\n\nAnd a producer.",
          "known_for_department": "Acting", "birthday": "1963-12-18", "deathday": null,
          "place_of_birth": "Shawnee, Oklahoma, USA", "also_known_as": ["Бред Питт", " ", "William Bradley Pitt"],
          "homepage": "", "profile_path": "/brad.jpg", "popularity": 40.1,
          "external_ids": {"imdb_id": "nm0000093"},
          "combined_credits": {
            "cast": [
              {"id": 550, "media_type": "movie", "title": "Fight Club", "release_date": "1999-10-15",
               "character": "Tyler Durden", "poster_path": "/fc.jpg", "vote_average": 8.4},
              {"id": 550, "media_type": "movie", "title": "Fight Club", "release_date": "1999-10-15",
               "character": " The Narrator's Friend ", "poster_path": "/other.jpg", "vote_average": 1.0},
              {"id": 550, "media_type": "movie", "title": "Fight Club", "character": "Tyler Durden"},
              {"id": 1399, "media_type": "tv", "name": "A Show", "first_air_date": "2011-04-17",
               "character": "Himself", "episode_count": 3, "poster_path": null, "vote_average": 0},
              {"id": 1399, "media_type": "tv", "name": "A Show", "first_air_date": "2011-04-17",
               "character": "", "episode_count": 5},
              {"id": 7, "media_type": "movie", "title": "Unannounced", "release_date": "", "character": null},
              {"id": 9, "media_type": "movie", "title": "zebra", "release_date": "2011-04-17"},
              {"id": 8, "media_type": "movie", "title": "Apple", "release_date": "2011-04-17", "episode_count": 4},
              {"id": 0, "media_type": "movie", "title": "No Id"},
              {"id": 11, "media_type": "movie", "title": " "},
              {"id": 12, "media_type": "person", "name": "Somebody"},
              {"id": 550, "media_type": "tv", "name": "Same Id, Other Kind", "first_air_date": "1990-01-01"}
            ],
            "crew": [{"id": 99, "media_type": "movie", "title": "Produced Only", "job": "Producer"}]
          }
        }
    """.trimIndent()

    @Test
    fun projectsThePerson() {
        val p = parsePerson(body)
        assertEquals(287L, p.tmdbId)
        assertEquals("Brad Pitt", p.name)
        assertEquals("An actor.\n\nAnd a producer.", p.biography)
        assertEquals("Acting", p.department)
        assertEquals("1963-12-18", p.birthday)
        assertNull(p.deathday)
        assertEquals("Shawnee, Oklahoma, USA", p.placeOfBirth)
        // Blank aliases are dropped; an empty string reads as none.
        assertEquals(listOf("Бред Питт", "William Bradley Pitt"), p.alsoKnownAs)
        assertNull(p.homepage)
        assertEquals("nm0000093", p.imdbId)
        assertEquals("/brad.jpg", p.profilePath)
    }

    @Test
    fun creditsAreCastOnlyOnePerTitleUndatedFirstThenNewest() {
        val credits = parsePerson(body).credits
        // Undated first; the shared date ties on title, case-insensitively; crew never appears.
        assertEquals(listOf("Unannounced", "A Show", "Apple", "zebra", "Fight Club", "Same Id, Other Kind"), credits.map { it.title })
        assertEquals(listOf(null, "2011", "2011", "2011", "1999", "1990"), credits.map { it.year })
    }

    @Test
    fun aTitleListedPerCharacterIsOneCardWithThePartsJoined() {
        val fightClub = parsePerson(body).credits.single { it.movie && it.tmdbId == 550L }
        assertEquals("Tyler Durden / The Narrator's Friend", fightClub.character)
        // The first occurrence sets the poster and the score.
        assertEquals("/fc.jpg", fightClub.posterPath)
        assertEquals(8.4, fightClub.voteAverage!!, 0.0)
        assertNull(fightClub.episodes)
    }

    @Test
    fun aShowKeepsItsLargestEpisodeCountNotTheSum() {
        val show = parsePerson(body).credits.single { !it.movie && it.tmdbId == 1399L }
        assertEquals(5, show.episodes)
        assertEquals("Himself", show.character)
        // No poster and no votes both read as none.
        assertNull(show.posterPath)
        assertNull(show.voteAverage)
    }

    @Test
    fun aMovieNeverCarriesEpisodesAndAnIdIsUniqueOnlyWithinItsKind() {
        val credits = parsePerson(body).credits
        assertNull(credits.single { it.title == "Apple" }.episodes)
        assertNull(credits.single { it.title == "Unannounced" }.character)
        assertEquals(2, credits.count { it.tmdbId == 550L })
    }

    @Test
    fun aPersonWithNothingListedIsStillAPerson() {
        val p = parsePerson("""{"id": 5, "name": "Nobody Yet"}""")
        assertEquals("Nobody Yet", p.name)
        assertNull(p.biography)
        assertNull(p.imdbId)
        assertTrue(p.alsoKnownAs.isEmpty())
        assertTrue(p.credits.isEmpty())
    }

    @Test
    fun aBodyThatIsNotAPersonIsRefused() {
        assertThrows(SerializationException::class.java) { parsePerson("not json") }
    }

    @Test
    fun theLifeLine() {
        val today = LocalDate.of(2026, 11, 25)
        assertEquals("Born 18 Dec 1963 (age 62)", lifeLine("1963-12-18", null, today))
        // The birthday itself turns the year.
        assertEquals("Born 25 Nov 1963 (age 63)", lifeLine("1963-11-25", null, today))
        assertEquals("28 Aug 1930 – 5 Jan 2011 (aged 80)", lifeLine("1930-08-28", "2011-01-05", today))
        assertNull(lifeLine(null, "2011-01-05", today))
        // A date TMDB only half knows is not shown as one.
        assertNull(lifeLine("1963", null, today))
        assertEquals("Born 18 Dec 1963 (age 62)", lifeLine("1963-12-18", "unknown", today))
    }
}
