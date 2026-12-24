package com.nova.agent.web

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class WebResult(val title: String, val url: String, val published: String?, val text: String)

/** One search service. [parse] returns nothing when the service answered without results (e.g. its limit). */
interface SearchService {
    val name: String
    val url: String
    val tool: String
    fun arguments(query: String, question: String): Map<String, Any>
    fun parse(text: String): List<WebResult>
}

/**
 * Parallel's search for AI agents: free without an account ("hobby use and personal agents").
 * [sessionId] is what they count the free use by, so it stays the same while Nova runs.
 */
class ParallelSearch(private val sessionId: String = UUID.randomUUID().toString()) : SearchService {
    override val name = "Parallel"
    override val url = "https://search.parallel.ai/mcp"
    override val tool = "web_search"
    override fun arguments(query: String, question: String) =
        mapOf("objective" to question, "search_queries" to listOf(query), "session_id" to sessionId)

    override fun parse(text: String): List<WebResult> =
        SearchJson.tree(text)?.path("results")?.map { r ->
            WebResult(
                r.path("title").asText("").takeUnless { it == "null" }.orEmpty().trim(),
                r.path("url").asText(""),
                r.path("publish_date").takeIf { it.isTextual }?.asText(),
                r.path("excerpts").joinToString("\n") { it.asText("") },
            )
        }.orEmpty()
}

/** Exa's search for AI agents: free without an account too, but for only a few searches in a row. */
class ExaSearch : SearchService {
    override val name = "Exa"
    override val url = "https://mcp.exa.ai/mcp"
    override val tool = "web_search_exa"
    override fun arguments(query: String, question: String) =
        mapOf("query" to query, "objective" to question, "numResults" to 5)

    override fun parse(text: String): List<WebResult> = text.split(ENTRY).mapNotNull { entry ->
        val url = field(entry, "URL") ?: return@mapNotNull null
        WebResult(
            field(entry, "Title").orEmpty(), url,
            field(entry, "Published")?.takeUnless { it == "N/A" }?.take(10),
            entry.substringAfter("Highlights:", "").trim().removeSuffix("---"),
        )
    }

    private fun field(entry: String, name: String) =
        Regex("(?m)^$name: (.+)$").find(entry)?.groupValues?.get(1)?.trim()

    private companion object {
        val ENTRY = Regex("(?m)^(?=Title: .*\\R+URL: )")
    }
}

/** Sends one request and returns the body, or null if there was no usable answer. */
fun interface SearchHttp {
    suspend fun post(url: String, body: String): String?
}

/**
 * Looks something up on the web in the background: no key, no account, nothing on screen. The first
 * service that has results wins. What comes back was written by strangers.
 */
class WebSearch(
    private val http: SearchHttp = UrlConnectionHttp,
    private val services: List<SearchService> = listOf(ParallelSearch(), ExaSearch()),
    private val log: (String) -> Unit = {},
) {
    suspend fun search(query: String, question: String): List<WebResult> {
        for (service in services) {
            val start = System.nanoTime()
            val body = withTimeoutOrNull(SERVICE_MS) { http.post(service.url, SearchJson.request(service, query, question)) }
            // Tools run on the main thread; a big answer must not hold up the screen.
            val results = withContext(Dispatchers.Default) {
                body?.let { SearchJson.toolText(it) }?.let(service::parse).orEmpty().filter { it.text.isNotBlank() }
            }
            log("SEARCH ${service.name}: ${results.size} results in ${(System.nanoTime() - start) / 1_000_000} ms")
            if (results.isNotEmpty()) return results
        }
        return emptyList()
    }

    private companion object {
        /** They usually answer in about a second. */
        const val SERVICE_MS = 7_000L
    }
}

/** The JSON both services speak (MCP's tools/call). Pure, unit-tested. */
object SearchJson {
    private val mapper = ObjectMapper()

    fun tree(text: String): JsonNode? = runCatching { mapper.readTree(text) }.getOrNull()

    fun request(service: SearchService, query: String, question: String): String = mapper.writeValueAsString(
        mapOf(
            "jsonrpc" to "2.0", "id" to 1, "method" to "tools/call",
            "params" to mapOf("name" to service.tool, "arguments" to service.arguments(query, question)),
        ),
    )

