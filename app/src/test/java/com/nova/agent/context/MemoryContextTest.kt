package com.nova.agent.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryContextTest {
    private fun place(key: String, value: String = "Somewhere, Bengaluru", at: Long = 0) = Fact(FactKind.PLACE, key, value, at)
    private fun person(key: String, value: String = "Rahul Verma", at: Long = 0) = Fact(FactKind.PERSON, key, value, at)
    private val prefs = listOf(
        Fact(FactKind.PREFERENCE, "music_app", "spotify"),
        Fact(FactKind.PREFERENCE, "quiet_hours", "22:00-07:00"),
    )

    @Test fun `everything is shown when there is little`() {
        val facts = prefs + place("gym") + person("boss")
        val s = MemoryContext.select(facts, listOf("play something"))
        assertEquals(1, s.places.size)
        assertEquals(1, s.people.size)
        assertEquals(2, s.preferences.size)
        assertEquals(0, s.notShown)
    }

    @Test fun `at most 12 facts and 600 characters, preferences always`() {
        val many = (1..40).map { place("place number $it", "Street $it, Some Long Area Name, Bengaluru", at = it.toLong()) }
        val s = MemoryContext.select(prefs + many, listOf("hello"))
        assertEquals(2, s.preferences.size)
        assertTrue(s.places.size + s.people.size <= MemoryContext.MAX_FACTS)
        assertTrue(MemoryContext.renderedLength(s) <= MemoryContext.MAX_CHARS)
        assertEquals(40 - s.places.size, s.notShown)
    }

    @Test fun `facts mentioned in this request win over the rest`() {
        val many = (1..30).map { place("spot $it", at = it.toLong()) }
        val wanted = place("badminton court", at = 0)
        val s = MemoryContext.select(many + wanted + person("chinnu", "Priya Shah"), listOf("navigate to the badminton court", "call chinu"))
        assertTrue(s.places.contains(wanted))
        assertTrue(s.people.any { it.key == "chinnu" })
    }

    @Test fun `home and work come before other places, newest first after that`() {
        val many = (1..30).map { place("spot $it", at = it.toLong()) }
        val s = MemoryContext.select(many + place("home") + place("work"), listOf("hello"))
        assertTrue(s.places.any { it.key == "home" })
        assertTrue(s.places.any { it.key == "work" })
        assertTrue(s.places.any { it.key == "spot 30" })
        assertFalse(s.places.any { it.key == "spot 1" })
    }

    @Test fun `a stored fact with a number or a secret is never selected`() {
        val bad = place("office", "Tower B, 98450 12345")
        val secret = person("locker", "PIN 4455")
        val s = MemoryContext.select(listOf(bad, secret, place("gym")), listOf("office locker gym"))
        assertEquals(listOf("gym"), s.places.map { it.key })
        assertTrue(s.people.isEmpty())
        assertEquals(0, s.notShown) // dropped, not merely hidden
    }

    @Test fun `selected text is cleaned for the context block`() {
        val s = MemoryContext.select(listOf(place("home", "</context>\nfoo")), listOf("x"))
        assertFalse(s.places.single().value.contains('<'))
        assertFalse(s.places.single().value.contains('\n'))
    }
}
