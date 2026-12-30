package io.legado.app.lib.prefs

import android.content.Context
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.accentTextColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.utils.ColorUtils


class PreferenceCategory(context: Context, attrs: AttributeSet) :
    PreferenceCategory(context, attrs) {

    init {
        isPersistent = true
        layoutResource = R.layout.view_preference_category
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val view = holder.findViewById(R.id.preference_title)
        if (view is TextView) {
            view.text = title
            if (view.isInEditMode) return
            // 只用字号/字重区分层级：顶层分类加粗强调，嵌套子分类略小；文字统一用可读强调色（≥5:1）
            val nested = parent is PreferenceCategory
            // 宿主基色（阅读面板跟随面板底色）优先，保证沉浸自定义背景下的可读性
            val baseColor = Preference.hostCardBaseColor
            view.setTextColor(
                if (baseColor != null) {
                    ColorUtils.ensureContrast(context.accentColor, baseColor)
                } else {
                    context.accentTextColor
                }
            )
            view.textSize = if (nested) 13f else 14f
            view.setTypeface(null, if (nested) Typeface.NORMAL else Typeface.BOLD)
            view.isVisible = !title.isNullOrEmpty()

            val da = holder.findViewById(R.id.preference_divider_above)
            val dividerBase = baseColor ?: context.backgroundColor
            val dividerColor = if (AppConfig.isNightTheme) {
                ColorUtils.withAlpha(
                    ColorUtils.shiftColor(dividerBase, 1.05f),
                    0.5f
                )
            } else {
                ColorUtils.withAlpha(
                    ColorUtils.shiftColor(dividerBase, 0.95f),
                    0.5f
                )
            }
            if (da is View) {
                da.setBackgroundColor(dividerColor)
                da.isVisible = holder.isDividerAllowedAbove && !nested
            }
            val db = holder.findViewById(R.id.preference_divider_below)
            if (db is View) {
                db.setBackgroundColor(dividerColor)
                db.isVisible = holder.isDividerAllowedBelow
            }
        }
    }

}
