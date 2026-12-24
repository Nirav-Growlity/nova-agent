package com.nova.agent.web

import com.fasterxml.jackson.databind.ObjectMapper
import com.nova.agent.agent.AgentSession
import com.nova.agent.audio.AudioMode
import com.nova.agent.core.ConversationStore
import com.nova.agent.core.EventLog
import com.nova.agent.core.InputChannel
import com.nova.agent.exec.ActionExecutor
import com.nova.agent.exec.InteractionHost
import com.nova.agent.policy.ActionPolicy
import com.nova.agent.policy.PolicyContext
import com.nova.agent.tools.FindVideosTool
import com.nova.agent.tools.FoundVideos
import com.nova.agent.tools.ToolRegistry
import java.time.Instant
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Finding a video: what is read from YouTube's pages, and that only something on the list can play. */
class YouTubeTest {
    private val steph = "UC" + "a".repeat(22)
    private val other = "UC" + "b".repeat(22)
    private val now = Instant.parse("2026-12-24T06:00:00Z")

    private fun renderer(id: String, title: String, channel: String, channelId: String, age: String? = "2 days ago") = mapOf(
        "videoRenderer" to mapOf(
            "videoId" to id,
            "title" to mapOf("runs" to listOf(mapOf("text" to title))),
            "ownerText" to mapOf("runs" to listOf(mapOf("text" to channel, "navigationEndpoint" to mapOf("browseEndpoint" to mapOf("browseId" to channelId))))),
            "publishedTimeText" to age?.let { mapOf("simpleText" to it) },
            "lengthText" to mapOf("simpleText" to "12:04"),
        ).filterValues { it != null },
    )

    private fun page(vararg items: Map<String, Any?>) =
        "<html><script>var ytInitialData = " + ObjectMapper().writeValueAsString(mapOf("contents" to listOf(mapOf("ad" to 1)) + items)) + ";</script><script>x</script>"

    private val results = page(
        renderer("aaaaaaaaaa1", "a week in my life", "Steph Bohrer", steph),
        renderer("aaaaaaaaaa2", "\"best\" <b>day</b>", "Steph Bohrer", steph),
        renderer("bbbbbbbbbb1", "Steph reacts", "Someone", other, age = null),
        renderer("not an id", "broken", "Someone", other),
    )
    private val feed = """<feed><title>x</title><entry><yt:videoId>aaaaaaaaaa9</yt:videoId><title>new &amp; fresh</title>
        <author><name>Steph Bohrer</name></author><published>2026-12-23T06:00:00+00:00</published></entry>
        <entry><yt:videoId>aaaaaaaaaa1</yt:videoId><title>a week in my life</title><author><name>Steph Bohrer</name></author>
        <published>2026-12-22T05:00:00+00:00</published></entry></feed>"""

    @Test
    fun readsTheResultsPage() {
        val found = YouTubePages.results(results)
        assertEquals(listOf("aaaaaaaaaa1", "aaaaaaaaaa2", "bbbbbbbbbb1"), found.map { it.id })
        assertEquals(Video("aaaaaaaaaa1", "a week in my life", "Steph Bohrer", steph, "2 days ago", "12:04"), found[0])
        assertEquals(steph, YouTubePages.mainChannel(found))
        assertNull(YouTubePages.mainChannel(found.distinctBy { it.channelId }))
        assertEquals(emptyList<Video>(), YouTubePages.results("<html>consent</html>"))
        assertEquals(emptyList<Video>(), YouTubePages.results("var ytInitialData = {broken;</script>"))
    }

    @Test
    fun listHasNumbersAndNoMarkup() {
        val list = YouTubePages.render(Videos(YouTubePages.results(results)))
        assertEquals("Channel that sounds closest: Steph Bohrer", YouTubePages.render(Videos(YouTubePages.results(results), "Steph Bohrer")).lines()[0])
        assertEquals("1. \"a week in my life\" (Steph Bohrer, 2 days ago, 12:04)", list.lines()[0])
        assertEquals("2. \"best b day /b\" (Steph Bohrer, 2 days ago, 12:04)", list.lines()[1])
        assertFalse(list.contains("aaaaaaaaaa1"))
    }

