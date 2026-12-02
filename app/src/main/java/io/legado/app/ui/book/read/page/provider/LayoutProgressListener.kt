package io.legado.app.ui.book.read.page.provider

import io.legado.app.ui.book.read.page.entities.TextPage

interface LayoutProgressListener {

    fun onLayoutPageCompleted(index: Int, page: TextPage) {}

    fun onLayoutCompleted() {}

    fun onLayoutException(e: Throwable) {}

}
