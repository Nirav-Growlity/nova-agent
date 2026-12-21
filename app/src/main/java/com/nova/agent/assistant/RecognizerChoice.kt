package com.nova.agent.assistant

/** A RecognitionService component. */
data class Recognizer(val packageName: String, val className: String)

/**
 * Which speech recognizer to hand recognition to. While Nova is the default assistant, Android
 * makes Nova's own (proxy) RecognitionService the system's default recognizer, so the proxy must
 * forward to a real one, and never to itself. Pure, unit-tested.
 */
object RecognizerChoice {
    /** Google's recognizers first (the usual default before Nova), then any other, by package name. */
    private val preferred = listOf(
        "com.google.android.googlequicksearchbox",
        "com.google.android.as",
        "com.google.android.tts",
    )

    fun pick(available: List<Recognizer>, ownPackage: String): Recognizer? {
        val others = available.filter { it.packageName != ownPackage }
        return preferred.firstNotNullOfOrNull { p -> others.firstOrNull { it.packageName == p } }
            ?: others.sortedBy { it.packageName }.firstOrNull()
    }

    /**
     * The recognizer Nova's own listening should name explicitly, or null to use the system
     * default. Only needed while Nova is the assistant and the system default is Nova's proxy
     * (or can't be read), which would otherwise cost a hop through Nova. On Android 17 the
     * default stayed Google's after Nova took the role, so this is usually null.
     */
    fun forNova(isAssistant: Boolean, systemDefault: Recognizer?, available: List<Recognizer>, ownPackage: String): Recognizer? = when {
        !isAssistant -> null
        systemDefault != null && systemDefault.packageName != ownPackage -> null
        else -> pick(available, ownPackage)
    }
}
