package net.mangadot.scaffold.engine

import android.os.Bundle
import android.os.Parcel
import android.webkit.WebView

/**
 * Keeps a page's state small enough to hand to Android when its screen goes away. Android closes the whole
 * app over a state that's too big, and sites decide how big it gets: YouTube Music keeps hundreds of
 * kilobytes with each page in its history.
 */
object PageState {

    // Everything the app passes to Android at one time has to fit in about a megabyte
    private const val LIMIT_BYTES = 200 * 1024

    /**
     * Saves [webView]'s page and history into [outState], or nothing when they're too big. Coming back
     * then starts from the page's address, which has to be saved beside this.
     */
    fun save(webView: WebView, outState: Bundle) {
        val state = Bundle()
        webView.saveState(state)
        if (sizeOf(state) <= LIMIT_BYTES) outState.putAll(state)
    }

    private fun sizeOf(state: Bundle): Int {
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(state)
            return parcel.dataSize()
        } finally {
            parcel.recycle()
        }
    }
}
