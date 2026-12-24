package com.ikykalok.notype.service

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import com.ikykalok.notype.MainActivity

/**
 * Quick Settings Tile: toggles Notype's Floating Overlay & hands-free dictation from the
 * Android notification shade. Opens MainActivity when permissions are missing.
 */
class DictationTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val hasOverlay = Settings.canDrawOverlays(this)

        if (!hasMic || !hasOverlay) {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = android.app.PendingIntent.getActivity(
                    this, 0, intent, android.app.PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
            return
        }

        if (FloatingOverlayService.isRunning) {
            FloatingOverlayService.stop(this)
        } else {
            FloatingOverlayService.start(this, toggleRecording = true)
        }
        refreshTileState()
    }

    private fun refreshTileState() {
        val tile = qsTile ?: return
        tile.state = if (FloatingOverlayService.isRunning) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Notype Dictation"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (FloatingOverlayService.isRunning) "Overlay active" else "Tap to start"
        }
        tile.updateTile()
    }
}
