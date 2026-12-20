package io.opensky.android.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import io.opensky.android.controls.BadgePoint
import io.opensky.android.core.VisualOverlayCommand
import io.opensky.android.design.DesignTokens

/**
 * Non-touchable full-screen visual layer replicating opensky-main's overlay.js + pointer.js + label.js:
 * - Animated blue Opensky pointer marking where a tap is landing
 * - Visual markers: `label`, `box`, `line`
 * - Collision-free numbered control badges (`1..48`) for `show numbers`
 * Uses FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE so user touches always pass straight through.
 */
class PointerOverlay(private val context: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var canvasView: OverlayCanvasView? = null
    private var clearMarkerRunnable: Runnable? = null

    fun apply(command: VisualOverlayCommand) {
        mainHandler.post {
            when (command) {
                VisualOverlayCommand.ClearAll -> {
                    canvasView?.clearAll()
                    detachIfIdle()
                }
                VisualOverlayCommand.HideNumbers -> {
                    canvasView?.setBadges(emptyList())
                    detachIfIdle()
                }
                is VisualOverlayCommand.ShowNumbers -> {
                    ensureAttached()
                    canvasView?.setBadges(command.badges)
                }
                is VisualOverlayCommand.MovePointer -> {
                    ensureAttached()
                    canvasView?.showPointer(command.nx, command.ny)
                    scheduleMarkerFade(1600L)
                }
                is VisualOverlayCommand.ShowLabel -> {
                    ensureAttached()
                    canvasView?.showLabel(command.text, command.nx, command.ny)
                    scheduleMarkerFade(4500L)
                }
                is VisualOverlayCommand.ShowBox -> {
                    ensureAttached()
                    canvasView?.showBox(command.nx, command.ny, command.nw, command.nh, command.text)
                    scheduleMarkerFade(4500L)
                }
                is VisualOverlayCommand.ShowLine -> {
                    ensureAttached()
                    canvasView?.showLine(command.nx, command.ny, command.nw, command.nh)
                    scheduleMarkerFade(4500L)
                }
            }
        }
    }

    private fun scheduleMarkerFade(delayMs: Long) {
        clearMarkerRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            canvasView?.clearEphemeralMarkers()
            detachIfIdle()
        }
        clearMarkerRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun ensureAttached() {
        if (canvasView != null) return
        if (!Settings.canDrawOverlays(context)) return
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = windowManager
        val view = OverlayCanvasView(context)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        try {
            windowManager.addView(view, params)
            canvasView = view
        } catch (_: Exception) {
        }
    }

    private fun detachIfIdle() {
        val v = canvasView ?: return
        if (v.isEmpty()) {
            try { wm?.removeView(v) } catch (_: Exception) {}
            canvasView = null
        }
    }

    fun setTemporarilyHidden(hidden: Boolean) {
        mainHandler.post {
            canvasView?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        }
    }

    fun destroy() {
        mainHandler.post {
            clearMarkerRunnable?.let { mainHandler.removeCallbacks(it) }
            canvasView?.let { v ->
                try { wm?.removeView(v) } catch (_: Exception) {}
            }
            canvasView = null
        }
    }

    private class OverlayCanvasView(context: Context) : View(context) {
        private val dp = resources.displayMetrics.density
        private var badges: List<BadgePoint> = emptyList()
        private var pointerNorm: Pair<Int, Int>? = null
        private var labelMarker: Triple<String, Int, Int>? = null
        private var boxMarker: Pair<RectF, String?>? = null
        private var lineMarker: RectF? = null

        private val accentFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = DesignTokens.Color.ACCENT
        }
        private val surfaceFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = DesignTokens.Color.SURFACE_SOLID
        }
        private val strokeAccent = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * dp
            color = DesignTokens.Color.ICE
        }
        private val whiteStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * dp
            color = DesignTokens.Color.TEXT
        }
        private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = DesignTokens.Color.TEXT
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        private val labelText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = DesignTokens.Color.TEXT
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics)
            isFakeBoldText = true
        }
        private val pointerPath = Path()
        private val tempBoxRect = RectF()
        private val tempPillRect = RectF()

        fun isEmpty(): Boolean =
            badges.isEmpty() && pointerNorm == null && labelMarker == null && boxMarker == null && lineMarker == null

        fun setBadges(list: List<BadgePoint>) {
            badges = list
            invalidate()
        }

        fun showPointer(nx: Int, ny: Int) {
            pointerNorm = nx to ny
            invalidate()
        }

        fun showLabel(text: String, nx: Int, ny: Int) {
            labelMarker = Triple(text, nx, ny)
            invalidate()
        }

        fun showBox(nx: Int, ny: Int, nw: Int, nh: Int, text: String?) {
            boxMarker = RectF(nx.toFloat(), ny.toFloat(), (nx + nw).toFloat(), (ny + nh).toFloat()) to text
            invalidate()
        }

        fun showLine(nx: Int, ny: Int, nw: Int, nh: Int) {
            lineMarker = RectF(nx.toFloat(), ny.toFloat(), (nx + nw).toFloat(), (ny + nh).toFloat())
            invalidate()
        }

        fun clearEphemeralMarkers() {
            pointerNorm = null
            labelMarker = null
            boxMarker = null
            lineMarker = null
            invalidate()
        }

        fun clearAll() {
            badges = emptyList()
            clearEphemeralMarkers()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            // 1. Box marker
            boxMarker?.let { (normRect, title) ->
                tempBoxRect.set(
                    normRect.left * w / 1000f,
                    normRect.top * h / 1000f,
                    normRect.right * w / 1000f,
                    normRect.bottom * h / 1000f
                )
                canvas.drawRoundRect(tempBoxRect, 10f * dp, 10f * dp, strokeAccent)
                if (!title.isNullOrBlank()) {
                    drawPillLabel(canvas, title, tempBoxRect.centerX(), (tempBoxRect.top - 16f * dp).coerceAtLeast(24f * dp), w)
                }
            }

            // 2. Line / underline marker
            lineMarker?.let { nr ->
                val sx = nr.left * w / 1000f
                val sy = nr.bottom * h / 1000f
                val ex = nr.right * w / 1000f
                canvas.drawLine(sx, sy, ex, sy, strokeAccent)
            }

            // 3. Label marker
            labelMarker?.let { (text, nx, ny) ->
                val px = nx * w / 1000f
                val py = ny * h / 1000f
                canvas.drawCircle(px, py, 7f * dp, accentFill)
                canvas.drawCircle(px, py, 7f * dp, whiteStroke)
                drawPillLabel(canvas, text, px, (py - 28f * dp).coerceAtLeast(28f * dp), w)
            }

            // 4. Opensky blue pointer
            pointerNorm?.let { (nx, ny) ->
                val px = nx * w / 1000f
                val py = ny * h / 1000f
                canvas.drawCircle(px, py, 14f * dp, strokeAccent)
                pointerPath.reset()
                pointerPath.moveTo(px, py)
                pointerPath.lineTo(px, py + 22f * dp)
                pointerPath.lineTo(px + 6f * dp, py + 17f * dp)
                pointerPath.lineTo(px + 15f * dp, py + 17f * dp)
                pointerPath.close()
                canvas.drawPath(pointerPath, accentFill)
                canvas.drawPath(pointerPath, whiteStroke)
            }

            // 5. Numbered control badges
            for (b in badges) {
                val r = 13f * dp
                val cx = b.x.toFloat().coerceIn(r + 2f, w - r - 2f)
                val cy = b.y.toFloat().coerceIn(r + 2f, h - r - 2f)
                canvas.drawCircle(cx, cy, r, accentFill)
                canvas.drawCircle(cx, cy, r, whiteStroke)
                val baseline = cy - (badgeText.descent() + badgeText.ascent()) / 2f
                canvas.drawText(b.number.toString(), cx, baseline, badgeText)
            }
        }

        private fun drawPillLabel(canvas: Canvas, text: String, centerX: Float, centerY: Float, maxW: Float) {
            val short = text.take(48)
            val tw = labelText.measureText(short)
            val padH = 12f * dp
            val pillW = tw + padH * 2
            val pillH = 28f * dp
            val left = (centerX - pillW / 2f).coerceIn(8f * dp, (maxW - pillW - 8f * dp).coerceAtLeast(8f * dp))
            val top = centerY - pillH / 2f
            tempPillRect.set(left, top, left + pillW, top + pillH)
            canvas.drawRoundRect(tempPillRect, 14f * dp, 14f * dp, surfaceFill)
            canvas.drawRoundRect(tempPillRect, 14f * dp, 14f * dp, strokeAccent)
            val baseline = tempPillRect.centerY() - (labelText.descent() + labelText.ascent()) / 2f
            canvas.drawText(short, tempPillRect.left + padH, baseline, labelText)
        }
    }
}
