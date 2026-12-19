package com.nova.agent.context

import com.nova.agent.core.Fuzzy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NameMatcherTest {
    private val contacts = listOf("Shruti Rao", "Shruti Menon", "Priya Sharma", "Vikram Iyer", "Mom", "Rahul Office")

    private fun match(query: String, names: List<String> = contacts, aliases: Map<String, String> = emptyMap()) =
        NameMatcher.match(query, names, { it }, aliases)

    private fun uniqueName(query: String, names: List<String> = contacts, aliases: Map<String, String> = emptyMap()): String {
        val m = match(query, names, aliases)
        assertTrue("expected a unique match for '$query', got $m", m is NameMatch.Unique)
        return (m as NameMatch.Unique).match.name
    }

    @Test fun `exact and full names are unique`() {
        assertEquals("Shruti Rao", uniqueName("Shruti Rao"))
        assertEquals("Mom", uniqueName("mom"))
        assertEquals("Vikram Iyer", uniqueName("vikram iyer"))
    }

    @Test fun `a first name shared by two contacts is unsure`() {
        val m = match("Shruti")
        assertTrue(m is NameMatch.Unsure)
        assertEquals(setOf("Shruti Rao", "Shruti Menon"), (m as NameMatch.Unsure).candidates.map { it.name }.toSet())
    }

    @Test fun `a unique first name matches`() {
        assertEquals("Priya Sharma", uniqueName("priya"))
        assertEquals("Vikram Iyer", uniqueName("Vikram"))
    }

    @Test fun `indian spellings sound alike, but a sound-alike is only offered, never acted on`() {
        // "sounds like" scores below STRONG, so a call never goes to a guessed name without asking.
        val names = listOf("Priya Sharma", "Vikram Iyer")
        for ((query, expected) in listOf("Preeya" to "Priya Sharma", "Wikram" to "Vikram Iyer")) {
            val m = match(query, names)
            assertTrue("'$query' should be unsure, got $m", m is NameMatch.Unsure)
            assertEquals(expected, (m as NameMatch.Unsure).candidates.first().name)
        }
    }

    @Test fun `unrelated names are not found`() {
        assertTrue(match("Zubin") is NameMatch.NotFound)
        assertTrue(match("") is NameMatch.NotFound)
    }

    @Test fun `a learned correction wins`() {
        val aliases = mapOf(Fuzzy.compact("shooty") to "Shruti Rao")
        assertTrue(match("shooty") is NameMatch.NotFound)
        val m = match("shooty", aliases = aliases) as NameMatch.Unique
        assertEquals("Shruti Rao", m.match.name)
        assertEquals("learned", m.match.why)
    }

    @Test fun `a correction to a deleted contact matches nothing`() {
        val aliases = mapOf(Fuzzy.compact("shooty") to "Shruti Kapoor")
        assertTrue(match("shooty", aliases = aliases) is NameMatch.NotFound)
    }

    @Test fun `phonetic keys merge common spellings`() {
        assertEquals(PhoneticKey.of("Shruti"), PhoneticKey.of("Shruthi"))
        assertEquals(PhoneticKey.of("Shruti"), PhoneticKey.of("Sruti"))
        assertEquals(PhoneticKey.of("Priya"), PhoneticKey.of("Preeya"))
        assertEquals(PhoneticKey.of("Vikram"), PhoneticKey.of("Wikram"))
        assertEquals("srt", PhoneticKey.of("Shruti"))
        assertEquals("", PhoneticKey.of("123"))
    }
}
