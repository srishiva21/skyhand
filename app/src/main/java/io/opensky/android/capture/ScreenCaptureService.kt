package io.opensky.android.capture

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.opensky.android.R
import io.opensky.android.controls.ScreenThumb
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * In-memory MediaProjection screen vision service with GPU row-stride packing,
 * dynamic rotation handling, and zero disk writes during normal agent turns.
 */
class ScreenCaptureService : Service() {
    companion object {
        const val ACTION_STOP = "io.opensky.android.action.STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "result_data"
        private const val NOTIFICATION_ID = 22
        private const val IDLE_ENCODE_INTERVAL_MS = 900L
        private const val MAX_CAPTURE_DIM = 896
        private const val JPEG_QUALITY = 68

        private val forceEncodeNext = AtomicBoolean(true)
        private val frameWaiter = AtomicReference<CompletableDeferred<ByteArray?>?>(null)

        @Volatile var latestJpeg: ByteArray? = null
            private set
        @Volatile var latestThumb: ScreenThumb? = null
            private set
        @Volatile var isRunning: Boolean = false
            private set
        @Volatile var activeInstance: ScreenCaptureService? = null
            private set

        fun requestFreshFrame() { forceEncodeNext.set(true) }

        suspend fun captureFreshFrame(timeoutMs: Long = 220L): ByteArray? {
            if (!isRunning) return null
            val waiter = CompletableDeferred<ByteArray?>()
            frameWaiter.set(waiter)
            forceEncodeNext.set(true)
            val fresh = withTimeoutOrNull(timeoutMs) { waiter.await() }
            frameWaiter.compareAndSet(waiter, null)
            return fresh ?: latestJpeg
        }

        suspend fun copyRegionToClipboard(context: Context, nx: Int, ny: Int, nw: Int, nh: Int): String {
            val bytes = captureFreshFrame(250L) ?: return "Enable Screen Vision first to copy the screen."
            return CaptureClipRecorder.copyCroppedBytesToClipboard(context, bytes, nx, ny, nw, nh)
        }

        suspend fun recordSilentClip(seconds: Int): String {
            val svc = activeInstance ?: return "Enable Screen Vision first to record the screen."
            return svc.recordSilentClipInternal(seconds.coerceIn(1, 15))
        }
    }

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var lastEncodeMs: Long = 0L

    private var captureWidth: Int = 0
    private var captureHeight: Int = 0
    @Volatile private var isRecording: Boolean = false
    private var reusableBitmap: Bitmap? = null
    private var reusablePackedBytes: ByteArray? = null
    private var reusablePixels: IntArray? = null
    private val reusableBaos = ByteArrayOutputStream(32_768)

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() { cleanupCapture(); stopSelf() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_DATA)

