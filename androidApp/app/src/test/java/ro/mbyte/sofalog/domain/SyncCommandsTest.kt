package ro.mbyte.sofalog.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SyncCommandsTest {
    private data class Case(val name: String, val supported: Boolean, val valid: Boolean, val command: JsonObject)

    private val cases: List<Case> by lazy {
        val source = File("../../fixtures/video-rules/sync-commands.json")
        val root = Json.parseToJsonElement(source.readText()).jsonObject
        root.getValue("cases").jsonArray.map {
            val case = it.jsonObject
            Case(
                case.getValue("name").jsonPrimitive.content,
                case.getValue("supported").jsonPrimitive.boolean,
                case.getValue("valid").jsonPrimitive.boolean,
                case.getValue("command").jsonObject,
            )
        }
    }

    private fun case(name: String) = cases.single { it.name == name }

    /** The fixture's command as this app would send it: the fields this app knows, nothing else. */
    private fun known(command: JsonObject) = JsonObject(command.filterKeys { it != "queuedBy" })

    /** Builders with a pinned id, so a built command can be compared with the fixture's whole. */
    private fun builders(id: String) = SyncCommands { id }

    private fun encoded(command: SyncCommand) = Json.parseToJsonElement(encodeSyncCommand(command)).jsonObject

    // ------------------------------------------------------------------ the shared fixture

    @Test
    fun theFixtureHoldsEveryTypeThisAppSends() {
        val sent = cases.filter { it.valid }.map { it.command.getValue("type").jsonPrimitive.content }.toSet()
        listOf(
            CMD_WATCH, CMD_WATCH_DELETE, CMD_RATE, CMD_UNRATE, CMD_WATCHLIST_ADD, CMD_WATCHLIST_REMOVE,
            CMD_FAVORITE_ADD, CMD_FAVORITE_REMOVE, CMD_COPY_ADD, CMD_COPY_REMOVE, CMD_DROP, CMD_UNDROP,
        ).forEach { assertTrue("no well-formed $it command in the fixture", it in sent) }
    }

    @Test
    fun everyCaseIsJudgedAsTheServerJudgesIt() {
        for (case in cases) {
            val type = case.command.getValue("type").jsonPrimitive.content
            assertEquals(case.name, case.supported, syncCommandKnown(type))
            if (!case.supported) continue
            val decoded = if (readableAsGoReadsIt(case.command)) {
                runCatching { decodeSyncCommand(case.command.toString()) }.getOrNull()
            } else {
                null
            }
            val valid = decoded != null && syncEnvelopeError(decoded) == null
            assertEquals("${case.name}: ${decoded?.let(::syncEnvelopeError)}", case.valid, valid)
        }
    }

    @Test
    fun aWellFormedCommandRoundTripsToTheSameBody() {
        for (case in cases.filter { it.valid }) {
            val decoded = decodeSyncCommand(case.command.toString())
            assertEquals(case.name, known(case.command), encoded(decoded))
        }
    }

    /**
     * kotlinx reads a number sent as text; Go's decoder does not, and the server answers such a
     * command as unreadable. The app only ever reads back what it wrote itself, so the difference
     * matters to this test alone, which judges every case as the server does.
     */
    private fun readableAsGoReadsIt(command: JsonObject) =
        listOf("tmdbId", "season", "episode", "episodeTmdbId", "rating").none { command[it]?.jsonPrimitive?.isString == true }

    // ------------------------------------------------------------------ the builders

    @Test
    fun theBuildersWriteTheFixturesCommands() {
        val episode = SyncTarget.Episode(1396, 1, 1, 62085)
        val checks = listOf(
            "watch a movie" to builders("0b5f6d5e-1").watch(SyncTarget.Movie(603), "2026-08-01T20:00:00Z"),
            "watch an episode, named twice" to builders("0b5f6d5e-2").watch(episode, "2026-08-03T21:00:00Z"),
            "watch a pilot numbered zero" to builders("0b5f6d5e-3").watch(SyncTarget.Episode(1396, 0, 0, null), "2026-08-03T21:00:00Z"),
            "delete a watch by its instant" to builders("0b5f6d5e-7").watchDelete(SyncTarget.Episode(1396, 1, 1, null), "2026-08-03T21:00:00Z"),
            "rate a show" to builders("0b5f6d5e-8").rate(SyncTarget.Show(1396), 9, "2026-08-04T10:00:00Z"),
            "clear a rating" to builders("0b5f6d5e-9").unrate(SyncTarget.Movie(603)),
            "watchlist a movie" to builders("0b5f6d5e-10").watchlist(SyncTarget.Movie(603), true, "2026-07-01T08:00:00Z"),
            "take a show off the watchlist" to builders("0b5f6d5e-11").watchlist(SyncTarget.Show(1396), false, "2026-07-01T08:00:00Z"),
            "favorite a show" to builders("0b5f6d5e-12").favorite(SyncTarget.Show(1396), true, "2026-07-02T08:00:00Z"),
            "un-favorite a movie" to builders("0b5f6d5e-13").favorite(SyncTarget.Movie(603), false, "2026-07-02T08:00:00Z"),
            "own a season on a disc" to builders("0b5f6d5e-14").copy(SyncTarget.Season(1396, 2), "bluray", true, "2026-08-05T10:00:00Z"),
            "remove a copy of a movie" to builders("0b5f6d5e-16").copy(SyncTarget.Movie(603), "dvd", false, "2026-08-05T10:00:00Z"),
            "remove a copy of a season" to builders("0b5f6d5e-15").copy(SyncTarget.Season(1396, 2), "bluray", false, "2026-08-05T10:00:00Z"),
            "drop a show" to builders("0b5f6d5e-17").drop(1396, true, "2026-08-07T10:00:00Z"),
            "un-drop a show" to builders("0b5f6d5e-18").drop(1396, false, "2026-08-07T10:00:00Z"),
        )
        for ((name, built) in checks) {
            assertNull("$name: ${syncEnvelopeError(built)}", syncEnvelopeError(built))
            assertEquals(name, case(name).command, encoded(built))
        }
    }

    @Test
    fun aRemovalCarriesNoInstantAndAnAddAlwaysDoes() {
        val b = builders("x")
        assertNull(b.watchlist(SyncTarget.Movie(1), false, "2026-01-01T00:00:00Z").at)
        assertNull(b.copy(SyncTarget.Movie(1), "dvd", false, "2026-01-01T00:00:00Z").at)
        assertNull(b.drop(1, false, "2026-01-01T00:00:00Z").at)
        assertEquals("2026-01-01T00:00:00Z", b.drop(1, true, "2026-01-01T00:00:00Z").at)
    }

    @Test
    fun anEpisodeIdThatIsNotATmdbIdIsLeftOut() {
        val built = builders("x").watch(SyncTarget.Episode(1396, 1, 1, 0), "2026-01-01T00:00:00Z")
        assertNull(built.episodeTmdbId)
        assertNull(syncEnvelopeError(built))
    }

    @Test
    fun aCommandsTitleIsTheMovieOrTheWholeShow() {
        val b = builders("x")
        assertEquals(SyncTitle(show = false, tmdbId = 603), b.unrate(SyncTarget.Movie(603)).title)
        assertEquals(SyncTitle(show = true, tmdbId = 1396), b.unrate(SyncTarget.Show(1396)).title)
        assertEquals(SyncTitle(show = true, tmdbId = 1396), b.copy(SyncTarget.Season(1396, 2), "dvd", true, "2026-01-01T00:00:00Z").title)
        assertEquals(SyncTitle(show = true, tmdbId = 1396), b.watch(SyncTarget.Episode(1396, 1, 1, 5), "2026-01-01T00:00:00Z").title)
    }

    // ------------------------------------------------------------------ the push

    private fun queued(seq: Long, show: Boolean, tmdbId: Long) =
        QueuedCommand(seq, "c$seq", SyncTitle(show, tmdbId), """{"id":"c$seq"}""")

    @Test
    fun aChunkIsTheOldestHundred() {
        val queue = (1L..250L).map { queued(it, false, it) }
        val chunk = nextPushChunk(queue, emptySet())
        assertEquals(PUSH_BATCH, chunk.size)
        assertEquals(1L, chunk.first().seq)
        assertEquals(100L, chunk.last().seq)
    }

    @Test
    fun aHeldTitleKeepsItsLaterCommandsOutOfTheNextRequest() {
        val queue = listOf(queued(1, true, 7), queued(2, false, 7), queued(3, true, 7), queued(4, false, 8))
        val chunk = nextPushChunk(queue, setOf(SyncTitle(show = true, tmdbId = 7)))
        // The movie of the same TMDB id is another title and goes.
        assertEquals(listOf(2L, 4L), chunk.map { it.seq })
    }

    @Test
    fun settledCommandsLeaveAndTheRestHoldTheirTitles() {
        val sent = listOf(queued(1, false, 1), queued(2, false, 2), queued(3, true, 3), queued(4, true, 4), queued(5, false, 5), queued(6, true, 6))
        val answer = PushResults(
            listOf(
                PushResult("c1", PUSH_APPLIED),
                PushResult("c2", PUSH_ALREADY_APPLIED),
                PushResult("c3", PUSH_REFUSED, "not_found", "TMDB has no such show"),
                PushResult("c4", PUSH_RETRY, "clock_ahead"),
                PushResult("c5", PUSH_UNSUPPORTED),
                // c6 unanswered: kept, as a retry would be.
            ),
        )
        val s = settlePush(sent, answer)
        assertEquals(listOf("c1", "c2", "c3"), s.settled)
        assertEquals(listOf("c4", "c5", "c6"), s.kept.map { it.id })
        assertEquals(listOf("TMDB has no such show"), s.refused.map { it.message })
        assertEquals(1, s.unsupported)
        assertEquals(mapOf("c4" to "clock_ahead", "c5" to PUSH_UNSUPPORTED, "c6" to "no_answer"), s.reasons)
    }

    @Test
    fun theAnswerIsReadLeniently() {
        val parsed = parsePushResults(
            """{"results":[{"id":"a","status":"applied","extra":1},{"id":"b","status":"retry","reason":"held_back"}],"more":true}""",
        )
        assertEquals(2, parsed.results.size)
        assertEquals("held_back", parsed.results[1].reason)
        assertNull(parsed.results[0].reason)
    }

    @Test
    fun theRequestBodyIsTheStoredCommandsInOrder() {
        val first = encodeSyncCommand(builders("a").unrate(SyncTarget.Movie(603)))
        val second = encodeSyncCommand(builders("b").drop(1396, true, "2026-08-07T10:00:00Z"))
        val body = pushBody(
            listOf(
                QueuedCommand(1, "a", SyncTitle(false, 603), first),
                QueuedCommand(2, "b", SyncTitle(true, 1396), second),
            ),
        )
        val commands = Json.parseToJsonElement(body).jsonObject.getValue("commands") as JsonArray
        assertEquals(listOf("a", "b"), commands.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        assertFalse(body.contains("null"))
        assertNotNull(decodeSyncCommand(commands[1].toString()).at)
    }
}
