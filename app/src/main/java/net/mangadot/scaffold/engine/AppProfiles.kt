package net.mangadot.scaffold.engine

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Chooses whose cookies and site storage a page uses. Web apps and the browsers share one set, so
 * signing in once (to Google, say) carries everywhere. An app set to keep its own login gets a set
 * of its own instead, so a second account on the same site can sit beside the first, and removing
 * that app logs it out. On a WebView too old for profiles, everything shares the default one.
 */
@SuppressLint("RequiresFeature")
object AppProfiles {

    private const val PREFS_NAME = "scraffold_profiles"
    private const val KEY_PENDING_DELETE = "pending_delete"
    private const val KEY_OWN_LOGIN = "own_login"
    private const val INCOGNITO_PROFILE = "scraffold_incognito"

    internal const val DEFAULT_HTTP_CACHE_QUOTA_BYTES = 150L * 1024L * 1024L
    internal const val APP_HTTP_CACHE_QUOTA_BYTES = 64L * 1024L * 1024L
    internal const val INCOGNITO_HTTP_CACHE_QUOTA_BYTES = 16L * 1024L * 1024L

    @Volatile
    private var defaultQuotaApplied = false

    /** Whether an app can keep a login of its own on this device. */
    val supported: Boolean
        get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    fun profileName(appId: String) = "app_$appId"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun keepsOwnLogin(context: Context, appId: String): Boolean {
        return appId in prefs(context).getStringSet(KEY_OWN_LOGIN, emptySet()).orEmpty()
    }

    /** Takes effect the next time the app opens. Turning it off removes the isolated profile to reclaim storage. */
    fun setKeepsOwnLogin(context: Context, appId: String, own: Boolean) {
        val apps = prefs(context).getStringSet(KEY_OWN_LOGIN, emptySet()).orEmpty()
        prefs(context).edit().putStringSet(KEY_OWN_LOGIN, if (own) apps + appId else apps - appId).apply()
    }

    fun allOwnLogin(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_OWN_LOGIN, emptySet()).orEmpty().toSet()

    fun restoreOwnLogin(context: Context, appIds: Collection<String>) {
        if (appIds.isEmpty()) return
        val next = allOwnLogin(context) + appIds
        prefs(context).edit().putStringSet(KEY_OWN_LOGIN, next).apply()
    }

    // Null for the shared set, which is the WebView's default profile
    private fun ownProfile(context: Context, appId: String?): String? {
        if (!supported || appId.isNullOrEmpty() || !keepsOwnLogin(context, appId)) return null
        return profileName(appId)
    }

    /** Must run before the WebView loads anything or has a JavaScript interface added. */
    fun attach(webView: WebView, appId: String?) {
        (webView as? DeckWebView)?.appId = appId
        val name = ownProfile(webView.context, appId)
        if (name == null) {
            applyDefaultHttpCacheQuota()
            return
        }
        val profile = ProfileStore.getInstance().getOrCreateProfile(name)
        applyHttpCacheQuota(profile, APP_HTTP_CACHE_QUOTA_BYTES)
        WebViewCompat.setProfile(webView, name)
        ServiceWorkerBlocker.watch(webView.context, profile, appId)
    }

    private fun applyDefaultHttpCacheQuota() {
        if (defaultQuotaApplied || !supported) return
        defaultQuotaApplied = true
        runCatching {
            ProfileStore.getInstance().getProfile(androidx.webkit.Profile.DEFAULT_PROFILE_NAME)?.let {
                applyHttpCacheQuota(it, DEFAULT_HTTP_CACHE_QUOTA_BYTES)
            }
        }
    }

