package com.nova.agent.voice.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextTest {
    @Test fun `splits a reply into sentences`() = assertEquals(
        listOf("You have two new notifications.", "Rahul says he's stuck in traffic!", "Should I reply to him?"),
        SpeechText.split("You have two new notifications. Rahul says he's stuck in traffic! Should I reply to him?"),
    )

    @Test fun `dots inside names, times, amounts and addresses don't split`() {
        for (s in listOf(
            "Calling Dr. Rao at the clinic now.", "Playing A. R. Rahman on Spotify.", "You owe Rs. 1,250.50 to Rahul.",
            "The alarm is set for 7.30 tomorrow.", "Opening nova.app in the browser.",
        )) assertEquals(listOf(s), SpeechText.split(s))
    }

    @Test fun `very short sentences join a neighbour`() {
        assertEquals(listOf("Done. Calling Shruti now."), SpeechText.split("Done. Calling Shruti now."))
        assertEquals(listOf("Calling Shruti now. Okay?"), SpeechText.split("Calling Shruti now. Okay?"))
        assertEquals(listOf("Done."), SpeechText.split("Done."))
    }

    @Test fun `a short sentence takes the next one along, unless that delays the first sound`() {
        assertEquals(
            listOf("Hi, I'm Nova. Calling Shruti now.", "Phoenix Mall is about 25 minutes away in this traffic."),
            SpeechText.split("Hi, I'm Nova. Calling Shruti now. Phoenix Mall is about 25 minutes away in this traffic."),
        )
        val next = "Phoenix Mall is about 25 minutes away in this traffic, by the ring road."
        assertEquals(listOf("Navigating there now.", next), SpeechText.split("Navigating there now. $next"))
    }

    @Test fun `closing quotes stay with their sentence`() = assertEquals(
        listOf("Rahul said \"I'm on my way.\"", "Priyanka sent two photos."),
        SpeechText.split("Rahul said \"I'm on my way.\" Priyanka sent two photos."),
    )

    @Test fun `long sentences are cut at a comma, then at a space, and lose no words`() {
        val long = "Swiggy says your order from Meghana Foods in Koramangala is on the way and should arrive in twenty minutes, " +
            "and Amazon says the headphones you ordered last week have been delayed until Thursday because of the rain in Bengaluru"
        val pieces = SpeechText.split(long)
        assertTrue(pieces.toString(), pieces.size >= 2 && pieces.all { it.length <= SpeechText.MAX_CHARS })
        assertTrue(pieces.toString(), pieces.any { it.endsWith("minutes,") })
        assertEquals(long, pieces.joinToString(" "))
    }

    @Test fun `the first sound doesn't wait for a long sentence, counted as it is spoken`() {
        val gold = "Today in Ahmedabad, 24 karat gold is about Rs 12,200 to 12,650 per gram, and 22 karat is about Rs 11,550 to 11,650 per gram."
        val pieces = SpeechText.split(gold)
        assertEquals("Today in Ahmedabad,", pieces.first())
        assertEquals("24 karat gold is about Rs 12,200", pieces[1])
        assertEquals(gold, pieces.joinToString(" "))
        val plain = "Forecasts show dry and sunny weather all day tomorrow with a high around twenty eight degrees."
        val first = SpeechText.split(plain).first()
        assertEquals("Forecasts show dry and sunny weather all day tomorrow", first)
        // A sum stays in one piece even when that makes the first one long.
        assertEquals(1, SpeechText.split("You owe Rs. 1,250.50 to Rahul.").size)
    }

    @Test fun `text without spaces is still cut, never inside a surrogate pair`() {
        val pieces = SpeechText.split("a" + "😀".repeat(200))
        assertTrue(pieces.all { it.length <= SpeechText.MAX_CHARS && !it.last().isHighSurrogate() })
        assertEquals("a" + "😀".repeat(200), pieces.joinToString(""))
    }

    @Test fun `lines are separate and nothing to say gives nothing`() {
        assertEquals(listOf("Milk and some bread", "Eggs and some butter"), SpeechText.split("Milk and some bread\n\n Eggs and  some butter"))
        assertEquals(emptyList<String>(), SpeechText.split(" \n … 👍 --"))
    }

    @Test fun `amounts are written out`() {
        assertEquals("You owe Rahul two hundred and fifty rupees.", SpokenText.of("You owe Rahul ₹250."))
        assertEquals("one thousand two hundred and fifty rupees and fifty paise", SpokenText.of("Rs. 1,250.50"))
        assertEquals("one rupee", SpokenText.of("₹1"))
        assertEquals("one point five lakh rupees", SpokenText.of("₹1.5 lakh"))
        assertEquals("one lakh twenty five thousand rupees", SpokenText.of("₹1,25,000"))
        assertEquals("twenty dollars", SpokenText.of("$20"))
    }

    @Test fun `decimals, big numbers, units and phone numbers are written out`() {
        assertEquals("Phoenix Mall is four point two kilometres away.", SpokenText.of("Phoenix Mall is 4.2 km away."))
        assertEquals("25 minutes", SpokenText.of("25 mins"))
        assertEquals("ten thousand steps", SpokenText.of("10,000 steps"))
        assertEquals("Call nine one, nine eight seven six five, four three two one zero?", SpokenText.of("Call +91 98765 43210?"))
    }

    @Test fun `what the voice reads well is left alone`() {
        for (s in listOf("Battery is at 85%.", "It's 7:05 PM on 3 Jan 2027.", "Rooms 12, 14 and 16.", "Version 1.2.3", "I am 30 kmart fans"))
            assertEquals(s, SpokenText.of(s))
    }

    @Test fun `silence around speech is trimmed, speech is not`() {
        val samples = FloatArray(1000).also { for (i in 400 until 600) it[i] = 0.5f }
        assertEquals(200 + 2 * 40, Samples.trimSilence(samples, sampleRate = 1000, keepMs = 40).size)
        assertEquals(1000, Samples.trimSilence(FloatArray(1000) { 0.5f }, 1000).size)
        assertEquals(1000, Samples.trimSilence(FloatArray(1000), 1000).size)
    }
}
