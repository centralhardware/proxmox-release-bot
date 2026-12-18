package proxmox

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RepoTest {
    private val index = """
        Package: pve-manager
        Version: 9.2.41

        Package: pve-docs
        Version: 9.9.9

        Package: pve-manager
        Version: 9.3.1

        Package: pve-manager
        Version: 9.3.0
    """.trimIndent()

    @Test fun latest() {
        assertEquals("9.3.1", latestVersion(index, "pve-manager"))
        assertNull(latestVersion(index, "proxmox-backup-server"))
    }

    @Test fun compare() {
        assertTrue(compareVersions("9.3.1", "9.2.41") > 0)
        assertTrue(compareVersions("9.10", "9.9") > 0)
        assertTrue(compareVersions("4.1.2-1", "4.1.2") > 0)
        assertEquals(0, compareVersions("0.7.4", "0.7.4"))
    }

    @Test fun minorReleasesAreLeftToTheForum() {
        assertTrue(isMinorRelease("9.4.0"))
        assertTrue(isMinorRelease("9.4"))
        assertTrue(isMinorRelease("4.2.0-1"))
        assertTrue(!isMinorRelease("9.3.1"))
        assertTrue(!isMinorRelease("9.2.41"))
        assertTrue(!isMinorRelease("10.0.1"))
    }

    @Test fun normalize() {
        assertEquals("9.4", normalizeVersion("9.4.0"))
        assertEquals("4.2", normalizeVersion("4.2.0-1"))
        assertEquals("9.3.1", normalizeVersion("9.3.1"))
        assertEquals("10.0", normalizeVersion("10.0"))
    }
}
