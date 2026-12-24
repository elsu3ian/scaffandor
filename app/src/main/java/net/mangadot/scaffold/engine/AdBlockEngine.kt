package net.mangadot.scaffold.engine

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.mangadot.scaffold.engine.cache.CacheManager
import net.mangadot.scaffold.ui.browser.BrowserAddress
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * The shield: Brave's adblock-rust ([AdblockNative]) running the lists from [FilterLists]. Until
 * those have downloaded, a short built-in list still covers the largest ad networks.
 */
class AdBlockEngine private constructor(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val firstLoad = CountDownLatch(1)
    // Rebuildable compiled snapshot lives in a protected cacheDir folder rather than User Data
    private val cacheDir = File(context.cacheDir, CacheManager.PROTECTED_CACHE_DIR)

    // Telemetry
    private val statsPrefs = context.getSharedPreferences(STATS_PREFS_NAME, Context.MODE_PRIVATE)
    private val totalBlocked = AtomicLong(statsPrefs.getLong(KEY_TOTAL_BLOCKED, 0L))
    private val blockedByApp = ConcurrentHashMap<String, AtomicLong>()

    val totalBlockedRequests: Long
        get() = totalBlocked.get()

    @Volatile
    var ruleCount: Int = 0
        private set

    private val settingsPrefs = context.getSharedPreferences(SETTINGS_PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Whether $redirect rules that name no site answer with their stand-in, as uBlock Origin does, so
     * pages calling a blocked analytics or ad script don't break. Off, they only block, which ad-block
     * tests score higher. Rules written for a particular site always get their stand-in.
     */
    @Volatile
    var genericStandIns: Boolean = settingsPrefs.getBoolean(KEY_GENERIC_STAND_INS, false)
        set(value) {
            field = value
            settingsPrefs.edit().putBoolean(KEY_GENERIC_STAND_INS, value).apply()
        }

    init {
        statsPrefs.all.forEach { (key, value) ->
            if (key.startsWith(KEY_APP_BLOCKED_PREFIX) && value is Long) {
                blockedByApp[key.removePrefix(KEY_APP_BLOCKED_PREFIX)] = AtomicLong(value)
            }
        }
        scope.launch {
            try {
                cleanupLegacyStorage()
                FilterLists.compressLegacyFiles(context)
                loadLists(rebuild = false)
            } catch (e: Throwable) {
                Log.e(TAG, "Initial shield load failed", e)
            } finally {
                firstLoad.countDown()
            }
        }
    }

    /** Removes pre-compression snapshots from noBackupFilesDir (User Data) and stray temp dirs. */
    private fun cleanupLegacyStorage() {
        runCatching {
            listOf("shield", "shield.tmp", "shield.old").forEach { name ->
                File(context.noBackupFilesDir, name).takeIf { it.exists() }?.deleteRecursively()
            }
            listOf("${CacheManager.PROTECTED_CACHE_DIR}.tmp", "${CacheManager.PROTECTED_CACHE_DIR}.old").forEach { name ->
                File(context.cacheDir, name).takeIf { it.exists() }?.deleteRecursively()
            }
        }
    }

    /**
     * The engine kept from the last build loads in moments; parsing every list again is for when they
     * change, or [UserRules] did. One build at a time, so the last change is the one that stays.
     */
    @Synchronized
    private fun loadLists(rebuild: Boolean) {
        val started = SystemClock.elapsedRealtime()
        val files = FilterLists.files(context)
        val resources = FilterLists.resources(context).map { it.path }.toTypedArray()
        val mine = UserRules.load(context)
        val stamp = cacheStamp(mine)
        val mineStamp = File(cacheDir, USER_RULES_STAMP)
        val mineKept = runCatching { mineStamp.readText() }.getOrNull() == stamp
        var count = if (!rebuild && mineKept && files.isNotEmpty()) AdblockNative.restore(cacheDir.path, resources) else -1
        if (count < 0) {
            val keep = cacheDir.path.takeIf { files.isNotEmpty() }
            val trackers = FilterLists.trackerFiles(context).map { it.path }.toTypedArray()
            val trusted = FilterLists.trustedFiles(context).map { it.path }.toTypedArray()
            count = AdblockNative.build(files.map { it.path }.toTypedArray(), trackers, trusted, BUILT_IN_RULES + "\n" + mine, resources, keep)
            if (keep != null && count >= 0 && File(cacheDir, "count.txt").isFile) {
                runCatching { mineStamp.writeText(stamp) }
            }
        }
        ruleCount = count.coerceAtLeast(0)
        Log.i(TAG, "Loaded $ruleCount rules in ${SystemClock.elapsedRealtime() - started} ms")
    }

    /** Waits, for a while at most, until the lists from last time are in. Call before an app's first page. */
    suspend fun awaitLoaded() {
        withContext(Dispatchers.IO) { firstLoad.await(FIRST_LOAD_WAIT_MS, TimeUnit.MILLISECONDS) }
    }

    /** Builds again with the person's own filters, once they've changed. */
    fun userRulesChanged(then: (() -> Unit)? = null) {
        scope.launch {
            firstLoad.await()
            loadLists(rebuild = true)
            then?.let { withContext(Dispatchers.Main) { it() } }
        }
    }

    /** Called when the shelf opens. Quiet and in the background; the app works without it. */
    fun updateListsIfDue() {
        if (FilterLists.isDue(context)) scope.launch { updateListsNow() }
    }

    suspend fun updateListsNow(): Int {
        val result = FilterLists.update(context)
        // Skip spawning a headless WebView when offline (no list server could be reached)
        var importChanged = false
        if (result.reached > 0) {
            // Without them, +js rules still find Brave's scriptlets, and $redirect rules just block
            val imported = ScriptletImport.run(context, FilterLists.SCRIPTLETS_SOURCE, FilterLists.REDIRECTS_SOURCE)
            importChanged = FilterLists.saveImport(context, imported)
            Log.i(TAG, "Scriptlets ${if (imported.scriptlets != null) "imported" else "unavailable"}, " +
                "redirect resources ${if (imported.redirects != null) "imported" else "unavailable"}")
        }
        if (result.changed > 0 || importChanged) {
            withContext(Dispatchers.IO) { loadLists(rebuild = true) }
        }
        return result.reached
    }

    /**
     * For shouldInterceptRequest, on WebView's network threads: null to let [request] through, or what
     * to answer in its place, the harmless stand-in a $redirect rule names or else a refusal. A page
     * load started right at launch waits here for the lists. What it stops is counted in [stats], as
     * an ad or a tracker.
     */
    fun intercept(request: WebResourceRequest, pageHost: String?, stats: ShieldStats? = null): WebResourceResponse? {
        // A page someone chose to open is theirs to see, and only subresources are ads
        if (request.isForMainFrame) {
            stats?.heading(request.url.host)
            return null
        }
        // Turned off for the site the page is on, or the one it's heading to
        if (ShieldSites.isOff(context, pageHost) || ShieldSites.isOff(context, stats?.top)) return null
        val uri = request.url
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase() ?: return null
        if (NEVER_BLOCKED.any { host == it || host.endsWith(".$it") } || isChallengeUrl(uri)) return null
        val refererHost = request.requestHeaders["Referer"]?.let { runCatching { Uri.parse(it).host?.lowercase() }.getOrNull() }
        if (refererHost != null && (refererHost == "challenges.cloudflare.com" || refererHost.endsWith(".challenges.cloudflare.com"))) return null

        firstLoad.await(FIRST_LOAD_WAIT_MS, TimeUnit.MILLISECONDS)
        val source = request.requestHeaders["Referer"] ?: siteUrl(pageHost)
        val url = uri.toString()
        val (type, flags) = requestTypes(request).map { kind -> kind to AdblockNative.check(url, source, kind, false) }
            .firstOrNull { it.second and AdblockNative.BLOCK != 0 } ?: return null
        totalBlocked.incrementAndGet()
        if (flags and AdblockNative.TRACKER != 0) stats?.trackers?.incrementAndGet() else stats?.ads?.incrementAndGet()
        val generic = genericStandIns && flags and AdblockNative.GENERIC_REDIRECT != 0
        if (flags and AdblockNative.REDIRECT != 0 || generic) {
            AdblockNative.redirect(url, source, type, genericStandIns)?.let { standIn(it, request) }?.let { return it }
        }
        return blockedResponse()
    }

    /**
     * What a page at [url] needs at document start, as [AdblockNative.cosmetics] gives it. Pages
     * asking from the bridge wait for the lists like requests do; the main thread doesn't.
     */
    fun cosmetics(url: String, waitForLists: Boolean): String? {
        if (waitForLists) firstLoad.await(FIRST_LOAD_WAIT_MS, TimeUnit.MILLISECONDS)
        return AdblockNative.cosmetics(url)
    }

    enum class PopupVerdict { OPEN, BLOCK, ASK }

    /**
     * For a page about to replace the one in [view], on the main thread. Says so when it stops one.
     * Rules for page loads always count; ad hosts count too unless the person tapped a link to them.
     */
    fun stopsNavigation(view: WebView, request: WebResourceRequest, pageHost: String?): Boolean {
        if (!request.isForMainFrame) return false
        if (ShieldSites.isOff(context, pageHost)) return false
        val uri = request.url
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme in PAGE_SCHEMES) return false
        if (scheme != "http" && scheme != "https") {
            // Pages that throw open the Play Store or another app by themselves, as Chrome also stops
            if (request.hasGesture() || request.isRedirect) return false
            totalBlocked.incrementAndGet()
            (view as? DeckWebView)?.shieldStats?.popups?.incrementAndGet()
            Toast.makeText(context, "Shield stopped this page opening another app", Toast.LENGTH_SHORT).show()
            return true
        }
        // A server sending a tapped link on its way is still the link that was tapped
        val tapped = request.isRedirect || (request.hasGesture() && TappedLink(view).leadsTo(uri))
        if (!blocksNavigation(uri, pageHost, popup = false, tapped = tapped)) {
            (view as? DeckWebView)?.shield?.prepare(uri.toString())
            return false
        }
        totalBlocked.incrementAndGet()
        (view as? DeckWebView)?.shieldStats?.popups?.incrementAndGet()
        Toast.makeText(context, "Shield blocked ${uri.host}", Toast.LENGTH_SHORT).show()
        return true
    }

    /**
     * For a new window's first address. A window opened by a tapped link, on the opener's own site,
     * or for signing in opens; anything else a page opened on another site is held for the person to decide.
     */
    fun judgePopup(uri: Uri, openerHost: String?, tapped: TappedLink, openerStats: ShieldStats? = null): PopupVerdict {
        if (ShieldSites.isOff(context, openerHost)) return PopupVerdict.OPEN
        val verdict = popupVerdict(uri, openerHost, tapped)
        if (verdict != PopupVerdict.OPEN) openerStats?.popups?.incrementAndGet()
        return verdict
    }

    private fun popupVerdict(uri: Uri, openerHost: String?, tapped: TappedLink): PopupVerdict {
        val followsLink = tapped.leadsTo(uri)
        if (blocksNavigation(uri, openerHost, popup = true, tapped = followsLink)) {
            totalBlocked.incrementAndGet()
            return PopupVerdict.BLOCK
        }
        if (followsLink) return PopupVerdict.OPEN
        val sameSite = AdblockNative.check(uri.toString(), siteUrl(openerHost), "other", false) and AdblockNative.THIRD_PARTY == 0
        if (openerHost != null && sameSite) return PopupVerdict.OPEN
        // Signing in through another site happens in a window the page needs to hear back from
        if (BrowserAddress.isSignIn(uri.toString())) return PopupVerdict.OPEN
        return PopupVerdict.ASK
    }

    // Decided on the main thread, so it goes with whatever lists have loaded rather than waiting for them
    private fun blocksNavigation(uri: Uri, sourceHost: String?, popup: Boolean, tapped: Boolean): Boolean {
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.lowercase() ?: return false
        if (NEVER_BLOCKED.any { host == it || host.endsWith(".$it") } || isChallengeUrl(uri)) return false
        val url = uri.toString()
        val source = siteUrl(sourceHost)
        // Rules written for page loads always count, and for a new window so do the lists' $popup rules
        if (AdblockNative.check(url, source, "document", false) and AdblockNative.BLOCK != 0) return true
        if (popup && AdblockNative.check(url, source, "document", true) and AdblockNative.BLOCK != 0) return true
        if (tapped) return false
        // Rules for an ad host's requests count too when nobody tapped for it, unless a site is moving between its own pages
        val flags = AdblockNative.check(url, source, "other", false)
        return flags and AdblockNative.BLOCK != 0 && flags and AdblockNative.THIRD_PARTY != 0
    }

    /**
     * WebView doesn't say what a request is for, so this works from its Accept header and file
     * extension. Where those don't tell, it's whichever of the usual two a rule would stop.
     */
    private fun requestTypes(request: WebResourceRequest): List<String> {
        val accept = request.requestHeaders["Accept"].orEmpty()
        val path = request.url.path.orEmpty().lowercase()
        val extension = path.substringAfterLast('.', "")
        return when {
            accept.startsWith("text/css") || extension == "css" -> STYLESHEET
            accept.startsWith("image/") || extension in IMAGE_EXTENSIONS -> IMAGE
            accept.startsWith("text/html") -> SUBDOCUMENT
            extension == "js" || extension == "mjs" -> SCRIPT
            extension in FONT_EXTENSIONS -> FONT
            extension in MEDIA_EXTENSIONS -> MEDIA
            else -> UNSURE
        }
    }

    private fun siteUrl(host: String?): String = host?.takeIf { it.isNotEmpty() }?.let { "https://$it/" }.orEmpty()

    /**
     * A stand-in from its data URL, readable from whichever site asked: answers to cross-site fetches
     * have to name the asking origin to reach a page sending credentials.
     */
    private fun standIn(dataUrl: String, request: WebResourceRequest): WebResourceResponse? {
        val comma = dataUrl.indexOf(',')
        if (!dataUrl.startsWith("data:") || comma < 0) return null
        val mime = dataUrl.substring(5, comma).removeSuffix(";base64")
        val body = runCatching { Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT) }.getOrNull() ?: return null
        val origin = request.requestHeaders.entries.firstOrNull { it.key.equals("Origin", ignoreCase = true) }?.value
        val headers = mutableMapOf("Cache-Control" to "no-store", "Access-Control-Allow-Origin" to (origin ?: "*"))
        if (origin != null) headers["Access-Control-Allow-Credentials"] = "true"
        val text = mime.startsWith("text/") || mime.endsWith("javascript") || mime.endsWith("json")
        return WebResourceResponse(mime, if (text) "UTF-8" else null, 200, "OK", headers, ByteArrayInputStream(body))
    }

    /** Fails the way a blocked request does: script error events fire, and cross-site fetches reject. */
    private fun blockedResponse(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            403,
            "Blocked",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(ByteArray(0))
        )
    }

    fun recordBlockedForApp(appId: String) {
        blockedByApp.getOrPut(appId) { AtomicLong(0L) }.incrementAndGet()
    }

    fun blockedCountsByApp(): Map<String, Long> {
        return blockedByApp.mapValues { it.value.get() }
    }

    /**
     * Counters change on WebView network threads, so they are written out on pause rather than per request
     */
    fun flushStats() {
        statsPrefs.edit().apply {
            putLong(KEY_TOTAL_BLOCKED, totalBlocked.get())
            blockedByApp.forEach { (appId, count) ->
                putLong(KEY_APP_BLOCKED_PREFIX + appId, count.get())
            }
        }.apply()
    }

    fun resetStats() {
        totalBlocked.set(0L)
        blockedByApp.clear()
        statsPrefs.edit().clear().apply()
    }

    companion object {
        private fun cacheStamp(userRules: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("v3\n$BUILT_IN_RULES\n$userRules".toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        private const val STATS_PREFS_NAME = "scraffold_shield_stats"
        private const val SETTINGS_PREFS_NAME = "scraffold_shield_settings"
        private const val KEY_GENERIC_STAND_INS = "generic_stand_ins"
        private const val KEY_TOTAL_BLOCKED = "total_blocked"
        private const val KEY_APP_BLOCKED_PREFIX = "app_blocked_"
        private const val TAG = "Shield"
        private const val FIRST_LOAD_WAIT_MS = 4000L
        // The hash of the UserRules the kept engine was built with
        private const val USER_RULES_STAMP = "my_filters.stamp"

        // Human checks and sign-in. Blocking these locks people out, whatever a list says.
        private val NEVER_BLOCKED = listOf("challenges.cloudflare.com", "accounts.google.com")
        // Addresses a page uses for itself, rather than ones that leave for an app
        private val PAGE_SCHEMES = setOf("about", "blob", "data", "javascript", "file")

        /** Human verification and challenge endpoints that must never be blocked or redirected out. */
        fun isChallengeUrl(uri: Uri): Boolean {
            val host = uri.host?.lowercase().orEmpty()
            if (host == "challenges.cloudflare.com" || host.endsWith(".challenges.cloudflare.com")) return true
            val path = uri.path.orEmpty()
            return path.startsWith("/cdn-cgi/challenge-platform/") || path.startsWith("/cdn-cgi/turnstile/")
        }

        fun isChallengeUrl(url: String?): Boolean {
            if (url.isNullOrEmpty()) return false
            if (url.contains("__cf_chl")) return true
            return runCatching { isChallengeUrl(Uri.parse(url)) }.getOrDefault(false)
        }

        private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "avif", "svg", "ico", "bmp")
        private val FONT_EXTENSIONS = setOf("woff", "woff2", "ttf", "otf", "eot")
        private val MEDIA_EXTENSIONS = setOf("mp4", "webm", "m3u8", "mp3", "m4a", "ogg", "ts", "mpd")

        private val STYLESHEET = listOf("stylesheet")
        private val IMAGE = listOf("image")
        private val SUBDOCUMENT = listOf("subdocument")
        private val SCRIPT = listOf("script")
        private val FONT = listOf("font")
        private val MEDIA = listOf("media")
        private val UNSURE = listOf("xmlhttprequest", "script")

        private val BUILT_IN_RULES = listOf(
            "doubleclick.net", "googlesyndication.com", "google-analytics.com", "googletagmanager.com",
            "googleadservices.com", "adservice.google.com", "criteo.com", "adnxs.com", "amazon-adsystem.com",
            "taboola.com", "outbrain.com", "popads.net", "popcash.net", "exoclick.com", "adsterra.com",
            "propellerads.com", "mgid.com", "yadro.ru", "scorecardresearch.com", "quantserve.com", "hotjar.com",
            "branch.io", "appsflyer.com", "adjust.com", "adcolony.com", "mc.yandex.ru", "mc.yandex.com"
        ).map { "||$it^" }.plus(
            listOf(
                ".ad-banner", ".ad-box", ".ad-container", ".ad-slot", ".ad_wrapper",
                "#banner-ad", "#div-gpt-ad", ".sponsored-post", ".adsbygoogle",
                "[class*='AdSlot']", "[id*='AdSlot']", "[class*='banner_ad']"
            ).map { "##$it" }
        ).joinToString("\n")

        @Volatile
        private var INSTANCE: AdBlockEngine? = null

        fun getInstance(context: Context): AdBlockEngine {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AdBlockEngine(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
