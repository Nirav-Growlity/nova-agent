package com.nova.agent.service

import android.service.notification.NotificationListenerService

/**
 * Bound by Android once the user grants notification access. Nova doesn't react to incoming
 * notifications; it only reads the active ones when asked ("read my notifications").
 */
class NovaNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile var instance: NovaNotificationListener? = null
            private set
    }
}
