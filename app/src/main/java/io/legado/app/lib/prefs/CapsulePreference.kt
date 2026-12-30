package io.legado.app.lib.prefs

import android.content.Context
import android.util.AttributeSet
import android.widget.TextView
import androidx.preference.PreferenceViewHolder
import io.legado.app.R
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.utils.ColorUtils

/**
 * 右值胶囊偏好：summary 以 `item_fillet_text` 胶囊样式显示在右侧，
 * 用于引擎名称等动态右值（与 [NameListPreference] 视觉一致）。
 */
class CapsulePreference(context: Context, attrs: AttributeSet) : Preference(context, attrs) {

    private val isBottomBackground: Boolean

    init {
        val typedArray = context.obtainStyledAttributes(attrs, R.styleable.Preference)
        isBottomBackground = typedArray.getBoolean(R.styleable.Preference_isBottomBackground, false)
        typedArray.recycle()
    }

    override fun onBindView(holder: PreferenceViewHolder) {
        val v = Preference.bindView<TextView>(
            context, holder, icon, title, null,
            weightLayoutRes = R.layout.item_fillet_text,
            viewId = R.id.text_view,
            isBottomBackground = isBottomBackground
        )
        if (v is TextView) {
            v.text = summary
            if (isBottomBackground) {
                val bgColor = Preference.cardBaseColor(context, true)
                v.setTextColor(context.getPrimaryTextColor(ColorUtils.isColorLight(bgColor)))
            }
        }
    }

}
