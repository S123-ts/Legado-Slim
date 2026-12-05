package io.legado.app.ui.book.read

object ReadAloudBarVisibility {
    /** 朗读中且阅读菜单展开时显示浮条；对话框、搜索等其它面板会通过 chromeVisible=false 隐藏。 */
    fun shouldShow(isRun: Boolean, chromeVisible: Boolean): Boolean = isRun && chromeVisible
}
