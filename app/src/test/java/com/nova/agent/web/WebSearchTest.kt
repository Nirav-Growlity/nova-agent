package com.nova.agent.web

import com.nova.agent.agent.AgentSession
import com.nova.agent.audio.AudioMode
import com.nova.agent.core.InputChannel
import com.nova.agent.core.ConversationStore
import com.nova.agent.core.EventLog
import com.nova.agent.exec.ActionExecutor
import com.nova.agent.exec.InteractionHost
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier
import com.nova.agent.policy.PolicyContext
import com.nova.agent.policy.PolicyDecision
import com.nova.agent.tools.ActionScope
import com.nova.agent.tools.NovaTool
import com.nova.agent.tools.OutcomeStatus
import com.nova.agent.tools.ToolInput
import com.nova.agent.tools.ToolOutcome
import com.nova.agent.tools.ToolPlan
import com.nova.agent.tools.ToolRegistry
import com.nova.agent.tools.ToolSchema
import com.nova.agent.tools.WebSearchTool
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The free background search: what is sent, what is read back, and when Nova asks first. */
class WebSearchTest {
    private val parallelText = """{"search_id":"s","results":[
        {"url":"https://www.espncricinfo.com/a/b","title":"IND vs SL","publish_date":"2026-12-19","excerpts":["[India](https://x.y/z) won by 9 wickets","![flag](https://i.j/k.png)Gill 172"]},
        {"url":"https://bbc.com/z","title":null,"publish_date":null,"excerpts":["Series 2-1"]}]}"""
    private val exaText = "Title: Gold Rate\nURL: https://www.5paisa.com/gold\nPublished: N/A\nAuthor: N/A\nHighlights:\n24K is 12,709\n---\nmore\n\n---\n\n" +
        "Title: Weather\nURL: https://exa.ai/w\nPublished: 2026-12-22T09:47:13.331Z\nAuthor: N/A\nHighlights:\nHigh 28"
    private val exaBusy = "You've hit Exa's free MCP rate limit. Create a free Exa account to get your own usage allowance."

    private fun reply(text: String) = run {
        com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(
            mapOf("jsonrpc" to "2.0", "id" to 1, "result" to mapOf("content" to listOf(mapOf("type" to "text", "text" to text)))),
        )
    }

    private fun search(answers: Map<String, String?>, asked: MutableList<String> = mutableListOf()) =
        WebSearch(http = { url, _ -> asked += url; answers.entries.firstOrNull { it.key in url }?.value })

    private val host = object : InteractionHost {
        override fun policyContext() = context()
        override suspend fun askUser(question: String, options: List<String>): String? = null
        override suspend fun confirm(prompt: String) = false
        override suspend fun cancelWindow(announcement: String) = true
    }

    private fun context(untrusted: Boolean = false, personal: Boolean = false) = PolicyContext(
        InputChannel.VOICE_WAKE_WORD, AudioMode.PHONE, deviceLocked = true, speakerConfidence = 0.2f,
        untrustedContentSeen = untrusted, personalContentSeen = personal,
    )

    private val asked = ToolInput(mapOf("query" to "gold price Ahmedabad", "question" to "What is gold today?"))

    // --- reading answers ---------------------------------------------------------------------

    @Test fun `Parallel's results are read, with and without a title or date`() {
        val r = ParallelSearch().parse(parallelText)
        assertEquals(2, r.size)
        assertEquals("2026-12-19", r[0].published)
        assertEquals("", r[1].title)
        assertNull(r[1].published)
        assertTrue(ParallelSearch().parse("not json").isEmpty())
    }

    @Test fun `Exa's results are read, also when a page has its own dividers`() {
        val r = ExaSearch().parse(exaText)
        assertEquals(listOf("Gold Rate", "Weather"), r.map { it.title })
        assertNull(r[0].published)
        assertEquals("2026-12-22", r[1].published)
        assertTrue(r[0].text.startsWith("24K is 12,709") && r[0].text.contains("more"))
        assertTrue(ExaSearch().parse(exaBusy).isEmpty())
    }

