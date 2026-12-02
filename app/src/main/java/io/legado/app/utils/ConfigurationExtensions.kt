@file:Suppress("unused")

package io.legado.app.utils

import android.content.res.Configuration
import android.content.res.Resources

// 按需读取系统配置，避免缓存到切换日夜前的旧 uiMode
val sysConfiguration: Configuration
    get() = Resources.getSystem().configuration

val Configuration.isNightMode: Boolean
    get() {
        val mode = uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }