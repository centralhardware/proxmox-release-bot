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
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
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
    append("<a href=\"").append(html(r.item.link)).append("\">Announcement</a>\n").append(r.product.tag)
}

suspend fun fetchFeed(): String = fetchText(FEED)

/** #PBS, #PVE, …: the env suffix doubles as the hashtag. */
val Product.tag get() = "#" + env.removePrefix("TOPIC_")

const val MAX_ITEMS = 15
const val MAX_ITEMS_CHARS = 3000

fun packageMessage(
    product: Product,
    version: String,
    changelog: String,
    items: List<String> = emptyList(),
    tldr: String? = null,
    entries: List<ChangelogEntry> = emptyList(),
): String =
    buildString {
        append("<b>${html(product.title)} ${html(version)}</b>\n\n")
        tldr?.takeIf { it.isNotBlank() }?.let { append("<b>TL;DR:</b> ").append(html(it.trim())).append("\n\n") }
        // several versions since the last post: label each one's items with its version
        val groups = if (entries.size > 1) entries.map { it.version to it.items } else listOf(null to items)
        val total = groups.sumOf { it.second.size }
        if (total > 0) {
            val lines = mutableListOf<String>()
            var shown = 0
            var len = 0
            loop@ for ((v, its) in groups) {
                var header = v?.let { "<b>${html(it)}</b>" }
                for (item in its) {
                    if (shown >= MAX_ITEMS || (shown > 0 && len + item.length > MAX_ITEMS_CHARS)) break@loop
                    header?.let { lines += it; header = null }
                    lines += "• " + html(item); shown++; len += item.length
                }
            }
            append("<blockquote expandable>")
            append(lines.joinToString("\n"))
            if (shown < total) append("\n…and ${total - shown} more")
            append("</blockquote>\n")
        }
        append("<a href=\"${html(changelog)}\">Changelog</a>\n").append(product.tag)
    }

/** One-sentence summary from the claude-tldr service (TLDR_URL), or null when it is not set or fails. */
suspend fun tldr(title: String, items: List<String>): String? {
    val url = env("TLDR_URL") ?: return null
    if (items.isEmpty()) return null
    return try {
        val body = buildJsonObject {
            put("title", title)
            put("text", items.joinToString("\n") { "* $it" }.take(20_000))
        }
        val response = http.post(url.trimEnd('/') + "/tldr") {
            contentType(ContentType.Application.Json)
            setBody(body.toString())
            timeout { requestTimeoutMillis = 120_000 }
            expectSuccess = true
        }.bodyAsText()
        Json.parseToJsonElement(response).jsonObject["text"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        KSLog.warning("tldr failed", e)
        null
    }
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
        val items = try {
            parseFeed(fetchFeed()).also { pollFeed(it) }
        } catch (e: Exception) {
            KSLog.warning("feed poll failed", e)
            return // without the feed, a repo version cannot be checked against its announcement
        }
        val announced = items.mapNotNull(::classify).map { it.product to normalizeVersion(it.version) }.toSet()
        // one product failing (repo down, package renamed) must not stop the others
        for ((product, topic) in topics) {
            try {
                pollRepo(product, topic, announced)
            } catch (e: Exception) {
                KSLog.warning("repo poll failed for $product", e)
            }
        }
    }

    /**
     * Every new package version in the product's apt repo, e.g. pve-manager 9.3.1. The first sighting is only stored.
     * A version the forum announces (it is in the feed) is left to that post; a minor release (9.4.0) not in the
     * feed yet is not stored, so it is checked again until its announcement shows up.
     */
    private suspend fun pollRepo(product: Product, topic: Long, announced: Set<Pair<Product, String>>) {
        val p = product.repoPackage
        val index = fetchText(packagesUrl(p, codename))
        val latest = latestVersion(index, p.pkg)
        if (latest == null) {
            KSLog.warning("repo ${p.repo}: ${p.pkg} not found")
            return
        }
        val known = store.version(product)
        if (known != null && compareVersions(latest, known) <= 0) {
            KSLog.info("repo $product: ${p.pkg} $latest, no change")
            return
        }
        when {
            known == null -> KSLog.info("repo $product: ${p.pkg} $latest, first sighting stored")
            (product to normalizeVersion(latest)) in announced ->
                KSLog.info("$product package $latest is in the forum feed: posted from there")
            isMinorRelease(latest) -> {
                KSLog.info("$product package $latest: waiting for its forum announcement")
                return
            }
            else -> {
                val (source, sourceVersion) = sourceOf(index, p.pkg, latest)
                val url = changelogUrl(p, codename, source, sourceVersion)
                // only entries newer than the last posted version; several are labelled per version
                val entries = try {
                    changelogEntries(fetchText(url), known)
                } catch (e: Exception) {
                    KSLog.warning("changelog fetch failed: $url", e)
                    emptyList()
                }
                val items = entries.flatMap { it.items }
                val summary = tldr("${product.title} $latest", items)
                send(topic, packageMessage(product, latest, changelogPage(source), items, summary, entries))
                KSLog.info("posted $product package $latest (was $known)")
            }
        }
        store.setVersion(product, latest)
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
