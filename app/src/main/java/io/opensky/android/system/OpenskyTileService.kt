package io.opensky.android.system

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import io.opensky.android.MainActivity
import io.opensky.android.R
import io.opensky.android.capture.ScreenCaptureService
import io.opensky.android.core.OpenSkyEngine
import io.opensky.android.overlay.SkyOverlayService

/**
 * Android Quick Settings Tile: pull down the shade and tap Skyhand once to start or stop
 * voice + floating bar from anywhere on the phone.
 */
class OpenskyTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val engine = OpenSkyEngine.getInstance(applicationContext)
        if (!engine.configStore.get().setupDone) {
            launchMainAndCollapse()
            return
        }
        if (engine.uiState.value.running) {
            engine.stopSession()
            stopService(Intent(this, ScreenCaptureService::class.java))
            stopService(Intent(this, SkyOverlayService::class.java))
        } else {
            val overlayIntent = Intent(this, SkyOverlayService::class.java).apply {
                action = SkyOverlayService.ACTION_START
                putExtra(SkyOverlayService.EXTRA_START_SESSION, true)
                putExtra(SkyOverlayService.EXTRA_START_LISTENING, true)
            }
            try {
                ContextCompat.startForegroundService(this, overlayIntent)
            } catch (_: Exception) {
                launchMainAndCollapse()
                return
            }
        }
        refreshTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun launchMainAndCollapse() {
        val openMain = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                42,
                openMain,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(openMain)
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val st = OpenSkyEngine.getInstance(applicationContext).uiState.value
        tile.state = if (st.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.app_name)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(
                when {
                    st.running && st.micActive -> R.string.tile_subtitle_listening
                    st.running -> R.string.pill_ready
                    else -> R.string.tile_subtitle_start
                }
            )
        }
        tile.updateTile()
    }
}
