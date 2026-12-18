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
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

const val FEED = "https://forum.proxmox.com/forums/announcements.7/index.rss"

private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).followRedirects(HttpClient.Redirect.NORMAL).build()

private fun env(name: String) = System.getenv(name)?.takeIf { it.isNotBlank() }

fun html(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

fun message(r: Release): String = buildString {
    append("<b>").append(html(r.product.title)).append(' ').append(html(r.version)).append("</b>\n")
    append(r.item.published.format(DateTimeFormatter.ofPattern("d MMM yyyy"))).append("\n\n")
    summary(r.item.html).takeIf { it.isNotEmpty() }?.let { append(html(it)).append("\n\n") }
    append("<a href=\"").append(html(r.item.link)).append("\">Announcement</a>")
}

fun fetchFeed(): String {
    val req = HttpRequest.newBuilder(URI(FEED)).timeout(Duration.ofSeconds(30))
        .header("User-Agent", "proxmox-release-bot").GET().build()
    val resp = http.send(req, HttpResponse.BodyHandlers.ofString())
    check(resp.statusCode() == 200) { "feed ${resp.statusCode()}" }
    return resp.body()
}

class Poller(
    private val bot: TelegramBot,
    private val chat: ChatId,
    private val topics: Map<Product, Long>,
    private val store: Store,
) {
    suspend fun poll() {
        val items = parseFeed(fetchFeed())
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
                bot.sendTextMessage(
                    chat,
                    message(release),
                    parseMode = HTMLParseMode,
                    linkPreviewOptions = LinkPreviewOptions.Disabled,
                    threadId = MessageThreadId(topic),
                )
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
