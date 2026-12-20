package io.opensky.android.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View
import io.opensky.android.design.DesignTokens
import kotlin.math.sin

/**
 * Animated night-sky mountain voice waveform inspired by opensky-main/app/wave.js.
 * Renders smooth mountain peaks in `ice` (#66D7FF) -> `sky` (#268BFF) driven by real-time mic RMS.
 */
class WaveView(context: Context) : View(context) {
    private var level: Float = 0f
    private var phase: Float = 0f
    private var active: Boolean = false

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = DesignTokens.Color.ICE
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val path = Path()
    private val fillPath = Path()

    fun setVoiceState(isActive: Boolean, rmsLevel: Float) {
        active = isActive
        level = level * 0.55f + rmsLevel.coerceIn(0f, 1f) * 0.45f
        if (active) phase += 0.28f
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h > 0) {
            fillPaint.shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                0x6666D7FF,
                0x05268BFF,
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val baseY = h * 0.80f
        val maxAmp = h * 0.62f
        val amp = if (active) (0.14f + level * 0.86f) * maxAmp else h * 0.08f

        path.reset()
        fillPath.reset()

        val steps = 24
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val x = t * w
            // Envelope tapers smoothly at both edges like twin alpine peaks
            val env = sin(t * Math.PI).toFloat()
            val ridge = if (active) {
                (0.55f * sin(t * 7.5f + phase) + 0.45f * sin(t * 13.0f - phase * 1.3f))
            } else {
                0.5f * sin(t * 6.28f)
            }
            val y = (baseY - (0.35f + 0.65f * kotlin.math.abs(ridge)) * amp * env)
                .coerceIn(h * 0.12f, baseY)
            if (i == 0) {
                path.moveTo(x, y)
                fillPath.moveTo(x, h)
                fillPath.lineTo(x, y)
            } else {
                path.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(w, h)
        fillPath.close()

        strokePaint.color = if (active) DesignTokens.Color.ICE else DesignTokens.Color.OUTLINE
        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(path, strokePaint)
    }
}
