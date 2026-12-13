package clockmaker

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VersionsTest {
    @Test fun newer() {
        assertTrue(Versions.isNewer("1.1.1", "1.1.0"))
        assertTrue(Versions.isNewer("v1.10.0", "1.9.9"))
        assertTrue(Versions.isNewer("2.0", "1.99.99"))
        assertTrue(Versions.isNewer("1.0.1", "1.0"))
    }

    @Test fun notNewer() {
        assertFalse(Versions.isNewer("1.1.0", "1.1.0"))
        assertFalse(Versions.isNewer("1.1", "1.1.0"))
        assertFalse(Versions.isNewer("1.0.9", "1.1.0"))
        assertFalse(Versions.isNewer("v1.1.0-beta", "1.1.0"))
    }

    @Test fun parsing() {
        assertEquals(listOf(1, 2, 3), Versions.parse("v1.2.3"))
        assertEquals(listOf(1, 2, 0), Versions.parse("1.2.0-rc1"))
        assertEquals(0, Versions.compare("V1.0", "1.0.0"))
    }
}
