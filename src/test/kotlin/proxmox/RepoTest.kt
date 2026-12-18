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
}
