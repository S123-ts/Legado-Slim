package io.legado.app.ui.widget.recycler.scroller

interface FastScrollStateChangeListener {

    fun onFastScrollStart(fastScroller: FastScroller)

    fun onFastScrollStop(fastScroller: FastScroller)
}