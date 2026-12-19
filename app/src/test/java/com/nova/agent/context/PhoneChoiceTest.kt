package com.nova.agent.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneChoiceTest {
    private val mobile = PhoneNumber("+91 98450 12345", "Mobile", primary = false)
    private val mobileAgain = PhoneNumber("098450 12345", "Mobile", primary = false)
    private val work = PhoneNumber("+91 80 4123 4567", "Work", primary = false)

    private fun chosen(result: PhoneChoice.Result) = (result as PhoneChoice.Result.Chosen).phone

    @Test fun `one number is chosen`() {
        assertEquals(mobile, chosen(PhoneChoice.choose(listOf(mobile), null)))
    }

    @Test fun `the same number saved twice counts once`() {
        assertEquals(mobile, chosen(PhoneChoice.choose(listOf(mobile, mobileAgain), null)))
    }

    @Test fun `several numbers ask by label`() {
        val result = PhoneChoice.choose(listOf(mobile, work), null)
        assertEquals(PhoneChoice.Result.Several(listOf("Mobile", "Work")), result)
    }

    @Test fun `a named label picks it`() {
        assertEquals(work, chosen(PhoneChoice.choose(listOf(mobile, work), "work")))
        assertEquals(mobile, chosen(PhoneChoice.choose(listOf(mobile, work), "mobile")))
    }

    @Test fun `the default number is used when none is named`() {
        val primaryWork = work.copy(primary = true)
        assertEquals(primaryWork, chosen(PhoneChoice.choose(listOf(mobile, primaryWork), null)))
    }

    @Test fun `an unknown label falls back to the usual rules`() {
        assertTrue(PhoneChoice.choose(listOf(mobile, work), "home") is PhoneChoice.Result.Several)
        assertEquals(mobile, chosen(PhoneChoice.choose(listOf(mobile), "home")))
    }

    @Test fun `two numbers with the same label are numbered`() {
        val other = PhoneNumber("+91 99000 11111", "Mobile", primary = false)
        assertEquals(PhoneChoice.Result.Several(listOf("Mobile 1", "Mobile 2")), PhoneChoice.choose(listOf(mobile, other), null))
        assertEquals(other, chosen(PhoneChoice.choose(listOf(mobile, other), "mobile 2")))
        assertTrue(PhoneChoice.choose(listOf(mobile, other), "mobile") is PhoneChoice.Result.Several)
    }

    @Test fun `unnamed contacts whose name is their number are skipped`() {
        assertTrue(ContactsSource.looksLikeNumber("+91 98450 12345"))
        assertTrue(ContactsSource.looksLikeNumber("98450"))
        assertFalse(ContactsSource.looksLikeNumber("Rahul 2"))
        assertFalse(ContactsSource.looksLikeNumber("Shruti Rao"))
    }

    @Test fun `no numbers`() {
        assertEquals(PhoneChoice.Result.NoNumber, PhoneChoice.choose(emptyList(), null))
    }

    @Test fun `key ignores country code, trunk zero and spacing`() {
        assertEquals(PhoneChoice.key("+91 98450-12345"), PhoneChoice.key("098450 12345"))
    }
}
