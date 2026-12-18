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
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val FEED = "https://forum.proxmox.com/forums/announcements.7/index.rss"

@Serializable
data class State(val seen: Set<String> = emptySet())

private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).followRedirects(HttpClient.Redirect.NORMAL).build()
private val json = Json { ignoreUnknownKeys = true }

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
    private val stateFile: File,
) {
    private var state: State? = if (stateFile.exists()) json.decodeFromString<State>(stateFile.readText()) else null

    private fun save(s: State) {
        stateFile.writeText(json.encodeToString(State.serializer(), s))
        state = s
    }

    suspend fun poll() {
        val items = parseFeed(fetchFeed())
        val current = state
        if (current == null) {
            // first run: everything already in the feed is history, not news
            save(State(items.map { it.guid }.toSet()))
            KSLog.info("first run: marked ${items.size} existing posts as seen")
            return
        }
        var seen = current.seen
        for (item in items.sortedBy { it.published }.filter { it.guid !in seen }) {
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
            seen = seen + item.guid
            save(State(seen))
        }
    }
}

@OptIn(Warning::class)
suspend fun main() {
    val chat = ChatId(RawChatId(env("CHAT_ID")?.toLong() ?: error("CHAT_ID is not set")))
    val topics = Product.entries.mapNotNull { p -> env(p.env)?.let { p to it.toLong() } }.toMap()
    // krontab format: seconds minutes hours days months
    val schedule = env("POLL_CRON") ?: "0 /5 * * *"
    val stateFile = File(env("STATE_FILE") ?: "state.json")

    longPolling("proxmox-release-bot") {
        KSLog.info("topics: ${topics.entries.joinToString { "${it.key}=${it.value}" }}; schedule '$schedule'")
        val poller = Poller(this, chat, topics, stateFile)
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
