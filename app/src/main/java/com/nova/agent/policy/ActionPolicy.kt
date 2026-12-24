package com.nova.agent.policy

import com.nova.agent.audio.AudioMode
import com.nova.agent.core.Fuzzy

/**
 * The single gate every action passes through, whatever the channel. The rules are code, not
 * prompt text: even if Claude is talked into a payment step, this class refuses it.
 *
 * Order matters:
 *  1. FORBIDDEN checks (payment apps, payment buttons, secret fields, and for screen actions
 *     permission/installer/system screens) win over everything.
 *  2. Typed commands need an unlocked phone.
 *  3. Learning a correction needs the user's own words and no untrusted text in the session.
 *     Saving or deleting memory (M6) needs no untrusted text in the session; a remembered name and
 *     a routine's name must be the user's own words (a routine's, in this very request).
 *  4. Escalation to SENSITIVE: a control that sends, deletes, books and the like (e.g. a "Send"
 *     button), a change in system Settings, or personal content read out by voice through the
 *     phone speaker. Looking around (opening a page, searching, going back) never asks.
 *  5. Voice that might not be the owner (low speaker confidence, whispers) is limited to SAFE,
 *     and can't have personal content read or teach names either.
 *  6. SENSITIVE needs confirmation, plus an unlocked phone in Phone mode or when the voice
 *     command itself wasn't checked (Direct recognizer mode, or voice check off).
 *  7. A SAFE action that asked for it ([ActionRequest.confirmIfUntrusted]) is confirmed once
 *     untrusted text is in the session; a web search ([ActionRequest.sendsToWeb]) once private text is.
 *
 * A routine trigger running on its own (M7, [PolicyContext.unattended]) is not the user: after the
 * FORBIDDEN checks, anything but a plain SAFE action is refused, never asked (see [unattendedRefusal]).
 */