        if (code != Activity.RESULT_OK || data == null) { stopSelf(); return START_NOT_STICKY }
        startForegroundNotification()
        startCapture(code, data)
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!isRunning || projection == null || isRecording) return
        captureHandler?.post { if (!isRecording) rebuildDisplayForCurrentMetrics() }
    }

    override fun onTimeout(startId: Int, fgsType: Int) { cleanupCapture(); stopSelf() }

    private fun startForegroundNotification() {
        val channelId = "skyhand_capture"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channelId, getString(R.string.notif_capture_title), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = Notification.Builder(this, channelId)
            .setContentTitle(getString(R.string.notif_capture_title))
            .setContentText(getString(R.string.notif_capture_body))
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()

        var fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        val withMic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else fgsType

        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, withMic)
        } catch (_: SecurityException) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        }
    }

    private fun getRealScreenMetrics(): Triple<Int, Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.densityDpi
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            Triple(bounds.width(), bounds.height(), density)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(dm)
            Triple(dm.widthPixels, dm.heightPixels, dm.densityDpi)
        }
    }

    private fun computeScaledSize(realW: Int, realH: Int): Pair<Int, Int> {
        val maxDim = maxOf(realW, realH).coerceAtLeast(1)
        val scale = if (maxDim > MAX_CAPTURE_DIM) MAX_CAPTURE_DIM.toFloat() / maxDim else 1f
        val width = ((realW * scale).toInt() and 0xFFFE).coerceAtLeast(2)
        val height = ((realH * scale).toInt() and 0xFFFE).coerceAtLeast(2)
        return width to height
    }

    private fun startCapture(code: Int, data: Intent) {
        cleanupCapture()
        forceEncodeNext.set(true)
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mediaProjection = manager.getMediaProjection(code, data) ?: run { stopSelf(); return }
        projection = mediaProjection
        val thread = HandlerThread("SkyhandScreenCapture").apply { start() }
        val handler = Handler(thread.looper)
        captureThread = thread; captureHandler = handler
        mediaProjection.registerCallback(projectionCallback, handler)
        activeInstance = this
        handler.post { rebuildDisplayForCurrentMetrics(); isRunning = true }
    }

    private suspend fun recordSilentClipInternal(seconds: Int): String {
        val mediaProjection = projection ?: return "Screen Vision is not active."
        val (realW, realH, density) = getRealScreenMetrics()
        isRecording = true
        return try {
            CaptureClipRecorder.recordSilentMp4(
                context = this,
                mediaProjection = mediaProjection,
                existingDisplay = display,
                realW = realW,
                realH = realH,
                density = density,
                seconds = seconds
            ) {
                captureHandler?.post {
                    val d = display; val r = reader
                    if (d != null && r != null && captureWidth > 0 && captureHeight > 0) {
                        val (_, _, dens) = getRealScreenMetrics()
                        try { d.resize(captureWidth, captureHeight, dens); d.surface = r.surface }
                        catch (_: Exception) { rebuildDisplayForCurrentMetrics() }
                    }
                }
            }
        } finally {
            isRecording = false
        }
    }

    private fun rebuildDisplayForCurrentMetrics() {
        val mediaProjection = projection ?: return
        val handler = captureHandler ?: return
        val (realW, realH, density) = getRealScreenMetrics()
        val (width, height) = computeScaledSize(realW, realH)
        if (width == captureWidth && height == captureHeight && display != null && reader != null) return

        try { display?.release() } catch (_: Exception) {}; display = null
        try { reader?.close() } catch (_: Exception) {}; reader = null
        captureWidth = width; captureHeight = height

        val imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader = imageReader
        imageReader.setOnImageAvailableListener({ r ->
            val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.elapsedRealtime()
                val forced = forceEncodeNext.compareAndSet(true, false)
                if (!forced && now - lastEncodeMs < IDLE_ENCODE_INTERVAL_MS && latestJpeg != null) return@setOnImageAvailableListener
                lastEncodeMs = now

                val plane = image.planes[0]
                val buffer = plane.buffer
                if (plane.pixelStride != 4 || plane.rowStride < width * 4) return@setOnImageAvailableListener

                var bmp = reusableBitmap
                if (bmp == null || bmp.isRecycled || bmp.width != width || bmp.height != height) {
                    bmp?.recycle()
                    bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    reusableBitmap = bmp
                }

                val tightRowBytes = width * 4
                val neededTightBytes = tightRowBytes * height
                if (plane.rowStride == tightRowBytes && buffer.remaining() >= neededTightBytes) {
                    bmp.copyPixelsFromBuffer(buffer)
                } else {
                    var packed = reusablePackedBytes
                    if (packed == null || packed.size < neededTightBytes) {
                        packed = ByteArray(neededTightBytes); reusablePackedBytes = packed
                    }
                    val bufLimit = buffer.limit()
                    for (row in 0 until height) {
                        val srcOffset = row * plane.rowStride
                        if (srcOffset + tightRowBytes > bufLimit) break
                        buffer.position(srcOffset)
                        buffer.get(packed, row * tightRowBytes, tightRowBytes)
                    }
                    bmp.copyPixelsFromBuffer(ByteBuffer.wrap(packed, 0, neededTightBytes))
                }

                var pix = reusablePixels
                if (pix == null || pix.size < width * height) {
                    pix = IntArray(width * height); reusablePixels = pix
                }
                bmp.getPixels(pix, 0, width, 0, 0, width, height)
                latestThumb = ScreenThumb.fromArgbPixels(pix, width, height, maxDim = 128, capturedAtMs = now)

                reusableBaos.reset()
                bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, reusableBaos)
                val jpegBytes = reusableBaos.toByteArray()
                latestJpeg = jpegBytes
                frameWaiter.getAndSet(null)?.complete(jpegBytes)
            } catch (_: Exception) {
            } finally {
                image.close()
            }
        }, handler)

        display = mediaProjection.createVirtualDisplay(
            "SkyhandCapture", width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.surface, null, handler
        )
        forceEncodeNext.set(true)
    }

    private fun cleanupCapture() {
        if (activeInstance === this) activeInstance = null
        isRunning = false
        frameWaiter.getAndSet(null)?.complete(null)
        val handler = captureHandler; val thread = captureThread
        if (handler != null && thread != null && thread.isAlive && Thread.currentThread() !== thread) {
            val latch = CountDownLatch(1)
            handler.post { releaseInternalResources(); latch.countDown() }
            try { latch.await(500, TimeUnit.MILLISECONDS) } catch (_: Exception) {}
        } else releaseInternalResources()

        try { projection?.unregisterCallback(projectionCallback); projection?.stop() } catch (_: Exception) {}
        projection = null
        thread?.quitSafely(); captureThread = null; captureHandler = null
        latestJpeg = null; latestThumb = null
    }

    private fun releaseInternalResources() {
        try { display?.release() } catch (_: Exception) {}; display = null
        try { reader?.close() } catch (_: Exception) {}; reader = null
        try { reusableBitmap?.recycle() } catch (_: Exception) {}; reusableBitmap = null
        reusablePackedBytes = null; reusablePixels = null
        captureWidth = 0; captureHeight = 0
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { cleanupCapture(); super.onDestroy() }
}
