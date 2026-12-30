package io.legado.app.lib.prefs

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.preference.PreferenceViewHolder
import io.legado.app.R
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.cardBackgroundColor
import io.legado.app.lib.theme.errorTextColor
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.lib.theme.getSecondaryTextColor
import io.legado.app.utils.ColorUtils
import splitties.views.onLongClick
import kotlin.math.roundToInt

open class Preference(context: Context, attrs: AttributeSet) :
    androidx.preference.Preference(context, attrs) {

    private var onLongClick: ((preference: Preference) -> Boolean)? = null
    private val isBottomBackground: Boolean
    private val isDanger: Boolean

    init {
        layoutResource = R.layout.view_preference
        val typedArray = context.obtainStyledAttributes(attrs, R.styleable.Preference)
        isBottomBackground = typedArray.getBoolean(R.styleable.Preference_isBottomBackground, false)
        isDanger = typedArray.getBoolean(R.styleable.Preference_isDanger, false)
        typedArray.recycle()
    }

    companion object {

        fun <T : View> bindView(
            context: Context,
            viewHolder: PreferenceViewHolder?,
            icon: Drawable?,
            title: CharSequence?,
            summary: CharSequence?,
            weightLayoutRes: Int? = null,
            viewId: Int? = null,
            weightWidth: Int = 0,
            weightHeight: Int = 0,
            isBottomBackground: Boolean = false,
            isDanger: Boolean = false
        ): T? {
            if (viewHolder == null) return null
            val tvTitle = viewHolder.findViewById(R.id.preference_title) as? TextView
            tvTitle?.let {
                tvTitle.text = title
                tvTitle.isVisible = !title.isNullOrEmpty()
            }
            val tvSummary = viewHolder.findViewById(R.id.preference_desc) as? TextView
            tvSummary?.let {
                tvSummary.text = summary
                tvSummary.isGone = summary.isNullOrEmpty()
            }
            if (isBottomBackground && !viewHolder.itemView.isInEditMode) {
                val isLight = ColorUtils.isColorLight(cardBaseColor(context, true))
                val pTextColor = context.getPrimaryTextColor(isLight)
                tvTitle?.setTextColor(pTextColor)
                val sTextColor = context.getSecondaryTextColor(isLight)
                tvSummary?.setTextColor(sTextColor)
            }
            if (isDanger && !viewHolder.itemView.isInEditMode) {
                val dangerColor = context.errorTextColor
                tvTitle?.setTextColor(dangerColor)
                tvSummary?.setTextColor(dangerColor)
            }
            val iconView = viewHolder.findViewById(R.id.preference_icon)
            if (iconView is ImageView) {
                iconView.setImageDrawable(icon)
                iconView.setColorFilter(if (isDanger) context.errorTextColor else context.accentColor)
                val targetVisible = icon != null
                if (iconView.isVisible != targetVisible) {
                    iconView.animate().cancel()
                    if (targetVisible) {
                        iconView.visibility = View.VISIBLE
                        iconView.alpha = 0f
                        iconView.animate().alpha(1f).setDuration(ICON_FADE_MS).start()
                    } else {
                        iconView.animate().alpha(0f).setDuration(ICON_FADE_MS)
                            .withEndAction { iconView.visibility = View.GONE }.start()
                    }
                } else if (targetVisible) {
                    iconView.animate().cancel()
                    iconView.alpha = 1f
                }
            }
            if (!viewHolder.itemView.isInEditMode) {
                applyCardBackground(context, viewHolder.itemView, isBottomBackground)
            }

            if (weightLayoutRes != null && weightLayoutRes != 0 && viewId != null && viewId != 0) {
                val lay = viewHolder.findViewById(R.id.preference_widget)
                if (lay is FrameLayout) {
                    var needRequestLayout = false
                    var v = viewHolder.itemView.findViewById<T>(viewId)
                    if (v == null) {
                        val inflater: LayoutInflater = LayoutInflater.from(context)
                        val childView = inflater.inflate(weightLayoutRes, null)
                        lay.removeAllViews()
                        lay.addView(childView)
                        lay.isVisible = true
                        v = lay.findViewById(viewId)
                    } else
                        needRequestLayout = true

                    if (weightWidth > 0 || weightHeight > 0) {
                        val lp = lay.layoutParams
                        if (weightHeight > 0)
                            lp.height =
                                (context.resources.displayMetrics.density * weightHeight).roundToInt()
                        if (weightWidth > 0)
                            lp.width =
                                (context.resources.displayMetrics.density * weightWidth).roundToInt()
                        lay.layoutParams = lp
                    } else if (needRequestLayout)
                        v.requestLayout()

                    return v
                }
            }

            return null
        }

        private const val ICON_FADE_MS = 120L
        private const val CARD_RADIUS_DP = 12f
        private const val CARD_MARGIN_H_DP = 6f
        private const val CARD_MARGIN_V_DP = 2f

        /**
         * 宿主页面 / 面板的卡片基色：由 [io.legado.app.lib.prefs.fragment.PreferenceFragment] 在
         * 视图创建时按宿主入栈（设置页取页面底色，阅读页底部面板取面板底色），
         * 视图销毁时按宿主出栈——阅读页停留在后台时打开 ConfigActivity 不会清掉面板的宿主色；
         * 栈空时回退 [Context.backgroundColor] / [Context.bottomBackground]。
         */
        private val hostCardBaseStack = ArrayList<Pair<Any, Int>>()

        val hostCardBaseColor: Int?
            get() = hostCardBaseStack.lastOrNull()?.second

        fun pushHostCardBaseColor(owner: Any, color: Int) {
            hostCardBaseStack.removeAll { it.first === owner }
            hostCardBaseStack.add(owner to color)
        }

        fun removeHostCardBaseColor(owner: Any) {
            hostCardBaseStack.removeAll { it.first === owner }
        }

        internal fun cardBaseColor(context: Context, isBottomBackground: Boolean): Int {
            hostCardBaseColor?.let { return it }
            return if (isBottomBackground) context.bottomBackground else context.backgroundColor
        }

        /** 统一设置项卡片圆角背景（宿主底色派生 + 水波纹）。 */
        fun applyCardBackground(
            context: Context,
            itemView: View,
            isBottomBackground: Boolean = false,
        ) {
            val density = context.resources.displayMetrics.density
            val baseColor = cardBaseColor(context, isBottomBackground)
            val cardColor = context.cardBackgroundColor(baseColor)
            val content = GradientDrawable().apply {
                cornerRadius = CARD_RADIUS_DP * density
                setColor(cardColor)
            }
            val ripple = ColorStateList.valueOf(
                ColorUtils.withAlpha(context.accentColor, 0.12f),
            )
            itemView.background = RippleDrawable(ripple, content, null)
            val lp = itemView.layoutParams
            if (lp is ViewGroup.MarginLayoutParams) {
                val h = (CARD_MARGIN_H_DP * density).toInt()
                val v = (CARD_MARGIN_V_DP * density).toInt()
                if (lp.marginStart != h || lp.marginEnd != h ||
                    lp.topMargin != v || lp.bottomMargin != v
                ) {
                    lp.setMargins(h, v, h, v)
                    itemView.layoutParams = lp
                }
            }
        }

    }

    final override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        onBindView(holder)
        onLongClick?.let { listener ->
            holder.itemView.onLongClick {
                listener.invoke(this)
            }
        }
    }

    open fun onBindView(holder: PreferenceViewHolder) {
        bindView<View>(
            context, holder, icon, title, summary,
            isBottomBackground = isBottomBackground,
            isDanger = isDanger
        )
    }

    fun onLongClick(listener: (preference: Preference) -> Boolean) {
        onLongClick = listener
    }

}
