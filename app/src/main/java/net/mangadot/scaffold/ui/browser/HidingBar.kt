package net.mangadot.scaffold.ui.browser

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.animation.DecelerateInterpolator
import android.webkit.WebView

/**
 * Slides the address bar away while a page is read downwards, and back on the way up. The page grows
 * by the bar's height just before the bar leaves and shrinks just after it's back, so its layout is
 * worked out once each way rather than on every frame.
 */
class HidingBar(
    private val bar: View,
    private val page: View,
    private val mayHide: () -> Boolean
) {

    private val density = bar.resources.displayMetrics.density
    private val curve = DecelerateInterpolator(1.6f)
    private var hidden = false
    private var travelled = 0
    private var settledAt = 0L

    fun watch(web: WebView, isShown: () -> Boolean) {
        web.setOnScrollChangeListener { _, _, y, _, oldY -> if (isShown()) scrolled(web, y, y - oldY) }
    }

    private fun scrolled(web: WebView, y: Int, by: Int) {
        if (hidden && y <= 0) return show()
        // Moving the page under a finger scrolls it back by as much, which isn't the reader turning round
        if (SystemClock.uptimeMillis() < settledAt) return
        if ((by > 0) != (travelled > 0)) travelled = 0
        travelled += by
        if (!hidden && travelled > HIDE_AFTER_DP * density && y > bar.height && isLong(web) && mayHide() && !isExploredByTouch()) {
            hide()
        } else if (hidden && travelled < -SHOW_AFTER_DP * density) {
            show()
        }
    }

    // On a page barely longer than the screen, the extra room would leave nothing to scroll back with
    @Suppress("DEPRECATION")
    private fun isLong(web: WebView) = web.contentHeight * web.scale > web.height + 3 * bar.height

    // Someone finding buttons by touch needs them to stay put
    private fun isExploredByTouch() =
        bar.context.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled

    private fun hide() {
        hidden = true
        extendPage(bar.height)
        slide(-bar.height.toFloat(), null)
    }

    fun show(animated: Boolean = true) {
        travelled = 0
        if (!hidden) return
        hidden = false
        if (animated) {
            slide(0f) { extendPage(0) }
        } else {
            bar.animate().cancel()
            page.animate().cancel()
            bar.translationY = 0f
            page.translationY = 0f
            extendPage(0)
        }
    }

    private fun slide(to: Float, then: (() -> Unit)?) {
        travelled = 0
        settledAt = SystemClock.uptimeMillis() + SLIDE_MS + SETTLE_MS
        bar.animate().translationY(to).setDuration(SLIDE_MS).setInterpolator(curve).start()
        page.animate().translationY(to).setDuration(SLIDE_MS).setInterpolator(curve)
            .withEndAction { if (hidden == (to != 0f)) then?.invoke() }.start()
    }

    /** Lets the page reach [extra] pixels below the screen, which moving it up then brings into view. */
    private fun extendPage(extra: Int) {
        val params = page.layoutParams as ViewGroup.MarginLayoutParams
        if (params.bottomMargin == -extra) return
        params.bottomMargin = -extra
        page.layoutParams = params
    }

    private companion object {
        const val HIDE_AFTER_DP = 24
        const val SHOW_AFTER_DP = 40
        const val SLIDE_MS = 200L
        const val SETTLE_MS = 80L
    }
}
