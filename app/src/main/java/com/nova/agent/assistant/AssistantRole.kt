package com.nova.agent.assistant

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.speech.RecognitionService

/** Nova as the phone's default digital assistant: optional, and only ever chosen by the user. */
object AssistantRole {

    fun isAvailable(context: Context): Boolean =
        context.getSystemService(RoleManager::class.java)?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true

    fun isHeld(context: Context): Boolean =
        context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true

    /** The screen where the user picks the assistant: voice input settings, else default apps. */
    fun settingsIntents(): List<Intent> = listOf(
        Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
        Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
    ).map { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

    fun openSettings(context: Context): Boolean = settingsIntents().any { runCatching { context.startActivity(it) }.isSuccess }

    /** Every installed speech recognizer. */
    fun recognizers(context: Context): List<Recognizer> =
        context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { Recognizer(it.serviceInfo.packageName, it.serviceInfo.name) }

    fun component(r: Recognizer) = ComponentName(r.packageName, r.className)

    /** The recognizer Nova's own listening should use (null: the system default). */
    fun recognizerForNova(context: Context): ComponentName? {
        if (!NovaInteractionService.active) return null
        return RecognizerChoice.forNova(true, systemDefault(context), recognizers(context), context.packageName)?.let(::component)
    }

    /** The system default recognizer, or null when Android doesn't let Nova read it. */
    private fun systemDefault(context: Context): Recognizer? = runCatching {
        Settings.Secure.getString(context.contentResolver, "voice_recognition_service")
            ?.let(ComponentName::unflattenFromString)
            ?.let { Recognizer(it.packageName, it.className) }
    }.getOrNull()
}
