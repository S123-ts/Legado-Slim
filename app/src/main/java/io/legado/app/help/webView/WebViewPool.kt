package io.legado.app.help.webView

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.os.Build
import android.view.ViewGroup
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import io.legado.app.help.config.AppConfig
import io.legado.app.utils.setDarkeningAllowed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import splitties.init.appCtx
import java.util.Stack
import kotlin.math.max
import kotlin.random.Random

object WebViewPool {
    const val BLANK_HTML = "about:blank"
    const val DATA_HTML = "data:text/html;charset=utf-8;base64,"
    // 未使用的、已预初始化的WebView池 (使用栈结构，后进先出，复用缓存)
    private val idlePool = Stack<PooledWebView>()
    private val inUsePool = mutableMapOf<String, PooledWebView>()

    private var needInitialize = true
    private val CACHED_WEB_VIEW_MAX_NUM = max(AppConfig.threadCount / 10, 5) // 池子总容量（闲置+使用）
    private const val IDLE_TIME_OUT: Long = 5 * 60 * 1000 // 闲置5分钟后销毁
    private const val IDLE_TIME_OUT_LAST: Long = 30 * 60 * 1000 // 最后一个闲置30分钟后销毁
    private const val RECYCLE_TIME_OUT: Long = 15 * 1000L // 回收页加载超时上限，超时直接销毁
    private val cleanupScope by lazy {
        CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    }
    private var cleanupJob: Job? = null
    // 已摘出使用池、尚未回到闲置池的实例：回收回调不到达时它不属于任何一个池
    private val recyclingPool = mutableSetOf<PooledWebView>()

    // 获取一个WebView
    @Synchronized
    fun acquire(context: Context, forBackground: Boolean = false): PooledWebView {
        val pooledWebView = when {
            forBackground -> idlePool.indexOfFirst {
                !it.realWebView.isAttachedToWindow
            }.takeIf { it >= 0 }?.let(idlePool::removeAt)
            !forBackground && idlePool.isNotEmpty() -> idlePool.pop() // 复用闲置实例
            else -> null
        } ?: run {
            if (needInitialize) {
                needInitialize = false
                startCleanupTimer()
            }
            createNewWebView()
        }
        pooledWebView.upContext(context).apply {
            realWebView.settings.apply {
                setDarkeningAllowed(AppConfig.isNightTheme)
                userAgentString = AppConfig.userAgent
            }
            isInUse = true
        }
        inUsePool[pooledWebView.id] = pooledWebView
        return pooledWebView
    }

