package com.nova.agent.context

import com.nova.agent.tools.CorrectionRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CorrectionsTest {
    private val shooty = Correction(CorrectionKind.CONTACT, "shooty", "Shruti Rao")

    @Test fun `encode and decode round trip`() {
        val list = listOf(shooty, Correction(CorrectionKind.PLACE, "hoem", "Home"))
        assertEquals(list, Corrections.decode(Corrections.encode(list)))
    }

    @Test fun `tabs and newlines in names can't break the format`() {
        val odd = Correction(CorrectionKind.CONTACT, "a\tb", "c\nd")
        assertEquals(listOf(Correction(CorrectionKind.CONTACT, "a b", "c d")), Corrections.decode(Corrections.encode(listOf(odd))))
    }

    @Test fun `corrupt lines are skipped`() {
        assertEquals(listOf(shooty), Corrections.decode("garbage\nCONTACT\tshooty\tShruti Rao\nAPP\tx\ty\nCONTACT\t\tz"))
    }

    @Test fun `the same misheard text is replaced, newest last`() {
        val a = Corrections.add(listOf(shooty), Correction(CorrectionKind.PLACE, "office", "Work"))
        val b = Corrections.add(a, Correction(CorrectionKind.CONTACT, "Shooty", "Shruti Menon"))
        assertEquals(2, b.size)
        assertEquals("Shruti Menon", b.last().meant)
    }

    @Test fun `the list is capped`() {
        var list = emptyList<Correction>()
        repeat(Corrections.MAX + 5) { list = Corrections.add(list, Correction(CorrectionKind.CONTACT, "heard$it", "Name")) }
        assertEquals(Corrections.MAX, list.size)
        assertEquals("heard5", list.first().heard)
    }

    @Test fun `aliases are per kind and keyed by compact text`() {
        val list = listOf(shooty, Correction(CorrectionKind.PLACE, "hoem", "Home"))
        assertEquals(mapOf("shooty" to "Shruti Rao"), Corrections.aliases(list, CorrectionKind.CONTACT))
    }

    // --- what may be learned -----------------------------------------------------------------

    private val names = listOf("Shruti Rao", "Ruchi Shah", "Mom")

    @Test fun `a correction to a real contact is accepted with its stored spelling`() {
        assertEquals(CorrectionRules.Verdict.Ok("Shruti Rao"), CorrectionRules.check("shooty", "shruti rao", names))
    }

    @Test fun `meant must be a real name`() {
        assertTrue(CorrectionRules.check("shooty", "Shruti", names) is CorrectionRules.Verdict.Refuse)
    }

    @Test fun `heard can't hijack another contact's name`() {
        assertTrue(CorrectionRules.check("Mom", "Ruchi Shah", names) is CorrectionRules.Verdict.Refuse)
        assertTrue(CorrectionRules.check("ruchi shah", "Shruti Rao", names) is CorrectionRules.Verdict.Refuse)
    }

    @Test fun `heard can't take over another contact's first name`() {
        // Learning "Shruti" -> Ruchi Shah would beat Shruti Rao's own first-name match.
        assertTrue(CorrectionRules.check("Shruti", "Ruchi Shah", names) is CorrectionRules.Verdict.Refuse)
        assertEquals(CorrectionRules.Verdict.Ok("Ruchi Shah"), CorrectionRules.check("roochy", "Ruchi Shah", names))
    }

    @Test fun `empty or identical corrections are refused`() {
        assertTrue(CorrectionRules.check("", "Mom", names) is CorrectionRules.Verdict.Refuse)
        assertTrue(CorrectionRules.check("mom", "Mom", names) is CorrectionRules.Verdict.Refuse)
    }
}
