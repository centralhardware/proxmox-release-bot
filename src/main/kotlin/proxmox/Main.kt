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

fun message(r: Release): String = buildString {
    append("<b>").append(html(r.product.title)).append(' ').append(html(r.version)).append("</b>\n")
    append(r.item.published.format(DateTimeFormatter.ofPattern("d MMM yyyy"))).append("\n\n")
    summary(r.item.html).takeIf { it.isNotEmpty() }?.let { append(html(it)).append("\n\n") }
    append("<a href=\"").append(html(r.item.link)).append("\">Announcement</a>")
}

suspend fun fetchFeed(): String = fetchText(FEED)

fun packageMessage(product: Product, version: String): String {
    val p = product.repoPackage
    return "<b>${html(product.title)} ${html(version)}</b>\n" +
        "New <code>${html(p.pkg)}</code> in the no-subscription repository.\n\n" +
        "<a href=\"https://git.proxmox.com/?p=${html(p.pkg)}.git;a=shortlog\">Changes</a>"
}

suspend fun fetchText(url: String): String = http.get(url) {
    header(HttpHeaders.UserAgent, "proxmox-release-bot")
    expectSuccess = true
}.bodyAsText()

class Poller(
    private val bot: TelegramBot,
    private val chat: ChatId,
    private val topics: Map<Product, Long>,
    private val store: Store,
    private val codename: String,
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
            pollFeed()
        } catch (e: Exception) {
            KSLog.warning("feed poll failed", e)
        }
        // one product failing (repo down, package renamed) must not stop the others
        for ((product, topic) in topics) {
            try {
                pollRepo(product, topic)
            } catch (e: Exception) {
                KSLog.warning("repo poll failed for $product", e)
            }
        }
    }

    /** Every new package version in the product's apt repo, e.g. pve-manager 9.3.1. The first sighting is only stored. */
    private suspend fun pollRepo(product: Product, topic: Long) {
        val p = product.repoPackage
        val latest = latestVersion(fetchText(packagesUrl(p, codename)), p.pkg) ?: return
        val known = store.version(product)
        if (known != null && compareVersions(latest, known) > 0 && isMinorRelease(latest)) {
            KSLog.info("$product package $latest is a minor release: left to the forum announcement")
        } else if (known != null && compareVersions(latest, known) > 0) {
            send(topic, packageMessage(product, latest))
            KSLog.info("posted $product package $latest (was $known)")
        }
        if (known == null || compareVersions(latest, known) > 0) store.setVersion(product, latest)
    }

    private suspend fun pollFeed() {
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
                send(topic, message(release))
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
    val codename = env("DEBIAN_CODENAME") ?: "trixie"
    val store = Store(env("DB_FILE") ?: "bot.db")

    longPolling("proxmox-release-bot") {
        KSLog.info("topics: ${topics.entries.joinToString { "${it.key}=${it.value}" }}; schedule '$schedule'")
        val poller = Poller(this, chat, topics, store, codename)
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
