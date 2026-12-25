package net.mangadot.scaffold.ui.browser

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.Message
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebIconDatabase
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.mangadot.scaffold.R
import net.mangadot.scaffold.data.db.AppDatabase
import net.mangadot.scaffold.data.db.dao.BrowserHistoryDao
import net.mangadot.scaffold.data.db.entity.BrowserHistoryEntity
import net.mangadot.scaffold.data.db.entity.WebAppEntity
import net.mangadot.scaffold.data.repository.ScriptRepository
import net.mangadot.scaffold.data.repository.WebAppRepository
import net.mangadot.scaffold.data.settings.GlobalWebSettingsStore
import net.mangadot.scaffold.data.usage.UsageStore
import net.mangadot.scaffold.databinding.ActivityQuickBrowserBinding
import net.mangadot.scaffold.engine.AdBlockEngine
import net.mangadot.scaffold.engine.AppProfiles
import net.mangadot.scaffold.engine.BackgroundMedia
import net.mangadot.scaffold.engine.CustomTabLauncher
import net.mangadot.scaffold.engine.DeckWebView
import net.mangadot.scaffold.engine.PageState
import net.mangadot.scaffold.engine.PageZoom
import net.mangadot.scaffold.engine.ScriptEngine
import net.mangadot.scaffold.engine.SharedWorkerShim
import net.mangadot.scaffold.engine.TappedLink
import net.mangadot.scaffold.engine.WebDownloads
import net.mangadot.scaffold.ui.container.AppSwitcherBottomSheetDialog
import net.mangadot.scaffold.ui.downloads.DownloadFiles
import net.mangadot.scaffold.ui.container.AppTasks
import net.mangadot.scaffold.ui.browser.BrowserAddress.isSignIn
import net.mangadot.scaffold.ui.browser.BrowserAddress.isWebPage
import net.mangadot.scaffold.ui.container.AssistiveBall
import net.mangadot.scaffold.ui.container.FileChooser
import net.mangadot.scaffold.ui.container.FindInPageBar
import net.mangadot.scaffold.ui.container.FullscreenVideo
import net.mangadot.scaffold.ui.container.ElementPicker
import net.mangadot.scaffold.ui.container.PageTools
import net.mangadot.scaffold.ui.container.ShieldMeter
import net.mangadot.scaffold.ui.shelf.showAddWebApp
import net.mangadot.scaffold.ui.shelf.showAppOptions
import net.mangadot.scaffold.ui.theme.CosmicAccent
import net.mangadot.scaffold.ui.theme.CosmicActivity
import net.mangadot.scaffold.ui.theme.CosmicTheme
import net.mangadot.scaffold.ui.theme.CosmicThemeStore
import net.mangadot.scaffold.ui.theme.dialogField
import net.mangadot.scaffold.ui.theme.showCosmic
import java.util.concurrent.ConcurrentHashMap

/**
 * A small browser for quick look-ups. Its logins live in its own profile on this device, apart
 * from every web app, and passwords are left to whichever autofill service the phone uses.
 */
class QuickBrowserActivity : CosmicActivity() {

    private lateinit var binding: ActivityQuickBrowserBinding
    // Time on screen, for daily usage
    private val usage = UsageStore.Timer(this) { BROWSER_ID }
    private lateinit var adBlockEngine: AdBlockEngine
    private lateinit var scripts: ScriptRepository
    private lateinit var cookies: CookieManager
    private lateinit var history: BrowserHistoryDao
    private lateinit var addressBar: AddressBar
    private lateinit var startPage: StartPage
    private lateinit var pageList: PageList
    private lateinit var switcher: TabSwitcher
    private lateinit var errorPanel: PageErrorPanel
    private lateinit var hidingBar: HidingBar
    private lateinit var assistiveBall: AssistiveBall
    private var appliedTheme: CosmicTheme? = null
    private var adblock = true

    private val tabs = mutableListOf<BrowserTab>()
    private lateinit var current: BrowserTab

