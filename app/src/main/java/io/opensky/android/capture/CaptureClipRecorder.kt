package io.opensky.android.capture

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.Surface
import androidx.core.content.FileProvider
import kotlinx.coroutines.delay
import java.io.File
import java.io.FileOutputStream

/**
 * Pure-Kotlin crop math (`RegionCropMath`) + clipboard PNG exporter & silent MP4 screen recorder.
 */
object RegionCropMath {
    data class PixelRect(val left: Int, val top: Int, val width: Int, val height: Int)

    fun computeCropRect(imgWidth: Int, imgHeight: Int, nx: Int, ny: Int, nw: Int, nh: Int): PixelRect {
        require(imgWidth > 0 && imgHeight > 0) { "Invalid image dimensions" }
        val left = ((nx.coerceIn(0, 999) * imgWidth) / 1000).coerceIn(0, imgWidth - 1)
        val top = ((ny.coerceIn(0, 999) * imgHeight) / 1000).coerceIn(0, imgHeight - 1)
        val right = (((nx + nw).coerceIn(1, 1000) * imgWidth) / 1000).coerceIn(left + 1, imgWidth)
        val bottom = (((ny + nh).coerceIn(1, 1000) * imgHeight) / 1000).coerceIn(top + 1, imgHeight)
        return PixelRect(left, top, right - left, bottom - top)
    }
}

object CaptureClipRecorder {
    fun copyCroppedBytesToClipboard(
        context: Context,
        jpegBytes: ByteArray,
        nx: Int,
        ny: Int,
        nw: Int,
        nh: Int
    ): String {
        val fullBmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
            ?: return "Couldn’t decode screen frame."
        return try {
            val rect = RegionCropMath.computeCropRect(fullBmp.width, fullBmp.height, nx, ny, nw, nh)
            val cropped = Bitmap.createBitmap(fullBmp, rect.left, rect.top, rect.width, rect.height)
            try {
                val clipDir = File(context.cacheDir, "clips").apply { mkdirs() }
                val outFile = File(clipDir, "skyhand_clip_${System.currentTimeMillis()}.png")
                FileOutputStream(outFile).use { fos -> cropped.compress(Bitmap.CompressFormat.PNG, 100, fos) }
                clipDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(3)?.forEach { it.delete() }

                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newUri(context.contentResolver, "Skyhand Screenshot", uri))
                "Copied ${rect.width}×${rect.height} screenshot to clipboard."
            } finally {
                if (cropped !== fullBmp) cropped.recycle()
            }
        } catch (e: Exception) {
            "Clipboard copy failed: ${e.message ?: "error"}"
        } finally {
            fullBmp.recycle()
        }
    }

    suspend fun recordSilentMp4(
        context: Context,
        mediaProjection: MediaProjection,
        realW: Int,
        realH: Int,
        density: Int,
        seconds: Int,
        onAttachSurface: (Surface, Int, Int, Int) -> Boolean,
        onRestoreDisplay: () -> Unit
    ): String {
        val maxDim = 720
        val scale = if (maxOf(realW, realH) > maxDim) maxDim.toFloat() / maxOf(realW, realH) else 1f
        val videoW = (((realW * scale).toInt() / 16) * 16).coerceAtLeast(160)
        val videoH = (((realH * scale).toInt() / 16) * 16).coerceAtLeast(160)

        val fileName = "Skyhand_${System.currentTimeMillis()}.mp4"
        var recorder: MediaRecorder? = null
        var recDisplay: VirtualDisplay? = null
        var pfd: ParcelFileDescriptor? = null
        var createdUri: Uri? = null
        var succeeded = false
        var savedLabel = fileName

        return try {
            recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context)
            else @Suppress("DEPRECATION") MediaRecorder()

            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            recorder.setVideoSize(videoW, videoH)
            recorder.setVideoFrameRate(24)
            recorder.setVideoEncodingBitRate(2_500_000)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Skyhand")
                }
                val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return "Could not create recording file."
                createdUri = uri
                pfd = context.contentResolver.openFileDescriptor(uri, "w")
                    ?: return "Could not open recording output."
                recorder.setOutputFile(pfd.fileDescriptor)
                savedLabel = "Movies/Skyhand/$fileName"
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "Skyhand").apply { mkdirs() }
                val out = File(dir, fileName)
                recorder.setOutputFile(out.absolutePath)
                savedLabel = out.name
            }

            recorder.prepare()
            if (!onAttachSurface(recorder.surface, videoW, videoH, density)) {
                recDisplay = mediaProjection.createVirtualDisplay(
                    "SkyhandRecorder", videoW, videoH, density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, recorder.surface, null, null
                )
            }
            recorder.start()
            delay(seconds * 1000L)
            try { recorder.stop() } catch (_: Exception) {}
            succeeded = true
            "Saved ${seconds}s silent recording to $savedLabel"
        } catch (e: Exception) {
            "Recording failed: ${e.message ?: "error"}"
        } finally {
            // Restore original ImageReader surface BEFORE releasing MediaRecorder's surface
            onRestoreDisplay()
            try { recDisplay?.release() } catch (_: Exception) {}
            try { recorder?.reset() } catch (_: Exception) {}
            try { recorder?.release() } catch (_: Exception) {}
            try { pfd?.close() } catch (_: Exception) {}
            if (!succeeded && createdUri != null) {
                try { context.contentResolver.delete(createdUri, null, null) } catch (_: Exception) {}
            }
        }
    }
}