    // 释放WebView回池
    @Synchronized
    fun release(pooledWebView: PooledWebView) {
        if (inUsePool.remove(pooledWebView.id) == null) return
        val recycleGeneration = ++pooledWebView.recycleGeneration
        val recycleUrl = "$BLANK_HTML?legado-recycle=$recycleGeneration"
        // 重置WebView状态
        pooledWebView.realWebView.run {
            (parent as? ViewGroup)?.removeView(this)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            stopLoading()
            removeJavascriptInterface(WebJsExtensions.nameBasic)
            removeJavascriptInterface(WebJsExtensions.nameJava)
            removeJavascriptInterface(WebJsExtensions.nameSource)
            removeJavascriptInterface(WebJsExtensions.nameCache)
            clearFocus()
            isNestedScrollingEnabled = false
            setOnLongClickListener(null)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                setOnScrollChangeListener(null)
            }
            setDownloadListener(null)
            outlineProvider = null
            clipToOutline = false
            webChromeClient = null
            clearFormData()
            clearMatches()
            clearDisappearingChildren()
            clearAnimation()
            pooledWebView.upContext(appCtx)
            if (idlePool.size >= CACHED_WEB_VIEW_MAX_NUM - inUsePool.size) {
                // 池子已满，直接销毁
                pooledWebView.realWebView.destroy()
                return
            }
            recyclingPool.add(pooledWebView)
            webViewClient = object: WebViewClient() {
                @SuppressLint("SetJavaScriptEnabled")
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url != recycleUrl) return
                    synchronized(this@WebViewPool) {
                        if (!pooledWebView.isInUse || pooledWebView.id in inUsePool) return
                        view?.let { webview ->
                            webview.settings.apply {
                                javaScriptEnabled = false
                                javaScriptEnabled = true // 禁用再启用来重置js环境，注意需要禁用的订阅源需要再次执行
                                blockNetworkImage = false // 确保允许加载网络图片
                                cacheMode = WebSettings.LOAD_DEFAULT // 重置缓存模式
                                useWideViewPort = false // 恢复默认关闭宽视模式
                                loadWithOverviewMode = false // 恢复默认
                                textZoom = 100
                            }
                            webview.onPause()
                        }
                        // 入口处的容量判断发生在 loadUrl 之前，批量释放时
                        // idlePool 还未增长，多条 release 会同时通过；
                        // 这里在实际入池前再复核一次，超限就地销毁
                        if (idlePool.size >= CACHED_WEB_VIEW_MAX_NUM) {
                            recyclingPool.remove(pooledWebView)
                            pooledWebView.realWebView.destroy()
                            return
                        }
                        recyclingPool.remove(pooledWebView)
                        pooledWebView.isInUse = false
                        pooledWebView.lastUseTime = System.currentTimeMillis()
                        idlePool.push(pooledWebView)
                    }
                }
            }
            loadUrl(recycleUrl)
        }
        scheduleRecycleCheck(pooledWebView, recycleGeneration)
    }

    /**
     * 回收入池完全依赖 onPageFinished 回调；页面崩溃、被拦截或改写 URL 时回调不会到达，
     * 该实例既不在 inUsePool 也不在 idlePool，startCleanupTimer 只遍历 idlePool 扫不到它，
     * 会既不销毁也不复用。这里按回收代号做一次超时兜底，代号已变说明它已被重新回收过。
     */
    private fun scheduleRecycleCheck(pooledWebView: PooledWebView, generation: Long) {
        cleanupScope.launch {
            delay(RECYCLE_TIME_OUT)
            val stuck = synchronized(this@WebViewPool) {
                if (pooledWebView in recyclingPool && pooledWebView.recycleGeneration == generation) {
                    recyclingPool.remove(pooledWebView)
                    // 迟到的 onPageFinished 看到 isInUse=false 会直接返回，不会把已销毁实例推回池
                    pooledWebView.isInUse = false
                    true
                } else {
                    false
                }
            }
            if (stuck) {
                runCatching { pooledWebView.realWebView.destroy() }
            }
        }
    }

    private fun createNewWebView(): PooledWebView {
        val webView = VisibleWebView(MutableContextWrapper(appCtx))
        preInitWebView(webView)
        return PooledWebView(webView, generateId())
    }

    private fun generateId(): String {
        return "web_${System.currentTimeMillis()}_${Random.nextLong()}"
    }

    // 初始化
    @SuppressLint("SetJavaScriptEnabled")
    private fun preInitWebView(webView: WebView) {
        webView.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        webView.settings.apply {
            javaScriptEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowContentAccess = true
            builtInZoomControls = true
            displayZoomControls = false
            textZoom = 100
        }
    }

    private fun startCleanupTimer() {
        if (cleanupJob?.isActive == true) return
        cleanupJob = cleanupScope.launch {
            while (true) {
                delay(30_000) // 每30秒执行一次清理
                val now = System.currentTimeMillis()
                val toRemove = mutableListOf<PooledWebView>()
                var shouldCancel = false
                synchronized(this@WebViewPool) {
                    for ((index, pooled) in idlePool.withIndex()) {
                        val timeout = if (index == 0) {
                            IDLE_TIME_OUT_LAST
                        } else {
                            IDLE_TIME_OUT
                        }
                        if (now - pooled.lastUseTime > timeout) {
                            toRemove.add(pooled)
                        }
                    }
                    toRemove.forEach { pooled ->
                        idlePool.remove(pooled)
                        try {
                            pooled.realWebView.destroy()
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                    if (idlePool.isEmpty()) {
                        shouldCancel = true
                    }
                }
                if (shouldCancel) {
                    needInitialize = true
                    this@launch.cancel()
                }
            }
        }
    }

}
