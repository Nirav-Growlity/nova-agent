package com.nova.agent.tools

import android.content.Context
import android.media.AudioManager
import android.view.KeyEvent
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier

/** Play / pause / next / previous for whatever is playing, as a headset button would. SAFE. */
class MediaControlTool(context: Context) : NovaTool {
    private val audio = context.getSystemService(AudioManager::class.java)

    override val name = "media_control"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(
        name,
        "Control the music or video that is already playing: play (resume), pause, next or previous track.",
        ToolSchema.enum("command", "What to do.", COMMANDS.keys.toList()),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val command = input.string("command")
        val key = COMMANDS[command]
            ?: return ToolPlan.Answer(ToolOutcome("command must be one of ${COMMANDS.keys}", isError = true))
        return ToolPlan.Action(ActionRequest(name, tier, "$command media"), cancelWindowAnnouncement = null) {
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            ToolOutcome("Sent $command to the media player. Reply with a word at most.")
        }
    }

    private companion object {
        val COMMANDS = linkedMapOf(
            "play" to KeyEvent.KEYCODE_MEDIA_PLAY,
            "pause" to KeyEvent.KEYCODE_MEDIA_PAUSE,
            "next" to KeyEvent.KEYCODE_MEDIA_NEXT,
            "previous" to KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        )
    }
}
