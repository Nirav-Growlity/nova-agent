package com.nova.agent.apps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppMatcherTest {
    private val apps = listOf(
        LaunchableApp("Instagram", "com.instagram.android"),
        LaunchableApp("Instagram Lite", "com.instagram.lite"),
        LaunchableApp("YouTube", "com.google.android.youtube"),
        LaunchableApp("YouTube Music", "com.google.android.apps.youtube.music"),
        LaunchableApp("WhatsApp", "com.whatsapp"),
        LaunchableApp("Zepto", "com.zeptoconsumerapp"),
        LaunchableApp("Maps", "com.google.android.apps.maps"),
        LaunchableApp("Spotify", "com.spotify.music"),
        LaunchableApp("Settings", "com.android.settings"),
        LaunchableApp("Swiggy", "in.swiggy.android"),
    )

    private fun unique(q: String): String {
        val r = AppMatcher.match(q, apps)
        assertTrue("\"$q\" should be unique but was $r", r is AppMatchResult.Unique)
        return (r as AppMatchResult.Unique).match.app.label
    }

    @Test fun `exact names`() {
        assertEquals("Zepto", unique("Zepto"))
        assertEquals("Spotify", unique("spotify"))
        assertEquals("WhatsApp", unique("whats app"))
        assertEquals("Maps", unique("maps"))
    }

    @Test fun `exact label wins over a longer sibling`() {
        assertEquals("YouTube", unique("YouTube"))
        assertEquals("YouTube Music", unique("youtube music"))
    }

    @Test fun `prefix and package matches`() {
        assertEquals("Swiggy", unique("swig"))
        assertEquals("Spotify", unique("spoti"))
    }

    @Test fun `misheard names still match`() {
        assertEquals("Zepto", unique("zeptoe"))
        assertEquals("Spotify", unique("spotifi"))
    }

    @Test fun `insta is ambiguous between Instagram and Instagram Lite`() {
        val r = AppMatcher.match("insta", apps)
        assertTrue(r is AppMatchResult.Ambiguous)
        val labels = (r as AppMatchResult.Ambiguous).candidates.map { it.app.label }
        assertTrue(labels.containsAll(listOf("Instagram", "Instagram Lite")))
    }

    @Test fun `two apps with the very same name are not asked about`() {
        val twins = apps + LaunchableApp("Zepto", "com.example.zepto")
        val r = AppMatcher.match("zepto", twins)
        assertEquals("Zepto", (r as AppMatchResult.Unique).match.app.label)
        // A rival with another name still is.
        assertTrue(AppMatcher.match("insta", twins + LaunchableApp("Instagram", "com.example.insta")) is AppMatchResult.Ambiguous)
    }

    @Test fun `insta resolves when there is only one Instagram`() {
        val r = AppMatcher.match("insta", apps.filter { it.label != "Instagram Lite" })
        assertEquals("Instagram", (r as AppMatchResult.Unique).match.app.label)
    }

    @Test fun `initials`() {
        val r = AppMatcher.match("yt", apps.filter { it.label != "YouTube Music" })
        assertEquals("YouTube", (r as AppMatchResult.Unique).match.app.label)
    }

    @Test fun `unknown app is not found`() {
        assertTrue(AppMatcher.match("Uber", apps) is AppMatchResult.NotFound)
        assertTrue(AppMatcher.match("", apps) is AppMatchResult.NotFound)
    }
}
