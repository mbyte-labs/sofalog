package ro.mbyte.sofalog.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApiKeyTest {
    @Test
    fun aPastedKeyIsCleanedAndMasked() {
        assertEquals("abcd1234", cleanApiKey("  abcd1234\n"))
        assertEquals("eyJhbGci.eyJhdWQi.a-b_c", cleanApiKey("eyJhbGci.eyJhdWQi.a-b_c"))
        assertNull(cleanApiKey("   "))
        assertNull(cleanApiKey("abcd 1234"))
        assertNull(cleanApiKey("abcd\u00e91234"))
        assertEquals("••••1234", maskApiKey("abcd1234"))
        assertEquals("••••", maskApiKey("abc"))
    }

    @Test
    fun theUsersOwnTmdbKeyWinsOverTheBuilds() {
        assertEquals("own", effectiveTmdbKey("own", "built"))
        assertEquals("built", effectiveTmdbKey(null, "built"))
        assertEquals("built", effectiveTmdbKey("", " built "))
        assertEquals("", effectiveTmdbKey(null, ""))
    }
}
