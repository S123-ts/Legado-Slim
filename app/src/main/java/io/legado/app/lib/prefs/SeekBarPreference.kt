package io.legado.app.lib.prefs

import android.content.Context
import android.content.res.TypedArray
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.View
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import io.legado.app.R
import io.legado.app.lib.theme.getSecondaryTextColor
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.dpToPx
import kotlin.math.roundToInt

class SeekBarPreference(context: Context, attrs: AttributeSet) : Preference(context, attrs) {
    private var mMinValue = 0
    private var mMaxValue = 1000
    private var mIncrement = 1
    private val isBottomBackground: Boolean

    private var mSeekBar: SeekBar? = null
    private var mValueText: TextView? = null

    private var seekPlus: ImageView? = null
    private var seekReduce: ImageView? = null

    var value: Int = 0
        set(value) {
            field = value.coerceIn(mMinValue, mMaxValue)
            persistInt(field)
            mSeekBar?.progress = (field - mMinValue) / mIncrement
            mValueText?.text = field.toString()
        }

    init {
        layoutResource = R.layout.view_preference_seekbar
        val a = context.obtainStyledAttributes(attrs, R.styleable.NumberPickerPreference)
        mMinValue = a.getInt(R.styleable.NumberPickerPreference_MinValue, mMinValue)
        mMaxValue = a.getInt(R.styleable.NumberPickerPreference_MaxValue, mMaxValue)
        mIncrement = a.getInt(R.styleable.NumberPickerPreference_Increment, mIncrement)
            .coerceAtLeast(1)
        a.recycle()
        val typedArray = context.obtainStyledAttributes(attrs, R.styleable.Preference)
        isBottomBackground = typedArray.getBoolean(R.styleable.Preference_isBottomBackground, false)
        typedArray.recycle()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        io.legado.app.lib.prefs.Preference.bindView<View>(
            context, holder, icon, title, summary,
            isBottomBackground = isBottomBackground
        )
        mSeekBar = holder.findViewById(R.id.seek_bar) as? SeekBar
        mValueText = holder.findViewById(R.id.tv_seek_value) as? TextView
        seekPlus = holder.findViewById(R.id.iv_seek_plus) as? ImageView
        seekReduce = holder.findViewById(R.id.iv_seek_reduce) as? ImageView
        if (isBottomBackground && !holder.itemView.isInEditMode) {
            val isLight = ColorUtils.isColorLight(io.legado.app.lib.prefs.Preference.cardBaseColor(context, true))
            mValueText?.setTextColor(context.getSecondaryTextColor(isLight))
        }
        mSeekBar?.apply {
            max = (mMaxValue - mMinValue) / mIncrement
            progress = ((value - mMinValue).toFloat() / mIncrement).roundToInt()

            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    val newValue = mMinValue + progress * mIncrement
                    mValueText?.text = newValue.toString()
                    if (fromUser) {
                        value = newValue
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar) {}

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    val newValue = mMinValue + seekBar.progress * mIncrement
                    if (callChangeListener(newValue)) {
                        value = newValue
                    }
                }
            })
        }
        mValueText?.text = value.toString()
        seekPlus?.setOnClickListener {
            value += mIncrement
        }
        seekReduce?.setOnClickListener {
            value -= mIncrement
        }
        holder.itemView.post {
            if (holder.itemView.isAttachedToWindow) {
                installExpandedTouch(holder.itemView, seekReduce, seekPlus)
            }
        }
    }

    /** 加减按钮 24dp 过小：向图标外侧各扩 24dp、上下各扩 12dp 到 48×48，不侵占滑条轨道 */
    private fun installExpandedTouch(root: View, reduce: View?, plus: View?) {
        val targets = listOfNotNull(
            reduce?.let { targetFor(root, it, expandStart = 24.dpToPx(), expandEnd = 0) },
            plus?.let { targetFor(root, it, expandStart = 0, expandEnd = 24.dpToPx()) }
        )
        if (targets.isEmpty()) return
        root.touchDelegate = MultiTouchDelegate(targets)
    }

    private fun targetFor(root: View, child: View, expandStart: Int, expandEnd: Int): TouchTarget {
        val rootLoc = IntArray(2)
        val childLoc = IntArray(2)
        root.getLocationInWindow(rootLoc)
        child.getLocationInWindow(childLoc)
        val originX = childLoc[0] - rootLoc[0]
        val originY = childLoc[1] - rootLoc[1]
        val vReach = 12.dpToPx()
        val bounds = Rect(
            originX - expandStart,
            originY - vReach,
            originX + child.width + expandEnd,
            originY + child.height + vReach
        )
        return TouchTarget(child, bounds, originX, originY)
    }

    override fun onGetDefaultValue(a: TypedArray, index: Int): Any {
        return a.getInt(index, 500)
    }

    override fun onSetInitialValue(defaultValue: Any?) {
        value = getPersistedInt((defaultValue as? Int) ?: 0)
    }


}

private data class TouchTarget(
    val view: View,
    val bounds: Rect,
    val originX: Int,
    val originY: Int
)

/** 同一父视图下多个子控件的热区扩展（系统 TouchDelegate 只能绑定一个目标） */
private class MultiTouchDelegate(
    private val targets: List<TouchTarget>
) : TouchDelegate(Rect(), targets.first().view) {

    private var active: TouchTarget? = null

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x.toInt()
        val y = event.y.toInt()
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            active = targets.firstOrNull { it.bounds.contains(x, y) }
        }
        val target = active ?: return false
        event.setLocation((x - target.originX).toFloat(), (y - target.originY).toFloat())
        val handled = target.view.dispatchTouchEvent(event)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            active = null
        }
        return handled
    }
}
