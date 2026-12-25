package net.mangadot.scaffold.ui.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import net.mangadot.scaffold.R
import net.mangadot.scaffold.data.db.AppDatabase
import net.mangadot.scaffold.data.repository.ScriptRepository
import net.mangadot.scaffold.data.settings.GlobalWebSettingsStore
import net.mangadot.scaffold.databinding.ActivityInAppBrowserBinding
import net.mangadot.scaffold.engine.AdBlockEngine
import net.mangadot.scaffold.engine.AppProfiles
import net.mangadot.scaffold.engine.BackgroundMedia
import net.mangadot.scaffold.engine.CustomTabLauncher
import net.mangadot.scaffold.engine.DeckWebView
import net.mangadot.scaffold.ui.shelf.MainActivity
import net.mangadot.scaffold.engine.PageState
import net.mangadot.scaffold.engine.ScriptEngine
import net.mangadot.scaffold.engine.SharedWorkerShim
import net.mangadot.scaffold.engine.WebDownloads
import net.mangadot.scaffold.ui.container.AppTasks
import net.mangadot.scaffold.ui.container.ElementPicker
import net.mangadot.scaffold.ui.container.FileChooser
import net.mangadot.scaffold.ui.container.FindInPageBar
import net.mangadot.scaffold.ui.container.ShieldMeter
import net.mangadot.scaffold.ui.container.WebContainerActivity
import net.mangadot.scaffold.ui.theme.CosmicActivity

/** The web app a link left from. It shares that app's login, so sign-in redirects can come back. */
data class LinkOwner(
    val appId: String,
    val appUrl: String,
    val adblock: Boolean,
    val userscripts: Boolean
)

/** Where links that leave a web app go. Web pages open over the app, as in an installed PWA. */
object ExternalLinks {

    fun open(context: Context, uri: Uri, owner: LinkOwner? = null) {
        val scheme = uri.scheme?.lowercase()
        if (scheme == "http" || scheme == "https") {
            context.startActivity(Intent(context, InAppBrowserActivity::class.java).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(InAppBrowserActivity.EXTRA_URL, uri.toString())
                if (owner != null) {
                    putExtra(InAppBrowserActivity.EXTRA_APP_ID, owner.appId)
                    putExtra(InAppBrowserActivity.EXTRA_APP_URL, owner.appUrl)
                    putExtra(InAppBrowserActivity.EXTRA_ADBLOCK, owner.adblock)
                    putExtra(InAppBrowserActivity.EXTRA_USERSCRIPTS, owner.userscripts)
                }
            })
        } else {
            openNative(context, uri, owner)
        }
    }

    /** tel:, mailto:, tg:, intent: and so on belong to the apps that handle them. */
    fun openNative(context: Context, uri: Uri, owner: LinkOwner? = null) {
        val intent = try {
            if (uri.scheme.equals("intent", ignoreCase = true)) {
                // A page chooses this intent, so it may only reach what a browser link could
                Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    component = null
                    selector = null
                }
            } else {
                Intent(Intent.ACTION_VIEW, uri)
            }
        } catch (e: Exception) {
            Toast.makeText(context, "No app can open this link", Toast.LENGTH_SHORT).show()
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            val fallback = safeFallbackUri(intent.getStringExtra("browser_fallback_url"))
            if (fallback == null) {
                Toast.makeText(context, "No app can open this link", Toast.LENGTH_SHORT).show()
            } else {
                open(context, fallback, owner)
            }
        }
    }

    /** Only http(s) fallback URLs are allowed so crafted intent:// links cannot recurse or pivot schemes. */
    internal fun safeFallbackUri(raw: String?): Uri? {
        if (raw.isNullOrBlank()) return null
        val parsed = Uri.parse(raw)
        val scheme = parsed.scheme?.lowercase()
        if ((scheme != "http" && scheme != "https") || parsed.host.isNullOrBlank()) return null
        return parsed
    }

    /** Hands a page to the system browser, for the user's "Open in browser" button. */
    fun openInBrowser(context: Context, uri: Uri) {
        try {
            val view = Intent(Intent.ACTION_VIEW, uri)
            // As the phone's own browser, this app would only get the page back, and Android offers no
            // other one by itself, so another has to be named
            if (DefaultBrowser.isThisApp(context)) {
                val other = CustomTabLauncher.resolveBrowser(context) ?: throw ActivityNotFoundException()
                view.setPackage(other.pkg)
            }
            context.startActivity(view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(context, "No browser available on this device", Toast.LENGTH_SHORT).show()
        }
    }
}

class InAppBrowserActivity : CosmicActivity() {

    private lateinit var binding: ActivityInAppBrowserBinding
    private lateinit var adBlockEngine: AdBlockEngine
    private lateinit var scriptEngine: ScriptEngine
    private lateinit var cookies: CookieManager
    private lateinit var findInPage: FindInPageBar
    private lateinit var errorPanel: PageErrorPanel
    private val load = PageLoad()
    private val files = FileChooser(this)
    private val permissions = SitePermissions(this)
    private var appId: String? = null
    private var appHost: String? = null
    private var adblock = true