    // Read on the network thread, where a WebView itself can't be asked
    private val pageHosts = ConcurrentHashMap<WebView, String>()
    private var rendererGone = false
    private var appliedScripts: List<Pair<String, Long>>? = null
    private val files = FileChooser(this)
    private val permissions = SitePermissions(this)
    private val defaultBrowser = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (DefaultBrowser.isThisApp(this)) Toast.makeText(this, "Links will open here", Toast.LENGTH_SHORT).show()
    }
    private val fullscreenVideo = FullscreenVideo(this)
    private lateinit var findInPage: FindInPageBar

    private val atStart: Boolean
        get() = current.url == null

    private val pageClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            SharedWorkerShim.intercept(request)?.let { return it }
            (view as? DeckWebView)?.watchRequest(request)
            // A page's first requests can come before word of the page itself, and count for its site too
            if (request.isForMainFrame) (view as? DeckWebView)?.shieldStats?.enter(request.url.host)
            if (adblock) {
                adBlockEngine.intercept(request, pageHosts[view], (view as? DeckWebView)?.shieldStats)?.let {
                    adBlockEngine.recordBlockedForApp(BROWSER_ID)
                    return it
                }
            }
            return super.shouldInterceptRequest(view, request)
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val tab = tabFor(view)
            if (tab?.heldPopup != null) {
                if (!admitPopup(tab, request.url)) return true
            } else if (adblock && adBlockEngine.stopsNavigation(view, request, pageHosts[view])) {
                return true
            }
            val scheme = request.url.scheme?.lowercase()
            if (scheme == "about" || scheme == "blob" || scheme == "data" || scheme == "javascript") {
                return false
            }
            if (scheme == "http" || scheme == "https") {
                if (request.isForMainFrame) {
                    (view as? DeckWebView)?.beforeNavigation(request.url.toString())
                    tab?.load?.setOff(request.url.toString())
                }
                return false
            }
            ExternalLinks.openNative(this@QuickBrowserActivity, request.url)
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            // Where the opener sets a window's address in script, this is the first it's heard of
            val tab = tabFor(view)
            if (tab?.heldPopup != null && isWebPage(url) && !admitPopup(tab, Uri.parse(url))) {
                view.stopLoading()
                return
            }
            (view as? DeckWebView)?.pageStarted(url)
            tab?.load?.started(url)
            tab?.icon = null
            if (view === current.web) {
                permissions.leftPage()
                hidingBar.show()
                showAddress()
            }
            Uri.parse(url).host?.let { pageHosts[view] = it.lowercase() }
            (view as? DeckWebView)?.shieldStats?.enter(Uri.parse(url).host)
        }

        override fun onPageFinished(view: WebView, url: String) {
            cookies.flush()
            val tab = tabFor(view)
            tab?.load?.finished()
            if (tab != null) arrived(tab)
            if (tab === current) {
                showAddress()
                showArrows()
            }
            tab?.scriptEngine?.onPageFinished(view)
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            tabFor(view)?.let(::arrived)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            val description = error.description?.toString().orEmpty()
            // Stopped by hand, or by another page taking its place
            if (ABORTED in description) return
            val online = PageErrorPanel.isOnline(this@QuickBrowserActivity)
            failed(view, PageError.of(request.url.toString(), error.errorCode, description, online))
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            // A picture or script on a site with a bad certificate is only left out
            val target = tabFor(view)?.load?.target.orEmpty()
            if (PageText.site(error.url) == PageText.site(target)) failed(view, PageError(target, PageError.Kind.UNSAFE))
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            val tab = tabFor(view)
            if (isWebPage(url) && !isSignIn(url)) {
                tab?.url = url
                saveTabs()
            }
            if (tab === current) {
                showAddress()
                showArrows()
            }
            if (!isWebPage(url) || isSignIn(url) || tab == null) return
            // A page that never opened isn't one that was visited
            if (tab.incognito || tab.load.failed) return
            // Trying a failed page again counts as a reload, though this is the first time it opened
            if (isReload && tab.load.error == null) return
            lifecycleScope.launch {
                history.insert(BrowserHistoryEntity(url, view.title.orEmpty()))
                history.keepRecent(HISTORY_LIMIT)
            }
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // Tabs share one renderer, so they have all gone with it
            rendererGone = true
            recreate()
            return true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityQuickBrowserBinding.inflate(layoutInflater)
        setContentView(binding.root)
        CosmicThemeStore.load(this).let { theme ->
            theme.applyBackground(binding.browserRoot)
            appliedTheme = theme
        }
        @Suppress("DEPRECATION")
        setTaskDescription(ActivityManager.TaskDescription("Browser"))

        val db = AppDatabase.getInstance(this)
        history = db.browserHistoryDao()
        adBlockEngine = AdBlockEngine.getInstance(this)
        adblock = GlobalWebSettingsStore.load(this).adblock
        scripts = ScriptRepository(db.scriptDao(), db.scriptStorageDao())
        cookies = AppProfiles.cookies(this, BROWSER_ID)

        ViewCompat.setOnApplyWindowInsetsListener(binding.browserRoot) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        // Without this, WebView never asks sites for their icons
        @Suppress("DEPRECATION")
        WebIconDatabase.getInstance().open(cacheDir.path)

        setupControls()
        findInPage = FindInPageBar(this, binding.browserPages) { current.web }
        setupBall()
        setupBackNavigation()

        loadTabs()
        select(current, savedInstanceState?.getBundle(KEY_PAGE))
        observeHistory()
        handleOpenUrlIntent(intent)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenUrlIntent(intent)
    }

    private fun handleOpenUrlIntent(intent: android.content.Intent?) {
        val url = intent?.getStringExtra(EXTRA_OPEN_URL)?.trim() ?: return
        intent.removeExtra(EXTRA_OPEN_URL)
        if (!isWebPage(url)) return
        pageList.hide()
        switcher.hide()
        // Asked for from outside, so it doesn't belong among the incognito tabs
        if (!atStart || current.incognito) {
            val tab = newTab(url, null)
            tab.fromOutside = true
            select(tab)
        } else {
            open(url)
        }
    }

    private fun tabFor(view: WebView) = tabs.firstOrNull { it.web === view }

    /** The page for [tab], set up the first time it's needed. Scripts apply to what it loads next. */
    private fun webFor(tab: BrowserTab, state: Bundle? = null): DeckWebView {
        tab.web?.let { return it }
        val web = DeckWebView(this)
        val tabCookies = if (tab.incognito) {
            AppProfiles.attachIncognito(web)
        } else {
            AppProfiles.attach(web, BROWSER_ID)
            cookies
        }
        tab.cookies = tabCookies
        BackgroundMedia.attach(web, if (tab.incognito) "Incognito" else "Browser", AppTasks.browserIntent(this))
        web.presentAsBrowser()
        web.shield?.enabled = adblock
        configure(web)
        if (tab.incognito) {
            web.settings.cacheMode = WebSettings.LOAD_NO_CACHE
        }
        tab.pageZoom = PageZoom(web)
        if (tab.desktop) web.desktopMode = true
        web.webChromeClient = PageChromeClient(web)
        WebDownloads.listen(this, web, tabCookies) { url -> stayOnPage(web, url) }
        web.setOnLongClickListener { linkMenu(web, tabCookies).show() }
        hidingBar.watch(web) { tab === current && !atStart }
        binding.browserPages.addView(web, 0, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        tab.web = web
        val engine = ScriptEngine(this, scripts, lifecycleScope)
        tab.scriptEngine = engine
        tab.setup = lifecycleScope.launch {
            engine.attach(web, BROWSER_ID)
            val enabled = scripts.getEnabledScriptsList()
            appliedScripts = enabled.map { it.id to it.updatedAt }
            engine.register(web, enabled)
            if (adblock) adBlockEngine.awaitLoaded()
            if (tab.web !== web) return@launch
            if (!tab.url.isNullOrEmpty()) tab.load.setOff(tab.url)
            if (state?.let(web::restoreState) != null && isWebPage(web.url.orEmpty())) return@launch
            val target = tab.url
            if (!target.isNullOrEmpty() && web.url != target) web.loadUrl(target)
        }
        return web
    }

    /**
     * An address typed or opened that turned out to be a file leaves the tab where it was, as in
     * Chrome. Kept as the tab's page, it would download again each time the browser opens.
     */
    private fun stayOnPage(web: DeckWebView, url: String) {
        val tab = tabFor(web) ?: return
        if (tab.url != url) return
        val shown = web.copyBackForwardList().currentItem?.url?.takeIf { isWebPage(it) && it != url }
        if (shown == null) {
            if (tab === current) showStart() else tab.url = null
        } else {
            tab.url = shown
            tab.load.finished()
            if (tab === current) showAddress()
        }
        saveTabs()
    }

    private fun select(tab: BrowserTab, state: Bundle? = null) {
        if (findInPage.isShowing) findInPage.hide()
        current = tab
        tab.heldPopup = null
        tabs.forEach { other ->
            if (other !== tab) other.web?.let {
                it.visibility = View.GONE
                it.onPause()
            }
        }
        val web = webFor(tab, state ?: tab.savedState)
        tab.savedState = null
        applySizes(tab, web)
        web.onResume()
        addressBar.stopEditing()
        addressBar.setIncognito(tab.incognito)
        hidingBar.show(animated = false)
        binding.browserProgress.visibility = View.INVISIBLE
        showPage()
        showAddress()
        if (!atStart) web.requestFocus()
        showTabCount()
        showArrows()
        saveTabs()
    }

    /** Puts the start page, the page or what went wrong with it on screen, whichever this tab is at. */
    private fun showPage() {
        startPage.show(atStart, current.incognito)
        current.web?.visibility = if (atStart) View.INVISIBLE else View.VISIBLE
        errorPanel.show(current.load.error?.takeIf { !atStart })
    }

    private fun failed(view: WebView, error: PageError) {
        val tab = tabFor(view) ?: return
        tab.load.fail(error)
        tab.title = ""
        if (tab !== current) return
        hidingBar.show()
        showPage()
        showAddress()
        binding.browserProgress.visibility = View.INVISIBLE
        binding.browserPull.onProgress(100)
    }

    private fun arrived(tab: BrowserTab) {
        if (tab.load.arrived() && tab === current) showPage()
    }

    private fun reload() {
        val web = current.web ?: return
        if (atStart) return
        val error = current.load.error
        current.load.setOff(error?.url ?: web.url)
        // Where the failed page never took the place of the one before, reloading would bring that one back
        if (error != null && !PageText.samePage(web.url.orEmpty(), error.url)) web.loadUrl(error.url) else web.reload()
        showAddress()
    }

    private fun stop() {
        current.web?.stopLoading()
        current.load.finished()
        binding.browserProgress.visibility = View.INVISIBLE
        binding.browserPull.onProgress(100)
        showAddress()
    }

    /** Page and font size apply to the whole browser, so a tab catches up when it's shown. */
    private fun applySizes(tab: BrowserTab, web: DeckWebView) {
        web.settings.textZoom = PageTools.savedTextZoom(this, BROWSER_ID)
        val zoom = PageTools.savedPageZoom(this, BROWSER_ID)
        if (zoom != tab.appliedPageZoom) {
            tab.appliedPageZoom = zoom
            tab.pageZoom?.set(zoom)
        }
    }

    private fun showTabCount() {
        binding.browserTvTabs.text = if (tabs.size > 99) ":D" else tabs.size.toString()
        binding.browserBtnTabs.contentDescription = if (tabs.size == 1) "1 tab open" else "${tabs.size} tabs open"
    }

    private fun newTab(url: String? = null, opener: BrowserTab? = null, incognito: Boolean = false): BrowserTab {
        val tab = BrowserTab(url, "", incognito = incognito || (opener?.incognito == true))
        tab.opener = opener
        tabs.add(if (opener != null) tabs.indexOf(opener) + 1 else tabs.size, tab)
        return tab
    }

    private fun closeTab(tab: BrowserTab) {
        val index = tabs.indexOf(tab)
        tabs.remove(tab)
        tabs.forEach { if (it.opener === tab) it.opener = null }
        tab.setup?.cancel()
        tab.scriptEngine?.detach()
        tab.scriptEngine = null
        tab.web?.let { web ->
            pageHosts.remove(web)
            binding.browserPages.removeView(web)
            web.destroy()
        }
        tab.web = null
        if (tab.incognito && tabs.none { it.incognito }) {
            AppProfiles.clearIncognito(this)
        }
        if (tabs.isEmpty()) newTab()
        if (tab === current) {
            select(tab.opener?.takeIf { it in tabs } ?: tabs[index.coerceAtMost(tabs.size - 1)])
        } else {
            showTabCount()
            saveTabs()
        }
    }

    private fun saveTabs() = BrowserTabStore.save(this, tabs, tabs.indexOf(current))

    private fun loadTabs() {
        val (saved, selected) = BrowserTabStore.load(this)
        tabs += saved
        current = tabs[selected]
    }

    private fun showTabs() {
        addressBar.stopEditing()
        val web = current.web
        if (atStart || web == null || current.load.error != null) {
            current.preview = null
            switcher.show()
            return
        }
        // The ball stays out of the picture, which takes a frame to happen
        binding.browserBallLayer.visibility = View.INVISIBLE
        val tab = current
        binding.browserPages.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            TabSwitcher.picture(this, binding.browserPages) { picture ->
                binding.browserBallLayer.visibility = View.VISIBLE
                if (picture != null) tab.preview = picture
                if (!isDestroyed) switcher.show()
            }
        }, PICTURE_DELAY_MS)
    }

    private fun openNewTab(incognito: Boolean = false) {
        select(newTab(incognito = incognito))
        addressBar.startEditing()
    }

    /** Closes a tab from its card, with a way back for one that isn't incognito. */
    private fun closeFromSwitcher(tab: BrowserTab) {
        val index = tabs.indexOf(tab)
        if (index < 0) return
        val wasCurrent = tab === current
        val kept = if (tab.incognito || tab.url == null) null else BrowserTab(tab.url, tab.title).also { copy ->
            copy.desktop = tab.desktop
            copy.icon = tab.icon
            copy.preview = tab.preview
            copy.opener = tab.opener
            copy.savedState = tab.savedState ?: tab.web?.let { web -> Bundle().also { web.saveState(it) } }
        }
        val wasLast = tabs.size == 1
        closeTab(tab)
        switcher.refresh()
        if (wasLast) switcher.hide()
        if (kept == null) return
        Snackbar.make(binding.browserRoot, "Closed ${PageText.title(kept.url.orEmpty(), kept.title).take(MAX_CLOSED_NAME)}", Snackbar.LENGTH_LONG)
            .setAction("Undo") {
                val placeholder = tabs.singleOrNull()?.takeIf { wasLast && it.url == null }
                tabs.add(index.coerceAtMost(tabs.size), kept)
                if (kept.opener !in tabs) kept.opener = null
                if (wasCurrent) select(kept)
                placeholder?.let(::closeTab)
                showTabCount()
                saveTabs()
                switcher.refresh()
            }
            .setActionTextColor(CosmicAccent.color)
            .apply { if (switcher.isShowing) setAnchorView(binding.browserSwitcher.switcherBtnNew) }
            .show()
    }

    private fun confirmCloseAll(incognito: Boolean) {
        val closing = tabs.filter { it.incognito == incognito }
        val count = if (closing.size == 1) "1 tab" else "${closing.size} tabs"
        AlertDialog.Builder(this)
            .setTitle(if (incognito) "Close $count in incognito?" else "Close $count?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Close") { _, _ ->
                // The one on screen last, or each of the others would open for a moment in its place
                closing.sortedBy { it === current }.forEach(::closeTab)
                switcher.refresh()
                if (!incognito) switcher.hide()
            }
            .showCosmic()
    }

    private fun linkMenu(web: DeckWebView, tabCookies: CookieManager) = LinkMenu(
        this, web, tabCookies,
        onNewTab = { openInBackgroundTab(it) },
        onIncognito = { openInIncognito(it, current) }
    )

    private fun openInIncognito(url: String, opener: BrowserTab?) = select(newTab(url, opener, incognito = true))

    private fun openInBackgroundTab(url: String) {
        val tab = newTab(url, current)
        webFor(tab).visibility = View.GONE
        tab.web?.onPause()
        showTabCount()
        saveTabs()
        Snackbar.make(binding.browserRoot, "Opened in a new tab", Snackbar.LENGTH_LONG)
            .setAction("Show") { if (tab in tabs) select(tab) }
            .setActionTextColor(CosmicAccent.color)
            .show()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure(web: WebView) {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            // Sign-in windows are real popups, which need to talk back to the page that opened them
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
        }
        web.webViewClient = pageClient
        // Signing in through another site relies on these
        cookies.setAcceptThirdPartyCookies(web, true)
    }

    private fun setupControls() {
        binding.browserBtnClose.setOnClickListener { showStart() }
        binding.browserBtnBack.setOnClickListener { goBack() }
        binding.browserBtnForward.setOnClickListener { goForward() }
        binding.browserBtnTabs.setOnClickListener { showTabs() }
        // An error covers a page with nothing to pull down
        binding.browserPull.page = { current.web?.takeIf { !atStart && current.load.error == null } }
        binding.browserBtnMenu.setOnClickListener { showMenu() }

        addressBar = AddressBar(
            binding, lifecycleScope,
            knownPages = {
                val marked = BrowserPrefs.bookmarks(this).value.map { KnownPage(it.url, it.title, bookmarked = true) }
                val visited = history.recent(HISTORY_LIMIT).first().map { KnownPage(it.url, it.title) }
                // A page that's both is listed once, as the bookmark
                val known = marked.mapTo(HashSet()) { PageText.plain(it.url) }
                visited.filterNot { PageText.plain(it.url) in known } + marked
            },
            onOpen = ::open, onReload = ::reload, onStop = ::stop, onOfferSuggestions = ::offerSuggestions
        )
        startPage = StartPage(
            this, binding.browserStart,
            onOpen = ::open,
            onNewTab = { url, incognito -> if (incognito) openInIncognito(url, null) else openInBackgroundTab(url) },
            onSearch = { addressBar.startEditing() },
            onAllHistory = ::showHistory
        )
        pageList = PageList(binding.browserList, lifecycleScope, onOpen = ::open)
        switcher = TabSwitcher(
            binding.browserSwitcher,
            tabs = { tabs }, current = { current },
            onSelect = { tab ->
                if (tab !== current) select(tab)
                switcher.hide()
            },
            onClose = ::closeFromSwitcher,
            onNew = { incognito ->
                switcher.hide()
                openNewTab(incognito)
            },
            onCloseAll = ::confirmCloseAll
        )
        errorPanel = PageErrorPanel(binding.browserError, onRetry = ::reload, onBack = ::goBack)
        hidingBar = HidingBar(binding.browserBar, binding.browserPull) {
            !atStart && !addressBar.isEditing && !findInPage.isShowing && !assistiveBall.isOpen
        }
    }

    private fun setupBall() {
        assistiveBall = AssistiveBall(
            ball = binding.browserBall,
            icon = binding.browserBallIcon,
            menu = binding.browserBallMenu,
            buttons = listOf(
                binding.browserBallReload,
                binding.browserBallHome,
                binding.browserBallShield,
                binding.browserBallScripts,
                binding.browserBallTextSize,
                binding.browserBallDesktop,
                binding.browserBallHistory,
                binding.browserBallCopyLink
            ),
            onOpen = {
                binding.browserBallDesktop.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this, if (current.desktop) R.color.accent_emerald else R.color.text_primary)
                )
            },
            onLongPress = { openAppSwitcher() }
        )
        binding.browserBallHome.setOnClickListener {
            assistiveBall.close()
            AppTasks.goToShelf(this)
        }
        binding.browserBallReload.setOnClickListener {
            assistiveBall.close()
            reload()
        }
        binding.browserBallShield.setOnClickListener {
            assistiveBall.close()
            ShieldMeter.show(this, webFor(current), adblock)
        }
        binding.browserBallShield.setOnLongClickListener {
            assistiveBall.close()
            if (!atStart) ElementPicker.start(this, webFor(current))
            true
        }
        binding.browserBallScripts.setOnClickListener {
            assistiveBall.close()
            current.scriptEngine?.let { PageTools.showScriptMenu(this, current.url.orEmpty(), scripts, it) }
        }
        binding.browserBallTextSize.setOnClickListener {
            assistiveBall.close()
            showSizes()
        }
        binding.browserBallDesktop.setOnClickListener {
            assistiveBall.close()
            toggleDesktopSite()
        }
        binding.browserBallHistory.setOnClickListener {
            assistiveBall.close()
            showHistory()
        }
        binding.browserBallCopyLink.setOnClickListener {
            assistiveBall.close()
            val url = current.url
            if (url.isNullOrEmpty()) {
                Toast.makeText(this, "No page open", Toast.LENGTH_SHORT).show()
            } else {
                LinkMenu.copy(this, "Link", url)
            }
        }
    }

    private fun showSizes() {
        val web = webFor(current)
        current.pageZoom?.let { PageTools.showSizeDialog(this, BROWSER_ID, web.settings, it) }
        current.appliedPageZoom = -1
    }

    /** For the tab on screen, the way browsers usually do it. */
    private fun toggleDesktopSite() {
        val tab = current
        tab.desktop = !tab.desktop
        val web = webFor(tab)
        web.desktopMode = tab.desktop
        reload()
        saveTabs()
        Toast.makeText(this, if (tab.desktop) "Desktop site on" else "Desktop site off", Toast.LENGTH_SHORT).show()
    }

    /** Scripts changed in the manager take effect on coming back, same as in web apps. */
    private fun refreshScriptsIfChanged() {
        lifecycleScope.launch {
            val enabled = scripts.getEnabledScriptsList()
            val signature = enabled.map { it.id to it.updatedAt }
            if (signature == appliedScripts) return@launch
            appliedScripts = signature
            tabs.forEach { tab -> tab.web?.let { web -> tab.scriptEngine?.register(web, enabled) } }
            reload()
        }
    }

    private fun openAppSwitcher() {
        if (assistiveBall.isOpen) assistiveBall.close()
        lifecycleScope.launch {
            val repository = WebAppRepository(AppDatabase.getInstance(this@QuickBrowserActivity).webAppDao())
            val apps = repository.allWebApps.first()
            if (apps.isEmpty()) {
                Toast.makeText(this@QuickBrowserActivity, "No apps on shelf", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val open = { app: WebAppEntity -> AppTasks.open(this@QuickBrowserActivity, app) }
            AppSwitcherBottomSheetDialog(
                apps = apps,
                blockedCounts = adBlockEngine.blockedCountsByApp(),
                onAppSelected = open,
                onAppOptions = { app -> showAppOptions(app, repository, onLaunch = open) }
            ).show(supportFragmentManager, "app_switcher")
        }
    }

    private fun showHistory() {
        addressBar.stopEditing()
        pageList.show(PageList.Contents(
            title = "History",
            empty = "Pages you visit will show up here.",
            pages = history.recent(HISTORY_LIMIT).map { visits ->
                val now = System.currentTimeMillis()
                visits.map { PageList.Page(it.url, it.title, PageText.day(it.visitedAt, now)) }
            },
            clearLabel = "Clear history",
            onClear = ::confirmClearHistory,
            rowIcon = R.drawable.ic_close,
            rowLabel = "Remove from history",
            onRow = { page -> lifecycleScope.launch { history.delete(page.url) } }
        ))
    }

    private fun showBookmarks() {
        addressBar.stopEditing()
        pageList.show(PageList.Contents(
            title = "Bookmarks",
            empty = "Tap the star in the menu to keep a page here.",
            pages = BrowserPrefs.bookmarks(this).map { marks -> marks.map { PageList.Page(it.url, it.title) } },
            clearLabel = null,
            onClear = {},
            rowIcon = R.drawable.ic_more_vert,
            rowLabel = "Bookmark options",
            onRow = ::showBookmarkOptions
        ))
    }

    private fun showBookmarkOptions(page: PageList.Page) {
        BrowserSheet(this).header(PageText.title(page.url, page.title), PageText.plain(page.url), page.url).divider()
            .row(R.drawable.ic_add, "Open in new tab") { openInBackgroundTab(page.url) }
            .row(R.drawable.ic_incognito, "Open in incognito tab") {
                pageList.hide()
                openInIncognito(page.url, null)
            }
            .row(R.drawable.ic_share, "Share") { LinkMenu.share(this, page.url, page.title) }
            .row(R.drawable.ic_tune, "Rename") { renameBookmark(page) }
            .row(R.drawable.ic_delete, "Delete bookmark") { BrowserPrefs.removeBookmark(this, page.url) }
            .show()
    }

    private fun renameBookmark(page: PageList.Page) {
        val field = EditText(this).apply {
            setText(PageText.title(page.url, page.title))
            setSingleLine()
            selectAll()
        }
        AlertDialog.Builder(this)
            .setTitle("Rename bookmark")
            .setView(dialogField(field))
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ -> BrowserPrefs.renameBookmark(this, page.url, field.text.toString().trim()) }
            .showCosmic()
    }

    private fun toggleBookmark(url: String, title: String) {
        val marked = BrowserPrefs.isBookmarked(this, url)
        if (marked) BrowserPrefs.removeBookmark(this, url) else BrowserPrefs.addBookmark(this, url, title)
        Toast.makeText(this, if (marked) "Bookmark removed" else "Bookmark added", Toast.LENGTH_SHORT).show()
    }

    /** The start page's lists, kept up to date as pages are visited. */
    private fun observeHistory() {
        lifecycleScope.launch {
            history.recent(HISTORY_LIMIT)
                .map { visits ->
                    val sites = PageText.topSites(visits, System.currentTimeMillis(), BrowserPrefs.hiddenSites(this@QuickBrowserActivity), SHORTCUTS)
                    sites to visits.take(HISTORY_SHOWN)
                }
                .distinctUntilChanged()
                .flowOn(Dispatchers.Default)
                .collectLatest { (sites, recent) -> startPage.update(sites, recent) }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    switcher.isShowing -> switcher.hide()
                    pageList.isShowing -> pageList.hide()
                    addressBar.isEditing -> addressBar.stopEditing()
                    findInPage.isShowing -> findInPage.hide()
                    assistiveBall.isOpen -> assistiveBall.close()
                    fullscreenVideo.isShowing -> fullscreenVideo.exit()
                    canGoBackToPage() -> goBack()
                    // A tab opened from another page goes back to it, the way a popup closing does
                    current.opener != null -> closeTab(current)
                    current.fromOutside && !atStart -> {
                        closeTab(current)
                        moveTaskToBack(true)
                    }
                    atStart && tabs.size > 1 -> closeTab(current)
                    atStart -> {
                        AppTasks.goToShelf(this@QuickBrowserActivity)
                        finishAndRemoveTask()
                    }
                    else -> showStart()
                }
            }
        })
    }

    /** One page back, the start page behind the first one. */
    private fun goBack() {
        val error = current.load.error
        when {
            // The page that failed may never have taken the place of the one before, which is still there
            error != null && !atStart && isWebPage(current.web?.url) &&
                !PageText.samePage(current.web?.url.orEmpty(), error.url) -> {
                current.load.reset()
                current.load.started(current.web?.url.orEmpty())
                current.load.finished()
                current.url = current.web?.url
                showPage()
                showAddress()
                showArrows()
                saveTabs()
            }
            canGoBackToPage() -> {
                if (atStart) current.url = ""
                current.load.setOff(neighbour(-1))
                showPage()
                current.web?.goBack()
            }
            !atStart -> showStart()
        }
    }

    private fun goForward() {
        if (!canGoForwardToPage()) return
        if (atStart) current.url = ""
        current.load.setOff(neighbour(1))
        showPage()
        current.web?.goForward()
    }

    /** The page [step] away in this tab's own history, or null when there isn't one to show. */
    private fun neighbour(step: Int): String? {
        val list = current.web?.copyBackForwardList() ?: return null
        val index = list.currentIndex + step
        return if (index in 0 until list.size) list.getItemAtIndex(index).url?.takeIf { isWebPage(it) } else null
    }

    private fun canGoForwardToPage() = neighbour(1) != null

    /** Dims back when there's nowhere to go, and leaves forward out altogether. */
    private fun showArrows() {
        val back = !atStart || canGoBackToPage()
        val forward = canGoForwardToPage()
        binding.browserBtnBack.isEnabled = back
        binding.browserBtnBack.alpha = if (back) 1f else DIMMED
        addressBar.canGoForward = forward
    }

    /** The start page sits on about:blank, which isn't a page to step back onto. */
    private fun canGoBackToPage() = neighbour(-1) != null

    private fun open(url: String) {
        pageList.hide()
        current.url = url
        current.load.setOff(url)
        val web = webFor(current)
        showPage()
        showAddress()
        showArrows()
        // Clearing focus alone would hand it to the next button, which a hardware Enter key then presses
        web.requestFocus()
        // Wait for initial userscript registration if this tab is still setting up
        if (current.setup?.isActive != true) web.loadUrl(url)
        saveTabs()
    }

    private fun showStart() {
        current.url = null
        current.title = ""
        current.opener = null
        current.icon = null
        current.load.reset()
        current.web?.let {
            it.stopLoading()
            it.loadUrl(BLANK_PAGE)
        }
        if (findInPage.isShowing) findInPage.hide()
        hidingBar.show()
        showPage()
        showAddress()
        binding.browserProgress.visibility = View.INVISIBLE
        showArrows()
        saveTabs()
    }

    private fun showAddress() {
        // The page's own address where it has one: a sign-in's isn't stored, but should still be seen
        val url = if (atStart) null else current.load.error?.url ?: current.web?.url?.takeIf(::isWebPage) ?: current.url
        addressBar.show(url?.takeIf { it.isNotEmpty() }, current.load.loading, failed = current.load.error != null)
    }

    private fun showMenu() {
        addressBar.stopEditing()
        val web = webFor(current)
        val url = web.url?.takeIf { !atStart && isWebPage(it) }
        val title = web.title.orEmpty()
        val sheet = BrowserSheet(this)
        val marked = url != null && BrowserPrefs.isBookmarked(this, url)
        sheet.buttons(listOf(
            BrowserSheet.Button(R.drawable.ic_arrow_back, "Back", !atStart || canGoBackToPage()) { goBack() },
            BrowserSheet.Button(R.drawable.ic_arrow_forward, "Forward", canGoForwardToPage()) { goForward() },
            BrowserSheet.Button(if (marked) R.drawable.ic_star_filled else R.drawable.ic_star, "Bookmark", url != null, marked) {
                url?.let { toggleBookmark(it, title) }
            },
            BrowserSheet.Button(R.drawable.ic_share, "Share", url != null) { url?.let { LinkMenu.share(this, it, title) } },
            if (current.load.loading) {
                BrowserSheet.Button(R.drawable.ic_close, "Stop") { stop() }
            } else {
                BrowserSheet.Button(R.drawable.ic_refresh, "Reload", !atStart) { reload() }
            }
        )).divider()
        sheet.row(R.drawable.ic_add, "New tab") { openNewTab() }
        sheet.row(R.drawable.ic_incognito, "New incognito tab") { openNewTab(incognito = true) }
        sheet.divider()
        sheet.row(R.drawable.ic_star, "Bookmarks") { showBookmarks() }
        sheet.row(R.drawable.ic_history, "History") { showHistory() }
        sheet.row(R.drawable.ic_download, "Downloads") { DownloadFiles.showPage(this) }
        sheet.divider()
        if (!atStart) sheet.row(R.drawable.ic_search, "Find in page") {
            hidingBar.show()
            findInPage.show()
        }
        sheet.row(R.drawable.ic_desktop, "Desktop site", on = current.desktop) { toggleDesktopSite() }
        sheet.row(R.drawable.ic_text_size, "Page and font size") { showSizes() }
        if (url != null) {
            // A long page title makes a poor app name; left blank, the sheet names it after the site
            sheet.row(R.drawable.ic_home, "Add to homepage") { showAddWebApp(title.takeIf { it.length <= MAX_APP_NAME }.orEmpty(), url) }
            val browser = CustomTabLauncher.preferredBrowser(this)
            sheet.row(R.drawable.ic_open_external, "Open in ${browser.label}") { CustomTabLauncher.open(this, url, browser) }
        }
        sheet.divider()
        sheet.row(R.drawable.ic_globe, "Search engine", BrowserPrefs.searchEngine(this).label) { chooseSearchEngine() }
        val engine = BrowserPrefs.searchEngine(this)
        if (engine.canSuggest) {
            val on = BrowserPrefs.liveSuggestions(this) == true
            sheet.row(R.drawable.ic_tune, "Suggest searches as you type", on = on) {
                if (on) BrowserPrefs.setLiveSuggestions(this, false) else offerSuggestions()
            }
        }
        if (!DefaultBrowser.isThisApp(this)) sheet.row(R.drawable.ic_open_external, "Open links from other apps here") {
            runCatching { defaultBrowser.launch(DefaultBrowser.request(this)) }
        }
        sheet.row(R.drawable.ic_delete, "Clear logins and site data") { confirmClearLogins() }
        sheet.show()
    }

    private fun offerSuggestions(then: () -> Unit = {}) {
        val engine = BrowserPrefs.searchEngine(this).label
        AlertDialog.Builder(this)
            .setTitle("Suggest searches as you type?")
            .setMessage("What you type in the address box is sent to $engine as you type it. Addresses aren't sent, and nothing is sent from incognito tabs. You can change this in the browser's menu.")
            .setNegativeButton("No thanks") { _, _ ->
                BrowserPrefs.setLiveSuggestions(this, false)
                then()
            }
            .setPositiveButton("Turn on") { _, _ ->
                BrowserPrefs.setLiveSuggestions(this, true)
                then()
            }
            .showCosmic()
    }

    private fun chooseSearchEngine() {
        val engines = SearchEngine.entries
        AlertDialog.Builder(this)
            .setTitle("Search engine")
            .setSingleChoiceItems(engines.map { it.label }.toTypedArray(), engines.indexOf(BrowserPrefs.searchEngine(this))) { dialog, which ->
                BrowserPrefs.setSearchEngine(this, engines[which])
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .showCosmic()
    }

    private fun confirmClearHistory() {
        AlertDialog.Builder(this)
            .setTitle("Clear history?")
            .setMessage("This removes every page in your browser history.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Clear") { _, _ ->
                lifecycleScope.launch {
                    history.clear()
                    SiteIcons.clear(this@QuickBrowserActivity)
                    withContext(Dispatchers.IO) {
                        AppDatabase.getInstance(this@QuickBrowserActivity).runMaintenance(forceVacuum = true)
                    }
                }
            }
            .showCosmic()
    }

    private fun confirmClearLogins() {
        AlertDialog.Builder(this)
            .setTitle("Clear logins and site data?")
            .setMessage("You'll be signed out of every site in this browser and in the web apps that share its logins. Apps set to keep their own login aren't affected.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Clear") { _, _ ->
                AppProfiles.clearShared()
                current.web?.clearCache(true)
                Toast.makeText(this, "Logins and site data cleared", Toast.LENGTH_LONG).show()
                // A page still open could carry on signed in, so none stay
                tabs.filter { it !== current }.forEach(::closeTab)
                showStart()
            }
            .showCosmic()
    }

    /**
     * Stays tied to the page that opened it, which sign-in windows need in order to report back. With
     * the shield on, it stays out of sight until its address shows whether anyone asked for it.
     */
    private fun openWindowTab(opener: BrowserTab, resultMsg: Message, tapped: TappedLink?): Boolean {
        val tab = newTab("", opener)
        val web = webFor(tab)
        if (tapped == null) {
            select(tab)
        } else {
            tab.heldPopup = tapped
            web.visibility = View.GONE
            web.onPause()
            showTabCount()
        }
        (resultMsg.obj as WebView.WebViewTransport).webView = web
        resultMsg.sendToTarget()
        return true
    }

    /** Settles a held window on its first address. Returns whether it may go on loading. */
    private fun admitPopup(tab: BrowserTab, uri: Uri): Boolean {
        val tapped = tab.heldPopup ?: return true
        tab.heldPopup = null
        val openerHost = tab.opener?.web?.let { pageHosts[it] }
        // Tabs are shown and closed once the page's own callback has returned
        return when (adBlockEngine.judgePopup(uri, openerHost, tapped, tab.opener?.web?.shieldStats)) {
            AdBlockEngine.PopupVerdict.OPEN -> {
                binding.browserPages.post { if (tab in tabs) select(tab) }
                true
            }
            AdBlockEngine.PopupVerdict.BLOCK -> {
                adBlockEngine.recordBlockedForApp(BROWSER_ID)
                binding.browserPages.post { if (tab in tabs) closeTab(tab) }
                false
            }
            AdBlockEngine.PopupVerdict.ASK -> {
                binding.browserPages.post { offerPopup(tab, uri) }
                false
            }
        }
    }

    /** A window the page opened on another site without a link being tapped. Unless asked for, it closes. */
    private fun offerPopup(tab: BrowserTab, uri: Uri) {
        if (tab !in tabs) return
        var opened = false
        Snackbar.make(binding.browserRoot, "Blocked a popup to ${uri.host ?: uri.scheme}", Snackbar.LENGTH_LONG)
            .setAction("Open") {
                if (tab !in tabs) return@setAction
                opened = true
                select(tab)
                tab.web?.loadUrl(uri.toString())
            }
            .addCallback(object : Snackbar.Callback() {
                override fun onDismissed(bar: Snackbar?, event: Int) {
                    if (!opened && tab in tabs && tab !== current) closeTab(tab)
                }
            })
            .show()
    }

    /** [owner] is the page it's for, which WebView leaves out when a site asks for permission. */
    private inner class PageChromeClient(private val owner: WebView) : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            if (view !== current.web) return
            // Sliding on, but never sliding back for the next page
            binding.browserProgress.setProgress(newProgress, newProgress > binding.browserProgress.progress)
            binding.browserProgress.visibility = if (newProgress < 100 && !atStart) View.VISIBLE else View.INVISIBLE
            binding.browserPull.onProgress(newProgress)
        }

        override fun onReceivedTitle(view: WebView, title: String?) {
            val url = view.url ?: return
            if (title.isNullOrEmpty() || !isWebPage(url)) return
            val tab = tabFor(view)
            // WebView's own error page has a title too
            if (tab?.load?.failed == true) return
            tab?.title = title
            if (tab?.incognito != true) {
                lifecycleScope.launch { history.updateTitle(url, title) }
            }
        }

        override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
            val tab = tabFor(view) ?: return
            val url = view.url?.takeIf(::isWebPage) ?: return
            if (icon == null || tab.load.failed) return
            // An incognito tab's icon goes when it does
            if ((tab.icon?.width ?: 0) <= icon.width) tab.icon = SiteIcons.scaled(icon)
            if (!tab.incognito) SiteIcons.keep(this@QuickBrowserActivity, PageText.site(url), icon)
        }

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            // Windows nobody asked for are the ads this browser is meant to spare you
            val opener = tabFor(view) ?: return false
            return isUserGesture && openWindowTab(opener, resultMsg, if (adblock) TappedLink(view) else null)
        }

        override fun onCloseWindow(view: WebView) {
            tabFor(view)?.let(::closeTab)
        }

        override fun onPermissionRequest(request: PermissionRequest) =
            permissions.media(request, onScreen = tabFor(owner) === current && !atStart)

        override fun onPermissionRequestCanceled(request: PermissionRequest) = permissions.withdrawn(request)

        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) =
            permissions.location(origin, callback, onScreen = tabFor(owner) === current && !atStart)

        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean =
            files.choose(callback, params)

        override fun onShowCustomView(view: View, callback: CustomViewCallback) = fullscreenVideo.show(view, callback)

        override fun onHideCustomView() = fullscreenVideo.hide()
    }

    override fun onRestart() {
        super.onRestart()
        val theme = CosmicThemeStore.load(this)
        if (theme.accent != CosmicAccent.color || theme.accent != appliedTheme?.accent) {
            CosmicAccent.color = theme.accent
            recreate()
        } else if (theme != appliedTheme) {
            theme.applyBackground(binding.browserRoot)
            appliedTheme = theme
        }
        refreshAdblockIfChanged()
        refreshScriptsIfChanged()
    }

    /** Ad blocking turned on or off in Settings applies here on coming back, without closing the browser. */
    private fun refreshAdblockIfChanged() {
        val on = GlobalWebSettingsStore.load(this).adblock
        if (on == adblock) return
        adblock = on
        tabs.forEach { it.web?.shield?.enabled = on }
        reload()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Only the tab on screen: Android limits this bundle, and several pages' state could break it
        if (!rendererGone && !atStart) {
            current.web?.let { web -> outState.putBundle(KEY_PAGE, Bundle().also { PageState.save(web, it) }) }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.isCtrlPressed) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_R -> { reload(); return true }
                    KeyEvent.KEYCODE_F -> {
                        if (!atStart) {
                            hidingBar.show()
                            findInPage.show()
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_L -> {
                        hidingBar.show()
                        addressBar.startEditing()
                        return true
                    }
                    KeyEvent.KEYCODE_T -> { openNewTab(); return true }
                }
            } else if (event.isAltPressed) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { goBack(); return true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { goForward(); return true }
                }
            } else if (event.keyCode == KeyEvent.KEYCODE_F5) {
                reload()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onPause() {
        usage.stop()
        adBlockEngine.flushStats()
        cookies.flush()
        saveTabs()
        current.web?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        current.web?.onResume()
        usage.start()
    }

    override fun onDestroy() {
        val hadIncognito = tabs.any { it.incognito }
        tabs.forEach {
            it.scriptEngine?.detach()
            it.web?.destroy()
        }
        if (hadIncognito) AppProfiles.clearIncognito(this)
        super.onDestroy()
    }

    companion object {
        const val BROWSER_ID = "browser"
        const val EXTRA_OPEN_URL = "extra_open_url"
        private const val BLANK_PAGE = "about:blank"
        private const val ABORTED = "ERR_ABORTED"
        private const val HISTORY_SHOWN = 8
        private const val SHORTCUTS = 8
        private const val HISTORY_LIMIT = 2000
        private const val MAX_APP_NAME = 24
        private const val MAX_CLOSED_NAME = 30
        private const val PICTURE_DELAY_MS = 32L
        private const val DIMMED = 0.35f
        private const val KEY_PAGE = "page"
    }
}
