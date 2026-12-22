package com.nova.agent.pipeline

import com.nova.agent.policy.ActionPolicy
import com.nova.agent.voice.speaker.SpeakerCheck

/**
 * How sure Nova is about who is talking, for the whole conversation (command, follow-ups,
 * answers). Once the voice check has scored the speaker, each later check can only lower it (see
 * [SpeakerCheck.refinedBy]), and ActionPolicy reads the current value at the moment it decides.
 */
class SpeakerTrust(initial: SpeakerCheck) {
    var current: SpeakerCheck = initial
        private set

    /**
     * The voice check scored and accepted something the user said after the trigger (command, follow-up or
     * answer). Without that (Direct recognizer mode), only the wake word was checked, and
     * ActionPolicy asks for an unlocked phone before SENSITIVE actions. A checked follow-up or
     * answer counts too, even if the command itself wasn't: the owner is evidently there.
     */
    var commandChecked = false
        private set

    fun noteUtterance(check: SpeakerCheck?) {
        if (check?.scored == true) commandChecked = true
    }

    /** Folds in a new check. Returns false (and leaves trust unchanged) if it was someone else. */
    fun refine(next: SpeakerCheck?): Boolean {
        val refined = current.refinedBy(next)
        if (!refined.accepted) return false
        current = refined
        return true
    }

    /**
     * The request was whispered. A whisper whose speaker nobody actually checked (voice check
     * off, no voiceprints) counts as unverified, so ActionPolicy keeps it to SAFE actions.
     * Scored checks and trusted triggers (unlocked push-to-talk) are left alone.
     */
    fun markWhisper() {
        if (current.assumed) current = SpeakerCheck.unverified("${current.engine}; whisper, no voiceprint to check")
    }

    /**
     * Whether a spoken "yes" may confirm a SENSITIVE action. An unscored "yes" (usually too short
     * for the voice check) falls back to the conversation's trust, which ActionPolicy already accepted for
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
