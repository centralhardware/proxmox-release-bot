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

/** What the announcement thread's first post adds to the feed item. */
data class Details(
    val releaseNotes: String? = null,
    val pressRelease: String? = null,
    val base: String? = null,
    val highlights: List<String> = emptyList(),
)

fun message(r: Release, d: Details = Details()): String = buildString {
    append("<b>").append(html(r.product.title)).append(' ').append(html(r.version)).append("</b>\n")
    append(r.item.published.format(DateTimeFormatter.ofPattern("d MMM yyyy"))).append("\n\n")
    if (d.base != null || d.highlights.isNotEmpty()) {
        // two folded blocks: the base versions, then the highlights
        d.base?.let { append("<blockquote expandable>").append(html(it)).append("</blockquote>\n") }
        if (d.highlights.isNotEmpty()) {
            append("<blockquote expandable>").append(d.highlights.joinToString("\n") { "• " + html(it) }).append("</blockquote>\n")
        }
    } else {
        summary(r.item.html).takeIf { it.isNotEmpty() }?.let { append(html(it)).append("\n\n") }
    }
    val refs = listOfNotNull(
        d.releaseNotes?.let { "Release notes" to it },
        d.pressRelease?.let { "Press release" to it },
        "Announcement" to r.item.link,
    )
    append(refs.joinToString(" · ") { (name, url) -> "<a href=\"${html(url)}\">$name</a>" }).append('\n')
    append(r.product.tag)
}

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
                val details = post?.let {
                    Details(labelledLink(it, "Release notes"), labelledLink(it, "Press release"), baseVersions(it), highlights(it))
                } ?: Details()
                send(topic, message(release, details))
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
