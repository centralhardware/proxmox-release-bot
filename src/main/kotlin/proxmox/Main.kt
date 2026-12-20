package proxmox

import dev.inmo.krontab.doInfinity
import dev.inmo.kslog.common.KSLog
import dev.inmo.kslog.common.info
import dev.inmo.kslog.common.warning
import dev.inmo.micro_utils.common.Warning
import dev.inmo.tgbotapi.bot.TelegramBot
import dev.inmo.tgbotapi.extensions.api.send.sendTextMessage
import dev.inmo.tgbotapi.longPolling
import dev.inmo.tgbotapi.types.ChatId
import dev.inmo.tgbotapi.types.LinkPreviewOptions
import dev.inmo.tgbotapi.types.MessageThreadId
import dev.inmo.tgbotapi.types.RawChatId
import dev.inmo.tgbotapi.types.message.HTMLParseMode
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

const val FEED = "https://forum.proxmox.com/forums/announcements.7/index.rss"

private val http = HttpClient(OkHttp) {
    install(HttpTimeout) { requestTimeoutMillis = 30_000 }
}

private fun env(name: String) = System.getenv(name)?.takeIf { it.isNotBlank() }

fun html(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/** What the announcement thread and the release notes add to the feed item. */
data class Details(
    val releaseNotes: String? = null,
    val pressRelease: String? = null,
    val versions: List<String> = emptyList(),
    val highlights: List<Highlight> = emptyList(),
    val upgradeGuide: String? = null,
)

const val MAX_MESSAGE = 4000 // Telegram allows 4096 characters of text, markup not counted

private fun visible(s: String) = s.replace(Regex("<[^>]+>"), "").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").length

private fun highlightHtml(h: Highlight) = buildString {
    append("<b>").append(html(h.title)).append("</b>")
    h.details.forEach { append("\n– ").append(html(it)) }
}

private fun folded(lines: List<String>, sep: String) = "<blockquote expandable>" + lines.joinToString(sep) + "</blockquote>\n"

/** The release post, and continuation messages when the highlights do not fit into one. */
fun messages(r: Release, d: Details = Details()): List<String> {
    val head = buildString {
        append("<b>").append(html(r.product.title)).append(' ').append(html(r.version)).append("</b>\n")
        append(r.item.published.format(DateTimeFormatter.ofPattern("d MMM yyyy"))).append("\n\n")
        if (d.versions.isNotEmpty()) append(folded(d.versions.map { "• " + html(it) }, "\n"))
        else if (d.highlights.isEmpty()) summary(r.item.html).takeIf { it.isNotEmpty() }?.let { append(html(it)).append("\n\n") }
    }
    val refs = listOfNotNull(
        d.releaseNotes?.let { "Release notes" to it },
        d.pressRelease?.let { "Press release" to it },
        d.upgradeGuide?.let { "Upgrade guide" to it },
        "Announcement" to r.item.link,
    )
    val foot = refs.joinToString(" · ") { (name, url) -> "<a href=\"${html(url)}\">$name</a>" } + "\n" + r.product.tag

    // the highlights go into folded blocks, as many per message as fit
    val chunks = mutableListOf<MutableList<String>>()
    var budget = MAX_MESSAGE - visible(head) - visible(foot)
    for (h in d.highlights.map(::highlightHtml)) {
        val size = visible(h) + 2
        if (chunks.isEmpty() || size > budget) { chunks += mutableListOf<String>(); if (chunks.size > 1) budget = MAX_MESSAGE }
        chunks.last() += h; budget -= size
    }
    if (chunks.isEmpty()) return listOf(head + foot)
    return chunks.mapIndexed { i, c ->
        val block = folded(c, "\n\n")
        when {
            chunks.size == 1 -> head + block + foot
            i == 0 -> head + block + foot
            else -> block.removeSuffix("\n")
        }
    }
}

fun message(r: Release, d: Details = Details()): String = messages(r, d).first()

suspend fun fetchFeed(): String = fetchText(FEED)

/** #PBS, #PVE, …: the env suffix doubles as the hashtag. */
val Product.tag get() = "#" + env.removePrefix("TOPIC_")

suspend fun fetchText(url: String): String = http.get(url) {
    header(HttpHeaders.UserAgent, "proxmox-release-bot")
    expectSuccess = true
}.bodyAsText()

class Poller(
    private val bot: TelegramBot,
    private val chat: ChatId,
    private val topics: Map<Product, Long>,
    private val store: Store,
) {
    private suspend fun send(topic: Long, text: String) = bot.sendTextMessage(
        chat,
        text,
        parseMode = HTMLParseMode,
        linkPreviewOptions = LinkPreviewOptions.Disabled,
        threadId = MessageThreadId(topic),
    )

    suspend fun poll() {
        try {
            pollFeed(parseFeed(fetchFeed()))
        } catch (e: Exception) {
            KSLog.warning("feed poll failed", e)
        }
    }

    private suspend fun pollFeed(items: List<Item>) {
        KSLog.info("feed: ${items.size} posts, ${items.count { !store.has(it.guid) }} new")
        if (store.isEmpty()) {
            // first run: everything already in the feed is history, not news
            items.forEach { store.add(it, posted = false) }
            KSLog.info("first run: marked ${items.size} existing posts as seen")
            return
        }
        for (item in items.sortedBy { it.published }.filterNot { store.has(it.guid) }) {
            val release = classify(item)
            val topic = release?.let { topics[it.product] }
            if (release != null && topic != null) {
                // the feed truncates the post: read the thread for the full highlights and its links
                val post = try {
                    firstPost(fetchText(item.link))
                } catch (e: Exception) {
                    KSLog.warning("thread fetch failed: ${item.link}", e)
                    null
                }
                val rn = post?.let { labelledLink(it, "Release notes") }
                // highlights and component versions as written in the release notes, else from the post
                val notes = rn?.let {
                    try {
                        releaseNotes(fetchText(it), release.version)
                    } catch (e: Exception) {
                        KSLog.warning("release notes fetch failed: $it", e)
                        null
                    }
                }
                val details = Details(
                    releaseNotes = rn,
                    pressRelease = post?.let { labelledLink(it, "Press release") },
                    versions = notes?.versions?.takeIf { it.isNotEmpty() } ?: listOfNotNull(post?.let(::baseVersions)),
                    upgradeGuide = post?.let { upgradeGuide(it, release.version) },
                    highlights = notes?.highlights?.takeIf { it.isNotEmpty() } ?: post?.let { highlights(it).map(::Highlight) }.orEmpty(),
                )
                for (text in messages(release, details)) send(topic, text)
                KSLog.info("posted ${release.product} ${release.version}")
            } else {
                KSLog.info("skipped: ${item.title}")
            }
            store.add(item, posted = release != null && topic != null)
        }
    }
}

@OptIn(Warning::class)
suspend fun main() {
    val chat = ChatId(RawChatId(env("CHAT_ID")?.toLong() ?: error("CHAT_ID is not set")))
    val topics = Product.entries.mapNotNull { p -> env(p.env)?.let { p to it.toLong() } }.toMap()
    // krontab format: seconds minutes hours days months
    val schedule = env("POLL_CRON") ?: "0 /5 * * *"
    val store = Store(env("DB_FILE") ?: "bot.db")

    longPolling("proxmox-release-bot") {
        KSLog.info("topics: ${topics.entries.joinToString { "${it.key}=${it.value}" }}; schedule '$schedule'")
        val poller = Poller(this, chat, topics, store)
        launch {
            // once at startup, then on the schedule
            try {
                poller.poll()
            } catch (e: Exception) {
                KSLog.warning("poll failed", e)
            }
            doInfinity(schedule) {
                // caught here: an exception escaping the block would end doInfinity's loop for good
                try {
                    poller.poll()
                } catch (e: Exception) {
                    KSLog.warning("poll failed", e)
                }
            }
        }
    }.second.join()
}
