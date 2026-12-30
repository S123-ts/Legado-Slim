package io.legado.app.ui.book.toc

import android.content.Context
import android.graphics.Color
import androidx.annotation.ColorInt
import androidx.core.graphics.toColorInt
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.accentTextColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.cardBackgroundColor
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.getCompatColor

/**
 * 阅读页目录抽屉配色。
 * 沉浸跟随（readBarStyleFollowPage 且纯色阅读背景）时取阅读背景 / 正文色 / 阅读强调文字色，
 * 否则回退界面主题表面色；文字与强调色均按最差底色兜底对比度。
 */
data class TocPalette(
    @ColorInt val surface: Int,
    @ColorInt val header: Int,
    @ColorInt val headerText: Int,
    @ColorInt val headerTextMuted: Int,
    @ColorInt val accentIcon: Int,
    @ColorInt val accentText: Int,
    @ColorInt val textPrimary: Int,
    @ColorInt val textSecondary: Int,
    @ColorInt val currentRowBg: Int,
    @ColorInt val volumeRowBg: Int,
    @ColorInt val cardBg: Int,
    val isDarkSurface: Boolean,
)

internal fun tocPalette(context: Context): TocPalette {
    val immersive = AppConfig.readBarStyleFollowPage &&
            ReadBookConfig.durConfig.curBgType() == 0
    val readBg = if (immersive) {
        runCatching { ReadBookConfig.durConfig.curBgStr().toColorInt() }.getOrNull()
    } else {
        null
    }
    if (readBg != null) {
        val surface = ColorUtils.stripAlpha(readBg)
        val lightBg = ColorUtils.isColorLight(surface)
        val cardBg = if (lightBg) {
            ColorUtils.shiftColor(surface, 0.92f)
        } else {
            ColorUtils.nightCardColor(surface)
        }
        val accentBase = ColorUtils.stripAlpha(ReadBookConfig.durConfig.curTextAccentColor())
        val currentRowBg = blend(accentBase, surface, 0.10f)
        val accentText = readableOn(accentBase, lightBg, 5.0, surface, currentRowBg, cardBg)
        val textPrimary = readableOn(
            ReadBookConfig.durConfig.curTextColor(), lightBg, 5.0,
            surface, currentRowBg, cardBg
        )
        val textSecondary = readableOn(
            blend(textPrimary, surface, 0.72f), lightBg, 4.5,
            surface, currentRowBg, cardBg
        )
        return TocPalette(
            surface = surface,
            header = surface,
            headerText = textPrimary,
            headerTextMuted = textSecondary,
            accentIcon = accentText,
            accentText = accentText,
            textPrimary = textPrimary,
            textSecondary = textSecondary,
            currentRowBg = currentRowBg,
            volumeRowBg = cardBg,
            cardBg = cardBg,
            isDarkSurface = !lightBg,
        )
    }
    val surface = ColorUtils.stripAlpha(context.backgroundColor)
    val lightBg = ColorUtils.isColorLight(surface)
    val cardBg = context.cardBackgroundColor(surface)
    val accentIcon = context.accentColor
    val currentRowBg = blend(accentIcon, surface, 0.10f)
    val textPrimary = readableOn(
        context.getCompatColor(R.color.primaryText), lightBg, 5.0,
        surface, currentRowBg, cardBg
    )
    val textSecondary = readableOn(
        context.getCompatColor(R.color.tv_text_summary), lightBg, 4.5,
        surface, currentRowBg, cardBg
    )
    val accentText = readableOn(
        context.accentTextColor, lightBg, 5.0, surface, currentRowBg, cardBg
    )
    return TocPalette(
        surface = surface,
        header = surface,
        headerText = textPrimary,
        headerTextMuted = textSecondary,
        accentIcon = accentIcon,
        accentText = accentText,
        textPrimary = textPrimary,
        textSecondary = textSecondary,
        currentRowBg = currentRowBg,
        volumeRowBg = cardBg,
        cardBg = cardBg,
        isDarkSurface = !lightBg,
    )
}

@ColorInt
private fun blend(@ColorInt fg: Int, @ColorInt bg: Int, alpha: Float): Int {
    val mixed = ColorUtils.blendColors(
        ColorUtils.stripAlpha(bg),
        ColorUtils.stripAlpha(fg),
        alpha
    )
    return Color.argb(255, Color.red(mixed), Color.green(mixed), Color.blue(mixed))
}

/** 依次按各底色兜底：浅底压暗 / 深底提亮（方向由 surface 决定，避免中间调底色判断翻转） */
@ColorInt
private fun readableOn(
    @ColorInt color: Int,
    lightBg: Boolean,
    minRatio: Double,
    vararg backgrounds: Int,
): Int {
    var current = ColorUtils.stripAlpha(color)
    backgrounds.forEach { bg ->
        current = ensureReadable(current, bg, lightBg, minRatio)
    }
    return current
}

@ColorInt
private fun ensureReadable(
    @ColorInt color: Int,
    @ColorInt background: Int,
    lightBg: Boolean,
    minRatio: Double,
): Int {
    val fg = ColorUtils.stripAlpha(color)
    val bg = ColorUtils.stripAlpha(background)
    if (ColorUtils.contrastRatio(fg, bg) >= minRatio) return fg
    val hsv = FloatArray(3)
    Color.colorToHSV(fg, hsv)
    if (lightBg) {
        var v = hsv[2]
        while (v >= 0f) {
            hsv[2] = v
            val candidate = Color.HSVToColor(hsv)
            if (ColorUtils.contrastRatio(candidate, bg) >= minRatio) return candidate
            v -= 0.02f
        }
        return Color.BLACK
    }
    var v = minOf(hsv[2], 1f)
    while (v <= 1f) {
        hsv[2] = v
        val candidate = Color.HSVToColor(hsv)
        if (ColorUtils.contrastRatio(candidate, bg) >= minRatio) return candidate
        v += 0.02f
    }
    // 深底浅色已到 V=1，改为降饱和提亮（保留色相）避免直接退回纯白
    var s = hsv[1]
    hsv[2] = 1f
    while (s > 0f) {
        s = (s - 0.02f).coerceAtLeast(0f)
        if (s <= 0f) return Color.WHITE
        hsv[1] = s
        val candidate = Color.HSVToColor(hsv)
        if (ColorUtils.contrastRatio(candidate, bg) >= minRatio) return candidate
    }
    return Color.WHITE
}
