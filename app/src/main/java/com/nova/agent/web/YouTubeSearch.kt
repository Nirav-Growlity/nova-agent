package com.nova.agent.web

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.nova.agent.context.PhoneticKey
import com.nova.agent.core.Fuzzy
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One video as YouTube lists it. Title and channel were written by strangers. */
data class Video(
    val id: String,
    val title: String,
    val channel: String,
    val channelId: String? = null,
    /** "3 days ago"; empty when YouTube doesn't say (live videos). */
    val age: String = "",
    /** "12:04"; empty for live videos. */
    val length: String = "",
)

/** [closest]: the channel whose name sounds like the one in the search; its videos come first. */
data class Videos(val list: List<Video>, val closest: String? = null)

/** Fetches one page as text, or null if there was no usable answer. */
fun interface PageHttp {
    suspend fun get(url: String): String?
}

/**
 * Finds videos the way YouTube's own search does. That search copes with names the speech
 * recognizer spelled by ear ("steph boris vlog" finds Steph Bohrer), so the real spelling comes from
 * YouTube and not from a guess. No key, no account; the public results page, channel page and feed.
 */
class YouTubeSearch(
    private val http: PageHttp = UrlConnectionPage,
    private val log: (String) -> Unit = {},
    private val now: () -> Instant = Instant::now,
) {
    /** [newest]: the newest uploads of the channel the search is evidently about come first. */
    suspend fun find(query: String, newest: Boolean): Videos {
        val start = System.nanoTime()
        val page = withTimeoutOrNull(PAGE_MS) { http.get(YouTubePages.searchUrl(query)) }
        // A results page is over a megabyte; reading it must not hold up the screen.
        val found = withContext(Dispatchers.Default) { page?.let(YouTubePages::results).orEmpty() }
        val closest = YouTubePages.soundsLike(query, found)
        val channel = closest?.channelId ?: YouTubePages.mainChannel(found)
        val latest = channel?.takeIf { newest }?.let { id -> uploads(id, found.first { it.channelId == id }.channel) }.orEmpty()
        log("YOUTUBE: ${found.size} videos, ${latest.size} newest, in ${(System.nanoTime() - start) / 1_000_000} ms")
        val lengths = found.associate { it.id to it.length }
        val (theirs, others) = found.partition { closest != null && it.channelId == closest.channelId }
        val list = latest.take(MAX_NEWEST).map { if (it.length.isEmpty()) it.copy(length = lengths[it.id].orEmpty()) else it } + theirs + others
        return Videos(list.distinctBy { it.id }.take(MAX_RESULTS), closest?.channel)
    }

    /** Newest first. The channel's page leaves out Shorts; the feed is there for when the page can't be read. */
    private suspend fun uploads(id: String, name: String): List<Video> {
        val page = withTimeoutOrNull(UPLOADS_MS) { http.get(YouTubePages.uploadsUrl(id)) }
        val listed = withContext(Dispatchers.Default) { page?.let { YouTubePages.uploads(it, id, name) }.orEmpty() }
        if (listed.isNotEmpty()) return listed
        val feed = withTimeoutOrNull(FEED_MS) { http.get(YouTubePages.feedUrl(id)) }
        return withContext(Dispatchers.Default) { feed?.let { YouTubePages.feed(it, id, now()) }.orEmpty() }
    }

    companion object {
        const val MAX_RESULTS = 8
        private const val MAX_NEWEST = 4
        private const val PAGE_MS = 9_000L
        private const val UPLOADS_MS = 6_000L
        private const val FEED_MS = 4_000L
    }
}

/** What YouTube's pages contain. Pure, unit-tested. */
object YouTubePages {
    private val mapper = ObjectMapper()
    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    private val CHANNEL_ID = Regex("UC[A-Za-z0-9_-]{22}")
    private val LENGTH = Regex("\\d+(:\\d\\d)+")
    private const val DATA = "var ytInitialData = "