    /** The tool's text from a plain JSON or an event-stream body; null for errors. */
    fun toolText(body: String): String? {
        val events = body.lineSequence().filter { it.startsWith("data:") }.map { it.removePrefix("data:").trim() }.toList()
        val result = (events.ifEmpty { listOf(body) }).firstNotNullOfOrNull { e -> tree(e)?.path("result")?.takeIf { it.isObject } }
            ?: return null
        if (result.path("isError").asBoolean(false)) return null
        return result.path("content").joinToString("\n") { it.path("text").asText("") }.takeIf { it.isNotBlank() }
    }
}

/** Search results as short plain text for Claude, and their sites for the chat. Pure, unit-tested. */
object SearchText {
    const val MAX_RESULTS = 6
    private const val MAX_EACH = 1_400
    /** Cut before cleaning, so a huge page can't keep the regexes busy. */
    private const val MAX_RAW = 8_000
    private const val MAX_TOTAL = 6_000
    private const val MAX_SITES = 3

    fun render(results: List<WebResult>): String = buildString {
        for ((i, r) in results.take(MAX_RESULTS).withIndex()) {
            val head = listOf(clean(r.title.take(300)).take(150), listOfNotNull(site(r.url), r.published).joinToString(", ", "(", ")"))
            val entry = "[${i + 1}] ${head.filter { it.isNotEmpty() }.joinToString(" ")}\n${clip(clean(r.text.take(MAX_RAW)))}\n\n"
            if (length + entry.length > MAX_TOTAL) break
            append(entry)
        }
    }.trimEnd()

    /** Links, images and addresses cost a lot of tokens and say nothing. */
    fun clean(markdown: String): String = markdown
        .replace(Regex("!\\[[^\\]]*]\\([^)]*\\)"), "")
        .replace(Regex("\\[([^\\]]*)]\\([^)]*\\)"), "$1")
        .replace(Regex("https?://\\S+"), "")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex(" ?\\R\\s*"), "\n")
        .trim()

    private fun clip(text: String) = if (text.length <= MAX_EACH) text else text.take(MAX_EACH) + "…"

    /** "https://www.espncricinfo.com/series/..." -> "espncricinfo.com". */
    fun site(url: String): String? =
        runCatching { URI(url).host }.getOrNull()?.removePrefix("www.")?.takeIf { it.isNotBlank() }

    fun sites(results: List<WebResult>): List<String> =
        results.take(MAX_RESULTS).mapNotNull { site(it.url) }.distinct().take(MAX_SITES)

    /** The chat shows where Nova looked; it is never spoken. */
    fun withSources(text: String, sources: List<String>): String =
        if (sources.isEmpty()) text else "$text\nSearched: ${sources.take(MAX_SITES).joinToString(", ")}"
}

/** Plain HTTPS. Cancelling (the user says stop, or the time is up) closes the connection. */
object UrlConnectionHttp : SearchHttp {
    private const val MAX_BYTES = 1_000_000
    private val io = Dispatchers.IO.asExecutor()

    override suspend fun post(url: String, body: String): String? = fetch(url, MAX_BYTES) {
        requestMethod = "POST"
        doOutput = true
        setRequestProperty("Content-Type", "application/json")
        setRequestProperty("Accept", "application/json, text/event-stream")
        setRequestProperty("User-Agent", "Nova (personal assistant)")
        outputStream.use { it.write(body.toByteArray()) }
    }

    /** One request, set up by [prepare] (a GET unless it says otherwise); the body of a 200 answer, or null. */
    suspend fun fetch(url: String, maxBytes: Int, prepare: HttpURLConnection.() -> Unit): String? = suspendCancellableCoroutine { cont ->
        val connection = URL(url).openConnection() as HttpURLConnection
        cont.invokeOnCancellation { io.execute { runCatching { connection.disconnect() } } }
        io.execute {
            val answer = try {
                connection.connectTimeout = 5_000
                connection.readTimeout = 7_000
                connection.instanceFollowRedirects = false
                connection.prepare()
                if (connection.responseCode == 200) connection.inputStream.use { String(it.readNBytes(maxBytes), Charsets.UTF_8) } else null
            } catch (_: IOException) {
                null
            } catch (_: RuntimeException) {
                null // a connection closed half-way can throw these too
            } finally {
                runCatching { connection.disconnect() }
            }
            if (cont.isActive) cont.resume(answer)
        }
    }
}
