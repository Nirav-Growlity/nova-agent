package com.nova.agent.context

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.nova.agent.apps.InstalledApps
import com.nova.agent.policy.PaymentDenylist
import com.nova.agent.service.NovaNotificationListener

/** The notifications currently in the shade, through [NovaNotificationListener]. */
class NotificationsSource(private val context: Context, private val apps: InstalledApps) {
    private val component = ComponentName(context, NovaNotificationListener::class.java)

    fun isGranted(): Boolean =
        context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component)

    /** Settings page where the user turns on notification access for Nova. */
    fun settingsIntent(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString())

    /** Null when access is granted but Android hasn't connected the listener yet (asks it to). */
    fun current(): List<NotificationItem>? {
        val listener = NovaNotificationListener.instance
        if (listener == null) {
            NotificationListenerService.requestRebind(component)
            return null
        }
        val active = runCatching { listener.activeNotifications }.getOrNull() ?: return null
        return active.filter(::worthReading).mapNotNull(::toItem)
    }

    /** Payment and banking apps are off limits, and their alerts carry account details and codes. */
    private fun worthReading(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        return sbn.packageName != context.packageName &&
            !PaymentDenylist.isPaymentPackage(sbn.packageName) &&
            !sbn.isOngoing &&
            n.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_FOREGROUND_SERVICE) == 0 &&
            n.category != Notification.CATEGORY_TRANSPORT
    }

    private fun toItem(sbn: StatusBarNotification): NotificationItem? {
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n")
        val text = (lines ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return null
        return NotificationItem(
            packageName = sbn.packageName,
            appLabel = apps.label(sbn.packageName) ?: sbn.packageName,
            title = title,
            text = text,
            postedAtMs = sbn.postTime,
        )
    }
}