    /** As on a channel's page in December 2026. */
    private fun lockup(id: String, title: String, ago: String?, badge: String = "27:02") = mapOf(
        "lockupViewModel" to mapOf(
            "contentId" to id,
            "contentImage" to mapOf("overlays" to listOf(mapOf("thumbnailBadgeViewModel" to mapOf("text" to badge)))),
            "metadata" to mapOf("lockupMetadataViewModel" to mapOf(
                "title" to mapOf("content" to title),
                "metadata" to mapOf("metadataRows" to listOf(mapOf("metadataParts" to listOfNotNull(
                    mapOf("text" to mapOf("content" to "20K"), "accessibilityLabel" to "20 thousand views"),
                    ago?.let { mapOf("text" to mapOf("content" to "15h ago"), "accessibilityLabel" to it) },
                )))),
            )),
        ),
    )

    @Test
    fun newestComesFromTheChannelsPage() = runTest {
        val asked = mutableListOf<String>()
        val uploads = page(
            lockup("ccccccccccc", "premieres tomorrow", ago = null),
            lockup("aaaaaaaaaa8", "last minute to-dos", "15 hours ago"),
            lockup("aaaaaaaaaa1", "a week in my life", "2 days ago", badge = "New"),
        )
        val (videos, _) = YouTubeSearch(http = { url -> asked += url; if ("/videos?" in url) uploads else results }).find("steph borers vlog", newest = true)
        assertEquals(Video("aaaaaaaaaa8", "last minute to-dos", "Steph Bohrer", steph, "15 hours ago", "27:02"), videos[0])
        assertEquals(listOf("aaaaaaaaaa8", "aaaaaaaaaa1", "aaaaaaaaaa2", "bbbbbbbbbb1"), videos.map { it.id })
        assertEquals("12:04", videos[1].length) // from the search page
        assertEquals("https://www.youtube.com/channel/$steph/videos?hl=en", asked[1])
        assertEquals(2, asked.size)
    }

    @Test
    fun theFeedStepsInWhenTheChannelsPageCannotBeRead() = runTest {
        val asked = mutableListOf<String>()
        val youtube = YouTubeSearch(http = { url -> asked += url; if ("feeds" in url) feed else if ("/videos?" in url) "<html>" else results }, now = { now })
        val (videos, closest) = youtube.find("steph borers vlog", newest = true)
        assertEquals("Steph Bohrer", closest)
        assertEquals(listOf("aaaaaaaaaa9", "aaaaaaaaaa1", "aaaaaaaaaa2", "bbbbbbbbbb1"), videos.map { it.id })
        assertEquals("new & fresh", videos[0].title)
        assertEquals("1 day ago", videos[0].age)
        assertEquals("12:04", videos[1].length)
        assertEquals("https://www.youtube.com/results?hl=en&search_query=steph+borers+vlog", asked[0])
        assertEquals(1, YouTubeSearch(http = { url -> asked += url; if ("results" !in url) null else page(renderer("aaaaaaaaaa1", "t", "c", steph)) }).find("x", true).list.size)
    }

    @Test
    fun aPageThatNeverComesIsAnEmptyList() = runTest {
        assertEquals(Videos(emptyList()), YouTubeSearch(http = { awaitCancellation() }).find("x", newest = false))
    }

    private fun from(vararg channels: String) = channels.mapIndexed { i, c -> Video("v%010d".format(i), "t", c, "UC" + c.filter { it.isLetter() }.padEnd(22, 'x').take(22)) }

