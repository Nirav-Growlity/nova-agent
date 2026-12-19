package com.nova.agent.pipeline

import com.nova.agent.policy.ActionPolicy
import com.nova.agent.voice.speaker.SpeakerCheck

/**
 * How sure Nova is about who is talking, for the whole conversation (command, follow-ups,
 * answers). Once Eagle has scored the speaker, each later check can only lower it (see
 * [SpeakerCheck.refinedBy]), and ActionPolicy reads the current value at the moment it decides.
 */
class SpeakerTrust(initial: SpeakerCheck) {
    var current: SpeakerCheck = initial
        private set

    /** Folds in a new check. Returns false (and leaves trust unchanged) if it was someone else. */
    fun refine(next: SpeakerCheck?): Boolean {
        val refined = current.refinedBy(next)
        if (!refined.accepted) return false
        current = refined
        return true
    }

    /**
     * Whether a spoken "yes" may confirm a SENSITIVE action. An unscored "yes" (usually too short
     * for Eagle) falls back to the conversation's trust, which ActionPolicy already accepted for
     * this action. A scored one must meet the same bar ActionPolicy uses.
     */
    fun acceptsSpokenYes(answer: SpeakerCheck?): Boolean {
        if (answer == null || !answer.scored) return true
        if (!answer.accepted) return false
        val whisper = answer.whisperProfile || current.whisperProfile
        val bar = if (whisper) ActionPolicy.WHISPER_CONFIDENCE else ActionPolicy.LOW_CONFIDENCE
        return answer.confidence >= bar
    }
}
