package net.mangadot.scaffold.engine

import android.content.Context
import android.net.Uri
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import net.mangadot.scaffold.data.db.entity.WebAppEntity
import net.mangadot.scaffold.data.settings.WebAppSettings
import net.mangadot.scaffold.ui.browser.ExternalLinks
import net.mangadot.scaffold.ui.browser.LinkOwner
import java.io.ByteArrayInputStream

/**
 * High-performance WebViewClient with:
 * - Ad and tracker blocking from the shield's filter lists
 * - Domain sandboxing (out-of-scope links open in the in-app browser)
 * - Safe intent/deep-link dispatching
 * - Userscript install links
 */
class DeckWebViewClient(
    private val context: Context,
    private val adBlockEngine: AdBlockEngine,
    private val scriptEngine: ScriptEngine,
    private var webApp: WebAppEntity,
    private val onPageFinishedCallback: ((url: String) -> Unit)? = null,
    private val onUserscriptLink: ((url: String) -> Unit)? = null,
    private val onRendererGone: (() -> Unit)? = null,
    private val onCloudflareBlocked: ((url: String) -> Unit)? = null
) : WebViewClient() {

    // Hosts the app may navigate within, and whether its first page load is still resolving
    private var redirectedHost: String = ""
    private var isInitialNavigation = true

    @Volatile
    private var settings = WebAppSettings()

    // Read on the network thread by the third-party filter
    @Volatile
    private var pageHost: String = ""

    @Volatile
    private var cfBlockedHost: String? = null

    /** Whether the page that just loaded is Cloudflare's check standing in front of the site. */
    var showingCheck = false
        private set

    fun updateWebApp(updated: WebAppEntity, webSettings: WebAppSettings) {
        this.webApp = updated
        this.settings = webSettings
        this.pageHost = normalizeHost(Uri.parse(updated.url).host)
        this.redirectedHost = ""
        this.isInitialNavigation = true
        this.cfBlockedHost = null
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest
    ): WebResourceResponse? {
        val uri = request.url
        SharedWorkerShim.intercept(request)?.let { return it }
        (view as? DeckWebView)?.watchRequest(request)

        // 1. Ad and tracker blocking
        if (settings.adblock) {
            // A page's first requests can come before word of the page itself, and count for its site too
            if (request.isForMainFrame) (view as? DeckWebView)?.shieldStats?.enter(request.url.host)
            adBlockEngine.intercept(request, pageHost, (view as? DeckWebView)?.shieldStats)?.let {
                adBlockEngine.recordBlockedForApp(webApp.id)
                return it
            }
        }

        // 2. Third-party requests (never block Cloudflare human-verification resources)
        if (settings.blockThirdParty && !request.isForMainFrame && !AdBlockEngine.isChallengeUrl(uri) && isThirdParty(uri)) {
            return createEmptyResponse()
        }

        // 3. Data Saver: Block image media if Data Saver is enabled
        if (settings.dataSaver) {
            val path = uri.path?.lowercase() ?: ""
            if (path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg") ||
                path.endsWith(".webp") || path.endsWith(".gif") || path.endsWith(".avif")) {
                return createEmptyResponse()
            }
        }

        return super.shouldInterceptRequest(view, request)
    }

    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest
    ): Boolean {
        val uri = request.url
        val scheme = uri.scheme?.lowercase() ?: ""
        if (request.isForMainFrame) (view as? DeckWebView)?.beforeNavigation(uri.toString())

        // Userscript links open the install prompt, as Tampermonkey does
        if (request.isForMainFrame && uri.path?.endsWith(".user.js", ignoreCase = true) == true && onUserscriptLink != null) {
            onUserscriptLink.invoke(uri.toString())
            return true
        }

        // Redirect ads, and pages opening other apps by themselves
        if (settings.adblock && adBlockEngine.stopsNavigation(view, request, pageHost)) return true

        // With Allow HTTP off, plain links are upgraded rather than loaded, unless the app itself was saved as http
        if (scheme == "http" && !settings.allowHttp && request.isForMainFrame && !webApp.url.startsWith("http://", ignoreCase = true)) {
            view.loadUrl(uri.buildUpon().scheme("https").build().toString())
            return true
        }

        // Browser-internal schemes stay in WebView rather than being dispatched as external native apps
        if (scheme == "about" || scheme == "blob" || scheme == "data" || scheme == "javascript") {
            return false
        }

        // Handle non-http/https schemes and native deep-links (tg://, discord://, intent://, market://, etc.)
        if (scheme != "http" && scheme != "https" && scheme.isNotEmpty()) {
            ExternalLinks.openNative(context, uri, linkOwner())
            return true
        }

        // Domain Sandboxing: only top-level out-of-scope navigations open in the in-app browser.
        // Subframe navigations (e.g. Cloudflare Turnstile or OAuth iframes) must stay inside their frame.
        if (request.isForMainFrame && (scheme == "http" || scheme == "https") && !staysInApp(uri)) {
            // Keep Cloudflare human-verification pages in the container so cf_clearance is set in place
            if (AdBlockEngine.isChallengeUrl(uri)) return false
            // The site's own launch redirect moved it to a new domain: keep the app in the container
            if (isInitialNavigation && request.isRedirect) {
                redirectedHost = normalizeHost(uri.host)
                return false
            }
            ExternalLinks.open(context, uri, linkOwner())
            return true
        }

        return false
    }

    fun linkOwner() = LinkOwner(webApp.id, webApp.url, settings.adblock, webApp.userscriptsEnabled)

    /** Whether a link belongs inside the container, rather than in the system browser. */
    fun staysInApp(uri: Uri): Boolean {
        if (!webApp.openExternalLinks) return true
        webApp.scopeVerdict(uri)?.let { return it }
        val appBaseHost = normalizeHost(Uri.parse(webApp.url).host)
        val requestHost = normalizeHost(uri.host)
        if (appBaseHost.isEmpty() || requestHost.isEmpty()) return true
        return isSameSite(requestHost, appBaseHost) ||
            (redirectedHost.isNotEmpty() && isSameSite(requestHost, redirectedHost)) ||
            AppDomains.isAllowed(context, webApp.id, requestHost)
    }

    override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
        super.onPageStarted(view, url, favicon)
        val startedHost = normalizeHost(Uri.parse(url).host)
        if (cfBlockedHost != startedHost) cfBlockedHost = null
        (view as? DeckWebView)?.pageStarted(url)
        pageHost = startedHost
        (view as? DeckWebView)?.shieldStats?.enter(pageHost)
    }

    override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        errorResponse: WebResourceResponse
    ) {
        super.onReceivedHttpError(view, request, errorResponse)
        if (request.isForMainFrame && errorResponse.responseHeaders.orEmpty()
                .any { it.key.equals("cf-mitigated", ignoreCase = true) && it.value.equals("challenge", ignoreCase = true) }
        ) {
            showingCheck = true
        }
        if (request.isForMainFrame && errorResponse.statusCode == 403) {
            val server = errorResponse.responseHeaders?.entries
                ?.firstOrNull { it.key.equals("server", ignoreCase = true) }?.value.orEmpty()
            if (server.contains("cloudflare", ignoreCase = true)) {
                cfBlockedHost = normalizeHost(request.url.host)
            }
        }
    }

    fun checkCloudflareBlock(view: WebView, title: String?, url: String?) {
        val blocked = cfBlockedHost ?: return
        if (blocked == pageHost && title?.contains("Attention Required", ignoreCase = true) == true) {
            cfBlockedHost = null
            onCloudflareBlocked?.invoke(url ?: view.url.orEmpty())
        }
    }

    override fun onPageFinished(view: WebView, url: String) {
        super.onPageFinished(view, url)
        isInitialNavigation = false

        scriptEngine.onPageFinished(view)

        onPageFinishedCallback?.invoke(url)
        showingCheck = false
        val title = view.title
        checkCloudflareBlock(view, title, url)
        if (cfBlockedHost != null && !title.isNullOrEmpty()) {
            cfBlockedHost = null
        }
    }

    /** Android kills the whole app when a page's renderer dies, unless it's handled here. */
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onRendererGone?.invoke()
        return onRendererGone != null
    }

    /** Uses the native Public Suffix List so multi-label TLDs (.co.uk, .github.io) are classified accurately. */
    private fun isThirdParty(uri: Uri): Boolean {
        val host = normalizeHost(uri.host)
        if (host.isEmpty() || pageHost.isEmpty()) return false
        return AdblockNative.check(uri.toString(), "https://$pageHost/", "other", false) and AdblockNative.THIRD_PARTY != 0
    }

    private fun normalizeHost(host: String?): String {
        return host?.lowercase()?.removePrefix("www.") ?: ""
    }

    private fun isSameSite(requestHost: String, baseHost: String): Boolean {
        return requestHost == baseHost || requestHost.endsWith(".$baseHost")
    }

    private fun createEmptyResponse(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            200,
            "OK",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(ByteArray(0))
        )
    }
}
