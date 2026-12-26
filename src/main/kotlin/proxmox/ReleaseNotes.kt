package proxmox

/** One highlight of a release: its headline and the explanation lines under it. */
data class Highlight(val title: String, val details: List<String> = emptyList())

/** A release's section of a Proxmox wiki Roadmap page: its component versions and highlights, as written there. */
data class Notes(val versions: List<String>, val highlights: List<Highlight>)

private val HEADING = Regex("""<h([23])><span class="mw-headline" id="([^"]+)">(.*?)</span></h\1>""")

fun plainText(html: String) = html
    .replace(Regex("<[^>]+>"), "")
    .replace("&quot;", "\"").replace("&#039;", "'").replace("&#39;", "'").replace("&apos;", "'")
    .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&amp;", "&")
    .replace(Regex("""\s+"""), " ").trim()

/** The section of [page] headed "<product> [version]" (e.g. "Proxmox VE 9.3"), or null when there is none. */
fun releaseNotes(page: String, version: String): Notes? {
    val headings = HEADING.findAll(page).toList()
    val start = headings.firstOrNull {
        Regex("""\s${Regex.escape(version)}$""").containsMatchIn(plainText(it.groupValues[3]))
    } ?: return null
    val level = start.groupValues[1].toInt()
    val end = headings.firstOrNull { it.range.first > start.range.last && it.groupValues[1].toInt() <= level }
    val section = page.substring(start.range.last + 1, end?.range?.first ?: page.length)

    // by its text: MediaWiki numbers repeated ids (Highlights_5 in older sections)
    val hl = HEADING.findAll(section).firstOrNull { plainText(it.groupValues[3]) == "Highlights" }
    val intro = if (hl != null) section.substring(0, hl.range.first) else section
    val versions = Regex("""<ul>(.*?)</ul>""", RegexOption.DOT_MATCHES_ALL).find(intro)?.groupValues?.get(1)
        ?.let { ul -> Regex("""<li>(.*?)</li>""", RegexOption.DOT_MATCHES_ALL).findAll(ul).map { plainText(it.groupValues[1]) }.toList() }
        .orEmpty()

    val highlights = hl?.let {
        val after = section.substring(it.range.last + 1)
        val body = after.substring(0, HEADING.find(after)?.range?.first ?: after.length)
        Regex("""<li>(.*?)</li>""", RegexOption.DOT_MATCHES_ALL).findAll(body).map { li ->
            val item = li.groupValues[1]
            Highlight(
                title = plainText(item.substringBefore("<dl>")),
                details = Regex("""<dd>(.*?)</dd>""", RegexOption.DOT_MATCHES_ALL).findAll(item).map { d -> plainText(d.groupValues[1]) }.toList(),
            )
        }.filter { h -> h.title.isNotEmpty() }.toList()
    }.orEmpty()

    return if (versions.isEmpty() && highlights.isEmpty()) null else Notes(versions, highlights)
}