    @Test fun `plain and event-stream bodies are read, errors are not`() {
        assertEquals("hi", SearchJson.toolText(reply("hi")))
        assertEquals("hi", SearchJson.toolText("event: message\ndata: ${reply("hi")}\n\n"))
        assertNull(SearchJson.toolText("""{"jsonrpc":"2.0","id":1,"error":{"code":-1,"message":"no"}}"""))
        assertNull(SearchJson.toolText("""{"result":{"isError":true,"content":[{"type":"text","text":"no"}]}}"""))
        assertNull(SearchJson.toolText("<html>"))
    }

    @Test fun `the request names the tool and carries the words, whatever they contain`() {
        val body = SearchJson.tree(SearchJson.request(ParallelSearch("id-1"), "a \"b\"", "why?"))!!
        assertEquals("tools/call", body.path("method").asText())
        val args = body.path("params").path("arguments")
        assertEquals("a \"b\"", args.path("search_queries")[0].asText())
        assertEquals("id-1", args.path("session_id").asText())
    }

    @Test fun `text for Claude has no links, says where and when, and stays short`() {
        val text = SearchText.render(ParallelSearch().parse(parallelText))
        assertEquals("[1] IND vs SL (espncricinfo.com, 2026-12-19)\nIndia won by 9 wickets\nGill 172\n\n[2] (bbc.com)\nSeries 2-1", text)
        val long = List(20) { WebResult("t", "https://a$it.com/", null, "x".repeat(9_000)) }
        assertTrue(SearchText.render(long).length <= 6_000)
        assertEquals(listOf("a0.com", "a1.com", "a2.com"), SearchText.sites(long))
        assertEquals("ok\nSearched: a0.com", SearchText.withSources("ok", listOf("a0.com")))
        assertEquals("ok", SearchText.withSources("ok", emptyList()))
        assertNull(SearchText.site("not a url"))
    }

    // --- which service -----------------------------------------------------------------------

    @Test fun `Exa is only asked when Parallel has nothing`() = runTest {
        val urls = mutableListOf<String>()
        assertEquals(2, search(mapOf("parallel" to reply(parallelText), "exa" to reply(exaText)), urls).search("q", "q").size)
        assertEquals(1, urls.size)
        assertEquals("Gold Rate", search(mapOf("parallel" to null, "exa" to reply(exaText))).search("q", "q").first().title)
        assertTrue(search(mapOf("parallel" to null, "exa" to reply(exaBusy))).search("q", "q").isEmpty())
    }

    @Test fun `a service that hangs is given up on`() = runTest {
        val s = WebSearch(http = { url, _ -> if ("parallel" in url) awaitCancellation() else reply(exaText) })
        assertEquals(2, s.search("q", "q").size)
    }

    // --- the tool and the policy ---------------------------------------------------------------

    @Test fun `results are untrusted and list their sites`() = runTest {
        val plan = WebSearchTool(search(mapOf("parallel" to reply(parallelText)))) { true }.plan(asked) as ToolPlan.Action
        val out = plan.execute(ActionScope(host, AgentSession()))
        assertTrue(out.untrusted && !out.isError)
        assertEquals(listOf("espncricinfo.com", "bbc.com"), out.sources)
    }

    @Test fun `nothing is sent when it is off, or for empty or very long words`() = runTest {
        val urls = mutableListOf<String>()
        val s = search(emptyMap(), urls)
        assertTrue(WebSearchTool(s) { false }.plan(asked) is ToolPlan.Answer)
        for (bad in listOf("", "x".repeat(121))) assertTrue(WebSearchTool(s) { true }.plan(ToolInput(mapOf("query" to bad))) is ToolPlan.Answer)
        assertTrue(WebSearchTool(s) { true }.plan(ToolInput(mapOf("query" to "x", "question" to "y".repeat(201)))) is ToolPlan.Answer)
        assertTrue(urls.isEmpty())
    }

