package com.mystx.app.service

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast

class OcrTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = if (Build.VERSION.SDK_INT >= 30 && AssistantService.isConnectedLive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }
    override fun onClick() {
        super.onClick()
        if (Build.VERSION.SDK_INT < 30 || !AssistantService.isConnectedLive) {
            Toast.makeText(this, "Enable Mystx accessibility on Android 11+ to use OCR", Toast.LENGTH_SHORT).show()
            return
        }
        if (isLocked) unlockAndRun { launchOcr() } else launchOcr()
    }
    @Suppress("DEPRECATION")
    private fun launchOcr() {
        val intent = Intent(this, OcrShortcutActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        } else startActivityAndCollapse(intent)
    }
}

/** No UI: finish before capture so the original foreground app remains visible. */
class OcrShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!AssistantService.requestOcrShortcut()) {
            Toast.makeText(this, "Enable Mystx accessibility first", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
