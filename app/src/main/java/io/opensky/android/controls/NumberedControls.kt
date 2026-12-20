package io.opensky.android.controls

import io.opensky.android.commands.CommandParser
import io.opensky.android.commands.LanguagePhrases
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Exact port of opensky-main/app/controls/numbers.js:
 * - Parses `show numbers`, `hide numbers`, `click 1..48`, spoken English numbers (`twenty-one`),
 *   and Simplified/Traditional Chinese (`显示编号`, `点击编号二十一`).
 * - Reserves malformed selections locally as `NumberCommand.Invalid` so they NEVER go to an AI.
 * - Collision-free badge placement beside controls so button names remain readable.
 * - Hard 20-second expiration & single-use consumption.
 */
sealed class NumberCommand {
    data object Show : NumberCommand()
    data object Hide : NumberCommand()
    data class Pick(val number: Int) : NumberCommand()
    data object Invalid : NumberCommand()
}

data class BadgePoint(val number: Int, val x: Int, val y: Int)

data class NumberLayout(
    val points: List<BadgePoint>,
    val targets: List<ControlMap.UiControl>
)

class NumberedControls(
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val MAX_BADGES = 48
        const val LIFETIME_MS = 20_000L
        private const val HALF = 14

        private val ENGLISH_WORDS: List<String> = buildList {
            val base = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(" ")
            addAll(base)
            for (tens in listOf("twenty", "thirty", "forty")) {
                add(tens)
                for (i in 1..9) add("$tens ${base[i]}")
            }
        }

        private val CHINESE_WORDS: List<String> = buildList {
            val digits = "零一二三四五六七八九".map { it.toString() }
            addAll(digits)
            for (tens in listOf("十", "二十", "三十", "四十")) {
                add(tens)
                for (i in 1..9) add("$tens${digits[i]}")
            }
        }

        private val DIGIT_REGEX = Regex("^[1-9]\\d?$")
        private val ZH_SHOW = Regex("^(?:显示编号|顯示編號)$")
        private val ZH_HIDE = Regex("^(?:隐藏编号|隱藏編號)$")
        private val ZH_PICK = Regex("^(?:点击编号|點擊編號) *(.*)$", RegexOption.DOT_MATCHES_ALL)
        private val ZH_CLICK_PREFIX = Regex("^(?:点击|點擊)")
        private val EN_SHOW = Regex("^show (?:the )?numbers$")
        private val EN_HIDE = Regex("^hide (?:the )?numbers$")
        private val EN_CLICK = Regex("^click (?:number )?(.+)$")
        private val EN_BAD_CLICK = Regex("^click (?:number\\b|[+\\-#]?\\d|(?:fifty|sixty|seventy|eighty|ninety)\\b)")

        private fun parseSelection(value: String, names: List<String>): Int {
            val idx = if (DIGIT_REGEX.matches(value)) {
                value.toIntOrNull() ?: 0
            } else {
                names.indexOf(value)
            }
            return if (idx in 1..MAX_BADGES) idx else 0
        }

        fun parseCommand(input: String, active: Boolean = false, language: String = "auto"): NumberCommand? {
            if (LanguagePhrases.chineseCommands(language)) {
                val phrase = input.trim().replace(Regex("[。！.!]$"), "")
                if (ZH_SHOW.matches(phrase)) return NumberCommand.Show
                if (ZH_HIDE.matches(phrase)) return NumberCommand.Hide
                val pick = ZH_PICK.matchEntire(phrase)
                if (pick != null) {
                    val idx = parseSelection(pick.groupValues[1], CHINESE_WORDS)
                    return if (idx > 0) NumberCommand.Pick(idx) else NumberCommand.Invalid
                }
                if (active && ZH_CLICK_PREFIX.containsMatchIn(phrase)) return NumberCommand.Invalid
            }

            val text = CommandParser.spoken(input)
            if (EN_SHOW.matches(text)) return NumberCommand.Show
            if (EN_HIDE.matches(text)) return NumberCommand.Hide
            val match = EN_CLICK.matchEntire(text)
            if (match == null) {
                return if (active && text == "click") NumberCommand.Invalid else null
            }
            val value = match.groupValues[1].replace('-', ' ')
            val idx = parseSelection(value, ENGLISH_WORDS)
            if (idx > 0) return NumberCommand.Pick(idx)
            val firstWord = value.substringBefore(' ')
            if (active || EN_BAD_CLICK.containsMatchIn(text) || firstWord in ENGLISH_WORDS) {
                return NumberCommand.Invalid
            }
            return null
        }

        /**
         * Collision-free badge layout placing numbers beside controls when possible so
         * control text stays readable, falling back to clamped corners without overlapping.
         */
        fun layout(
            items: List<ControlMap.UiControl>,
            screenWidth: Int,
            screenHeight: Int,
            density: Float = 1f
        ): NumberLayout {
            if (screenWidth <= 0 || screenHeight <= 0) return NumberLayout(emptyList(), emptyList())
            val d = density.coerceAtLeast(1f).toDouble()
            val half = HALF * d
            val margin = 2.0 * d
            val gapX = 5.0 * d
            val gapY = 3.0 * d
            val crowdX = 33.0 * d
            val crowdY = 32.0 * d
            val points = mutableListOf<BadgePoint>()
            val targets = mutableListOf<ControlMap.UiControl>()
            val ordered = items.sortedWith(compareBy<ControlMap.UiControl> { it.top }.thenBy { it.left })

            data class RectF(val left: Double, val top: Double, val right: Double, val bottom: Double)
            val rects = ordered.map { item ->
                RectF(
                    left = (item.left * screenWidth) / 1000.0,
                    top = (item.top * screenHeight) / 1000.0,
                    right = ((item.left + item.w) * screenWidth) / 1000.0,
                    bottom = ((item.top + item.h) * screenHeight) / 1000.0
                )
            }

            fun crowded(x: Double, y: Double): Boolean =
                points.any { abs(it.x - x) < crowdX && abs(it.y - y) < crowdY }

            fun isFree(x: Double, y: Double): Boolean {
                if (x < half + margin || y < half + margin || x > screenWidth - half - margin || y > screenHeight - half - margin) {
                    return false
                }
                if (crowded(x, y)) return false
                return rects.none { r ->
                    x + half > r.left && x - half < r.right && y + half > r.top && y - half < r.bottom
                }
            }

            for ((i, item) in ordered.withIndex()) {
                if (ControlMap.hit(items, item.x, item.y) != item) continue
                val r = rects[i]
                val middle = (r.top + r.bottom) / 2.0
                val center = (r.left + r.right) / 2.0
                val candidates = listOf(
                    (r.left - half - gapX) to middle,
                    (r.right + half + gapX) to middle,
                    center to (r.bottom + half + gapY),
                    center to (r.top - half - gapY)
                )
                val beside = candidates.firstOrNull { (cx, cy) -> isFree(cx, cy) }
                val chosen = beside ?: (
                    max(half + margin, min(screenWidth - half - margin, r.left)) to
                        max(half + margin, min(screenHeight - half - margin, r.top))
                )
                val rx = chosen.first.roundToInt()
                val ry = chosen.second.roundToInt()
                if (beside == null && crowded(rx.toDouble(), ry.toDouble())) continue

                val num = targets.size + 1
                points.add(BadgePoint(num, rx, ry))
                targets.add(item.copy(number = num))
                if (targets.size == MAX_BADGES) break
            }

            return NumberLayout(points, targets)
        }
    }

    @Volatile
    private var activeTargets: List<ControlMap.UiControl>? = null

    @Volatile
    private var expiresAtMs: Long = 0L

    val isActive: Boolean
        get() = activeTargets != null && nowMs() < expiresAtMs

    fun start(items: List<ControlMap.UiControl>, screenWidth: Int, screenHeight: Int, density: Float = 1f): NumberLayout {
        val result = layout(items, screenWidth, screenHeight, density)
        if (result.targets.isEmpty()) {
            clear()
            return result
        }
        activeTargets = result.targets
        expiresAtMs = nowMs() + LIFETIME_MS
        return result
    }

    /**
     * Consumes the selection immediately (single-use) and returns the matched control,
     * or null if expired / out of range.
     */
    fun consume(number: Int): ControlMap.UiControl? {
        val targets = activeTargets
        val valid = targets != null && nowMs() < expiresAtMs && number in 1..targets.size
        clear()
        return if (valid) targets!![number - 1] else null
    }

    fun clear() {
        activeTargets = null
        expiresAtMs = 0L
    }
}
