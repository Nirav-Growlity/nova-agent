package com.nova.agent.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryFactsTest {
    private val gym = Fact(FactKind.PLACE, "gym", "Cult, HSR Layout", 1)
    private val boss = Fact(FactKind.PERSON, "my boss", "Rahul Verma", 2)
    private val music = Fact(FactKind.PREFERENCE, "music_app", "spotify", 3)

    @Test fun `encode and decode round trip, including tabs, newlines and backslashes`() {
        val odd = Fact(FactKind.PLACE, "a\tb", "line 1\nline 2 \\ end", 4)
        val list = listOf(gym, boss, music, odd)
        assertEquals(list, Facts.decode(Facts.encode(list)))
    }

    @Test fun `corrupt lines are skipped`() {
        val good = Facts.encode(listOf(gym))
        assertEquals(listOf(gym), Facts.decode("garbage\nPLANET\tx\ty\t1\n$good\nPLACE\t\tvalue\t1"))
    }

    @Test fun `upsert replaces the same kind and key, ignoring case and a leading my`() {
        val a = Facts.upsert(listOf(gym, boss), Fact(FactKind.PERSON, "Boss", "Anita Rao", 5))
        assertEquals(2, a.size)
        assertEquals("Anita Rao", a.last().value)
        // Same key, different kind: both kept.
        val b = Facts.upsert(a, Fact(FactKind.PLACE, "boss", "Office", 6))
        assertEquals(3, b.size)
    }

    @Test fun `the list is capped, oldest dropped`() {
        var list = emptyList<Fact>()
        repeat(Facts.MAX + 3) { list = Facts.upsert(list, Fact(FactKind.PLACE, "place$it", "addr", it.toLong())) }
        assertEquals(Facts.MAX, list.size)
        assertEquals("place3", list.first().key)
    }

    @Test fun `find and remove by kind and key`() {
        val list = listOf(gym, boss, music)
        assertEquals(boss, Facts.find(list, FactKind.PERSON, "boss"))
        assertNull(Facts.find(list, FactKind.PLACE, "boss"))
        assertEquals(listOf(gym, music), Facts.remove(list, FactKind.PERSON, "My Boss"))
    }

    @Test fun `contact aliases work with and without my`() {
        val aliases = Facts.contactAliases(listOf(gym, boss))
        assertEquals("Rahul Verma", aliases["myboss"])
        assertEquals("Rahul Verma", aliases["boss"])
        assertTrue("gym" !in aliases)
    }

    @Test fun `places and preferences are read back`() {
        val list = listOf(gym, boss, music)
        assertEquals(listOf(SavedPlace("gym", "Cult, HSR Layout")), Facts.places(list))
        assertEquals("spotify", Facts.preference(list, Preference.MUSIC_APP))
        assertNull(Facts.preference(list, Preference.NAV_MODE))
    }
}