    @Test
    fun aMisheardNameIsFoundByItsSound() {
        // What YouTube really gives for these searches, in this order.
        val barber = from("Steph Bohrer", "Steph YOUR Barber", "STEPH BLURRY", "Fairfield Barber • Steph")
        listOf("steph barber vlog", "steph boris vlog", "Steph Bower's latest vlog", "steph borers").forEach {
            assertEquals(it, "Steph Bohrer", YouTubePages.soundsLike(it, barber)?.channel)
        }
        assertEquals("Marques Brownlee", YouTubePages.soundsLike("marcus brown lee phone review", from("Mrwhosetheboss", "Marques Brownlee"))?.channel)
        assertEquals("MrBeast", YouTubePages.soundsLike("mr beast latest video", from("MrBeast Gaming", "MrBeast"))?.channel)
        assertEquals("PewDiePie", YouTubePages.soundsLike("latest pewdiepie video", from("PewDiePie Clips", "PewDiePie"))?.channel)
        assertEquals("Emma Chamberlain", YouTubePages.soundsLike("emma chamberlin", from("Some Clips", "Emma Chamberlain"))?.channel)
    }

    @Test
    fun aTopicIsNotAName() {
        assertNull(YouTubePages.soundsLike("cricket highlights", from("ICC", "Cricket Australia", "Star Sports")))
        assertNull(YouTubePages.soundsLike("dune trailer review", from("Warner Bros.", "Dune Fans")))
        assertNull(YouTubePages.soundsLike("latest video", from("Latest Video")))
        assertNull(YouTubePages.soundsLike("how to tie a tie", from("Real Men Real Style")))
    }

    // ---- the tool, through the executor

    private val host = object : InteractionHost {
        override fun policyContext() = PolicyContext(InputChannel.VOICE_MEDIA_BUTTON, AudioMode.EARPHONE, deviceLocked = false, speakerConfidence = 0f)
        override suspend fun askUser(question: String, options: List<String>): String? = null
        override suspend fun confirm(prompt: String) = false
        override suspend fun cancelWindow(announcement: String) = true
    }

    @Test
    fun onlyAFoundVideoHasANumber() = runTest {
        val found = FoundVideos()
        assertNull(found[1])
        var html: String? = results
        val executor = ActionExecutor(ToolRegistry(listOf(FindVideosTool(YouTubeSearch(http = { html }), found))), ActionPolicy(), { false }, EventLog(), ConversationStore())
        val session = AgentSession()
        val outcome = executor.run("find_videos", mapOf("query" to "steph boris vlog"), host, session)
        assertTrue(outcome.text, !outcome.isError && outcome.untrusted && outcome.text.contains("1. \"a week in my life\""))
        assertTrue(session.untrustedContentSeen)
        assertEquals("aaaaaaaaaa1", found[1]?.id)
        assertNull(found[0]); assertNull(found[5])
        // A second search goes on counting, so "3" still means what Claude saw as 3.
        val again = executor.run("find_videos", mapOf("query" to "steph bohrer"), host, session)
        assertTrue(again.text, again.text.contains("4. \"a week in my life\"") && !again.text.contains("1. \""))
        assertEquals("bbbbbbbbbb1", found[3]?.id)
        assertEquals("aaaaaaaaaa1", found[4]?.id)
        html = null
        val none = executor.run("find_videos", mapOf("query" to "x"), host, session)
        assertTrue(none.isError && none.text.contains("use_app"))
        assertNull(found[7])
        repeat(30) { found.add(YouTubePages.results(results)) }
        assertNull(found[1]) // long gone from the conversation
        assertEquals("bbbbbbbbbb1", found[96]?.id)
    }

    @Test
    fun agesInWords() {
        fun age(iso: String) = YouTubePages.age(Instant.parse(iso), now)
        assertEquals("just now", age("2026-12-24T05:30:00Z"))
        assertEquals("3 hours ago", age("2026-12-24T03:00:00Z"))
        assertEquals("3 weeks ago", age("2026-12-01T06:00:00Z"))
        assertEquals("2 years ago", age("2024-12-01T06:00:00Z"))
        assertEquals("not out yet", age("2026-12-25T06:00:00Z"))
    }
}
