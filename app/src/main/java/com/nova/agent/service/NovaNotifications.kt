package com.nova.agent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import com.nova.agent.R
import com.nova.agent.exec.LaunchTrampolineActivity
import com.nova.agent.input.NotificationActionActivity
import com.nova.agent.pipeline.PendingPrompt
import com.nova.agent.pipeline.PipelineState
import com.nova.agent.reminders.Reminder
import com.nova.agent.reminders.Reminders
import com.nova.agent.routines.triggers.ReadyTokens
import com.nova.agent.routines.triggers.RoutineTapActivity
import com.nova.agent.routines.triggers.TriggerFire
import com.nova.agent.ui.MainActivity
import java.util.concurrent.atomic.AtomicInteger

data class StatusModel(
    val state: PipelineState,
    val modeLabel: String,
    val wakeStatus: String,
    val lastReply: String,
    val prompt: PendingPrompt?,
    val micAvailable: Boolean = true,
)

class NovaNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val launchIds = AtomicInteger(LAUNCH_ID_BASE)

    fun ensureChannels() {
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_STATUS, "Nova status", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Persistent notification while Nova listens. Reply inline to type a command."
                    setShowBadge(false)
                },
                NotificationChannel(CHANNEL_LAUNCH, "Open apps", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Used to open Maps or other apps when Android blocks launching from the background."
                },
                NotificationChannel(CHANNEL_ALERTS, "Nova alerts", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(CHANNEL_ROUTINES, "Routines", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "A routine's time or place came up. Tap to run it; nothing runs until you do."
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
                NotificationChannel(CHANNEL_REMINDERS, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "What you asked Nova to remind you of, at the time you chose. Also in quiet hours."
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
                // Quiet hours: the same notification with no sound and no heads-up.
                NotificationChannel(CHANNEL_ROUTINES_QUIET, "Routines in quiet hours", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Routine notifications during your quiet hours, without sound."
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
            )
        )
    }

    fun status(model: StatusModel): Notification {
        val title = "Nova · ${model.modeLabel} mode"
        val body = when {
            model.prompt != null -> model.prompt.text
            !model.micAvailable -> "Mic paused. Open Nova to resume listening."
            model.state.isBusy -> model.state.label
            model.lastReply.isNotBlank() -> model.lastReply
            else -> model.wakeStatus
        }
        val builder = Notification.Builder(context, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_nova)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText("$body\n${model.state.label}"))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(activityIntent(Intent(context, MainActivity::class.java), 1))

        // Android shows at most three actions, so the Type action makes way for Yes / No.
        when (val prompt = model.prompt) {
            is PendingPrompt.Confirm -> {
                builder.addAction(promptAction("Yes", NotificationActionActivity.ACTION_YES, 2, prompt.id, requireAuth = true))
                builder.addAction(promptAction("No", NotificationActionActivity.ACTION_NO, 3, prompt.id, requireAuth = false))
            }
            is PendingPrompt.CancelWindow -> {
                builder.addAction(promptAction("Cancel", NotificationActionActivity.ACTION_CANCEL, 4, prompt.id, requireAuth = false))
                builder.addAction(replyAction(isAnswer = false))
            }
            else -> builder.addAction(replyAction(prompt is PendingPrompt.Question))
        }
        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(context, R.drawable.ic_nova), "Stop",
                PendingIntent.getService(
                    context, 5, Intent(context, VoiceService::class.java).setAction(VoiceService.ACTION_STOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            ).build()
        )
        return builder.build()
    }

    fun update(model: StatusModel) = manager.notify(STATUS_ID, status(model))

    /**
     * Inline reply. The PendingIntent targets a translucent activity rather than a receiver:
     * the activity is visible while Nova works, which is what lets it open Maps afterwards
     * (receivers can't start activities on Android 12+). Authentication is required so a
     * command can't be typed from the lock screen without unlocking.
     */
    private fun replyAction(isAnswer: Boolean): Notification.Action {
        val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
            .setLabel(if (isAnswer) "Answer Nova" else "Tell Nova…")
            .build()
        val intent = Intent(context, NotificationActionActivity::class.java).setAction(NotificationActionActivity.ACTION_REPLY)
        val pending = PendingIntent.getActivity(
            context, 6, intent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT, // RemoteInput needs a mutable intent
        )
        return Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_nova), if (isAnswer) "Answer" else "Type", pending)
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .setAuthenticationRequired(true)
            .build()
    }

    private fun promptAction(label: String, action: String, requestCode: Int, promptId: Int, requireAuth: Boolean): Notification.Action {
        val intent = Intent(context, NotificationActionActivity::class.java)
            .setAction(action)
            .putExtra(NotificationActionActivity.EXTRA_PROMPT_ID, promptId)
        return Notification.Action.Builder(
            Icon.createWithResource(context, R.drawable.ic_nova), label,
            PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
        ).setAuthenticationRequired(requireAuth).build()
    }

    /** Opens [target] through the trampoline: full-screen when allowed, otherwise tap-to-open. */
    fun postLaunch(label: String, target: Intent, fullScreen: Boolean) {
        val id = launchIds.incrementAndGet()
        val trampoline = Intent(context, LaunchTrampolineActivity::class.java)
            .putExtra(LaunchTrampolineActivity.EXTRA_TARGET, target)
            .putExtra(LaunchTrampolineActivity.EXTRA_NOTIFICATION_ID, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY)
        val pending = PendingIntent.getActivity(context, id, trampoline, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = Notification.Builder(context, CHANNEL_LAUNCH)
            .setSmallIcon(R.drawable.ic_nova)
            .setContentTitle("Open $label")
            .setContentText("Tap to open $label")
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .setAutoCancel(true)
            .setTimeoutAfter(LAUNCH_TIMEOUT_MS)
            .setContentIntent(pending)
        if (fullScreen) builder.setFullScreenIntent(pending, true)
        manager.notify(id, builder.build())
    }

    /**
     * "… is ready. Tap to run." Hidden on the lock screen behind "A routine is ready" (the name can
     * say something about the user's day). No action buttons: the only way to run it is the tap,
     * which needs the phone unlocked. [silent] in quiet hours.
     */
    fun postRoutineReady(routineId: String, name: String, token: String, silent: Boolean) {
        val id = routineNotificationId(routineId)
        val tap = Intent(context, RoutineTapActivity::class.java)
            .putExtra(RoutineTapActivity.EXTRA_TOKEN, token)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        val pending = PendingIntent.getActivity(context, id, tap, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = TriggerFire.readyText(name)
        manager.notify(
            id,
            Notification.Builder(context, routineChannel(silent))
                .setSmallIcon(R.drawable.ic_nova)
                .setContentTitle(text)
                .setCategory(Notification.CATEGORY_REMINDER)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion(TriggerFire.PUBLIC_TITLE))
                .setAutoCancel(true)
                .setTimeoutAfter(ReadyTokens.EXPIRY_MS)
                .setContentIntent(pending)
                .build()
        )
    }

    /** Reminders would be seen: Nova may post, and the user hasn't switched the category off. */
    val canShowReminders: Boolean
        get() = manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL_REMINDERS)?.importance != NotificationManager.IMPORTANCE_NONE

    /**
     * Shows a due reminder; false when the user wouldn't see it. The text is hidden on the lock
     * screen. One notification per reminder, so showing it again doesn't add a second or ring twice.
     */
    fun postReminder(reminder: Reminder, late: Boolean): Boolean {
        if (!canShowReminders) return false
        val id = REMINDER_ID_BASE + (reminder.id.hashCode() and 0x0FFFFFFF)
        val at = Reminders.whenText(reminder.at, java.time.LocalDate.now())
        manager.notify(
            id,
            Notification.Builder(context, CHANNEL_REMINDERS)
                .setSmallIcon(R.drawable.ic_nova)
                .setContentTitle(reminder.text)
                .setContentText(if (late) "This was due $at" else "Reminder, $at")
                .setCategory(Notification.CATEGORY_REMINDER)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion("Reminder", CHANNEL_REMINDERS))
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setContentIntent(activityIntent(Intent(context, MainActivity::class.java), id))
                .build()
        )
        return true
    }

    /** What a routine's simple steps did on the trigger alone. Never spoken. */
    fun postRoutineRan(routineId: String, name: String, summary: String, silent: Boolean) {
        val id = routineNotificationId(routineId)
        manager.notify(
            id,
            Notification.Builder(context, routineChannel(silent))
                .setSmallIcon(R.drawable.ic_nova)
                .setContentTitle(TriggerFire.ranTitle(name))
                .setContentText(summary)
                .setStyle(Notification.BigTextStyle().bigText(summary))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion(TriggerFire.PUBLIC_RAN))
                .setAutoCancel(true)
                .setContentIntent(activityIntent(Intent(context, MainActivity::class.java), id))
                .build()
        )
    }

    private fun publicVersion(title: String, channel: String = CHANNEL_ROUTINES) = Notification.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_nova)
        .setContentTitle(title)
        .build()

    private fun routineChannel(silent: Boolean) = if (silent) CHANNEL_ROUTINES_QUIET else CHANNEL_ROUTINES

    private fun routineNotificationId(routineId: String) = ROUTINE_ID_BASE + (routineId.hashCode() and 0x0FFFFFFF)

    fun postMicNeedsRestart() {
        manager.notify(
            RESTART_ID,
            Notification.Builder(context, CHANNEL_ALERTS)
                .setSmallIcon(R.drawable.ic_nova)
                .setContentTitle("Nova stopped listening")
                .setContentText("Android needs Nova on screen to restart the mic. Tap to resume.")
                .setAutoCancel(true)
                .setContentIntent(activityIntent(Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_START_LISTENING), 7))
                .build()
        )
    }

    fun cancelRestart() = manager.cancel(RESTART_ID)

    private fun activityIntent(intent: Intent, requestCode: Int) =
        PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    companion object {
        const val CHANNEL_STATUS = "nova_status"
        const val CHANNEL_LAUNCH = "nova_launch"
        const val CHANNEL_ALERTS = "nova_alerts"
        const val CHANNEL_ROUTINES = "nova_routines"
        const val CHANNEL_ROUTINES_QUIET = "nova_routines_quiet"
        const val CHANNEL_REMINDERS = "nova_reminders"
        const val STATUS_ID = 1
        const val RESTART_ID = 2
        const val KEY_TEXT_REPLY = "nova_text_reply"
        private const val LAUNCH_ID_BASE = 1000
        private const val ROUTINE_ID_BASE = 100_000
        /** Above every routine ID (100,000 plus 28 bits). */
        private const val REMINDER_ID_BASE = 300_000_000
        private const val LAUNCH_TIMEOUT_MS = 60_000L
    }
}
