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

    private val pbsIndex = """
        Package: proxmox-backup-server
        Version: 4.2.9-1
        Source: rust-proxmox-backup

        Package: proxmox-backup-file-restore
        Version: 4.2.9-1
        Source: rust-proxmox-backup (4.2.9-2)

        Package: pve-manager
        Version: 9.3.1
    """.trimIndent()

    @Test fun source() {
        assertEquals("rust-proxmox-backup" to "4.2.9-1", sourceOf(pbsIndex, "proxmox-backup-server", "4.2.9-1"))
        assertEquals("rust-proxmox-backup" to "4.2.9-2", sourceOf(pbsIndex, "proxmox-backup-file-restore", "4.2.9-1"))
        assertEquals("pve-manager" to "9.3.1", sourceOf(pbsIndex, "pve-manager", "9.3.1"))
    }

    @Test fun changelogLink() {
        assertEquals(
            "https://metadata.cdn.proxmox.com/download/changelogs/pbs/dists/trixie/pbs-no-subscription/" +
                "r/rust-proxmox-backup/rust-proxmox-backup_4.2.9-1.changelog",
            changelogUrl(RepoPackage("pbs", "proxmox-backup-server"), "trixie", "rust-proxmox-backup", "4.2.9-1"),
        )
        assertTrue(changelogUrl(RepoPackage("pve", "x"), "trixie", "libpve-common-perl", "1:9.0").endsWith("/libp/libpve-common-perl/libpve-common-perl_9.0.changelog"))
    }

    private val changelog = """
        rust-proxmox-backup (4.2.9-1) trixie; urgency=medium

          * docs: installer: document the advanced network options

          * snapshot locking: improve error contexts, prefer short human readable
            format instead of struct-debug printing

         -- Proxmox Support Team <support@proxmox.com>  Tue, 03 Nov 2026 11:10:56 +0100

        rust-proxmox-backup (4.2.8-1) trixie; urgency=medium

          * tape: labeling: improve error message

         -- Proxmox Support Team <support@proxmox.com>  Mon, 02 Nov 2026 11:10:56 +0100

        rust-proxmox-backup (4.2.7-1) trixie; urgency=medium

          * old entry

         -- Proxmox Support Team <support@proxmox.com>  Sun, 01 Nov 2026 11:10:56 +0100
    """.trimIndent()

    @Test fun changelogItemsSinceKnown() {
        assertEquals(
            listOf(
                "docs: installer: document the advanced network options",
                "snapshot locking: improve error contexts, prefer short human readable format instead of struct-debug printing",
                "tape: labeling: improve error message",
            ),
            changelogItems(changelog, "4.2.7-1"),
        )
        assertEquals(2, changelogItems(changelog, null).size)
        assertEquals(emptyList(), changelogItems(changelog, "4.2.9-1"))
    }

    @Test fun changelogPageStripsRustPrefix() {
        assertEquals(
            "https://git.proxmox.com/?p=proxmox-backup.git;a=blob;f=debian/changelog;hb=HEAD",
            changelogPage("rust-proxmox-backup"),
        )
    }

    @Test fun messageHasTldr() {
        val m = packageMessage(Product.MAIL, "9.1.11", "https://x", listOf("a"), "Hardens & fixes")
        assertTrue("<b>TL;DR:</b> Hardens &amp; fixes\n\n<blockquote" in m)
    }

    @Test fun messageFoldsItems() {
        val m = packageMessage(Product.BACKUP, "4.2.9-1", "https://x/c?a=1&b", listOf("a <b>"))
        assertTrue("<blockquote expandable>• a &lt;b&gt;</blockquote>" in m)
        assertTrue(m.endsWith("<a href=\"https://x/c?a=1&amp;b\">Changelog</a>\n#PBS"))
    }

    @Test fun changelogEntriesScopedAndLabelled() {
        val cl = """rust-proxmox-backup (4.2.16-2) trixie; urgency=medium

  * revert runtime libzstd dependency bump

 -- Proxmox Support Team <support@proxmox.com>  Wed, 16 Dec 2026 14:12:19 +0100

rust-proxmox-backup (4.2.16-1) trixie; urgency=medium

  * fix #8502: a
  * update to proxmox-shared-cache 1.0.1

 -- Proxmox Support Team <support@proxmox.com>  Wed, 16 Dec 2026 11:49:21 +0100

rust-proxmox-backup (4.2.15-1) trixie; urgency=medium

  * old

 -- Proxmox Support Team <support@proxmox.com>  Mon, 14 Dec 2026 10:00:00 +0100
"""
        assertEquals(listOf(ChangelogEntry("4.2.16-2", listOf("revert runtime libzstd dependency bump"))), changelogEntries(cl, "4.2.16-1"))
        val both = changelogEntries(cl, "4.2.15-1")
        assertEquals(listOf("4.2.16-2", "4.2.16-1"), both.map { it.version })
        val m = packageMessage(Product.BACKUP, "4.2.16-2", "https://x", both.flatMap { it.items }, null, both)
        assertTrue("<blockquote expandable><b>4.2.16-2</b>\n• revert runtime libzstd dependency bump\n<b>4.2.16-1</b>\n• fix #8502: a" in m)
        val one = changelogEntries(cl, "4.2.16-1")
        assertTrue("<b>4.2.16-2</b>" !in packageMessage(Product.BACKUP, "4.2.16-2", "https://x", one.flatMap { it.items }, null, one).substringAfter("</b>"))
    }
}
