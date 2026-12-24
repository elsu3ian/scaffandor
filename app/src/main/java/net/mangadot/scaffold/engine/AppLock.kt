package net.mangadot.scaffold.engine

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import net.mangadot.scaffold.R
import net.mangadot.scaffold.ui.theme.CosmicAccent
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Biometric and device-credential app lock (global vault and per-app lock).
 *
 * Unlock state is strictly in-memory and timed via monotonic elapsedRealtime() so cold starts,
 * process kills, and wall-clock changes cannot bypass the lock. Locked windows also receive
 * FLAG_SECURE (when hideInRecents is enabled) and an opaque cover view before authentication.
 */
object AppLock {

    private const val PREFS_NAME = "scraffold_app_lock"
    private const val KEY_GLOBAL = "global_lock"
    private const val KEY_APPS = "locked_apps"
    private const val KEY_TIMEOUT_MS = "timeout_ms"
    private const val KEY_HIDE_RECENTS = "hide_recents"

    const val TIMEOUT_IMMEDIATE = 0L
    const val TIMEOUT_1_MIN = 60_000L
    const val TIMEOUT_5_MIN = 300_000L
    const val TIMEOUT_15_MIN = 900_000L

    val TIMEOUT_OPTIONS = listOf(
        TIMEOUT_IMMEDIATE to "Immediately",
        TIMEOUT_1_MIN to "After 1 minute",
        TIMEOUT_5_MIN to "After 5 minutes",
        TIMEOUT_15_MIN to "After 15 minutes"
    )

    private const val ALLOWED_AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    private val activeActivities = AtomicInteger(0)
    private val activeAppCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val authenticatingCount = AtomicInteger(0)

    @Volatile
    private var globalUnlocked = false

    @Volatile
    private var globalBackgroundedAt = 0L

    private val unlockedApps = ConcurrentHashMap<String, Boolean>()
    private val appBackgroundedAt = ConcurrentHashMap<String, Long>()
    private val covers = WeakHashMap<Activity, View>()
    private val backGuards = WeakHashMap<Activity, OnBackPressedCallback>()
    private val prompting = WeakHashMap<Activity, Boolean>()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun canAuthenticate(context: Context): Boolean {
        val status = BiometricManager.from(context.applicationContext)
            .canAuthenticate(ALLOWED_AUTHENTICATORS)
        return status == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun isGlobalEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_GLOBAL, false)

