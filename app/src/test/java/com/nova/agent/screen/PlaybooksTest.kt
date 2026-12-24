package com.nova.agent.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybooksTest {

    @Test fun `the app on screen picks the playbook`() {
        assertEquals("WhatsApp", Playbooks.select("com.whatsapp", null, "reply to mom")?.app)
        assertEquals("Settings", Playbooks.select("com.android.settings", "Settings", "turn on dark mode")?.app)
        assertEquals("Food delivery", Playbooks.select("in.swiggy.android", "Swiggy", "order paneer")?.app)
    }

    @Test fun `package beats the app name and the task`() {
        assertEquals("YouTube", Playbooks.select("com.google.android.youtube", "Spotify", "find a whatsapp tutorial")?.app)
    }

    @Test fun `without a known package, the app name then the task decide`() {
        assertEquals("YouTube", Playbooks.select("com.unknown", "YouTube", "search lofi")?.app)
        assertEquals("Rides", Playbooks.select(null, null, "book an Uber to the airport")?.app)
        assertEquals("Groceries", Playbooks.select(null, null, "add milk to my Zepto cart")?.app)
    }

    @Test fun `words in the task only bring in hints for the kind of app, never for another app`() {
        assertNull(Playbooks.select("com.example.shop", "Corner Shop", "find a snake plant in the web shop"))
        assertEquals("Groceries", Playbooks.select("com.example.shop", "Corner Shop", "add milk from groceries")?.app)
        assertEquals("Chrome", Playbooks.select("com.android.launcher3", "Launcher", "open the BBC website")?.app)
    }

    @Test fun `camel-case names match as one word, and words don't match inside others`() {
        assertEquals("WhatsApp", Playbooks.select(null, "WhatsApp Business", "")?.app)
        assertNull(Playbooks.select(null, "Coca-Cola Store", "check the rewards"))
        assertNull(Playbooks.select("com.example.notes", "Notes", "add a note about the meeting"))
    }

    @Test fun `multi-word keywords match whole phrases`() {
        assertEquals("Food delivery", Playbooks.select(null, null, "please order food for dinner")?.app)
    }

    @Test fun `shopping playbooks stop before payment`() {
        for (name in listOf("Food delivery", "Groceries", "Shopping")) {
            val book = Playbooks.all.first { it.app == name }
            assertTrue(name, book.hints.any { "Stop" in it || "Never" in it })
        }
    }

    @Test fun `only apps known by package to show nothing private skip the read-aloud question`() {
        for (pkg in listOf("com.zeptoconsumerapp", "in.swiggy.android", "com.ubercab", "com.google.android.apps.maps")) assertTrue(pkg, Playbooks.nothingPersonal(pkg))
        for (pkg in listOf("com.whatsapp", "com.google.android.gm", "com.instagram.android", "com.android.chrome", "com.unknown", null)) assertFalse("$pkg", Playbooks.nothingPersonal(pkg))
    }

    @Test fun `rendered as a tagged list`() {
        val text = Playbooks.render(Playbooks.all.first { it.app == "YouTube" })
        assertTrue(text.startsWith("<playbook app=\"YouTube\">\n- "))
        assertTrue(text.endsWith("</playbook>"))
    }
}
