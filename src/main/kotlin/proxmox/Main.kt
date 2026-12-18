package proxmox

import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.format.DateTimeFormatter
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

class Bot(private val token: String, private val chat: String) {
    fun send(topic: Long, text: String) {
        val form = mapOf(
            "chat_id" to chat,
            "message_thread_id" to topic.toString(),
            "text" to text,
            "parse_mode" to "HTML",
            "link_preview_options" to """{"is_disabled":true}""",
        ).entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
        val req = HttpRequest.newBuilder(URI("https://api.telegram.org/bot$token/sendMessage"))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form)).build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofString())
        check(resp.statusCode() == 200) { "sendMessage ${resp.statusCode()}: ${resp.body()}" }
    }
}

fun fetchFeed(): String {
    val req = HttpRequest.newBuilder(URI(FEED)).timeout(Duration.ofSeconds(30))
        .header("User-Agent", "proxmox-release-bot").GET().build()
    val resp = http.send(req, HttpResponse.BodyHandlers.ofString())
    check(resp.statusCode() == 200) { "feed ${resp.statusCode()}" }
    return resp.body()
}

fun main() {
    val bot = Bot(env("BOT_TOKEN") ?: error("BOT_TOKEN is not set"), env("CHAT_ID") ?: error("CHAT_ID is not set"))
    val topics = Product.entries.mapNotNull { p -> env(p.env)?.let { p to it.toLong() } }.toMap()
    val interval = Duration.ofMinutes(env("POLL_MINUTES")?.toLong() ?: 30)
    val stateFile = File(env("STATE_FILE") ?: "state.json")
    println("topics: ${topics.entries.joinToString { "${it.key}=${it.value}" }}; polling every $interval")

    var state: State? = if (stateFile.exists()) json.decodeFromString<State>(stateFile.readText()) else null
    fun save(s: State) = stateFile.writeText(json.encodeToString(State.serializer(), s))
    while (true) {
        try {
            val items = parseFeed(fetchFeed())
            var seen = state
            if (seen == null) {
                // first run: everything already in the feed is history, not news
                seen = State(items.map { it.guid }.toSet())
                println("first run: marked ${items.size} existing posts as seen")
            } else {
                for (item in items.sortedBy { it.published }.filter { it.guid !in seen.seen }) {
                    val release = classify(item)
                    val topic = release?.let { topics[it.product] }
                    if (release != null && topic != null) {
                        bot.send(topic, message(release))
                        println("posted ${release.product} ${release.version}")
                    } else {
                        println("skipped: ${item.title}")
                    }
                    seen = State(seen.seen + item.guid)
                    save(seen)
                }
            }
            save(seen)
            state = seen
        } catch (e: Exception) {
            System.err.println("poll failed: $e")
        }
        Thread.sleep(interval)
    }
}
