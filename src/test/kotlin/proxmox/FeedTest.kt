package proxmox

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FeedTest {
    private val items = parseFeed(javaClass.getResource("/announcements.rss")!!.readText())

    private fun release(title: String) = classify(items.first().copy(title = title))

    @Test fun parsesItems() {
        assertTrue(items.size >= 10)
        assertTrue(items.all { it.guid.isNotEmpty() && it.link.startsWith("https://") })
    }

    @Test fun stableReleases() {
        assertEquals(Product.DATACENTER to "1.2", release("Proxmox Datacenter Manager 1.2 released!")!!.let { it.product to it.version })
        assertEquals(Product.VE to "9.2", release("Proxmox Virtual Environment 9.2 available!")!!.let { it.product to it.version })
        assertEquals(Product.VE to "8.4", release("Proxmox VE 8.4 released!")!!.let { it.product to it.version })
        assertEquals(Product.BACKUP to "4.1", release("Proxmox Backup Server 4.1 released!")!!.let { it.product to it.version })
        assertEquals(Product.MAIL to "9.1", release("Proxmox Mail Gateway 9.1 released!")!!.let { it.product to it.version })
        assertEquals(Product.DATACENTER to "1.0", release("Proxmox Datacenter Manager 1.0 (stable)")!!.let { it.product to it.version })
        assertEquals(Product.OFFLINE_MIRROR to "0.7", release("Proxmox Offline Mirror 0.7 released")!!.let { it.product to it.version })
    }

    @Test fun skipsPrereleasesAndNews() {
        assertNull(release("Proxmox VE 9.0 BETA released!"))
        assertNull(release("Proxmox Mail Gateway 9.0 Beta released!"))
        assertNull(release("Proxmox Datacenter Manager 0.9 Beta released!"))
        assertNull(release("Proxmox Virtual Environment now available for 64-bit ARM (arm64)!"))
        assertNull(release("New Archive CDN for End-of-Life (EOL) Releases"))
        assertNull(release("Proxmox announces global 24/7 enterprise support and launches Proxmox North America Inc."))
    }

    @Test fun summaryIsTheFirstRealParagraph() {
        val s = summary(items.first { it.title.startsWith("Proxmox Datacenter Manager 1.2") }.html)
        assertTrue(s.startsWith("With this release"), s)
        assertTrue(!s.contains("<"))
    }

    @Test fun messageEscapesHtml() {
        val r = release("Proxmox Backup Server 4.2 released!")!!
        val m = message(r.copy(item = r.item.copy(html = "<div>a<br /><br />x &lt;y&gt; &amp; z</div>")))
        assertTrue(m.startsWith("<b>Proxmox Backup Server 4.2</b>"), m)
        assertTrue(m.contains("x &lt;y&gt; &amp; z"), m)
    }

    private val post = """<div class="bbWrapper">We are excited to announce 9.3! Focus on SAN.<br />
<br />
Proxmox VE 9.3 is based on Debian 13.8 &quot;Trixie&quot; and includes
Linux kernel 7.0.<br />
<br />
Here are the highlights:<br />
<ul><li>HA maintenance mode via GUI</li><li>Unique guest identities</li><li>and much more</li></ul>Bugfixes.<br />
<br />
<b>Release notes</b><br />
<a href="https://pve.proxmox.com/wiki/Roadmap" target="_blank">https://pve.proxmox.com/wiki/Roadmap</a><br />
<br />
<b>Press release</b><br />
<a href="https://www.proxmox.com/en/press?a=1&amp;b=2" target="_blank">x</a><br />
</div>
<div class="js-selectToQuoteEnd"></div><div class="bbWrapper">reply</div>
<div class="js-selectToQuote"></div>"""

    @Test fun announcementLinksAndChanges() {
        val p = firstPost(post)!!
        assertTrue("reply" !in p)
        assertEquals("https://pve.proxmox.com/wiki/Roadmap", labelledLink(p, "Release notes"))
        assertEquals("https://www.proxmox.com/en/press?a=1&b=2", labelledLink(p, "Press release"))
        assertEquals(null, labelledLink(p, "Video tutorial"))
        assertEquals(listOf("HA maintenance mode via GUI", "Unique guest identities"), highlights(p))
        assertEquals("Proxmox VE 9.3 is based on Debian 13.8 \"Trixie\" and includes Linux kernel 7.0.", baseVersions(p))
    }

    @Test fun messageFoldsDetails() {
        val r = release("Proxmox Backup Server 4.2 released!")!!
        val m = message(r, Details("https://rn", null, "Based on Debian 13 & kernel 7", listOf("S3 <sync>")))
        assertTrue("<blockquote expandable>Based on Debian 13 &amp; kernel 7</blockquote>\n<blockquote expandable>• S3 &lt;sync&gt;</blockquote>\n" in m, m)
        assertTrue("<a href=\"https://rn\">Release notes</a> · <a href=\"" in m, m)
        assertTrue("Press release" !in m, m)
        assertTrue(m.endsWith("Announcement</a>\n#PBS"), m)
    }
}
