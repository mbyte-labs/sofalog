package ro.mbyte.sofalog.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.mbyte.sofalog.data.AppSettings
import ro.mbyte.sofalog.data.CopyKind

class LinkedSettingsTest {
    private fun config(timezone: String = "Europe/Bucharest", region: String = "RO", omdb: Boolean = true, jellyfin: Boolean = false) = ServerConfig(
        protocolVersion = 1,
        timezone = timezone,
        serverTime = "2026-12-04T10:00:00Z",
        watchRegion = region,
        omdbAvailable = omdb,
        jellyfinSynced = jellyfin,
        tmdbLink = ServerTmdbLink(linked = false, broken = false, username = null, setupDone = false, sync = ServerSyncKinds(false, false, false)),
    )

    @Test
    fun theServersZoneAppliesOnlyWhenLinkedAndChosen() {
        assertEquals("Europe/Bucharest", effectiveZone("Asia/Tokyo", linked = true, mode = ZoneMode.SERVER, serverZone = "Europe/Bucharest"))
        assertEquals("Asia/Tokyo", effectiveZone("Asia/Tokyo", linked = true, mode = ZoneMode.DEVICE, serverZone = "Europe/Bucharest"))
        // Unanswered: the phone's own, so nothing moves before the user says so.
        assertEquals("Asia/Tokyo", effectiveZone("Asia/Tokyo", linked = true, mode = null, serverZone = "Europe/Bucharest"))
        // A mode left over without a link changes nothing.
        assertEquals("Asia/Tokyo", effectiveZone("Asia/Tokyo", linked = false, mode = ZoneMode.SERVER, serverZone = "Europe/Bucharest"))
        // No own zone: follow the device.
        assertNull(effectiveZone(null, linked = true, mode = ZoneMode.DEVICE, serverZone = "Europe/Bucharest"))
    }

    @Test
    fun aServerZoneThisPhoneDoesNotKnowFallsBackToTheOwnSetting() {
        assertEquals("Asia/Tokyo", effectiveZone("Asia/Tokyo", linked = true, mode = ZoneMode.SERVER, serverZone = "Mars/Olympus_Mons"))
        assertNull(effectiveZone(null, linked = true, mode = ZoneMode.SERVER, serverZone = null))
        assertNull(effectiveZone("nonsense", linked = false, mode = null, serverZone = null))
    }

    @Test
    fun theRegionIsTheServersWhileLinked() {
        assertEquals("US", effectiveRegion("RO", linked = true, serverRegion = "us"))
        assertEquals("DE", effectiveRegion("DE", linked = false, serverRegion = "US"))
        // No configuration read yet, or a malformed one: the phone's own.
        assertEquals("DE", effectiveRegion("DE", linked = true, serverRegion = null))
        assertEquals("DE", effectiveRegion("DE", linked = true, serverRegion = "USA"))
        assertEquals(WATCH_REGION, effectiveRegion(null, linked = false, serverRegion = null))
        assertTrue(serverRegionApplies(true, "GB"))
        assertFalse(serverRegionApplies(false, "GB"))
    }

    @Test
    fun theServersOmdbKeyIsOfferedOnlyToALinkedPhoneWithoutOne() {
        assertTrue(serverOmdbKeyOffered(linked = true, config = config(), hasOwnKey = false))
        assertFalse(serverOmdbKeyOffered(linked = true, config = config(), hasOwnKey = true))
        assertFalse(serverOmdbKeyOffered(linked = true, config = config(omdb = false), hasOwnKey = false))
        assertFalse(serverOmdbKeyOffered(linked = false, config = config(), hasOwnKey = false))
        assertFalse(serverOmdbKeyOffered(linked = true, config = null, hasOwnKey = false))
    }

    @Test
    fun theJellyfinKindIsTheServersOnlyWhileLinkedAndItsScanOwnsIt() {
        assertTrue(jellyfinManaged(linked = true, config = config(jellyfin = true)))
        assertFalse(jellyfinManaged(linked = true, config = config(jellyfin = false)))
        // No configuration read yet: the server's refusal and the next pull settle a write.
        assertFalse(jellyfinManaged(linked = true, config = null))
        // A configuration left over without a link changes nothing.
        assertFalse(jellyfinManaged(linked = false, config = config(jellyfin = true)))
    }

    @Test
    fun aManagedJellyfinKindLeavesTheCopyTilesAndNothingElse() {
        val managed = AppSettings(linked = true, serverConfig = config(jellyfin = true))
        assertEquals(CopyKind.entries - CopyKind.JELLYFIN, managed.settableCopyKinds)
        assertTrue(managed.jellyfinManaged)
        // Standalone, unscanned or after unlinking, every kind is the user's, in the page's order.
        assertEquals(CopyKind.entries, AppSettings().settableCopyKinds)
        assertEquals(CopyKind.entries, AppSettings(linked = true, serverConfig = config()).settableCopyKinds)
        assertEquals(CopyKind.entries, AppSettings(linked = false, serverConfig = config(jellyfin = true)).settableCopyKinds)
    }

    @Test
    fun theFirstLinksQuestionsWaitForAConfigurationAndCloseOnceAnswered() {
        assertEquals(LinkQuestions(zone = false, omdb = false), linkQuestions(true, null, null, hasOwnKey = false, omdbAnswered = false))
        assertEquals(LinkQuestions(zone = true, omdb = true), linkQuestions(true, config(), null, hasOwnKey = false, omdbAnswered = false))
        assertEquals(LinkQuestions(zone = false, omdb = true), linkQuestions(true, config(), ZoneMode.DEVICE, hasOwnKey = false, omdbAnswered = false))
        assertEquals(LinkQuestions(zone = true, omdb = false), linkQuestions(true, config(), null, hasOwnKey = false, omdbAnswered = true))
        assertEquals(LinkQuestions(zone = true, omdb = false), linkQuestions(true, config(), null, hasOwnKey = true, omdbAnswered = false))
        assertFalse(linkQuestions(true, config(omdb = false), ZoneMode.SERVER, hasOwnKey = false, omdbAnswered = false).any)
        assertFalse(linkQuestions(false, config(), null, hasOwnKey = false, omdbAnswered = false).any)
    }

    @Test
    fun aStoredConfigurationRoundTripsAndAnUnreadableOneIsNone() {
        val c = config()
        assertEquals(c, decodeServerConfig(encodeServerConfig(c)))
        assertNull(decodeServerConfig(null))
        assertNull(decodeServerConfig("{not json"))
        assertEquals(ZoneMode.SERVER, parseZoneMode("server"))
        assertEquals(ZoneMode.DEVICE, parseZoneMode("device"))
        assertNull(parseZoneMode("other"))
    }
}
