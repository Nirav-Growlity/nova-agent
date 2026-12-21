package com.nova.agent.exec

import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.nova.agent.core.quietly
import com.nova.agent.graph

/**
 * Opened by a full-screen-intent (or tapped) notification. It shows over the lock screen and
 * turns the screen on; being visible gives Nova the right to start the target activity.
 * On a secure lock screen it also asks the system to show the unlock prompt.
 *
 * Started directly by the ASSISTANT and OVERLAY paths (M7) with a one-time [EXTRA_ACK] id: it claims
 * the id once it is resumed (really on screen), and only then starts the target. A claim that
 * comes too late (the launcher already moved on to the next path) finishes without launching.
 */
class LaunchTrampolineActivity : Activity() {
    private var launched = false
    private val ackId: Long get() = intent.getLongExtra(EXTRA_ACK, NO_ACK)

    override fun onResume() {
        super.onResume()
        if (ackId == NO_ACK || launched || isFinishing) return
        // Locked since the launcher looked: the target would be blocked behind the keyguard, so don't
        // claim; the ack times out and the launcher uses the next path (full-screen or tap).
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) { launched = true; finish(); return }
        if (graph.launchAcks.claim(ackId)) launchTarget() else { launched = true; finish() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        // Acked starts (phone unlocked) launch from onResume.
        if (ackId != NO_ACK) return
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
        const val EXTRA_ACK = "com.nova.agent.extra.LAUNCH_ACK"
        private const val NO_ACK = -1L
        private const val UNLOCK_WAIT_MS = 2_500L
    }
}