class ActionPolicy(
    private val lowConfidenceThreshold: Float = LOW_CONFIDENCE,
    private val whisperConfidenceThreshold: Float = WHISPER_CONFIDENCE,
) {

    fun evaluate(request: ActionRequest, context: PolicyContext): PolicyDecision {
        forbiddenReason(request)?.let { return it }

        if (context.unattended) unattendedRefusal(request, context)?.let { return it }

        if (context.channel.isText && context.deviceLocked) {
            return PolicyDecision.Deny(
                message = "Unlock your phone first, then send that again.",
                reason = "typed command while locked",
                forbidden = false,
            )
        }

        request.learnsFrom?.let { heard -> learningRefusal(heard, context)?.let { return it } }
        memoryRefusal(request, context)?.let { return it }

        val escalated = request.irreversible ?: request.uiTexts.any(PaymentDenylist::isSensitiveUiText)
        val inSettings = request.drivesScreen && request.changesSettings && PaymentDenylist.isSystemSettingsPackage(request.targetPackage)
        // Before the confidence check, so a doubtful voice can't have messages read out loud either.
        val readAloud = request.readsPersonalContent && request.asksBeforeReadingAloud &&
            context.channel.isVoice && context.audioMode == AudioMode.PHONE
        val tier = if ((escalated || inSettings || readAloud) && request.declaredTier == ActionTier.SAFE) ActionTier.SENSITIVE else request.declaredTier

        // Reading personal content and learning names are SAFE but still need a voice that is
        // probably the owner's: a locked-phone push-to-talk or a stranger gets neither.
        val needsOwner = tier != ActionTier.SAFE || request.readsPersonalContent || request.learnsFrom != null || request.savesMemory
        if (context.channel.isVoice && needsOwner) {
            val lowConfidence = context.speakerConfidence < lowConfidenceThreshold
            val unsureWhisper = context.whisper && context.speakerConfidence < whisperConfidenceThreshold
            if (lowConfidence || unsureWhisper) {
                return PolicyDecision.Deny(
                    message = "I couldn't confirm it's you, so I can only do simple things right now.",
                    reason = "voice confidence %.2f%s is too low for %s".format(
                        context.speakerConfidence, if (context.whisper) " (whisper)" else "", tier
                    ),
                    forbidden = false,
                )
            }
        }

        return when (tier) {
            ActionTier.SAFE -> when {
                request.confirmIfUntrusted && context.untrustedContentSeen ->
                    PolicyDecision.Confirm("Should I ${request.summary}?", requireUnlock = false, reason = "SAFE, but untrusted content in this session")
                request.sendsToWeb && context.personalContentSeen ->
                    PolicyDecision.Confirm("Should I ${request.summary}?", requireUnlock = false, reason = "SAFE, but private content in this session")
                else -> PolicyDecision.Allow(reason = "SAFE")
            }
            ActionTier.SENSITIVE -> {
                val unchecked = context.channel.isVoice && context.commandUnverified
                PolicyDecision.Confirm(
                    prompt = request.question ?: "Should I ${request.summary}?",
                    requireUnlock = context.audioMode == AudioMode.PHONE || unchecked,
                    reason = when {
                        escalated -> "SENSITIVE (irreversible UI action)"
                        inSettings -> "SENSITIVE (changing system settings)"
                        readAloud -> "SENSITIVE (personal content aloud in Phone mode)"
                        unchecked -> "SENSITIVE (voice command not checked: needs unlock)"
                        else -> "SENSITIVE"
                    },
                    unlockHint = if (unchecked && context.audioMode != AudioMode.PHONE) {
                        PolicyDecision.Confirm.HANDS_FREE_HINT
                    } else {
                        PolicyDecision.Confirm.UNLOCK_HINT
                    },
                )
            }
            ActionTier.FORBIDDEN -> PolicyDecision.Deny(PAYMENT_MESSAGE, "declared FORBIDDEN", forbidden = true)
        }
    }

    /**
     * Nobody can confirm, unlock or answer, so only what the user would get without being asked is
     * allowed: SAFE after escalation (a "Send" button makes a tap SENSITIVE), nothing personal read
     * out, no screen driving, no memory, no learning, nothing that needs the user's own words; and
     * only on an unlocked phone (nothing happens behind the lock screen) outside quiet hours.
     */
    private fun unattendedRefusal(request: ActionRequest, context: PolicyContext): PolicyDecision.Deny? {
        val why = when {
            context.deviceLocked -> "phone locked"
            context.quietHours -> "quiet hours"
            request.declaredTier != ActionTier.SAFE -> "${request.declaredTier} needs the user"
            request.uiTexts.any(PaymentDenylist::isSensitiveUiText) -> "irreversible UI action needs the user"
            request.readsPersonalContent -> "personal content needs the user"
            request.drivesScreen -> "screen actions need the user"
            request.savesMemory || request.learnsFrom != null -> "memory needs the user"
            request.requiredUserWords != null -> "needs the user's own words"
            request.sendsToWeb -> "a web search needs the user"
            else -> return null
        }
        return PolicyDecision.Deny(UNATTENDED_MESSAGE, "routine trigger, nobody there: $why", forbidden = false)
    }

    /**
     * A learned correction changes who later commands reach, so it must come from the user:
     * the misheard text has to be something they said, and no notification or app text (which
     * could say "remember that Mom means Rahul") may be in the conversation.
     */
    private fun learningRefusal(heard: String, context: PolicyContext): PolicyDecision.Deny? {
        if (context.untrustedContentSeen) {
            return PolicyDecision.Deny(
                message = "I won't learn names right after reading messages or the web. Ask me again in a few minutes.",
                reason = "untrusted content in this session",
                forbidden = false,
            )
        }
        if (context.userWords.none { saidAsWholeWords(heard, it) }) {
            return PolicyDecision.Deny(
                message = "I can only learn a name you said yourself.",
                reason = "\"$heard\" is not in the user's own words",
                forbidden = false,
            )
        }
        return null
    }

    /**
     * Memory changes what later requests do ("call my boss" reaches whoever is remembered), and a
     * routine runs several actions, so neither may be triggered by text the user didn't write.
     */
    private fun memoryRefusal(request: ActionRequest, context: PolicyContext): PolicyDecision.Deny? {
        if (request.savesMemory && context.untrustedContentSeen) {
            return PolicyDecision.Deny(MEMORY_UNTRUSTED_MESSAGE, "untrusted content in this session", forbidden = false)
        }
        val required = request.requiredUserWords ?: return null
        val pool = if (request.wordsThisTurn) context.turnWords else context.userWords
        if (pool.none { saidAsWholeWords(required, it) }) {
            return PolicyDecision.Deny(
                OWN_WORDS_MESSAGE,
                "\"$required\" is not in the user's own words${if (request.wordsThisTurn) " in this request" else ""}",
                forbidden = false,
            )
        }
        return null
    }

    /**
     * [heard] is one or more whole words of [said], ignoring spacing ("shooty" matches "call shoo
     * tea"), and long enough to mean something. A fragment ("a", "ru" inside "Ruchi") doesn't count,
     * or one correction could take over a common word.
     */
    private fun saidAsWholeWords(heard: String, said: String): Boolean {
        val target = Fuzzy.compact(heard)
        if (target.length < MIN_LEARNED_LENGTH) return false
        val words = Fuzzy.words(said)
        for (start in words.indices) {
            val joined = StringBuilder()
            for (word in words.subList(start, words.size)) {
                joined.append(Fuzzy.compact(word))
                if (joined.length >= target.length) break
            }
            if (joined.toString() == target) return true
        }
        return false
    }

    /** The refusal when the action is FORBIDDEN, else null. */
    private fun forbiddenReason(request: ActionRequest): PolicyDecision.Deny? {
        fun deny(message: String, reason: String) = PolicyDecision.Deny(message, reason, forbidden = true)
        if (request.declaredTier == ActionTier.FORBIDDEN) return deny(PAYMENT_MESSAGE, "declared FORBIDDEN")
        if (PaymentDenylist.isPaymentPackage(request.targetPackage)) {
            return deny(PAYMENT_MESSAGE, "payment/banking app package ${request.targetPackage}")
        }
        if (PaymentDenylist.isPaymentAppLabel(request.targetAppLabel)) {
            return deny(PAYMENT_MESSAGE, "payment/banking app \"${request.targetAppLabel}\"")
        }
        if (request.drivesScreen && PaymentDenylist.isGuardedSystemPackage(request.targetPackage)) {
            return deny(SYSTEM_SCREEN_MESSAGE, "system screen ${request.targetPackage}")
        }
        if (request.isPasswordField) return deny(SECRET_FIELD_MESSAGE, "password field")
        request.fieldHints.firstOrNull(PaymentDenylist::isSecretField)?.let {
            return deny(SECRET_FIELD_MESSAGE, "secret field \"$it\"")
        }
        // Last, because it is the only refusal a task may outlive (see [PolicyDecision.Deny.nearby]).
        val own = request.ownTexts ?: request.uiTexts
        own.firstOrNull(PaymentDenylist::isPaymentUiText)?.let { return deny(PAYMENT_MESSAGE, "payment UI element \"$it\"") }
        request.uiTexts.firstOrNull(PaymentDenylist::isPaymentUiText)?.let {
            return deny(PAYMENT_MESSAGE, "payment words next to it: \"$it\"").copy(nearby = true)
        }
        return null
    }

    companion object {
        const val LOW_CONFIDENCE = 0.5f
        const val WHISPER_CONFIDENCE = 0.8f
        /** Shortest misheard text (letters and digits) Nova will learn. */
        const val MIN_LEARNED_LENGTH = 3
        const val PAYMENT_MESSAGE = "That's a payment step, over to you."
        const val SECRET_FIELD_MESSAGE = "That's a password or code field, over to you."
        const val SYSTEM_SCREEN_MESSAGE = "That's a permission or system screen, over to you."
        const val MEMORY_UNTRUSTED_MESSAGE =
            "I won't remember, forget or save routines right after reading messages, the web or another app's screen. Ask me again in a few minutes."
        const val OWN_WORDS_MESSAGE = "I can only do that for something you said yourself."
        const val UNATTENDED_MESSAGE = "That step needs you, so it didn't run on its own."
    }
}
