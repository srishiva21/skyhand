package io.opensky.android.design

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Source of truth for Opensky's night-sky visual language, ported from opensky-main/design/tokens.json.
 * Every surface, button, typography size (minimum 13sp), spacing (4dp grid), corner radius,
 * and WCAG contrast pair comes from here.
 */
object DesignTokens {
    object Color {
        const val TEXT = 0xFFFFFFFF.toInt()
        const val TEXT_2 = 0xD9D3E3FA.toInt()
        const val TEXT_3 = 0xB8C9DCF8.toInt()
        const val ON_LIGHT = 0xFF0A2350.toInt()
        const val ON_LIGHT_2 = 0xFF2B4A76.toInt()

        const val SURFACE_TOP = 0xF722365F.toInt()
        const val SURFACE_BOTTOM = 0xFA101C3A.toInt()
        const val SURFACE_SOLID = 0xFF1A2A4D.toInt()
        const val BACKGROUND = 0xFF0C152B.toInt()

        const val WELL = 0x9904102C.toInt()
        const val LINE = 0x1FFFFFFF.toInt()
        const val FILL = 0x1CFFFFFF.toInt()
        const val FILL_HOVER = 0x30FFFFFF.toInt()

        const val PRIMARY = 0xFFFFFFFF.toInt()
        const val ACCENT = 0xFF1763E6.toInt()
        const val SKY = 0xFF268BFF.toInt()
        const val ICE = 0xFF66D7FF.toInt()
        const val INDIGO = 0xFF3844DF.toInt()

        const val OK = 0xFF4FE0B0.toInt()
        const val WARN = 0xFFFFC861.toInt()
        const val STOP = 0xFFFF8D85.toInt()

        const val SHADOW = 0xA6020715.toInt()
        const val GLOW = 0x807CC4FF.toInt()
        const val OUTLINE = 0x80FFFFFF.toInt()
        const val OFF = 0xFF59637A.toInt()
        const val KEY_FACE = 0xFFD7E7FA.toInt()
        const val KEY_SIDE = 0xFF7F9FC6.toInt()
        const val DAYLIGHT = 0xFFEEF6FF.toInt()
    }

    object TextSizeSp {
        const val DISPLAY = 32f
        const val TITLE = 24f
        const val HEADING = 17f
        const val LEAD = 16f
        const val BODY = 15f
        const val LABEL = 14f
        const val CAPTION = 13f // Minimum allowed text size per DESIGN.md rule 11
    }

    object SpaceDp {
        const val S1 = 4
        const val S2 = 8
        const val S3 = 12
        const val S4 = 16
        const val S5 = 20
        const val S6 = 24
        const val S8 = 40
    }

    object RadiusDp {
        const val WINDOW = 24
        const val SHEET = 22
        const val CARD = 20
        const val TILE = 14
        const val CONTROL = 10
        const val SMALL = 6
        const val PILL = 999
    }

    object MotionMs {
        const val QUICK = 200L
        const val MOVE = 400L
        const val ARRIVE = 700L
        const val CLIMB = 1400L
    }

    data class ContrastPair(val name: String, val fg: Int, val bg: Int, val minRatio: Double)

    val contrastPairs = listOf(
        ContrastPair("text/surface-top", Color.TEXT, Color.SURFACE_TOP, 7.0),
        ContrastPair("text-2/surface-top", Color.TEXT_2, Color.SURFACE_TOP, 4.5),
        ContrastPair("text-3/surface-top", Color.TEXT_3, Color.SURFACE_TOP, 4.5),
        ContrastPair("text-2/surface-bottom", Color.TEXT_2, Color.SURFACE_BOTTOM, 4.5),
        ContrastPair("text/accent", Color.TEXT, Color.ACCENT, 4.5),
        ContrastPair("on-light/primary", Color.ON_LIGHT, Color.PRIMARY, 7.0),
        ContrastPair("ok/surface-top", Color.OK, Color.SURFACE_TOP, 3.0),
        ContrastPair("warn/surface-top", Color.WARN, Color.SURFACE_TOP, 4.5),
        ContrastPair("stop/surface-top", Color.STOP, Color.SURFACE_TOP, 4.5),
        ContrastPair("ice/surface-top", Color.ICE, Color.SURFACE_TOP, 3.0),
        ContrastPair("on-light/key-face", Color.ON_LIGHT, Color.KEY_FACE, 4.5),
        ContrastPair("on-light/daylight", Color.ON_LIGHT, Color.DAYLIGHT, 4.5),
        ContrastPair("on-light-2/daylight", Color.ON_LIGHT_2, Color.DAYLIGHT, 4.5),
        ContrastPair("primary/off", Color.PRIMARY, Color.OFF, 3.0)
    )

    fun compositeOver(fgArgb: Int, bgArgb: Int): Int {
        val fgA = ((fgArgb ushr 24) and 0xFF) / 255.0
        val fgR = (fgArgb ushr 16) and 0xFF
        val fgG = (fgArgb ushr 8) and 0xFF
        val fgB = fgArgb and 0xFF

        val bgR = (bgArgb ushr 16) and 0xFF
        val bgG = (bgArgb ushr 8) and 0xFF
        val bgB = bgArgb and 0xFF

        val outR = (fgR * fgA + bgR * (1.0 - fgA)).toInt().coerceIn(0, 255)
        val outG = (fgG * fgA + bgG * (1.0 - fgA)).toInt().coerceIn(0, 255)
        val outB = (fgB * fgA + bgB * (1.0 - fgA)).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
    }

    private fun linearize(channel: Int): Double {
        val s = channel / 255.0
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }

    fun relativeLuminance(rgb: Int): Double {
        val r = linearize((rgb ushr 16) and 0xFF)
        val g = linearize((rgb ushr 8) and 0xFF)
        val b = linearize(rgb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun contrastRatio(fgArgb: Int, bgArgb: Int): Double {
        val solidBg = compositeOver(bgArgb, Color.BACKGROUND)
        val solidFg = compositeOver(fgArgb, solidBg)
        val l1 = relativeLuminance(solidFg)
        val l2 = relativeLuminance(solidBg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
