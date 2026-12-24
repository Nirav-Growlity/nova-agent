package com.nova.agent.pipeline

import com.nova.agent.voice.stt.SpeechOdds
import com.nova.agent.voice.whisper.AudioFeatures
import java.util.Locale

/**
 * Notices, from the earphones' mic while Nova speaks, that the user has started talking.
 *
 * It answers in two steps: after about a quarter of a second of speech it says [Step.MAYBE], so Nova
 * can hold its tongue, and a moment later [Step.DECIDE] with [clip] to look at. If that didn't tell,
 * [lookAgain] waits for more of it. A cough or a passing voice that stops by itself ends in
 * [Step.FALSE_ALARM]. Pure logic on the mic thread.
 */
class TalkOver(private val odds: SpeechOdds, private val frameMs: Double = AudioFeatures.FRAME / 16.0) {
    enum class Step { NOTHING, MAYBE, DECIDE, FALSE_ALARM }

    private val kept = ArrayDeque<ShortArray>()
    private var room = AudioFeatures.SILENCE_DB
    private var frames = 0
    private var recent = 0L // one bit per frame, newest lowest: was it speech?
    private var suspecting = false
    private var voicedMs = 0.0
    private var quietMs = 0.0
    private var lookedMs = 0.0 // how much of voicedMs the last clip had
    private var looks = 0 // clips of this stretch of talk that weren't for Nova
    private var ignoring = false // someone else is talking: until they pause
    private var turnedDown = 0

    /** Someone seems to be starting to talk right now. */
    @Volatile var hearing = false
        private set

    fun offer(frame: ShortArray): Step = step(frame).also { hearing = !ignoring && (suspecting || inWindow() >= HEARING_FRAMES) }

    private fun inWindow() = java.lang.Long.bitCount(recent and WINDOW_MASK)

    private fun step(frame: ShortArray): Step {
        kept.addLast(frame)
        if (!suspecting && kept.size > LEAD_FRAMES) kept.removeFirst()
        val db = AudioFeatures.dbfs(frame)
        val speech = (odds.of(frame) ?: 0f) > VOICE && db > MIN_DB && (frames < ROOM_FRAMES || db > room + ABOVE_ROOM_DB)
        if (!speech) room = if (frames == 0) db else room + (db - room) * ROOM_FOLLOW
        frames++
        recent = (recent shl 1) or (if (speech) 1L else 0L)

        if (ignoring) {
            quietMs = if (speech) 0.0 else quietMs + frameMs
            if (quietMs >= PAUSE_MS) { ignoring = false; recent = 0L }
            return Step.NOTHING
        }
        if (!suspecting) {
            if (inWindow() < MAYBE_FRAMES) return Step.NOTHING
            suspecting = true
            // From a little before the first word: "wait," may have come a good while before the rest.
            val first = 64 - java.lang.Long.numberOfLeadingZeros(recent and ((1L shl kept.size) - 1))
            while (kept.size > first + RUN_UP_FRAMES) kept.removeFirst()
            voicedMs = inWindow() * frameMs
            quietMs = 0.0
            lookedMs = 0.0
            looks = 0
            // With people talking nearby Nova would stop at every sentence of theirs.
            return if (turnedDown < PATIENCE) Step.MAYBE else Step.NOTHING
        }
        if (speech) { voicedMs += frameMs; quietMs = 0.0 } else quietMs += frameMs
        val fresh = voicedMs - lookedMs
        return when {
            fresh >= DECIDE_MS || (quietMs >= WORD_END_MS && fresh >= if (looks == 0) WORD_MS else MORE_MS) -> {
                lookedMs = voicedMs
                Step.DECIDE
            }
            quietMs >= WORD_END_MS -> { if (looks > 0) turnedDown++; again(); Step.FALSE_ALARM }
            else -> Step.NOTHING
        }
    }

    /**
     * [clip] wasn't something for Nova, but its start alone may have been unclear, so the same talk is
     * looked at again once there is more of it. [since]: the frames that came after the clip. After
     * [MAX_LOOKS] it is someone else, and ignored until they pause.
     */
    fun lookAgain(since: List<ShortArray>): Step {
        if (++looks >= MAX_LOOKS) {
            turnedDown++
            again()
            quietMs = 0.0
            ignoring = true
        }
        var last = Step.NOTHING
        since.forEachIndexed { i, frame ->
            when (val step = offer(frame)) {
                Step.NOTHING -> Unit
                Step.DECIDE -> { kept.addAll(since.drop(i + 1)); return step }
                else -> last = step
            }
        }
        return last
    }

    /** Everything since just before the user started. */
    fun clip(): List<ShortArray> = kept.toList()

    /** It wasn't the user: start watching afresh. */
    fun again() {
        kept.clear()
        recent = 0L
        suspecting = false
    }

    companion object {
        private const val VOICE = 0.6f
        private const val MIN_DB = -55.0
        private const val ABOVE_ROOM_DB = 8.0
        private const val ROOM_FOLLOW = 0.1
        private const val ROOM_FRAMES = 8
        /** Speech in 7 of the last 10 frames (≈ 220 of 320 ms). */
        private const val MAYBE_FRAMES = 7
        private const val HEARING_FRAMES = 3
        private const val WINDOW_MASK = (1L shl 10) - 1
        /** Enough for a word or two to be recognised. */
        private const val DECIDE_MS = 600.0
        private const val WORD_MS = 250.0
        private const val WORD_END_MS = 300.0
        /** The rest of a sentence that was cut in two by the first look. */
        private const val MORE_MS = 100.0
        private const val MAX_LOOKS = 3
        private const val PAUSE_MS = 500.0
        /** After this many false alarms in one reply Nova listens on without pausing for them. */
        private const val PATIENCE = 2
        /** 1.5 s from before it was noticed, of which the quiet start is cut off. */
        private const val LEAD_FRAMES = 47
        private const val RUN_UP_FRAMES = 8

        /**
         * True if [heard] is just Nova's own voice coming back through the mic: most of its words are
         * among the ones being [spoken]. Errs towards "own voice", so an answer that only repeats
         * Nova's words waits until Nova has finished.
         */
        fun isEcho(heard: String, spoken: String): Boolean {
            val said = words(spoken)
            val mine = words(heard)
            if (mine.isEmpty()) return true
            return mine.count { w -> said.any { alike(w, it) } } >= mine.size * ECHO_SHARE
        }

        /** True if [heard] is word for word a piece of [spoken], for when a near miss must not count. */
        fun repeats(heard: String, spoken: String): Boolean {
            val mine = words(heard)
            return mine.isNotEmpty() && words(spoken).windowed(mine.size).any { it == mine }
        }

        fun wordCount(s: String) = words(s).size

        private const val ECHO_SHARE = 0.6

        private fun words(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N} ]"), " ").split(' ').filter { it.isNotEmpty() }

        /** The same word, or a piece of it, as at the edges of a short clip. */
        private fun alike(a: String, b: String) = a == b || (a.length >= 4 && b.length >= 4 && (a.startsWith(b.take(4)) || a.endsWith(b.takeLast(4))))
    }
}
