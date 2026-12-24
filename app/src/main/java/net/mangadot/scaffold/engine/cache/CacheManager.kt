package net.mangadot.scaffold.engine.cache

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.mangadot.scaffold.engine.WebLifecycle
import java.io.File
import java.text.DecimalFormat

/**
 * Manages Scaffandor storage & cache lifecycle:
 * - Tracks HTTP cache, code cache, external cache, and safe non-login WebView caches
 *   (Service Worker CacheStorage/ScriptCache, GPUCache/ShaderCache, blob_storage, Crash Reports)
 * - Strictly preserves persistent logins (Cookies, Local Storage, Session Storage, IndexedDB)
 * - Avoids unlinking live Chromium SimpleCache files while WebViews are active in the process
 * - Automatic clearing above 300 MB across shelf resume, background idle, and cold startup
 */
object CacheManager {

    const val DEFAULT_AUTO_PURGE_LIMIT_MB = 300L
    /** Subfolder of cacheDir reserved for the compiled adblock snapshot, never wiped by HTTP purges. */
    const val PROTECTED_CACHE_DIR = "shield_engine"
    private const val BYTES_PER_MB = 1024L * 1024L
    private const val PREFS_NAME = "scraffold_cache_state"
    private const val KEY_PENDING_DEEP_PURGE = "pending_deep_purge"
    private const val KEY_LAST_BG_CHECK = "last_bg_check"
    private const val BG_CHECK_INTERVAL_MS = 30L * 60L * 1000L

    /**
     * Explicit allowlist of cache-only directories inside app_webview and its profile folders.
     * Logins (Cookies, Local Storage, Session Storage, IndexedDB, Web Data) are never included.
     */
    internal val SAFE_WEBVIEW_CACHE_PATHS = listOf(
        "Service Worker/CacheStorage",
        "Service Worker/ScriptCache",
        "GPUCache",
        "DawnGraphiteCache",
        "DawnWebGPUCache",
        "GrShaderCache",
        "ShaderCache",
        "Code Cache",
        "Cache",
        "blob_storage",
        "Crash Reports",
        "Crashpad"
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun webViewRootDir(context: Context): File =
        File(context.applicationInfo.dataDir, "app_webview")

    suspend fun getCacheSizeBytes(context: Context): Long = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        var total = 0L
        app.cacheDir?.let { total += getFolderSize(it, skipChildName = PROTECTED_CACHE_DIR) }
        app.codeCacheDir?.let { total += getFolderSize(it) }
        app.externalCacheDir?.let { total += getFolderSize(it) }
        collectSafeWebViewCacheDirs(webViewRootDir(app)).forEach { dir ->
            total += getFolderSize(dir)
        }
        total
    }

    suspend fun getFormattedCacheSize(context: Context): String {
        val bytes = getCacheSizeBytes(context)
        val mb = bytes.toDouble() / BYTES_PER_MB
        return if (mb < 1.0) {
            "${(bytes / 1024)} KB"
        } else {
            val df = DecimalFormat("#,##0.0")
            "${df.format(mb)} MB"
        }
    }

    /**
     * Checks if current cache footprint exceeds [limitMb] and purges safely if breached.
     */
    suspend fun checkAndAutoPurge(
        context: Context,
        limitMb: Long = DEFAULT_AUTO_PURGE_LIMIT_MB
    ): Boolean = withContext(Dispatchers.IO) {
        val currentSizeMb = getCacheSizeBytes(context) / BYTES_PER_MB
        if (currentSizeMb >= limitMb) {
            purgeTemporaryHttpCache(context)
            return@withContext true
        }
        false
    }

    /** Throttled check run when all activities move to the background (covers widget/Recents launches). */
    suspend fun checkOnBackgroundIfDue(context: Context, autoPurgeEnabled: Boolean) {
        if (!autoPurgeEnabled) return
        val now = System.currentTimeMillis()
        val state = prefs(context)
        if (now - state.getLong(KEY_LAST_BG_CHECK, 0L) < BG_CHECK_INTERVAL_MS) return
        state.edit().putLong(KEY_LAST_BG_CHECK, now).apply()
        checkAndAutoPurge(context)
    }

