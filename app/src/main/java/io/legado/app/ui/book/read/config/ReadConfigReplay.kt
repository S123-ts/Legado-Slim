package io.legado.app.ui.book.read.config

import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.postEvent
import splitties.init.appCtx

/**
 * 阅读显示配置改动的分发与暂存。
 *
 * 阅读设置片段既可能挂在阅读页（更多设置面板内嵌），也可能挂在设置页 ConfigActivity：
 * 后者宿主不是 ReadBookActivity，直接调用阅读页方法会空操作，postEvent 也会被
 * stopped 的订阅者丢弃。因此宿主不是阅读页时先把动作暂存，阅读页 onResume 时统一重放。
 */
object ReadConfigReplay {

    private val upConfigValues = linkedSetOf<Int>()
    private val eventTags = linkedSetOf<String>()
    private var needRecreate = false
    private var needOrientation = false

    /** 阅读页在前台时立即分发，否则暂存到阅读页下次 onResume */
    fun dispatchUpConfig(live: Boolean, vararg values: Int) {
        if (live) {
            postUpConfig(values.toList())
        } else {
            upConfigValues.addAll(values.toList())
        }
    }

    fun dispatchEvent(live: Boolean, tag: String) {
        if (live) {
            postEventByTag(tag)
        } else {
            eventTags.add(tag)
        }
    }

    fun queueRecreate() {
        needRecreate = true
    }

    fun queueOrientation() {
        needOrientation = true
    }

    /** 取出并清空暂存动作；无待办返回 null */
    fun consume(): Pending? {
        if (!needRecreate && !needOrientation && upConfigValues.isEmpty() && eventTags.isEmpty()) {
            return null
        }
        val pending = Pending(
            upConfigValues = upConfigValues.toList(),
            eventTags = eventTags.toList(),
            recreate = needRecreate,
            orientation = needOrientation,
        )
        upConfigValues.clear()
        eventTags.clear()
        needRecreate = false
        needOrientation = false
        return pending
    }

    /** 重放暂存动作（阅读页 onResume 调用，此时订阅者处于活跃态） */
    fun replay(pending: Pending) {
        if (pending.upConfigValues.isNotEmpty()) {
            postUpConfig(pending.upConfigValues)
        }
        pending.eventTags.forEach(::postEventByTag)
    }

    private fun postUpConfig(values: List<Int>) {
        postEvent(EventBus.UP_CONFIG, ArrayList(values))
    }

    private fun postEventByTag(tag: String) {
        when (tag) {
            EventBus.UPDATE_READ_ACTION_BAR,
            EventBus.UP_SEEK_BAR,
            PreferKey.keepLight -> postEvent(tag, true)

            PreferKey.textSelectAble -> postEvent(tag, appCtx.getPrefBoolean(tag))
            PreferKey.showFloatingButton -> postEvent(tag, "")
            else -> postEvent(tag, true)
        }
    }

    class Pending(
        val upConfigValues: List<Int>,
        val eventTags: List<String>,
        val recreate: Boolean,
        val orientation: Boolean,
    )
}