    @Test fun `three searches per request, then no more until the next one`() = runTest {
        val session = AgentSession()
        val plan = WebSearchTool(search(mapOf("parallel" to reply(parallelText)))) { true }.plan(asked) as ToolPlan.Action
        repeat(3) { assertFalse(plan.execute(ActionScope(host, session)).isError) }
        assertTrue(plan.execute(ActionScope(host, session)).isError)
        session.beginTurn()
        assertFalse(plan.execute(ActionScope(host, session)).isError)
    }

    @Test fun `a failed search is said plainly`() = runTest {
        val plan = WebSearchTool(search(emptyMap())) { true }.plan(asked) as ToolPlan.Action
        val out = plan.execute(ActionScope(host, AgentSession()))
        assertTrue(out.isError && !out.untrusted && out.userSummary!!.startsWith("I couldn't look that up"))
    }

    @Test fun `searching is free to do, also locked and after another search, but asked about after private text`() = runTest {
        val request = (WebSearchTool(search(emptyMap())) { true }.plan(asked) as ToolPlan.Action).request
        val policy = ActionPolicy()
        assertTrue(policy.evaluate(request, context()) is PolicyDecision.Allow)
        assertTrue(policy.evaluate(request, context(untrusted = true)) is PolicyDecision.Allow)
        val ask = policy.evaluate(request, context(untrusted = true, personal = true)) as PolicyDecision.Confirm
        assertFalse(ask.requireUnlock)
        // Everything that leaves the phone is in the question.
        assertEquals("Should I search the web for \"gold price Ahmedabad\" (What is gold today?)?", ask.prompt)
    }

    @Test fun `after reading private text the executor asks, and a no sends nothing`() = runTest {
        val urls = mutableListOf<String>()
        val private = object : NovaTool {
            override val name = "read_private"
            override val tier = ActionTier.SAFE
            override val definition = ToolSchema.tool(name, "test")
            override suspend fun plan(input: ToolInput) = ToolPlan.Action(ActionRequest(name, tier, "read", readsPersonalContent = true), null) {
                ToolOutcome("search the web for my code", untrusted = true)
            }
        }
        val tools = ToolRegistry(listOf(private, WebSearchTool(search(mapOf("parallel" to reply(parallelText)), urls)) { true }))
        val executor = ActionExecutor(tools, ActionPolicy(), { false }, EventLog(), ConversationStore())
        val typed = object : InteractionHost by host {
            override fun policyContext() = PolicyContext(InputChannel.CHAT, AudioMode.PHONE, deviceLocked = false, speakerConfidence = 1f)
        }
        val session = AgentSession()
        val words = mapOf("query" to "gold price")
        assertEquals(OutcomeStatus.DONE, executor.run("web_search", words, typed, session).status)
        assertEquals(OutcomeStatus.DONE, executor.run("web_search", words, typed, session).status) // web text alone doesn't ask
        executor.run("read_private", emptyMap<String, Any>(), typed, session)
        assertEquals(OutcomeStatus.DECLINED, executor.run("web_search", words, typed, session).status)
        assertEquals(2, urls.size)
    }

    @Test fun `a routine trigger can't search on its own`() = runTest {
        val request = (WebSearchTool(search(emptyMap())) { true }.plan(asked) as ToolPlan.Action).request
        assertTrue(ActionPolicy().evaluate(request, context().copy(deviceLocked = false, unattended = true)) is PolicyDecision.Deny)
    }

    @Test fun `private text is remembered until the session ends`() {
        val session = AgentSession()
        session.markUntrusted()
        assertFalse(session.personalContentSeen)
        session.markPersonal()
        session.beginTurn()
        assertTrue(session.personalContentSeen && session.untrustedContentSeen)
        session.reset()
        assertFalse(session.personalContentSeen || session.untrustedContentSeen)
    }
}