    /**
     * Runs during Application.onCreate() before any WebView initializes, when no Chromium file
     * descriptors are open, so pending deep purges and oversized Service Worker/GPU caches can
     * be deleted cleanly without corrupting SimpleCache indexes or touching logins.
     */
    fun runStartupMaintenance(context: Context, autoPurgeEnabled: Boolean) {
        val app = context.applicationContext
        val state = prefs(app)
        val pending = state.getBoolean(KEY_PENDING_DEEP_PURGE, false)
        if (pending) {
            state.edit().putBoolean(KEY_PENDING_DEEP_PURGE, false).apply()
            purgeOnDiskSafe(app)
            return
        }
        if (!autoPurgeEnabled) return
        var total = 0L
        app.cacheDir?.let { total += getFolderSize(it, skipChildName = PROTECTED_CACHE_DIR) }
        app.codeCacheDir?.let { total += getFolderSize(it) }
        app.externalCacheDir?.let { total += getFolderSize(it) }
        collectSafeWebViewCacheDirs(webViewRootDir(app)).forEach { total += getFolderSize(it) }
        if (total / BYTES_PER_MB >= DEFAULT_AUTO_PURGE_LIMIT_MB) {
            purgeOnDiskSafe(app)
        }
    }

    /**
     * Safely evicts temporary HTTP media, shader, and Service Worker caches while preserving
     * user logins (Cookies, Local Storage, Session Storage, IndexedDB).
     */
    suspend fun purgeTemporaryHttpCache(context: Context) {
        val app = context.applicationContext
        val liveViews = WebLifecycle.liveWebViewsSnapshot()
        if (liveViews.isNotEmpty()) {
            // Let Chromium evict its own open SimpleCache safely; defer raw filesystem sweep to cold start
            withContext(Dispatchers.Main) {
                liveViews.forEach { web -> runCatching { web.clearCache(true) } }
            }
            withContext(Dispatchers.IO) {
                app.externalCacheDir?.let { deleteContents(it) }
                prefs(app).edit().putBoolean(KEY_PENDING_DEEP_PURGE, true).apply()
            }
        } else {
            withContext(Dispatchers.IO) {
                purgeOnDiskSafe(app)
                prefs(app).edit().putBoolean(KEY_PENDING_DEEP_PURGE, false).apply()
            }
        }
    }

    internal fun purgeOnDiskSafe(app: Context) {
        app.cacheDir?.let { deleteContents(it, skipChildName = PROTECTED_CACHE_DIR) }
        app.codeCacheDir?.let { deleteContents(it) }
        app.externalCacheDir?.let { deleteContents(it) }
        collectSafeWebViewCacheDirs(webViewRootDir(app)).forEach { dir ->
            deleteContents(dir)
        }
    }

    /**
     * Locates allowlisted cache-only subdirectories under [webViewRoot] (both top-level and inside
     * every profile directory such as Default/, Profile N/, and app_<id>/).
     */
    internal fun collectSafeWebViewCacheDirs(webViewRoot: File): List<File> {
        if (!webViewRoot.isDirectory) return emptyList()
        val candidates = mutableListOf<File>()
        val roots = mutableListOf(webViewRoot)
        webViewRoot.listFiles()?.forEach { child ->
            if (child.isDirectory) roots += child
        }
        val seen = HashSet<String>()
        for (base in roots) {
            for (rel in SAFE_WEBVIEW_CACHE_PATHS) {
                val target = File(base, rel)
                if (target.isDirectory && seen.add(target.path)) {
                    candidates += target
                }
            }
        }
        return candidates
    }

    internal fun getFolderSize(dir: File, skipChildName: String? = null): Long {
        var size = 0L
        val files = dir.listFiles() ?: return 0L
        for (file in files) {
            if (skipChildName != null && file.name == skipChildName) continue
            size += if (file.isDirectory) getFolderSize(file) else file.length()
        }
        return size
    }

    internal fun deleteContents(dir: File, skipChildName: String? = null) {
        val files = dir.listFiles() ?: return
        for (file in files) {
            if (skipChildName != null && file.name == skipChildName) continue
            if (file.isDirectory) {
                deleteContents(file)
            }
            file.delete()
        }
    }
}