    fun setGlobalEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_GLOBAL, enabled).apply()
        if (enabled) {
            globalUnlocked = true
            globalBackgroundedAt = 0L
        } else {
            globalUnlocked = false
            globalBackgroundedAt = 0L
        }
    }

    fun isAppLocked(context: Context, appId: String?): Boolean {
        if (appId.isNullOrEmpty()) return false
        return appId in prefs(context).getStringSet(KEY_APPS, emptySet()).orEmpty()
    }

    fun setAppLocked(context: Context, appId: String, locked: Boolean) {
        val current = prefs(context).getStringSet(KEY_APPS, emptySet()).orEmpty()
        prefs(context).edit().putStringSet(KEY_APPS, if (locked) current + appId else current - appId).apply()
        if (locked) {
            unlockedApps[appId] = true
            appBackgroundedAt.remove(appId)
        } else {
            unlockedApps.remove(appId)
            appBackgroundedAt.remove(appId)
        }
    }

    fun lockedAppCount(context: Context): Int =
        prefs(context).getStringSet(KEY_APPS, emptySet()).orEmpty().size

    fun clearApp(context: Context, appId: String) = setAppLocked(context, appId, false)

    fun timeoutMs(context: Context): Long =
        prefs(context).getLong(KEY_TIMEOUT_MS, TIMEOUT_1_MIN)

    fun setTimeoutMs(context: Context, ms: Long) {
        prefs(context).edit().putLong(KEY_TIMEOUT_MS, ms.coerceAtLeast(0L)).apply()
    }

    fun timeoutLabel(ms: Long): String =
        TIMEOUT_OPTIONS.firstOrNull { it.first == ms }?.second ?: "After 1 minute"

    fun hideInRecents(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HIDE_RECENTS, true)

    fun setHideInRecents(context: Context, hide: Boolean) {
        prefs(context).edit().putBoolean(KEY_HIDE_RECENTS, hide).apply()
    }

    fun isProtected(context: Context, appId: String?): Boolean =
        isGlobalEnabled(context) || isAppLocked(context, appId)

    /** Pure decision function, also covered by JVM unit tests. */
    internal fun isExpired(unlocked: Boolean, backgroundedAt: Long, nowElapsed: Long, timeoutMs: Long): Boolean {
        if (!unlocked) return true
        if (backgroundedAt <= 0L) return false
        if (timeoutMs <= 0L) return true
        return (nowElapsed - backgroundedAt) >= timeoutMs
    }

    fun requiresUnlock(context: Context, appId: String?, nowElapsed: Long = SystemClock.elapsedRealtime()): Boolean {
        if (!isProtected(context, appId)) return false
        val timeout = timeoutMs(context)
        if (isGlobalEnabled(context) && isExpired(globalUnlocked, globalBackgroundedAt, nowElapsed, timeout)) {
            return true
        }
        if (!appId.isNullOrEmpty() && isAppLocked(context, appId)) {
            val appUnlocked = unlockedApps[appId] == true
            val bgAt = appBackgroundedAt[appId] ?: 0L
            if (isExpired(appUnlocked, bgAt, nowElapsed, timeout)) return true
        }
        return false
    }

    fun markUnlocked(appId: String?) {
        globalUnlocked = true
        globalBackgroundedAt = 0L
        if (!appId.isNullOrEmpty()) {
            unlockedApps[appId] = true
            appBackgroundedAt.remove(appId)
        }
    }

    fun lockNow() {
        globalUnlocked = false
        globalBackgroundedAt = 0L
        unlockedApps.clear()
        appBackgroundedAt.clear()
    }

    fun applyWindowPrivacy(activity: Activity, appId: String?) {
        val secure = isProtected(activity, appId) && hideInRecents(activity)
        if (secure) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    fun onActivityStarted(appId: String?) {
        activeActivities.incrementAndGet()
        if (!appId.isNullOrEmpty()) {
            activeAppCounts.computeIfAbsent(appId) { AtomicInteger(0) }.incrementAndGet()
        }
    }

    fun onActivityStopped(activity: Activity, appId: String?) {
        if (activity.isChangingConfigurations) return
        val remainingGlobal = activeActivities.decrementAndGet().coerceAtLeast(0)
        val now = SystemClock.elapsedRealtime()
        val isAuthInFlight = authenticatingCount.get() > 0

        if (!appId.isNullOrEmpty()) {
            val count = activeAppCounts[appId]?.decrementAndGet()?.coerceAtLeast(0) ?: 0
            if (count == 0 && !isAuthInFlight && isAppLocked(activity, appId)) {
                if (timeoutMs(activity) == TIMEOUT_IMMEDIATE) {
                    unlockedApps.remove(appId)
                    appBackgroundedAt.remove(appId)
                } else {
                    appBackgroundedAt[appId] = now
                }
            }
        }

        if (remainingGlobal == 0 && !isAuthInFlight && isGlobalEnabled(activity)) {
            if (timeoutMs(activity) == TIMEOUT_IMMEDIATE) {
                globalUnlocked = false
                globalBackgroundedAt = 0L
            } else {
                globalBackgroundedAt = now
            }
        }
    }

    fun onActivityDestroyed(activity: Activity) {
        covers.remove(activity)
        backGuards.remove(activity)?.remove()
        if (prompting.remove(activity) == true) {
            authenticatingCount.decrementAndGet().coerceAtLeast(0)
        }
    }

    /**
     * Covers [activity] with an opaque shield and runs BiometricPrompt when locked.
     * Returns true if already unlocked, false if locked (invoking [onUnlocked] upon success).
     */
    fun enforce(activity: FragmentActivity, appId: String?, onUnlocked: (() -> Unit)? = null): Boolean {
        applyWindowPrivacy(activity, appId)
        if (!requiresUnlock(activity, appId)) {
            // Returned within the grace period: reset background timestamps so active usage never times out
            if (globalUnlocked) globalBackgroundedAt = 0L
            if (!appId.isNullOrEmpty() && unlockedApps[appId] == true) appBackgroundedAt.remove(appId)
            removeCover(activity)
            return true
        }
        showCover(activity, appId, onUnlocked)
        if (prompting[activity] != true) {
            launchPrompt(activity, appId, onUnlocked)
        }
        return false
    }

    /** One-shot verification used before disabling global or per-app lock in settings. */
    fun authenticateOnce(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onCancel: () -> Unit = {}
    ) {
        if (!canAuthenticate(activity)) {
            onCancel()
            return
        }
        authenticatingCount.incrementAndGet()
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(activity, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                authenticatingCount.decrementAndGet().coerceAtLeast(0)
                onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                authenticatingCount.decrementAndGet().coerceAtLeast(0)
                onCancel()
            }
        })
        prompt.authenticate(buildPromptInfo(title, subtitle))
    }

    private fun launchPrompt(activity: FragmentActivity, appId: String?, onUnlocked: (() -> Unit)?) {
        if (!canAuthenticate(activity)) {
            // Device lock screen was removed after AppLock was enabled; avoid permanent lockout
            markUnlocked(appId)
            removeCover(activity)
            onUnlocked?.invoke()
            return
        }
        prompting[activity] = true
        authenticatingCount.incrementAndGet()
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(activity, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                if (prompting.remove(activity) == true) {
                    authenticatingCount.decrementAndGet().coerceAtLeast(0)
                }
                markUnlocked(appId)
                removeCover(activity)
                onUnlocked?.invoke()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (prompting.remove(activity) == true) {
                    authenticatingCount.decrementAndGet().coerceAtLeast(0)
                }
                // Keep the opaque cover mounted so dismissed prompts never expose content
            }
        })
        val title = if (appId.isNullOrEmpty()) "Unlock Scaffandor" else "Unlock app"
        val subtitle = "Verify with biometrics or device PIN to continue"
        prompt.authenticate(buildPromptInfo(title, subtitle))
    }

    private fun buildPromptInfo(title: String, subtitle: String): BiometricPrompt.PromptInfo {
        val builder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
        } else {
            @Suppress("DEPRECATION")
            builder.setDeviceCredentialAllowed(true)
        }
        return builder.build()
    }

    private fun showCover(activity: FragmentActivity, appId: String?, onUnlocked: (() -> Unit)?) {
        val existing = covers[activity]
        if (existing != null && existing.parent != null) {
            existing.visibility = View.VISIBLE
            existing.bringToFront()
            return
        }
        val d = activity.resources.displayMetrics.density
        val cover = FrameLayout(activity).apply {
            setBackgroundColor(ContextCompat.getColor(activity, R.color.bg_primary))
            isClickable = true
            isFocusable = true
            elevation = 64 * d
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding((28 * d).toInt(), (28 * d).toInt(), (28 * d).toInt(), (28 * d).toInt())
        }
        val title = TextView(activity).apply {
            text = if (appId.isNullOrEmpty()) "Scaffandor is locked" else "App is locked"
            setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            textSize = 20f
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        val note = TextView(activity).apply {
            text = "Verify your identity to view this screen."
            setTextColor(ContextCompat.getColor(activity, R.color.text_muted))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, (8 * d).toInt(), 0, (24 * d).toInt())
        }
        val unlockBtn = TextView(activity).apply {
            text = "Unlock"
            setTextColor(Color.BLACK)
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setBackgroundColor(CosmicAccent.color)
            setPadding((28 * d).toInt(), (12 * d).toInt(), (28 * d).toInt(), (12 * d).toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (prompting[activity] != true) launchPrompt(activity, appId, onUnlocked)
            }
        }
        val closeBtn = TextView(activity).apply {
            text = "Close"
            setTextColor(ContextCompat.getColor(activity, R.color.text_muted))
            textSize = 13f
            setPadding((20 * d).toInt(), (16 * d).toInt(), (20 * d).toInt(), (8 * d).toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener { activity.finish() }
        }
        content.addView(title)
        content.addView(note)
        content.addView(unlockBtn)
        content.addView(closeBtn)
        cover.addView(
            content,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        root.addView(
            cover,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        cover.bringToFront()
        covers[activity] = cover
        if (backGuards[activity] == null) {
            val guard = object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    activity.finish()
                }
            }
            activity.onBackPressedDispatcher.addCallback(activity, guard)
            backGuards[activity] = guard
        }
    }

    private fun removeCover(activity: Activity) {
        backGuards.remove(activity)?.remove()
        val cover = covers.remove(activity) ?: return
        (cover.parent as? ViewGroup)?.removeView(cover)
    }
}
