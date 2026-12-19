package com.nova.agent.exec

import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.nova.agent.core.quietly

/**
 * Opened by a full-screen-intent (or tapped) notification. It shows over the lock screen and
 * turns the screen on; being visible gives Nova the right to start the target activity.
 * On a secure lock screen it also asks the system to show the unlock prompt.
 */
class LaunchTrampolineActivity : Activity() {
    private var launched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        getSystemService(NotificationManager::class.java)
            .cancel(intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0))

        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard.isKeyguardLocked) {
            keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = launchTarget()
                override fun onDismissCancelled() = launchTarget()
                override fun onDismissError() = launchTarget()
            })
            // If the user never answers the unlock prompt (phone in a pocket), start the target
            // anyway so it is waiting behind the lock screen.
            Handler(Looper.getMainLooper()).postDelayed({ launchTarget() }, UNLOCK_WAIT_MS)
        } else {
            launchTarget()
        }
    }

    private fun launchTarget() {
        if (launched || isFinishing) return
        launched = true
        intent.getParcelableExtra(EXTRA_TARGET, Intent::class.java)?.let {
            quietly { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        finish()
    }

    companion object {
        const val EXTRA_TARGET = "com.nova.agent.extra.TARGET"
        const val EXTRA_NOTIFICATION_ID = "com.nova.agent.extra.NOTIFICATION_ID"
        private const val UNLOCK_WAIT_MS = 2_500L
    }
}