    // Read on the network thread, where the WebView itself can't be asked
    @Volatile
    private var pageHost: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityInAppBrowserBinding.inflate(layoutInflater)
        setContentView(binding.root)

        appId = intent.getStringExtra(EXTRA_APP_ID)
        appHost = intent.getStringExtra(EXTRA_APP_URL)?.let { siteHost(Uri.parse(it)) }
        adblock = intent.getBooleanExtra(EXTRA_ADBLOCK, GlobalWebSettingsStore.load(this).adblock)
        adBlockEngine = AdBlockEngine.getInstance(this)
        val db = AppDatabase.getInstance(this)
        val scripts = ScriptRepository(db.scriptDao(), db.scriptStorageDao())
        scriptEngine = ScriptEngine(this, scripts, lifecycleScope)

        AppProfiles.attach(binding.browserWebview, appId)
        // Reopening an app's task would close this page on top of it, so the notification leads to the shelf
        BackgroundMedia.attach(binding.browserWebview, "Browser", Intent(this, MainActivity::class.java))
        binding.browserWebview.presentAsBrowser()
        binding.browserWebview.shield?.enabled = adblock
        cookies = AppProfiles.cookies(this, appId)

        ViewCompat.setOnApplyWindowInsetsListener(binding.browserRoot) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        binding.browserWebview.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
        }
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(binding.browserWebview, true)
        binding.browserWebview.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                SharedWorkerShim.intercept(request)?.let { return it }
                // A page's first requests can come before word of the page itself, and count for its site too
                if (request.isForMainFrame) (view as? DeckWebView)?.shieldStats?.enter(request.url.host)
                if (adblock) {
                    adBlockEngine.intercept(request, pageHost, (view as? DeckWebView)?.shieldStats)?.let { answer ->
                        appId?.let { adBlockEngine.recordBlockedForApp(it) }
                        return answer
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (adblock && adBlockEngine.stopsNavigation(view, request, pageHost)) return true
                val scheme = request.url.scheme?.lowercase()
                if (scheme == "about" || scheme == "blob" || scheme == "data" || scheme == "javascript") {
                    return false
                }
                if (scheme != "http" && scheme != "https") {
                    ExternalLinks.openNative(this@InAppBrowserActivity, request.url)
                    return true
                }
                // Arriving back on the app's own site, as a sign-in redirect does, returns to the app
                val host = siteHost(request.url)
                val base = appHost
                if (request.isForMainFrame && base != null && (host == base || host.endsWith(".$base"))) {
                    returnToApp(request.url.toString())
                    return true
                }
                if (request.isForMainFrame) {
                    (view as? DeckWebView)?.beforeNavigation(request.url.toString())
                    load.setOff(request.url.toString())
                }
                return false
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                (view as? DeckWebView)?.pageStarted(url)
                load.started(url)
                permissions.leftPage()
                binding.browserTvHost.text = Uri.parse(url).host ?: url
                pageHost = Uri.parse(url).host?.lowercase()
                (view as? DeckWebView)?.shieldStats?.enter(pageHost)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                finish()
                return true
            }

            override fun onPageCommitVisible(view: WebView, url: String) = arrived()

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                val description = error.description?.toString().orEmpty()
                // Stopped by hand, or by another page taking its place
                if ("ERR_ABORTED" in description) return
                val online = PageErrorPanel.isOnline(this@InAppBrowserActivity)
                failed(PageError.of(request.url.toString(), error.errorCode, description, online))
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                // A picture or script on a site with a bad certificate is only left out
                if (PageText.site(error.url) == PageText.site(load.target)) failed(PageError(load.target, PageError.Kind.UNSAFE))
            }

            override fun onPageFinished(view: WebView, url: String) {
                load.finished()
                arrived()
                scriptEngine.onPageFinished(view)
            }
        }
        // An error covers a page with nothing to pull down
        binding.browserPull.page = { binding.browserWebview.takeIf { load.error == null } }
        binding.browserWebview.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                binding.browserProgress.progress = newProgress
                binding.browserProgress.visibility = if (newProgress < 100) View.VISIBLE else View.INVISIBLE
                binding.browserPull.onProgress(newProgress)
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                // WebView's own error page has a title too
                if (load.failed) return
                binding.browserTvTitle.text = title
            }

            override fun onPermissionRequest(request: PermissionRequest) = permissions.media(request, onScreen = true)

            override fun onPermissionRequestCanceled(request: PermissionRequest) = permissions.withdrawn(request)

            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) =
                permissions.location(origin, callback, onScreen = true)

            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean = files.choose(callback, params)
        }
        WebDownloads.listen(this, binding.browserWebview, cookies)

        findInPage = FindInPageBar(this, binding.browserPages) { binding.browserWebview }
        errorPanel = PageErrorPanel(binding.browserError, onRetry = ::reload, onBack = ::goBack)
        binding.browserWebview.setOnLongClickListener {
            LinkMenu(
                this, binding.browserWebview, cookies,
                onNewTab = { AppTasks.openBrowser(this, it) },
                onIncognito = null
            ).show()
        }
        binding.browserBtnMenu.setOnClickListener { showMenu() }

        binding.browserBtnClose.setOnClickListener { finish() }
        binding.browserBtnShield.setOnClickListener { ShieldMeter.show(this, binding.browserWebview, adblock) }
        binding.browserBtnShield.setOnLongClickListener {
            ElementPicker.start(this, binding.browserWebview)
            true
        }
        binding.browserBtnExternal.setOnClickListener {
            binding.browserWebview.url?.let { ExternalLinks.openInBrowser(this, Uri.parse(it)) }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (findInPage.isShowing) findInPage.hide() else goBack()
            }
        })

        lifecycleScope.launch {
            scriptEngine.attach(binding.browserWebview, appId)
            val active = if (intent.getBooleanExtra(EXTRA_USERSCRIPTS, true)) scripts.getEnabledScriptsList() else emptyList()
            scriptEngine.register(binding.browserWebview, active)
            if (adblock) adBlockEngine.awaitLoaded()
            if (savedInstanceState?.let(binding.browserWebview::restoreState) == null) {
                val url = savedInstanceState?.getString(KEY_URL) ?: intent.getStringExtra(EXTRA_URL).orEmpty()
                binding.browserTvTitle.text = Uri.parse(url).host ?: url
                load.setOff(url)
                binding.browserWebview.loadUrl(url)
            }
        }
    }

    private fun failed(error: PageError) {
        load.fail(error)
        errorPanel.show(error)
        binding.browserTvTitle.text = error.title
        binding.browserTvHost.text = PageText.site(error.url)
        binding.browserPull.onProgress(100)
    }

    private fun arrived() {
        if (load.arrived()) errorPanel.show(null)
    }

    private fun reload() {
        val web = binding.browserWebview
        val error = load.error
        load.setOff(error?.url ?: web.url)
        // Where the failed page never took the place of the one before, reloading would bring that one back
        if (error != null && !PageText.samePage(web.url.orEmpty(), error.url)) web.loadUrl(error.url) else web.reload()
    }

    private fun goBack() {
        val web = binding.browserWebview
        val error = load.error
        val shown = web.url
        when {
            // The page before the one that failed is still there underneath
            error != null && BrowserAddress.isWebPage(shown) && !PageText.samePage(shown.orEmpty(), error.url) -> {
                load.reset()
                errorPanel.show(null)
                binding.browserTvTitle.text = web.title
                binding.browserTvHost.text = Uri.parse(shown).host ?: shown
            }
            web.canGoBack() -> {
                load.setOff(null)
                web.goBack()
            }
            else -> finish()
        }
    }

    private fun showMenu() {
        val web = binding.browserWebview
        val url = web.url?.takeIf(BrowserAddress::isWebPage)
        val title = web.title.orEmpty()
        val sheet = BrowserSheet(this)
        sheet.buttons(listOf(
            BrowserSheet.Button(R.drawable.ic_arrow_back, "Back", web.canGoBack()) { goBack() },
            BrowserSheet.Button(R.drawable.ic_arrow_forward, "Forward", web.canGoForward()) {
                load.setOff(null)
                web.goForward()
            },
            BrowserSheet.Button(R.drawable.ic_share, "Share", url != null) { url?.let { LinkMenu.share(this, it, title) } },
            BrowserSheet.Button(R.drawable.ic_refresh, "Reload") { reload() }
        )).divider()
        if (load.error == null) sheet.row(R.drawable.ic_search, "Find in page") { findInPage.show() }
        sheet.row(R.drawable.ic_desktop, "Desktop site", on = web.desktopMode) {
            web.desktopMode = !web.desktopMode
            reload()
        }
        if (url != null) {
            sheet.row(R.drawable.ic_link, "Copy link") { LinkMenu.copy(this, "Link", url) }
            sheet.row(R.drawable.ic_add, "Open in a browser tab") { AppTasks.openBrowser(this, url) }
            sheet.row(R.drawable.ic_open_external, "Open in another browser") { ExternalLinks.openInBrowser(this, Uri.parse(url)) }
        }
        sheet.show()
    }

    private fun siteHost(uri: Uri) = uri.host?.lowercase()?.removePrefix("www.").orEmpty()

    private fun returnToApp(url: String) {
        val owner = appId ?: return finish()
        startActivity(AppTasks.intent(this, owner).apply {
            putExtra(WebContainerActivity.EXTRA_NAVIGATE_URL, url)
        })
        finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        PageState.save(binding.browserWebview, outState)
        binding.browserWebview.url?.let { outState.putString(KEY_URL, it) }
    }

    override fun onPause() {
        cookies.flush()
        binding.browserWebview.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        binding.browserWebview.onResume()
    }

    override fun onDestroy() {
        scriptEngine.detach()
        binding.browserWebview.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "extra_url"
        private const val KEY_URL = "url"
        const val EXTRA_APP_ID = "extra_app_id"
        const val EXTRA_APP_URL = "extra_app_url"
        const val EXTRA_ADBLOCK = "extra_adblock"
        const val EXTRA_USERSCRIPTS = "extra_userscripts"
    }
}
