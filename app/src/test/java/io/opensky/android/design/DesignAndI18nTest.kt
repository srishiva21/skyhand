package io.opensky.android.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesignAndI18nTest {
    @Test
    fun allDesignTokenContrastPairsMeetMinimumWcagRatio() {
        for (pair in DesignTokens.contrastPairs) {
            val ratio = DesignTokens.contrastRatio(pair.fg, pair.bg)
            assertTrue(
                "Contrast pair ${pair.name} was %.2f, expected >= %.2f".format(ratio, pair.minRatio),
                ratio >= pair.minRatio
            )
        }
    }

    @Test
    fun minimumTextSizeIsAtLeast13Sp() {
        val sizes = listOf(
            DesignTokens.TextSizeSp.DISPLAY,
            DesignTokens.TextSizeSp.TITLE,
            DesignTokens.TextSizeSp.HEADING,
            DesignTokens.TextSizeSp.LEAD,
            DesignTokens.TextSizeSp.BODY,
            DesignTokens.TextSizeSp.LABEL,
            DesignTokens.TextSizeSp.CAPTION
        )
        assertTrue(sizes.all { it >= 13f })
    }

    @Test
    fun i18nResolvesChineseScriptsAndRegionalFallbacks() {
        assertEquals("zh-Hans", I18n.resolveLocale("zh-Hans-TW"))
        assertEquals("zh-Hant", I18n.resolveLocale("zh-Hant-CN"))
        assertEquals("zh-Hant", I18n.resolveLocale("zh-TW"))
        assertEquals("zh-Hant", I18n.resolveLocale("zh-HK"))
        assertEquals("zh-Hans", I18n.resolveLocale("zh-CN"))
        assertEquals("ko", I18n.resolveLocale("ko-KR"))
        assertEquals("hi", I18n.resolveLocale("hi-IN"))
        assertEquals("es", I18n.resolveLocale("es-MX"))
        assertEquals("en", I18n.resolveLocale("xx-UNKNOWN"))

        assertEquals("允许", I18n.tr("btn.allow", localeTag = "zh-Hans"))
        assertEquals("允許", I18n.tr("btn.allow", localeTag = "zh-TW"))
        assertEquals("허용", I18n.tr("btn.allow", localeTag = "ko"))
        assertEquals("Allow", I18n.tr("btn.allow", localeTag = "en"))
    }
}
