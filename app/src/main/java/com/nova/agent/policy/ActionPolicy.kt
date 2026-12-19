package com.nova.agent.policy

import com.nova.agent.audio.AudioMode

/**
 * The single gate every action passes through, whatever the channel. The rules are code, not
 * prompt text: even if Claude is talked into a payment step, this class refuses it.
 *
 * Order matters:
 *  1. FORBIDDEN checks (payment apps, payment buttons, secret fields) win over everything.
 *  2. Typed commands need an unlocked phone.
 *  3. UI text can escalate a SAFE action to SENSITIVE (e.g. a "Send" button).
 *  4. Voice that might not be the owner (low speaker confidence, whispers) is limited to SAFE.
 *  5. SENSITIVE needs confirmation, plus an unlocked phone in Phone mode.
 */
class ActionPolicy(
    private val lowConfidenceThreshold: Float = LOW_CONFIDENCE,
    private val whisperConfidenceThreshold: Float = WHISPER_CONFIDENCE,
) {

    fun evaluate(request: ActionRequest, context: PolicyContext): PolicyDecision {
        forbiddenReason(request)?.let { (message, reason) ->
            return PolicyDecision.Deny(message, reason, forbidden = true)
        }

        if (context.channel.isText && context.deviceLocked) {
            return PolicyDecision.Deny(
                message = "Unlock your phone first, then send that again.",
                reason = "typed command while locked",
                forbidden = false,
            )
        }

        val escalated = request.uiTexts.any(PaymentDenylist::isSensitiveUiText)
        val tier = if (escalated && request.declaredTier == ActionTier.SAFE) ActionTier.SENSITIVE else request.declaredTier

        if (context.channel.isVoice && tier != ActionTier.SAFE) {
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
            ActionTier.SAFE -> PolicyDecision.Allow(reason = "SAFE")
            ActionTier.SENSITIVE -> PolicyDecision.Confirm(
                prompt = "Should I ${request.summary}?",
                requireUnlock = context.audioMode == AudioMode.PHONE,
                reason = if (escalated) "SENSITIVE (irreversible UI action)" else "SENSITIVE",
            )
            ActionTier.FORBIDDEN -> PolicyDecision.Deny(PAYMENT_MESSAGE, "declared FORBIDDEN", forbidden = true)
        }
    }

    /** Returns (message, reason) when the action is FORBIDDEN, else null. */
    private fun forbiddenReason(request: ActionRequest): Pair<String, String>? {
        if (request.declaredTier == ActionTier.FORBIDDEN) return PAYMENT_MESSAGE to "declared FORBIDDEN"
        if (PaymentDenylist.isPaymentPackage(request.targetPackage)) {
            return PAYMENT_MESSAGE to "payment/banking app package ${request.targetPackage}"
        }
        if (PaymentDenylist.isPaymentAppLabel(request.targetAppLabel)) {
            return PAYMENT_MESSAGE to "payment/banking app \"${request.targetAppLabel}\""
        }
        request.uiTexts.firstOrNull(PaymentDenylist::isPaymentUiText)?.let {
            return PAYMENT_MESSAGE to "payment UI element \"$it\""
        }
        if (request.isPasswordField) return SECRET_FIELD_MESSAGE to "password field"
        request.fieldHints.firstOrNull(PaymentDenylist::isSecretField)?.let {
            return SECRET_FIELD_MESSAGE to "secret field \"$it\""
        }
        return null
    }

    companion object {
        const val LOW_CONFIDENCE = 0.5f
        const val WHISPER_CONFIDENCE = 0.8f
        const val PAYMENT_MESSAGE = "That's a payment step, over to you."
        const val SECRET_FIELD_MESSAGE = "That's a password or code field, over to you."
    }
}
