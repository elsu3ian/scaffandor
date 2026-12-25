package net.mangadot.scaffold.engine

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Coordinates process-wide WebView timer suspension with Android activity visibility and
 * background media playback. WebView.onPause() alone does not stop JavaScript timers across
 * backgrounded tasks; pauseTimers() is invoked once every Scaffandor activity has stopped and
 * no WebView is actively playing background media.
 */
object WebLifecycle {

    private const val BACKGROUND_DEBOUNCE_MS = 500L

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val liveWebViews = WeakHashMap<DeckWebView, Unit>()
    private val backgroundListeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    private var installed = false

    @Volatile
    private var startedActivities = 0

    @Volatile
    private var timersPaused = false

    private val backgroundTask = Runnable {
        syncTimers()
        if (startedActivities == 0) {
            backgroundListeners.forEach { runCatching { it() } }
        }
    }

    fun install(application: Application) {
        if (installed) return
        installed = true
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
                mainHandler.removeCallbacks(backgroundTask)
                syncTimers()
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                if (startedActivities == 0) {
                    mainHandler.removeCallbacks(backgroundTask)
                    mainHandler.postDelayed(backgroundTask, BACKGROUND_DEBOUNCE_MS)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    fun register(webView: DeckWebView) {
        synchronized(liveWebViews) {
            liveWebViews[webView] = Unit
        }
        if (timersPaused && !shouldPauseTimers(startedActivities, hasBackgroundMedia())) {
            syncTimers()
        }
    }

    fun unregister(webView: DeckWebView) {
        synchronized(liveWebViews) {
            liveWebViews.remove(webView)
        }
    }

    fun addBackgroundListener(listener: () -> Unit) {
        backgroundListeners.add(listener)
    }

    fun hasLiveWebViews(): Boolean = synchronized(liveWebViews) { liveWebViews.isNotEmpty() }

    fun liveWebViewsSnapshot(): List<DeckWebView> = synchronized(liveWebViews) { liveWebViews.keys.toList() }

    /** Re-evaluates global WebView timer state when background media starts or ends. */
    fun onKeepRunningChanged() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            syncTimers()
        } else {
            mainHandler.post { syncTimers() }
        }
    }

    private fun hasBackgroundMedia(): Boolean {
        if (MediaPlaybackService.isActive) return true
        return synchronized(liveWebViews) { liveWebViews.keys.any { it.keepRunningHidden } }
    }

    private fun syncTimers() {
        val wantPaused = shouldPauseTimers(startedActivities, hasBackgroundMedia())
        if (wantPaused == timersPaused) return
        val anyView = synchronized(liveWebViews) { liveWebViews.keys.firstOrNull() } ?: run {
            timersPaused = false
            return
        }
        timersPaused = wantPaused
        runCatching {
            if (wantPaused) anyView.pauseTimers() else anyView.resumeTimers()
        }
    }

    /** Pure decision rule for JVM unit tests. */
    internal fun shouldPauseTimers(startedCount: Int, hasBackgroundMedia: Boolean): Boolean {
        return startedCount <= 0 && !hasBackgroundMedia
    }

    /** Whether a page keeps the screen on. The engine [asked] for more than videos being [watched]. */
    internal fun shouldHoldScreen(asked: Boolean, watched: Boolean, savingFile: Boolean): Boolean {
        return savingFile || (asked && watched)
    }
}
