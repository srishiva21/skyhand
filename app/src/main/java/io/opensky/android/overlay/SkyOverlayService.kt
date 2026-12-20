package io.opensky.android.overlay

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.opensky.android.MainActivity
import io.opensky.android.R
import io.opensky.android.capture.ScreenCaptureService
import io.opensky.android.controls.ApprovalOutcome
import io.opensky.android.controls.ApprovalProposal
import io.opensky.android.controls.FrameDiffer
import io.opensky.android.core.BarMode
import io.opensky.android.core.EngineUiState
import io.opensky.android.core.OpenSkyEngine
import io.opensky.android.core.OverlayBridge
import io.opensky.android.core.VisualOverlayCommand
import io.opensky.android.providers.ProviderId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground overlay host service managing the FloatingPillView, PointerOverlay, ApprovalOverlay,
 * and automatic 3-minute idle WakeLock/Wi-Fi lock release for all-day battery safety.
 */
class SkyOverlayService : Service(), OverlayBridge {
    companion object {
        const val ACTION_START = "io.opensky.android.action.START_OVERLAY"
        const val ACTION_STOP = "io.opensky.android.action.STOP_OVERLAY"
        private const val NOTIFICATION_ID = 23
        private const val WAKELOCK_RENEW_MS = 45 * 60 * 1000L
        const val IDLE_LOCK_RELEASE_MS = 3 * 60 * 1000L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var windowManager: WindowManager? = null
    private var pillView: FloatingPillView? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLockJob: Job? = null
    private var idleLockReleaseJob: Job? = null
    private var stateObserverJob: Job? = null
    private var pointerOverlay: PointerOverlay? = null
    private var approvalOverlay: ApprovalOverlay? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            OpenSkyEngine.getInstance(applicationContext).stopSession()
            stopService(Intent(this, ScreenCaptureService::class.java))
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundNotification()
        acquireAndScheduleLocks()

        if (pointerOverlay == null) pointerOverlay = PointerOverlay(this)
        if (approvalOverlay == null) approvalOverlay = ApprovalOverlay(this)

        attachOverlayIfPermitted()
        OpenSkyEngine.getInstance(applicationContext).attachOverlayBridge(this)
        observeEngineState()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        OpenSkyEngine.getInstance(applicationContext).stopSession()
        stopSelf()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        pillView?.clampToScreen()
    }

