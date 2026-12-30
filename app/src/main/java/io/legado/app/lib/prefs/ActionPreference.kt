package io.legado.app.lib.prefs

import android.content.Context
import android.util.AttributeSet
import android.widget.TextView
import androidx.preference.PreferenceViewHolder
import io.legado.app.R
import io.legado.app.lib.theme.accentTextColor

/**
 * 右侧动作文字偏好：summary 以 accentTextColor 显示在右侧（如「执行」），
 * 用于备份/恢复等动作项，与开关类项区分主次。
 */
class ActionPreference(context: Context, attrs: AttributeSet) : Preference(context, attrs) {

    override fun onBindView(holder: PreferenceViewHolder) {
        super.onBindView(holder)
        val desc = holder.findViewById(R.id.preference_desc) as? TextView ?: return
        desc.text = summary
        desc.setTextColor(context.accentTextColor)
    }

}
