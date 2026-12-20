package proxmox

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

enum class Product(val title: String, val env: String, private val names: List<String>) {
    VE("Proxmox Virtual Environment", "TOPIC_PVE", listOf("Virtual Environment", "VE")),
    BACKUP("Proxmox Backup Server", "TOPIC_PBS", listOf("Backup Server")),
    MAIL("Proxmox Mail Gateway", "TOPIC_PMG", listOf("Mail Gateway")),
    DATACENTER("Proxmox Datacenter Manager", "TOPIC_PDM", listOf("Datacenter Manager")),
    OFFLINE_MIRROR("Proxmox Offline Mirror", "TOPIC_POM", listOf("Offline Mirror"));

    /** "Proxmox <name> <version>" at the start of a title; the version must start with a digit. */
    val pattern = Regex("""^Proxmox (?:${names.joinToString("|") { Regex.escape(it) }})\s+(\d+(?:\.\d+)*)\b""", RegexOption.IGNORE_CASE)
}

data class Item(val guid: String, val title: String, val link: String, val published: ZonedDateTime, val html: String)

data class Release(val item: Item, val product: Product, val version: String)

private val PRERELEASE = Regex("""\b(beta|alpha|rc\d*|release candidate|preview|test)\b""", RegexOption.IGNORE_CASE)

fun parseFeed(xml: String): List<Item> {
    val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }
    val doc = factory.newDocumentBuilder().parse(xml.byteInputStream())
    val items = doc.getElementsByTagName("item")
    return (0 until items.length).map { i ->
        val e = items.item(i) as Element
        fun text(tag: String) = e.getElementsByTagName(tag).item(0)?.textContent?.trim().orEmpty()
        val html = e.getElementsByTagNameNS("http://purl.org/rss/1.0/modules/content/", "encoded").item(0)?.textContent.orEmpty()
        Item(
            guid = text("guid").ifEmpty { text("link") },
            title = text("title"),
            link = text("link"),
            published = ZonedDateTime.parse(text("pubDate"), DateTimeFormatter.RFC_1123_DATE_TIME),
            html = html,
        )
    }
}

/** A stable product release, or null for betas, RCs and announcements that are not releases. */
fun classify(item: Item): Release? {
    if (PRERELEASE.containsMatchIn(item.title)) return null
    for (p in Product.entries) {
        val m = p.pattern.find(item.title) ?: continue
        return Release(item, p, m.groupValues[1])
    }
    return null
}

/** The first paragraph of the post as plain text: what the release is about. */
fun summary(html: String, max: Int = 600): String {
    val text = html
        .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&quot;", "\"").replace("&#039;", "'").replace("&apos;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&amp;", "&")
    val paragraphs = text.split(Regex("""\n\s*\n""")).map { it.trim() }.filter { it.isNotEmpty() && it != "Read more" }
    val first = paragraphs.drop(1).firstOrNull() ?: paragraphs.firstOrNull().orEmpty()
    return if (first.length <= max) first else first.take(max).substringBeforeLast(' ') + "…"
}

/** The first post of a forum thread: its HTML body, without the replies. */
fun firstPost(page: String): String? =
    Regex("""<div class="bbWrapper">(.*?)</div>\s*<div class="js-selectToQuote""", RegexOption.DOT_MATCHES_ALL)
        .find(page)?.groupValues?.get(1)

/** The URL under a bold label such as "Release notes" or "Press release" in an announcement post. */
fun labelledLink(post: String, label: String): String? =
    Regex("""<b>\s*${Regex.escape(label)}\s*</b>\s*(?:<br\s*/?>\s*)*<a href="([^"]+)"""", RegexOption.IGNORE_CASE)
        .find(post)?.groupValues?.get(1)?.replace("&amp;", "&")

private fun plain(html: String) = html
    .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
    .replace(Regex("<[^>]+>"), "")
    .replace("&quot;", "\"").replace("&#039;", "'").replace("&apos;", "'")
    .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&amp;", "&")
    .trim()

/** The announcement's highlights: the bullet list before its link list. */
fun highlights(post: String): List<String> =
    Regex("""<li[^>]*>(.*?)</li>""", RegexOption.DOT_MATCHES_ALL)
        .findAll(post.substringBefore("<b>Release notes</b>"))
        .map { plain(it.groupValues[1]).replace(Regex("""\s+"""), " ") }
        .filter { it.isNotEmpty() && !it.equals("and much more", ignoreCase = true) }
        .toList()

/** The paragraph naming the base versions, e.g. "… based on Debian 13.8 "Trixie" and includes Linux kernel 7.0 …". */
fun baseVersions(post: String): String? =
    plain(post.substringBefore("<b>Release notes</b>")).split(Regex("""\n\s*\n"""))
        .map { it.trim().replace(Regex("""\s+"""), " ") }
        .firstOrNull { Regex("""\bbased on\b""", RegexOption.IGNORE_CASE).containsMatchIn(it) }

/** For a new major version (9.0): the post's link to the upgrade guide from the previous major, e.g. .../Upgrade_from_8_to_9. */
fun upgradeGuide(post: String, version: String): String? {
    val parts = version.split('.')
    if (parts.drop(1).any { it != "0" }) return null
    val major = parts[0]
    return Regex("""href="([^"]*Upgrade_from_\d+(?:\.x)?_to_${Regex.escape(major)}(?:\.0)?)"""", RegexOption.IGNORE_CASE)
        .find(post)?.groupValues?.get(1)?.replace("&amp;", "&")
}