    fun searchUrl(query: String) = "https://www.youtube.com/results?hl=en&search_query=" + URLEncoder.encode(query, "UTF-8")

    /** YouTube's official feed: a channel's last 15 uploads, newest first. */
    fun feedUrl(channelId: String) = "https://www.youtube.com/feeds/videos.xml?channel_id=$channelId"

    /** A channel's own list of videos, newest first, without Shorts and live streams. */
    fun uploadsUrl(channelId: String) = "https://www.youtube.com/channel/$channelId/videos?hl=en"

    fun watchUrl(id: String) = "https://www.youtube.com/watch?v=$id"

    private fun data(html: String): JsonNode? {
        val from = html.indexOf(DATA).takeIf { it >= 0 }?.plus(DATA.length) ?: return null
        val to = html.indexOf(";</script>", from).takeIf { it > from } ?: return null
        return runCatching { mapper.readTree(html.substring(from, to)) }.getOrNull()
    }

    fun results(html: String): List<Video> {
        val root = data(html) ?: return emptyList()
        // Ads come as other renderers, so they are never in this list.
        return root.findValues("videoRenderer").mapNotNull { v ->
            val id = v.path("videoId").asText("").takeIf(VIDEO_ID::matches) ?: return@mapNotNull null
            val owner = v.path("ownerText")
            Video(
                id = id,
                title = text(v.path("title")).takeIf { it.isNotBlank() } ?: return@mapNotNull null,
                channel = text(owner),
                channelId = owner.findValue("browseId")?.asText()?.takeIf(CHANNEL_ID::matches),
                age = text(v.path("publishedTimeText")),
                length = text(v.path("lengthText")),
            )
        }.distinctBy { it.id }
    }

    fun uploads(html: String, channelId: String, channel: String): List<Video> =
        data(html)?.findValues("lockupViewModel").orEmpty().mapNotNull { v ->
            val id = v.path("contentId").asText("").takeIf(VIDEO_ID::matches) ?: return@mapNotNull null
            val about = v.path("metadata").path("lockupMetadataViewModel")
            val title = about.path("title").path("content").asText("").trim().ifEmpty { return@mapNotNull null }
            // No "… ago" means it isn't out yet. The label spells out what the page shortens ("15h ago").
            val age = about.findValues("metadataParts").flatten()
                .flatMap { listOf(it.path("accessibilityLabel").asText(""), it.path("text").path("content").asText("")) }
                .firstOrNull { it.endsWith(" ago") } ?: return@mapNotNull null
            val length = v.findValues("thumbnailBadgeViewModel").map { it.path("text").asText("") }.firstOrNull(LENGTH::matches).orEmpty()
            Video(id, title, channel, channelId, age, length)
        }.distinctBy { it.id }

    private fun text(node: JsonNode): String =
        node.path("simpleText").asText("").ifEmpty { node.path("runs").joinToString("") { it.path("text").asText("") } }.trim()

    /** The channel most of the first results come from, or null when none stands out ("cricket highlights"). */
    fun mainChannel(results: List<Video>): String? =
        results.take(8).mapNotNull { it.channelId }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.takeIf { it.value >= 2 }?.key

    /**
     * A video of the channel the user probably named, going by the sound: "steph barber vlog" means Steph
     * Bohrer when YouTube, too, puts that channel up front. Null when no name comes close.
     */
    fun soundsLike(query: String, results: List<Video>): Video? {
        val asked = Fuzzy.words(query).filter { it !in COMMON }
        if (asked.isEmpty()) return null
        return results.filter { it.channelId != null }.distinctBy { it.channelId }.mapIndexedNotNull { rank, video ->
            val name = Fuzzy.words(video.channel).filter { it !in COMMON }.ifEmpty { return@mapIndexedNotNull null }
            val score = maxOf(
                0.7 * covered(name, asked) + 0.3 * covered(asked, name),
                alike(name.joinToString(""), asked.joinToString("")), // "PewDiePie"
            )
            // One word is easily the topic instead of a name ("dune trailer").
            val enough = if (name.size == 1 || asked.size == 1) 0.85 else 0.72
            if (score >= enough) video to score - rank * 0.03 else null
        }.maxByOrNull { it.second }?.first
    }

