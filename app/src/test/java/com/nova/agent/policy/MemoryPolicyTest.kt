package com.nova.agent.policy

import com.nova.agent.audio.AudioMode
import com.nova.agent.core.InputChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** M6: saving memory and running routines. Written before the policy change; the policy may only get stricter. */
class MemoryPolicyTest {
    private val policy = ActionPolicy()

    private fun voice(
        mode: AudioMode = AudioMode.EARPHONE,
        locked: Boolean = false,
        confidence: Float = 1f,
        words: List<String> = emptyList(),
        turn: List<String> = words,
        untrusted: Boolean = false,
    ) = PolicyContext(
        InputChannel.VOICE_WAKE_WORD, mode, locked, confidence,
        untrustedContentSeen = untrusted, userWords = words, turnWords = turn,
    )

    private fun typed(locked: Boolean = false, words: List<String> = emptyList(), turn: List<String> = words, untrusted: Boolean = false) =
        PolicyContext(InputChannel.CHAT, AudioMode.PHONE, locked, 1f, untrustedContentSeen = untrusted, userWords = words, turnWords = turn)

    private fun remember(key: String?, summary: String = "remember that your gym is Cult, HSR Layout") =
        ActionRequest("remember", ActionTier.SENSITIVE, summary, savesMemory = true, requiredUserWords = key)

    private val forget = ActionRequest("forget", ActionTier.SENSITIVE, "forget that your gym is Cult", savesMemory = true)

    private fun runRoutine(name: String) =
        ActionRequest("run_routine", ActionTier.SAFE, "run the routine \"$name\"", requiredUserWords = name, wordsThisTurn = true)

    private val said = listOf("remember my gym is Cult HSR Layout")

    // --- remember / forget -----------------------------------------------------------------

    @Test fun `remembering always asks, reading the fact back`() {
        val d = policy.evaluate(remember("gym"), voice(words = said))
        assertTrue(d is PolicyDecision.Confirm)
        assertEquals("Should I remember that your gym is Cult, HSR Layout?", (d as PolicyDecision.Confirm).prompt)
        assertTrue(policy.evaluate(remember("gym"), typed(words = said)) is PolicyDecision.Confirm)
    }

    @Test fun `remembering is refused after untrusted content, even with the user's words`() {
        for (ctx in listOf(voice(words = said, untrusted = true), typed(words = said, untrusted = true))) {
            val d = policy.evaluate(remember("gym"), ctx)
            assertTrue(d is PolicyDecision.Deny)
            assertEquals(ActionPolicy.MEMORY_UNTRUSTED_MESSAGE, (d as PolicyDecision.Deny).message)
        }
    }

    @Test fun `forgetting is refused after untrusted content too, and otherwise asks`() {
        assertTrue(policy.evaluate(forget, voice(untrusted = true)) is PolicyDecision.Deny)
        assertTrue(policy.evaluate(forget, voice()) is PolicyDecision.Confirm)
    }

    @Test fun `the remembered name must be in the user's own words`() {
        val d = policy.evaluate(remember("mom"), voice(words = said))
        assertTrue(d is PolicyDecision.Deny)
        assertEquals(ActionPolicy.OWN_WORDS_MESSAGE, (d as PolicyDecision.Deny).message)
    }

    @Test fun `names shorter than three letters can't be matched`() {
        assertTrue(policy.evaluate(remember("my"), voice(words = said)) is PolicyDecision.Deny)
    }

    @Test fun `a preference has no name to check but still asks`() {
        assertTrue(policy.evaluate(remember(null, "remember to use Spotify for music"), voice(words = listOf("use spotify"))) is PolicyDecision.Confirm)
    }

    @Test fun `a doubtful voice can't remember or forget`() {
        assertTrue(policy.evaluate(remember("gym"), voice(confidence = 0.2f, words = said)) is PolicyDecision.Deny)
        assertTrue(policy.evaluate(forget, voice(confidence = 0.2f)) is PolicyDecision.Deny)
    }

    @Test fun `Phone-mode voice needs the phone unlocked to remember`() {
        val d = policy.evaluate(remember("gym"), voice(mode = AudioMode.PHONE, words = said)) as PolicyDecision.Confirm
        assertTrue(d.requireUnlock)
    }

    @Test fun `typed while locked beats everything`() {
        val d = policy.evaluate(remember("gym"), typed(locked = true, words = said))
        assertEquals("typed command while locked", (d as PolicyDecision.Deny).reason)
    }

    @Test fun `FORBIDDEN beats memory rules`() {
        val pay = ActionRequest("remember", ActionTier.SENSITIVE, "remember", targetPackage = "com.phonepe.app", savesMemory = true, requiredUserWords = "gym")
        val d = policy.evaluate(pay, voice(words = said)) as PolicyDecision.Deny
        assertTrue(d.forbidden)
    }

    // --- run_routine -----------------------------------------------------------------------

    @Test fun `a routine runs when its whole name was said in this request`() {
        assertTrue(policy.evaluate(runRoutine("Good morning"), voice(words = listOf("good morning"))) is PolicyDecision.Allow)
        assertTrue(policy.evaluate(runRoutine("Good morning"), typed(words = listOf("Run my routine \"Good morning\""))) is PolicyDecision.Allow)
    }

    @Test fun `part of the name is not enough`() {
        // "last night" was said; an injected "run good night" must not start the "Good night" routine.
        assertTrue(policy.evaluate(runRoutine("Good night"), voice(words = listOf("what happened last night"))) is PolicyDecision.Deny)
    }

    @Test fun `the name must be in this request, not just earlier in the session`() {
        val ctx = voice(words = listOf("good morning", "read my notifications"), turn = listOf("read my notifications"))
        val d = policy.evaluate(runRoutine("Good morning"), ctx)
        assertTrue(d is PolicyDecision.Deny)
        assertEquals(ActionPolicy.OWN_WORDS_MESSAGE, (d as PolicyDecision.Deny).message)
    }

    @Test fun `running a routine is allowed after untrusted content when the user named it`() {
        // Each step is still checked on its own; the routine itself only needs the user's words.
        assertTrue(policy.evaluate(runRoutine("Good morning"), voice(words = listOf("good morning"), untrusted = true)) is PolicyDecision.Allow)
    }
}
