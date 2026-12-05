package ro.mbyte.sofalog.domain

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant

class ServerLinkTest {
    @Test
    fun addresses() {
        assertEquals("https://media.example.com", normalizeServerAddress("media.example.com"))
        assertEquals("https://media.example.com", normalizeServerAddress("  https://Media.Example.com/ "))
        assertEquals("http://192.168.1.10:8080", normalizeServerAddress("http://192.168.1.10:8080/"))
        assertEquals("https://example.com/sofalog", normalizeServerAddress("https://example.com/sofalog/"))
        assertNull(normalizeServerAddress(""))
        assertNull(normalizeServerAddress("ftp://example.com"))
        assertNull(normalizeServerAddress("https://example.com/?x=1"))
        assertNull(normalizeServerAddress("https://user:pw@example.com"))
        assertNull(normalizeServerAddress("my server"))
        // A name with an underscore is no strict host name, but home networks use them.
        assertEquals("http://my_nas:8080", normalizeServerAddress("http://My_NAS:8080/"))
        assertEquals("https://sofalog_app/media", normalizeServerAddress("sofalog_app/media/"))
        assertNull(normalizeServerAddress("http://user:pw@my_nas"))
        assertNull(normalizeServerAddress("http://my_nas:99999"))
        assertNull(normalizeServerAddress("http://_:8080"))
        // What the form accepts, the client must be able to call.
        assertEquals("my_nas", "${normalizeServerAddress("http://my_nas:8080")}/api/v1/token".toHttpUrl().host)
        assertTrue(isCleartext("http://192.168.1.10:8080"))
        assertFalse(isCleartext("https://example.com"))
    }

    @Test
    fun pageUrlEncodesEveryValue() {
        assertEquals(
            "https://example.com/sofalog/settings/devices/pair?name=Pixel%209%20%26%20co&challenge=abc-_&state=s%2F1",
            pairingPageUrl("https://example.com/sofalog", "Pixel 9 & co", "abc-_", "s/1"),
        )
    }

    @Test
    fun challengeIsRfc7636() {
        // RFC 7636 Appendix B.
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            pkceChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
    }

    @Test
    fun returns() {
        assertEquals(PairReturn("s1", "c1", false), parsePairReturn("sofalog://pair?code=c1&state=s1"))
        assertEquals(PairReturn("s1", null, true), parsePairReturn("sofalog://pair?error=denied&state=s1"))
        assertNull(parsePairReturn("sofalog://tmdb-link?request_token=x"))
        assertNull(parsePairReturn("sofalog://pairing?code=c1"))
        assertNull(parsePairReturn(null))
        // Any page can open the link: a bad escape is ignored, never thrown.
        assertNull(parsePairReturn("sofalog://pair?state=%zz&code=c1"))
        assertNull(parsePairReturn("sofalog://pair?code=c1&state=%"))

        val start = "2026-12-03T10:00:00Z"
        val now = Instant.parse(start).plusSeconds(60)
        val ok = PairReturn("s1", "c1", false)
        assertEquals(PairDecision.EXCHANGE, pairReturnDecision("s1", start, now, ok))
        // Another attempt's answer, or none pending: not ours.
        assertEquals(PairDecision.IGNORE, pairReturnDecision("s2", start, now, ok))
        assertEquals(PairDecision.IGNORE, pairReturnDecision(null, start, now, ok))
        assertEquals(PairDecision.DENIED, pairReturnDecision("s1", start, now, PairReturn("s1", null, true)))
        assertEquals(
            PairDecision.EXPIRED,
            pairReturnDecision("s1", start, Instant.parse(start).plus(PAIRING_TTL), ok),
        )
    }

    @Test
    fun expiry() {
        val start = "2026-12-03T10:00:00Z"
        assertFalse(pairingExpired(start, Instant.parse(start).plus(PAIRING_TTL).minusSeconds(1)))
        // The waiting card asks this before reopening the browser, so a stale attempt is started over.
        assertTrue(pairingExpired(start, Instant.parse(start).plus(PAIRING_TTL)))
        assertTrue(pairingExpired(null, Instant.parse(start)))
        assertTrue(pairingExpired("garbage", Instant.parse(start)))
    }

    @Test
    fun accessCodes() {
        assertEquals("sfl_abc-_123", normalizeAccessCode("  sfl_abc-_123\n"))
        assertNull(normalizeAccessCode(""))
        assertNull(normalizeAccessCode("sfl_"))
        assertNull(normalizeAccessCode("abc123"))
        assertNull(normalizeAccessCode("sfl_abc 123"))
        // An invisible character a copy picked up, or anything else no HTTP header can carry.
        assertNull(normalizeAccessCode("sfl_abc123\u200B"))
        assertNull(normalizeAccessCode("\uFEFFsfl_abc123"))
        assertNull(normalizeAccessCode("sfl_abc…"))
        // The server's address pasted into the wrong field is not a code.
        assertNull(normalizeAccessCode("https://media.example.com"))
    }

    @Test
    fun skew() {
        assertEquals(Duration.ofMinutes(3), clockSkew("2026-12-03T10:00:00Z", Instant.parse("2026-12-03T10:03:00Z")))
        assertNull(clockSkew("garbage", Instant.EPOCH))
    }

    @Serializable
    private data class Case(val name: String, val document: JsonObject)

    @Serializable
    private data class FixtureFile(val cases: List<Case>)

    /** The documents the server's `config_fixtures_test.go` serves, read by this app's parser. */
    @Test
    fun configFixtures() {
        val source = File("../../fixtures/video-rules/sync-config.json")
        assertTrue("fixture not found at ${source.absolutePath}", source.exists())
        // The cases also carry the server side's inputs (zone, link, key), which this side does not read.
        val file = Json { ignoreUnknownKeys = true }.decodeFromString<FixtureFile>(source.readText())
        assertTrue(file.cases.isNotEmpty())
        for (c in file.cases) {
            val config = parseServerConfig(c.document.toString())
            val doc = c.document
            assertEquals(c.name, SYNC_PROTOCOL_VERSION, config.protocolVersion)
            assertEquals(c.name, doc["timezone"].toString().trim('"'), config.timezone)
            assertEquals(c.name, doc["omdbAvailable"].toString().toBoolean(), config.omdbAvailable)
            assertEquals(c.name, doc["jellyfinSynced"].toString().toBoolean(), config.jellyfinSynced)
            val link = doc["tmdbLink"] as JsonObject
            assertEquals(c.name, link["linked"].toString().toBoolean(), config.tmdbLink.linked)
            assertEquals(c.name, link["broken"].toString().toBoolean(), config.tmdbLink.broken)
            assertEquals(c.name, link["username"].toString().trim('"').takeIf { it != "null" }, config.tmdbLink.username)
            val sync = link["sync"] as JsonObject
            assertEquals(c.name, sync["favorites"].toString().toBoolean(), config.tmdbLink.sync.favorites)
        }
        // An extra field from a newer server is not an error.
        val newer = file.cases.first().document.toString().dropLast(1) + ""","somethingNew":42}"""
        parseServerConfig(newer)
    }

    @Test
    fun tmdbSwitchAnswer() {
        // The web's TMDBLinkStatus, snake_case, with the fields the phone does not keep.
        val body = """
            {"configured":true,"linked":true,"broken":false,"username":"mihai",
             "linked_at":"2026-08-18T12:00:00Z","pending":3,"setup_done":true,
             "sync":{"ratings":true,"watchlist":false,"favorites":true},"pull":null}
        """.trimIndent()
        assertEquals(
            ServerTmdbLink(linked = true, broken = false, username = "mihai", setupDone = true, sync = ServerSyncKinds(true, false, true)),
            parseServerTmdbLinkStatus(body),
        )
        // The request carries all three switches: one left out would be read as off.
        assertEquals(
            """{"ratings":false,"watchlist":true,"favorites":false}""",
            encodeServerSyncKinds(ServerSyncKinds(ratings = false, watchlist = true, favorites = false)),
        )
    }

    @Test
    fun serverTmdbCards() {
        val off = ServerSyncKinds(false, false, false)
        assertEquals(ServerTmdbCard.UNKNOWN, serverTmdbCard(null))
        assertEquals(ServerTmdbCard.NONE, serverTmdbCard(ServerTmdbLink(false, false, null, false, off)))
        assertEquals(ServerTmdbCard.BROKEN, serverTmdbCard(ServerTmdbLink(true, true, "mihai", true, off)))
        assertEquals(ServerTmdbCard.SETUP_PENDING, serverTmdbCard(ServerTmdbLink(true, false, "ana", false, off)))
        assertEquals(ServerTmdbCard.READY, serverTmdbCard(ServerTmdbLink(true, false, "mihai", true, off)))
        // A broken link whose setup was never done is still broken: it is linked again first.
        assertEquals(ServerTmdbCard.BROKEN, serverTmdbCard(ServerTmdbLink(true, true, "mihai", false, off)))
    }
}
