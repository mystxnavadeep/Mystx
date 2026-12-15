package com.mystx.app.service

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.annotation.RequiresApi
import com.mystx.app.R
import com.mystx.app.manager.AccessGateManager

/**
 * Invisible zero-UI trampoline activity used strictly to collapse the Android Quick Settings
 * panel cleanly on API 34+ without launching MainActivity or opening a keyboard.
 */
class MystxTileTrampolineActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!AccessGateManager.hasAiAccess(applicationContext)) {
            Toast.makeText(applicationContext, "Watch 1 ad to unlock Mystx for 6 hours", Toast.LENGTH_SHORT).show()
            AccessGateManager.launchUnlockPrompt(applicationContext)
        } else if (!AssistantService.isConnectedLive) {
            Toast.makeText(
                applicationContext,
                "Enable Mystx Accessibility Service to use Super Lens OCR",
                Toast.LENGTH_LONG
            ).show()
        } else {
            Handler(Looper.getMainLooper()).postDelayed({
                AssistantService.requestOcrFromShortcut(LensMode.EXTRACT_OCR)
            }, 340L)
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}

/**
 * Mystx OCR Quick Settings Tile — Keyboard-Free, No Main App Launch.
 *
 * Strictly opens Super Lens OCR directly after collapsing the notification panel.
 * Never opens general AI commands or Vault.
 */
@RequiresApi(Build.VERSION_CODES.N)
class MystxOcrTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            label = getString(R.string.tile_ocr_label)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                subtitle = if (AssistantService.isConnectedLive) {
                    getString(R.string.tile_ocr_subtitle)
                } else {
                    "Service off"
                }
            }
            state = if (AssistantService.isConnectedLive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MystxTileTrampolineActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                4041,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