    /** How much of [words] has a match by sound or spelling in [among], long words counting more. */
    private fun covered(words: List<String>, among: List<String>): Double {
        val pairs = among + among.zipWithNext { a, b -> a + b } // "brown lee"
        return words.sumOf { w -> w.length * pairs.maxOf { alike(w, it) } } / words.sumOf { it.length }
    }

    private fun alike(a: String, b: String): Double =
        if (a == b) 1.0 else maxOf(Fuzzy.similarity(a, b), Fuzzy.similarity(PhoneticKey.of(a), PhoneticKey.of(b)))

    /** Words that are about the video, not anyone's name. */
    private val COMMON = setOf(
        "the", "a", "an", "of", "by", "from", "on", "in", "to", "and", "with", "latest", "newest", "new", "last", "recent", "best", "full",
        "youtube", "video", "videos", "vlog", "vlogs", "vlogger", "channel", "official", "show", "episode", "trailer", "review", "music", "song", "tv", "hd",
    )

    private val ENTRY = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)

    fun feed(xml: String, channelId: String, now: Instant): List<Video> = ENTRY.findAll(xml).mapNotNull { m ->
        val entry = m.groupValues[1]
        fun tag(name: String) = Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(entry)?.groupValues?.get(1)?.trim()?.let(::unescape)
        val id = tag("yt:videoId")?.takeIf(VIDEO_ID::matches) ?: return@mapNotNull null
        val published = tag("published")?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() }.getOrNull() }
        Video(id, tag("title") ?: return@mapNotNull null, tag("name").orEmpty(), channelId, published?.let { age(it, now) }.orEmpty())
    }.toList()

    private fun unescape(s: String) =
        s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")

    internal fun age(then: Instant, now: Instant): String {
        val d = Duration.between(then, now)
        fun ago(n: Long, unit: String) = "$n $unit${if (n == 1L) "" else "s"} ago"
        return when {
            d.isNegative -> "not out yet"
            d.toHours() < 1 -> "just now"
            d.toDays() < 1 -> ago(d.toHours(), "hour")
            d.toDays() < 14 -> ago(d.toDays(), "day")
            d.toDays() < 60 -> ago(d.toDays() / 7, "week")
            d.toDays() < 365 -> ago(d.toDays() / 30, "month")
            else -> ago(d.toDays() / 365, "year")
        }
    }

    /** The list Claude picks from. Numbers, not ids: shorter, and nothing else can be played. */
    fun render(videos: Videos, first: Int = 1): String = videos.list.withIndex().joinToString("\n", prefix = videos.closest?.let { "Channel that sounds closest: ${clip(it, 50)}\n" }.orEmpty()) { (i, v) ->
        val about = listOf(clip(v.channel, 50), v.age, v.length).filter { it.isNotBlank() }.joinToString(", ")
        "${first + i}. \"${clip(v.title, 90)}\"${if (about.isEmpty()) "" else " ($about)"}"
    }

    private fun clip(s: String, max: Int): String {
        val clean = s.replace(Regex("[<>\"\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim()
        return if (clean.length <= max) clean else clean.take(max).trimEnd() + "…"
    }
}

/** Plain HTTPS GET as a desktop browser, so YouTube sends the full page. Cancelling closes the connection. */
object UrlConnectionPage : PageHttp {
    private const val MAX_BYTES = 6_000_000
    private const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

    override suspend fun get(url: String): String? = UrlConnectionHttp.fetch(url, MAX_BYTES) {
        setRequestProperty("User-Agent", AGENT)
        setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        // "No cookies" answered in advance; without it some countries get a consent page instead.
        setRequestProperty("Cookie", "SOCS=CAI")
    }
}
