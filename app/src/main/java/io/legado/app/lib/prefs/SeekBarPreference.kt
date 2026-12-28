package io.legado.app.lib.prefs

import android.content.Context
import android.content.res.TypedArray
import android.util.AttributeSet
import android.view.View
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import io.legado.app.R
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getSecondaryTextColor
import io.legado.app.utils.ColorUtils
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
            val isLight = ColorUtils.isColorLight(context.bottomBackground)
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
    }

    override fun onGetDefaultValue(a: TypedArray, index: Int): Any {
        return a.getInt(index, 500)
    }

    override fun onSetInitialValue(defaultValue: Any?) {
        value = getPersistedInt((defaultValue as? Int) ?: 0)
    }


}
