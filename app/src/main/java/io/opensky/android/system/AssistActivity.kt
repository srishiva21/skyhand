package io.opensky.android.system

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.core.content.ContextCompat
import io.opensky.android.MainActivity
import io.opensky.android.core.OpenSkyEngine
import io.opensky.android.overlay.SkyOverlayService

/**
 * Hardware Assistant Summon Activity (`ACTION_ASSIST` / `ACTION_VOICE_COMMAND`):
 * Lets users set Opensky as their default Digital Assistant so holding the power button
 * or swiping from the bottom corner immediately summons the floating bar & starts listening
 * without leaving the current app (Android equivalent of desktop Ctrl+Space).
 */
class AssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val engine = OpenSkyEngine.getInstance(applicationContext)
        if (!engine.configStore.get().setupDone) {
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
            )
            finish()
            return
        }
        val overlayIntent = Intent(this, SkyOverlayService::class.java).apply {
            action = SkyOverlayService.ACTION_START
        }
        ContextCompat.startForegroundService(this, overlayIntent)
        if (engine.uiState.value.running) {
            engine.toggleMic()
        } else {
            engine.startSession(startListeningImmediately = true)
        }
        finish()
    }
}
