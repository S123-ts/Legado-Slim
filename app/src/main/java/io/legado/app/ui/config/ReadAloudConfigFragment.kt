package io.legado.app.ui.config

import io.legado.app.R
import io.legado.app.ui.book.read.config.ReadConfigFragment

/**
 * 设置页「阅读与听书」：同一页依次展示阅读常用与听书常用。
 */
class ReadAloudConfigFragment : ReadConfigFragment() {

    override val showAloud: Boolean get() = true
    override val pageTitleRes: Int get() = R.string.read_and_aloud

}
