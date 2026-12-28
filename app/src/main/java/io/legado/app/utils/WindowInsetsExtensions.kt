package io.legado.app.utils

import android.os.Build
import android.view.WindowInsets
import androidx.core.view.WindowInsetsCompat

val WindowInsetsCompat.navigationBarHeight
    get() = (getInsets(WindowInsetsCompat.Type.systemBars()).bottom - imeHeight).coerceAtLeast(0)

val WindowInsetsCompat.imeHeight
    get() = getInsets(WindowInsetsCompat.Type.ime()).bottom

/** 底部强制系统手势区高度（API 30+ 可用，低版本按 0 处理） */
val WindowInsets.mandatoryGestureBottom: Int
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        getInsetsIgnoringVisibility(WindowInsets.Type.mandatorySystemGestures()).bottom
    } else {
        0
    }

/** 左侧系统手势热区宽度（含返回手势，API 30+ 可用） */
val WindowInsets.systemGestureLeft: Int
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        getInsets(WindowInsets.Type.systemGestures()).left
    } else {
        0
    }

/** 右侧系统手势热区宽度（含返回手势，API 30+ 可用） */
val WindowInsets.systemGestureRight: Int
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        getInsets(WindowInsets.Type.systemGestures()).right
    } else {
        0
    }
