package com.nova.agent.input

import android.app.PendingIntent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.nova.agent.core.InputChannel

/**
 * Quick Settings tile. Tap = floating text input. Long-press = push-to-talk: Android opens the
 * activity that handles ACTION_QS_TILE_PREFERENCES, which is PushToTalkActivity (see manifest).
 */
class NovaTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_ACTIVE
            label = "Nova"
            subtitle = "Tap: type · Hold: talk"
            updateTile()
        }
    }

    override fun onClick() {
        val open = {
            val pending = PendingIntent.getActivity(
                this, 0, FloatingInputActivity.intent(this, InputChannel.QS_TILE_TEXT),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            startActivityAndCollapse(pending) // the Intent overload throws on targetSdk 34+
        }
        if (isLocked) unlockAndRun(open) else open()
    }
}
