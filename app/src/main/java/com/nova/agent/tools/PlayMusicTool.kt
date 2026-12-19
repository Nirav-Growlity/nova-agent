package com.nova.agent.tools

import android.app.SearchManager
import android.content.Intent
import android.provider.MediaStore
import com.nova.agent.apps.InstalledApps
import com.nova.agent.exec.ActivityLauncher
import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier

/** Plays a song, artist, album or playlist via MEDIA_PLAY_FROM_SEARCH in a music app. SAFE. */
class PlayMusicTool(
    private val apps: InstalledApps,
    private val launcher: ActivityLauncher,
) : NovaTool {
    override val name = "play_music"
    override val tier = ActionTier.SAFE

    override val definition = ToolSchema.tool(
        name,
        "Play music in a music app: a song, artist, album, playlist or mood. Use 'any' for the app " +
            "unless the user named one.",
        ToolSchema.string("query", "What to play, e.g. 'Kesariya Arijit Singh', 'lofi playlist', 'AR Rahman'."),
        ToolSchema.enum("app", "Music app the user asked for, or any.", listOf("any") + MusicApp.entries.map { it.key }),
    )

    override suspend fun plan(input: ToolInput): ToolPlan {
        val query = input.string("query")
            ?: return ToolPlan.Answer(ToolOutcome("query is empty; ask the user what to play", isError = true))
        val search = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .putExtra(SearchManager.QUERY, query)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
        val handlers = apps.handlers(search)
        val wanted = MusicApp.entries.firstOrNull { it.key == input.string("app") }
        val pkg = MusicApp.pick(wanted, handlers)
            ?: return ToolPlan.Answer(
                ToolOutcome(
                    if (wanted != null) "${wanted.label} isn't installed or can't play by search. Tell the user."
                    else "No installed music app can play by search. Tell the user.",
                    isError = true,
                )
            )
        val label = MusicApp.entries.firstOrNull { it.packageName == pkg }?.label ?: apps.label(pkg) ?: "music app"
        val request = ActionRequest(name, tier, "play $query in $label", targetPackage = pkg, targetAppLabel = label)
        return ToolPlan.Action(request, cancelWindowAnnouncement = null) {
            val result = launcher.launch(search.setPackage(pkg), label)
            ToolOutcome(result.describeFor("Playing $query in $label"), isError = !result.started && !result.needsUserTap)
        }
    }
}

/** Music apps Nova knows by name, in the order it prefers them. */
enum class MusicApp(val key: String, val label: String, val packageName: String) {
    YOUTUBE_MUSIC("youtube_music", "YouTube Music", "com.google.android.apps.youtube.music"),
    SPOTIFY("spotify", "Spotify", "com.spotify.music"),
    JIOSAAVN("jiosaavn", "JioSaavn", "com.jio.media.jiobeats"),
    GAANA("gaana", "Gaana", "com.gaana"),
    AMAZON_MUSIC("amazon_music", "Amazon Music", "com.amazon.mp3");

    companion object {
        /**
         * The app the user named if it can play by search, else the first known app that can,
         * else any other app that can. Null when the named app can't, or nothing can. Pure, unit-tested.
         */
        fun pick(wanted: MusicApp?, handlers: Set<String>): String? {
            if (wanted != null) return wanted.packageName.takeIf { it in handlers }
            return entries.firstOrNull { it.packageName in handlers }?.packageName ?: handlers.sorted().firstOrNull()
        }
    }
}