    private fun startForegroundNotification() {
        val channelId = "skyhand_live_agent"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channelId, getString(R.string.notif_active_title), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openAppIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, SkyOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = Notification.Builder(this, channelId)
            .setContentTitle(getString(R.string.notif_active_title))
            .setContentText(getString(R.string.notif_active_body))
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openAppIntent)
            .addAction(Notification.Action.Builder(null, getString(R.string.btn_close), stopIntent).build())
            .setOngoing(true)
            .build()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        val withMic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else fgsType

        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, withMic)
        } catch (_: SecurityException) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        }
    }

    private fun acquireAndScheduleLocks() {
        acquireLocksOnce()
        wakeLockJob?.cancel()
        wakeLockJob = serviceScope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(WAKELOCK_RENEW_MS)
                val st = OpenSkyEngine.getInstance(applicationContext).uiState.value
                if (isSessionActivelyWorking(st)) acquireLocksOnce()
            }
        }
    }

    private fun isSessionActivelyWorking(st: EngineUiState): Boolean =
        st.micActive || st.mode == BarMode.WORKING || st.mode == BarMode.CONNECTING || st.mode == BarMode.ASKING

    private fun needsWifiLock(): Boolean =
        OpenSkyEngine.getInstance(applicationContext).configStore.get().provider != ProviderId.LOCAL_ONLY

    private fun updateLockPowerPolicy(st: EngineUiState) {
        if (isSessionActivelyWorking(st)) {
            idleLockReleaseJob?.cancel()
            idleLockReleaseJob = null
            val needWifi = needsWifiLock()
            if (wakeLock?.isHeld != true || (needWifi && wifiLock?.isHeld != true)) {
                acquireLocksOnce()
            } else if (!needWifi && wifiLock?.isHeld == true) {
                try { wifiLock?.release() } catch (_: Exception) {}
            }
        } else if (idleLockReleaseJob == null) {
            idleLockReleaseJob = serviceScope.launch {
                delay(IDLE_LOCK_RELEASE_MS)
                val latest = OpenSkyEngine.getInstance(applicationContext).uiState.value
                if (!isSessionActivelyWorking(latest)) releasePowerLocks()
                idleLockReleaseJob = null
            }
        }
    }

    private fun acquireLocksOnce() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Skyhand::LiveSession").apply {
                    setReferenceCounted(false)
                }
            }
            wakeLock?.acquire(60 * 60 * 1000L)
        } catch (_: Exception) {}
        if (!needsWifiLock()) {
            try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) {}
            return
        }
        try {
            if (wifiLock?.isHeld != true) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "Skyhand::LowLatencyWifi").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (_: Exception) {}
    }

    private fun releasePowerLocks() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) {}
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun attachOverlayIfPermitted() {
        if (pillView != null || !Settings.canDrawOverlays(this)) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm
        val engine = OpenSkyEngine.getInstance(applicationContext)
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(38)
        }

        val pill = FloatingPillView(
            context = this,
            windowManager = wm,
            params = params,
            showFirstRunTip = !engine.configStore.get().pillTipShown,
            onDismissFirstRunTip = { engine.configStore.updateSettings { it.copy(pillTipShown = true) } },
            onMicClick = { engine.toggleMic() },
            onStopClick = {
                val st = engine.uiState.value
                if (st.mode == BarMode.WORKING || st.mode == BarMode.ASKING) {
                    engine.interruptCurrentTask()
                } else {
                    engine.stopSession()
                    stopService(Intent(this, ScreenCaptureService::class.java))
                    stopSelf()
                }
            },
            onTapBody = {
                val open = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                try { startActivity(open) } catch (_: Exception) {}
            },
            onSubmitQuickCommand = { cmd -> engine.submitTextCommand(cmd) }
        )

        try {
            wm.addView(pill.rootContainer, params)
            pillView = pill
            if (!engine.configStore.get().pillTipShown) {
                engine.configStore.updateSettings { it.copy(pillTipShown = true) }
            }
        } catch (_: Exception) {}
    }

    private fun observeEngineState() {
        val engine = OpenSkyEngine.getInstance(applicationContext)
        stateObserverJob?.cancel()
        stateObserverJob = serviceScope.launch {
            engine.uiState.collect { st ->
                pillView?.render(st)
                updateLockPowerPolicy(st)
            }
        }
    }

    override fun currentPillNormRect(): FrameDiffer.NormArea? {
        val view = pillView?.rootContainer ?: return null
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        if (w <= 0 || h <= 0 || view.width <= 0 || view.height <= 0) return null
        val nx = ((loc[0] * 1000) / w).coerceIn(0, 1000)
        val ny = ((loc[1] * 1000) / h).coerceIn(0, 1000)
        val nw = ((view.width * 1000) / w).coerceIn(1, 1000 - nx)
        val nh = ((view.height * 1000) / h).coerceIn(1, 1000 - ny)
        return FrameDiffer.NormArea(nx, ny, nw, nh)
    }

    override fun setOverlayVisibleForCapture(visible: Boolean) {
        mainHandler.post {
            pillView?.rootContainer?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        }
        pointerOverlay?.setTemporarilyHidden(!visible)
    }

    override fun dispatchVisual(cmd: VisualOverlayCommand) { pointerOverlay?.apply(cmd) }
    override suspend fun requestApproval(proposal: ApprovalProposal): ApprovalOutcome =
        approvalOverlay?.requestApproval(proposal) ?: ApprovalOutcome.DENIED
    override fun deliverVoiceApprovalWord(word: String): Boolean =
        approvalOverlay?.submitVoiceDecision(word) == true
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        OpenSkyEngine.getInstance(applicationContext).detachOverlayBridge(this)
        serviceScope.cancel()
        approvalOverlay?.cancelActive()
        pointerOverlay?.destroy()
        pillView?.rootContainer?.let { v -> try { windowManager?.removeView(v) } catch (_: Exception) {} }
        pillView = null
        releasePowerLocks()
        wakeLock = null; wifiLock = null
        super.onDestroy()
    }
}