    private fun applyHttpCacheQuota(profile: androidx.webkit.Profile, quotaBytes: Long) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.HTTP_CACHE_MANAGER)) {
            runCatching { profile.httpCache.setQuotaBytes(quotaBytes) }
        }
    }

    fun cookies(context: Context, appId: String?): CookieManager {
        val name = ownProfile(context, appId) ?: return CookieManager.getInstance()
        return ProfileStore.getInstance().getOrCreateProfile(name).cookieManager
    }

    /** Signs the shared set out of everything. Apps that keep their own login are left alone. */
    fun clearShared() {
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
    }

    /** Attaches an ephemeral incognito WebView profile when MultiProfile is supported. */
    fun attachIncognito(webView: WebView): CookieManager {
        (webView as? DeckWebView)?.appId = null
        if (!supported) return CookieManager.getInstance()
        val profile = ProfileStore.getInstance().getOrCreateProfile(INCOGNITO_PROFILE)
        applyHttpCacheQuota(profile, INCOGNITO_HTTP_CACHE_QUOTA_BYTES)
        WebViewCompat.setProfile(webView, INCOGNITO_PROFILE)
        ServiceWorkerBlocker.watch(webView.context, profile, null)
        return profile.cookieManager
    }

    /** Clears and deletes the ephemeral incognito profile once its tabs are closed. */
    fun clearIncognito(context: Context) {
        if (!supported) return
        runCatching {
            val profile = ProfileStore.getInstance().getProfile(INCOGNITO_PROFILE)
            profile?.cookieManager?.removeAllCookies(null)
            profile?.webStorage?.deleteAllData()
            ProfileStore.getInstance().deleteProfile(INCOGNITO_PROFILE)
        }.onFailure {
            val pending = prefs(context).getStringSet(KEY_PENDING_DELETE, emptySet()).orEmpty()
            prefs(context).edit().putStringSet(KEY_PENDING_DELETE, pending + INCOGNITO_PROFILE).apply()
        }
    }

    /** Erases a removed app's own logins and site data. A profile still in use is retried on the next launch. */
    fun delete(context: Context, appId: String) {
        setKeepsOwnLogin(context, appId, false)
        if (!supported) return
        val pending = prefs(context).getStringSet(KEY_PENDING_DELETE, emptySet()).orEmpty()
        val name = profileName(appId)
        try {
            ProfileStore.getInstance().deleteProfile(name)
        } catch (e: IllegalStateException) {
            prefs(context).edit().putStringSet(KEY_PENDING_DELETE, pending + name).apply()
        }
    }

    fun deletePending(context: Context) {
        if (!supported) return
        val pending = prefs(context).getStringSet(KEY_PENDING_DELETE, emptySet()).orEmpty()
        if (pending.isEmpty()) return
        val remaining = pending.filterNot { name ->
            try {
                ProfileStore.getInstance().deleteProfile(name)
                true
            } catch (e: IllegalStateException) {
                false
            }
        }
        prefs(context).edit().putStringSet(KEY_PENDING_DELETE, remaining.toSet()).apply()
    }

    /**
     * Reconciles on-disk Chromium profiles against active isolated apps. Removes abandoned
     * incognito profiles (after crashes or task swipes) and orphaned app_<id> profiles whose app
     * was removed or switched back to shared logins.
     */
    fun reconcileProfiles(context: Context, validAppIds: Set<String>) {
        val own = allOwnLogin(context)
        val validOwn = own.intersect(validAppIds)
        if (validOwn != own) {
            prefs(context).edit().putStringSet(KEY_OWN_LOGIN, validOwn).apply()
        }
        if (!supported) return
        deletePending(context)
        val keepNames = validOwn.map(::profileName).toSet()
        val store = runCatching { ProfileStore.getInstance() }.getOrNull() ?: return
        val existing = runCatching { store.allProfileNames }.getOrNull().orEmpty()
        val failed = mutableSetOf<String>()
        for (name in existing) {
            if (name == androidx.webkit.Profile.DEFAULT_PROFILE_NAME) continue
            val isStaleIncognito = name == INCOGNITO_PROFILE && !WebLifecycle.hasLiveWebViews()
            val isOrphanedApp = name.startsWith("app_") && name !in keepNames
            if (isStaleIncognito || isOrphanedApp) {
                runCatching {
                    store.getProfile(name)?.let {
                        it.cookieManager.removeAllCookies(null)
                        it.webStorage.deleteAllData()
                    }
                    store.deleteProfile(name)
                }.onFailure { failed += name }
            }
        }
        if (failed.isNotEmpty()) {
            val pending = prefs(context).getStringSet(KEY_PENDING_DELETE, emptySet()).orEmpty()
            prefs(context).edit().putStringSet(KEY_PENDING_DELETE, pending + failed).apply()
        }
    }
}
