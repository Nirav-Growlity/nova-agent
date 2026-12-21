package com.nova.agent.routines.triggers

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.nova.agent.graph
import com.nova.agent.ui.MainActivity

/**
 * The tap on "… is ready. Tap to run.". Not exported and not shown over the lock screen, so
 * Android asks for the unlock first. The notification's one-time token names the routine; it
 * works once, so tapping it again, reopening this from Recents or a recreate can't run it twice.
 * The routine then runs like Settings → Run now: by id, on the chat channel, every step through
 * ActionExecutor and its own confirmation. Chat opens so the user sees it.
 */
class RoutineTapActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        val token = intent.getStringExtra(EXTRA_TOKEN)
        if (savedInstanceState == null && !fromHistory && token != null) {
            val g = graph
            val id = g.readyTokens.claim(token)
            startActivity(
                Intent(this, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_OPEN_CHAT)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
            if (id != null) g.pipeline.runRoutineFromTrigger(id) { g.postRoutineReady(id) } else g.log.info("TRIGGER tap: notification expired or already used")
        }
        finish()
    }

    companion object {
        const val EXTRA_TOKEN = "com.nova.agent.extra.READY_TOKEN"
    }
}
