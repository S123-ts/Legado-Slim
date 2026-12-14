package io.legado.app.help.source

import kotlin.coroutines.CoroutineContext

/** 只限制携带该元素的操作；并行的阅读/登录任务仍可交互。 */
internal object SuppressSourceNavigation : CoroutineContext.Element,
    CoroutineContext.Key<SuppressSourceNavigation> {
    override val key: CoroutineContext.Key<*> get() = this
}

internal fun shouldSuppressSourceNavigation(enabled: Boolean, context: CoroutineContext): Boolean =
    enabled && context[SuppressSourceNavigation] != null
