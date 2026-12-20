package io.opensky.android.controls

import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Fast, zero-dependency, allocation-light visual frame differ for pre-click target stability
 * checks and post-action verification (matching opensky-main's patchMatches semantics).
 * Stores a small downsampled grayscale thumbnail (e.g., 96x192) in memory; never writes to disk.
 */
class ScreenThumb(
    val width: Int,
    val height: Int,
    val luma: ByteArray,
    val capturedAtMs: Long = System.currentTimeMillis()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ScreenThumb) return false
        return width == other.width && height == other.height && luma.contentEquals(other.luma)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + luma.contentHashCode()
        return result
    }

    companion object {
        fun fromArgbPixels(
            pixels: IntArray,
            srcWidth: Int,
            srcHeight: Int,
            maxDim: Int = 128,
            capturedAtMs: Long = System.currentTimeMillis()
        ): ScreenThumb {
            if (srcWidth <= 0 || srcHeight <= 0 || pixels.size < srcWidth * srcHeight) {
                return ScreenThumb(0, 0, ByteArray(0), capturedAtMs)
            }
            val scale = if (maxOf(srcWidth, srcHeight) > maxDim) {
                maxDim.toFloat() / maxOf(srcWidth, srcHeight)
            } else 1f
            val tw = (srcWidth * scale).toInt().coerceAtLeast(1)
            val th = (srcHeight * scale).toInt().coerceAtLeast(1)
            val out = ByteArray(tw * th)
            for (y in 0 until th) {
                val sy = (y * srcHeight) / th
                val rowOffset = sy * srcWidth
                val dstOffset = y * tw
                for (x in 0 until tw) {
                    val sx = (x * srcWidth) / tw
                    val argb = pixels[rowOffset + sx]
                    val r = (argb ushr 16) and 0xFF
                    val g = (argb ushr 8) and 0xFF
                    val b = argb and 0xFF
                    // Fast integer BT.601 luma
                    out[dstOffset + x] = ((r * 77 + g * 150 + b * 29) ushr 8).toByte()
                }
            }
            return ScreenThumb(tw, th, out, capturedAtMs)
        }

        /**
         * Zero-copy direct RGBA stride sampler (avoids 1.4-3.7 MB Bitmap.getPixels() copies).
         */
        fun fromRgbaBuffer(
            buffer: ByteBuffer,
            rowStride: Int,
            srcWidth: Int,
            srcHeight: Int,
            maxDim: Int = 128,
            capturedAtMs: Long = System.currentTimeMillis()
        ): ScreenThumb {
            if (srcWidth <= 0 || srcHeight <= 0 || rowStride < srcWidth * 4) {
                return ScreenThumb(0, 0, ByteArray(0), capturedAtMs)
            }
            val scale = if (maxOf(srcWidth, srcHeight) > maxDim) maxDim.toFloat() / maxOf(srcWidth, srcHeight) else 1f
            val tw = (srcWidth * scale).toInt().coerceAtLeast(1)
            val th = (srcHeight * scale).toInt().coerceAtLeast(1)
            val out = ByteArray(tw * th)
            val limit = buffer.limit()
            for (y in 0 until th) {
                val sy = (y * srcHeight) / th
                val rowOff = sy * rowStride
                val dstOff = y * tw
                for (x in 0 until tw) {
                    val sx = (x * srcWidth) / tw
                    val idx = rowOff + sx * 4
                    if (idx + 2 >= limit) continue
                    val r = buffer.get(idx).toInt() and 0xFF
                    val g = buffer.get(idx + 1).toInt() and 0xFF
                    val b = buffer.get(idx + 2).toInt() and 0xFF
                    out[dstOff + x] = ((r * 77 + g * 150 + b * 29) ushr 8).toByte()
                }
            }
            return ScreenThumb(tw, th, out, capturedAtMs)
        }
    }
}

object FrameDiffer {
    data class NormArea(val x: Int, val y: Int, val w: Int, val h: Int)

    /**
     * Compares a normalized (0..1000) region between two thumbnails.
     * Tolerates minor blinking-cursor / compression jitter while catching button shifts or screen changes.
     */
    fun patchMatches(
        a: ScreenThumb?,
        b: ScreenThumb?,
        area: NormArea? = null,
        maxChangedRatio: Double = 0.035,
        pixelDeltaThreshold: Int = 18,
        minChangedPixels: Int = 0
    ): Boolean {
        if (a == null || b == null) return true
        if (a === b) return true
        if (a.width != b.width || a.height != b.height || a.width <= 0 || a.height <= 0) return false

        val x0 = if (area == null) 0 else ((area.x.coerceIn(0, 1000) * a.width) / 1000).coerceIn(0, a.width - 1)
        val y0 = if (area == null) 0 else ((area.y.coerceIn(0, 1000) * a.height) / 1000).coerceIn(0, a.height - 1)
        val x1 = if (area == null) a.width else (((area.x + area.w).coerceIn(0, 1000) * a.width) / 1000).coerceIn(x0 + 1, a.width)
        val y1 = if (area == null) a.height else (((area.y + area.h).coerceIn(0, 1000) * a.height) / 1000).coerceIn(y0 + 1, a.height)

        var total = 0
        var changed = 0
        for (y in y0 until y1) {
            val row = y * a.width
            for (x in x0 until x1) {
                val p1 = a.luma[row + x].toInt() and 0xFF
                val p2 = b.luma[row + x].toInt() and 0xFF
                if (abs(p1 - p2) > pixelDeltaThreshold) changed++
                total++
            }
        }
        if (total == 0) return true
        if (minChangedPixels > 0 && total >= minChangedPixels * 2 && changed < minChangedPixels) return true
        return (changed.toDouble() / total.toDouble()) <= maxChangedRatio
    }

    fun patchAroundPoint(nx: Int, ny: Int, halfSize: Int = 55): NormArea {
        val x = (nx - halfSize).coerceIn(0, 1000 - halfSize)
        val y = (ny - halfSize).coerceIn(0, 1000 - halfSize)
        val w = (halfSize * 2).coerceAtMost(1000 - x)
        val h = (halfSize * 2).coerceAtMost(1000 - y)
        return NormArea(x, y, w, h)
    }
}
