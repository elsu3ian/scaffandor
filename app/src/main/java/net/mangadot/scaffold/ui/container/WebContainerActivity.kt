package net.mangadot.scaffold.ui.container

import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.util.Rational
import net.mangadot.scaffold.data.settings.WebAppSettings
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import net.mangadot.scaffold.R
import net.mangadot.scaffold.data.db.AppDatabase
import net.mangadot.scaffold.data.db.entity.WebAppEntity
import net.mangadot.scaffold.data.repository.ScriptRepository
import net.mangadot.scaffold.data.repository.WebAppRepository
import net.mangadot.scaffold.data.settings.effectiveSettings
import net.mangadot.scaffold.data.settings.withSettings
import net.mangadot.scaffold.data.usage.UsageStore
import net.mangadot.scaffold.databinding.ActivityWebContainerBinding
import net.mangadot.scaffold.engine.*
import net.mangadot.scaffold.engine.gesture.WebGestures
import net.mangadot.scaffold.engine.userscript.UserscriptMeta
import net.mangadot.scaffold.ui.browser.ExternalLinks
import net.mangadot.scaffold.ui.settings.SettingsActivity
import net.mangadot.scaffold.ui.theme.CosmicActivity
import net.mangadot.scaffold.ui.theme.CosmicAccent
import net.mangadot.scaffold.ui.theme.CosmicTheme
import net.mangadot.scaffold.ui.theme.CosmicThemeStore
import net.mangadot.scaffold.ui.theme.dialogField
import net.mangadot.scaffold.ui.theme.showCosmic
import net.mangadot.scaffold.ui.userscript.UserscriptInstallPrompt

class WebContainerActivity : CosmicActivity() {

    private lateinit var binding: ActivityWebContainerBinding
    // Time on screen, for daily usage
    private val usage = UsageStore.Timer(this) { currentApp?.id }
    private lateinit var webAppRepository: WebAppRepository
    private lateinit var scriptRepository: ScriptRepository
    private lateinit var adBlockEngine: AdBlockEngine
    private lateinit var scriptEngine: ScriptEngine
    private lateinit var webViewClient: DeckWebViewClient
    private lateinit var webChromeClient: DeckWebChromeClient

    private var currentApp: WebAppEntity? = null
    private lateinit var assistiveBall: AssistiveBall
    private lateinit var appLook: AppLook
    private lateinit var identity: AppIdentity
    private var isFullscreenEnabled = false
    private var showProgressBar = true
    private var userscriptsOn = true
    private var clearCacheOnExit = false
    private val permissions = PagePermissions(this)
    private val files = FileChooser(this)
    private val fullscreenVideo = FullscreenVideo(
        this,
        onShown = { WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars()) },
        onHidden = { configureFullscreen(isFullscreenEnabled) }
    )
    private var softwareNav = false
    private lateinit var cookies: CookieManager
    private lateinit var pageZoom: PageZoom
    private var restoredState: Bundle? = null
    private var rendererGone = false
    private var lastPage: String? = null
    private var appliedTheme: CosmicTheme? = null
    private var appliedSettings: WebAppSettings? = null
    private var appliedScripts: List<Pair<String, Long>> = emptyList()
    private var appliedForceDark: Boolean = false
    private var appliedCustomCss: String = ""
    private var customCssHandle: androidx.webkit.ScriptHandler? = null
    private var cfBlockDialog: AlertDialog? = null
    private var cfBlockPromptedHost: String? = null
    private var webNotifications: WebNotifications? = null
    private lateinit var findInPage: FindInPageBar

    companion object {
        const val EXTRA_NAVIGATE_URL = "extra_navigate_url"
        const val EXTRA_APP_ID = "extra_app_id"
        const val EXTRA_APP_URL = "extra_app_url"
        const val EXTRA_APP_NAME = "extra_app_name"
        private const val KEY_LAST_PAGE = "last_page"
    }

    override fun lockAppId(): String? = AppTasks.appId(intent).takeIf { it.isNotEmpty() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // True Edge-to-Edge Display Cutout Fullscreen (zero letterbox notch padding)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        binding = ActivityWebContainerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        CosmicThemeStore.load(this).let { theme ->
            theme.applyBackground(binding.containerRootLayout, dimmed = theme.dimInReader)
            appliedTheme = theme
        }
        restoredState = savedInstanceState
        lastPage = savedInstanceState?.getString(KEY_LAST_PAGE)

        val db = AppDatabase.getInstance(this)
        webAppRepository = WebAppRepository(db.webAppDao())
        scriptRepository = ScriptRepository(db.scriptDao(), db.scriptStorageDao())
        adBlockEngine = AdBlockEngine.getInstance(this)
        scriptEngine = ScriptEngine(this, scriptRepository, lifecycleScope)

        val appId = AppTasks.appId(intent)
        val appUrl = intent.getStringExtra(EXTRA_APP_URL)
            ?: intent.getStringExtra(EXTRA_NAVIGATE_URL)
            ?: "https://mangadot.net"

        // A WebView's profile can only be chosen before it does anything, so each app gets its own activity
        AppProfiles.attach(binding.deckWebview, appId)
        BackgroundMedia.attach(binding.deckWebview, intent.getStringExtra(EXTRA_APP_NAME).orEmpty(), AppTasks.intent(this, appId))
        binding.deckWebview.presentAsBrowser()
        webNotifications = WebNotifications.attach(this, binding.deckWebview, appId) {
            currentApp?.name ?: intent.getStringExtra(EXTRA_APP_NAME).orEmpty()
        }
        cookies = AppProfiles.cookies(this, appId)
        pageZoom = PageZoom(binding.deckWebview)
        appLook = AppLook(this)
        identity = AppIdentity(this, webAppRepository, binding.deckWebview, current = { currentApp }, update = { currentApp = it })

        setupWindowInsets()
        findInPage = FindInPageBar(this, binding.containerRootLayout) { binding.deckWebview }
        setupWebView(appId, appUrl)
        setupAssistiveEdgeBall()
        setupBackNavigation()
        loadAppData(appId, appUrl)
    }

    private fun setupWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.containerRootLayout) { view, insets ->
            val bars = if (isFullscreenEnabled) {
                if (softwareNav) Insets.of(0, 0, 0, insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom) else Insets.NONE
            } else {
                insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            }
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            appLook.onStatusBarHeight(bars.top)
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, imeBottom))
            // Handled here, so the page must not also see them as safe-area-inset-* and pad itself
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun setupWebView(appId: String, initialUrl: String) {
        val dummyApp = WebAppEntity(id = appId, name = "", url = initialUrl)

        webViewClient = DeckWebViewClient(
            context = this,
            adBlockEngine = adBlockEngine,
            scriptEngine = scriptEngine,
            webApp = dummyApp,
            onPageFinishedCallback = {
                // Keeps a fresh login safe even if the app is killed before it next pauses
                cookies.flush()
                rememberPage()
                appLook.hideSplash()
                // The check isn't the site: it has no icon or manifest to read, and is best left alone
                val ownPage = !webViewClient.showingCheck
                if (ownPage) identity.upgradeIcon()
                if (ownPage) identity.readManifest { merged ->
                    appliedSettings?.let { webViewClient.updateWebApp(merged, it) }
                    appLook.apply(merged, showSplash = false)
                }
            },
            onUserscriptLink = { url -> UserscriptInstallPrompt.fromUrl(this, scriptRepository, url) },
            onRendererGone = {
                Toast.makeText(this, "The page stopped working, reloading it", Toast.LENGTH_SHORT).show()
                rendererGone = true
                recreate()
            },
            onCloudflareBlocked = { url -> showCloudflareBlockedDialog(url) }
        )

        webChromeClient = DeckWebChromeClient(
            webApp = dummyApp,
            onProgressUpdate = { progress ->
                appLook.onProgress(progress)
                binding.containerPull.onProgress(progress)
                if (progress < 100 && showProgressBar) {
                    binding.containerProgressBar.visibility = View.VISIBLE
                    binding.containerProgressBar.progress = progress
                } else {
                    binding.containerProgressBar.visibility = View.GONE
                }
            },
            onExternalLinkRequested = { uri -> openWindowLink(uri) },
            onTitleReceived = { title -> webViewClient.checkCloudflareBlock(binding.deckWebview, title, binding.deckWebview.url) },
            onLocationRequested = { origin, callback -> permissions.requestLocation(origin, callback) },
            onFaviconReceived = { icon -> identity.storeFavicon(icon) },
            onMediaRequested = { request, allowed -> permissions.requestMedia(request, allowed) },
            onFileChooser = { callback, params -> files.choose(callback, params) },
            onShowFullscreenVideo = { view, callback -> fullscreenVideo.show(view, callback) },
            onHideFullscreenVideo = { fullscreenVideo.hide() },
            onPopupHeld = { uri -> offerPopup(uri) }
        )

        binding.deckWebview.webViewClient = webViewClient
        binding.deckWebview.webChromeClient = webChromeClient
        scriptEngine.attach(binding.deckWebview, appId)
        WebDownloads.listen(this, binding.deckWebview, cookies)

        val prefs = getSharedPreferences(SettingsActivity.PREFS_NAME, MODE_PRIVATE)
        binding.deckWebview.setOnTouchListener(
            WebGestures(
                context = this,
                onTwoFingerDown = if (prefs.getBoolean(SettingsActivity.KEY_GESTURE_RELOAD, true)) {
                    { binding.deckWebview.reload() }
                } else null,
                onTwoFingerHorizontal = if (prefs.getBoolean(SettingsActivity.KEY_GESTURE_NAV, true)) {
                    { forward -> navigateHistory(forward) }
                } else null,
                onThreeFingerHorizontal = if (prefs.getBoolean(SettingsActivity.KEY_GESTURE_APP_SWITCH, false)) {
                    { next -> switchToNeighbour(next) }
                } else null
            )
        )
        binding.containerPull.page = { binding.deckWebview }
    }

    private fun setupAssistiveEdgeBall() {
        assistiveBall = AssistiveBall(
            ball = binding.edgeDockBall,
            icon = binding.ivBallIcon,
            menu = binding.edgeQuickMenu,
            buttons = listOf(
                binding.btnBallReload,
                binding.btnBallHome,
                binding.btnBallShield,
                binding.btnBallScripts,
                binding.btnBallTextSize,
                binding.btnBallDesktop,
                binding.btnBallCopyLink,
                binding.btnBallExternal,
                binding.btnBallFind
            ),
            onOpen = {
                val currentDesktop = currentApp?.effectiveSettings(this)?.desktop == true
                binding.btnBallDesktop.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this, if (currentDesktop) R.color.accent_emerald else R.color.text_primary)
                )
            },
            onLongPress = { openAppSwitcher() }
        )

        // Quick Menu Actions
        binding.btnBallReload.setOnClickListener {
            binding.deckWebview.reload()
            hideQuickMenu()
        }

        binding.btnBallHome.setOnClickListener {
            hideQuickMenu()
            goToShelf()
        }

        binding.btnBallShield.setOnClickListener {
            hideQuickMenu()
            ShieldMeter.show(this, binding.deckWebview, appliedSettings?.adblock ?: true)
        }
        binding.btnBallShield.setOnLongClickListener {
            hideQuickMenu()
            ElementPicker.start(this, binding.deckWebview)
            true
        }

        binding.btnBallScripts.setOnClickListener {
            hideQuickMenu()
            showScriptMenu()
        }

        binding.btnBallTextSize.setOnClickListener {
            hideQuickMenu()
            showTextSizeDialog()
        }

        binding.btnBallDesktop.setOnClickListener {
            hideQuickMenu()
            toggleDesktopSite()
        }

        binding.btnBallCopyLink.setOnClickListener {
            hideQuickMenu()
            copyCurrentLink()
        }

        binding.btnBallExternal.setOnClickListener {
            hideQuickMenu()
            val url = binding.deckWebview.url ?: currentApp?.url ?: return@setOnClickListener
            CustomTabLauncher.open(this, url)
        }

        binding.btnBallExternal.setOnLongClickListener {
            hideQuickMenu()
            val url = binding.deckWebview.url ?: currentApp?.url ?: return@setOnLongClickListener true
            CustomTabLauncher.openInFullBrowser(this, url)
            true
        }

        binding.btnBallFind.setOnClickListener {
            hideQuickMenu()
            findInPage.show()
        }

    }

    private fun hideQuickMenu() = assistiveBall.close()

    /** Leaves this app running behind the shelf, so opening it again continues where it was. */
    private fun goToShelf() = AppTasks.goToShelf(this)

    /**
     * Where to continue if the page crashes, or Android ends it while it waits in the background. It goes
     * with the app's entry in Recents, so an app that was closed opens at its start page, like any other.
     */
    private fun rememberPage() {
        val app = currentApp ?: return
        if (isFinishing) return
        val url = binding.deckWebview.url ?: return
        val host = Uri.parse(url).host?.lowercase()?.removePrefix("www.") ?: return
        val appHost = Uri.parse(app.url).host?.lowercase()?.removePrefix("www.") ?: return
        // A sign-in or security check elsewhere isn't a page to come back to
        if (host != appHost && !host.endsWith(".$appHost")) return
        if (url.contains("__cf_chl")) return
        lastPage = url
    }

    /** Settings can change on the shelf while this app waits behind it. */
    private fun refreshIfChanged() {
        val shown = currentApp ?: return
        lifecycleScope.launch {
            val app = webAppRepository.getWebAppById(shown.id).first()
            if (app == null) {
                if (shown.name.isNotEmpty()) finishAndRemoveTask()
                return@launch
            }
            currentApp = app
            val theme = CosmicThemeStore.load(this@WebContainerActivity)
            val scripts = if (app.userscriptsEnabled) scriptRepository.getEnabledScriptsList() else emptyList()
            // Starting over keeps the page and its history, and applies everything the same way as a first open
            if (app.effectiveSettings(this@WebContainerActivity) != appliedSettings ||
                app.userscriptsEnabled != userscriptsOn ||
                scripts.map { it.id to it.updatedAt } != appliedScripts ||
                AppStyling.isForceDark(this@WebContainerActivity, app.id) != appliedForceDark ||
                AppStyling.customCss(this@WebContainerActivity, app.id) != appliedCustomCss ||
                theme.accent != appliedTheme?.accent
            ) {
                recreate()
            } else if (theme != appliedTheme) {
                theme.applyBackground(binding.containerRootLayout, dimmed = theme.dimInReader)
                appliedTheme = theme
            }
        }
    }

    private fun showTextSizeDialog() {
        PageTools.showSizeDialog(this, currentApp?.id.orEmpty(), binding.deckWebview.settings, pageZoom)
    }

    /** Remembered for this app, like its other Web App Settings. */
    private fun toggleDesktopSite() {
        val app = currentApp ?: return
        lifecycleScope.launch {
            val settings = app.effectiveSettings(this@WebContainerActivity)
            val updatedSettings = settings.copy(desktop = !settings.desktop)
            val updated = app.withSettings(updatedSettings).copy(overrideGlobal = true)
            webAppRepository.updateWebApp(updated)
            currentApp = updated
            appliedSettings = updatedSettings
            binding.deckWebview.applySettings(updatedSettings, cookies)
            binding.deckWebview.reload()
            Toast.makeText(
                this@WebContainerActivity,
                if (updatedSettings.desktop) "Desktop site on" else "Desktop site off",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun copyCurrentLink() {
        val url = binding.deckWebview.url ?: return
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("Link", url))
        Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show()
    }

    private fun openAppSwitcher() {
        hideQuickMenu()
        lifecycleScope.launch {
            val apps = webAppRepository.allWebApps.first()
            if (apps.isEmpty()) {
                Toast.makeText(this@WebContainerActivity, "No other apps on shelf", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val sheet = AppSwitcherBottomSheetDialog(
                apps = apps,
                onAppSelected = { app -> switchTo(app) }
            )
            sheet.show(supportFragmentManager, "app_switcher")
        }
    }

    private fun switchTo(app: WebAppEntity) {
        if (app.id == currentApp?.id) return
        AppTasks.open(this, app)
    }

    private fun switchToNeighbour(next: Boolean) {
        lifecycleScope.launch {
            // Launch order reshuffles the shelf, so step through the order apps were added
            val apps = webAppRepository.allWebApps.first().sortedBy { it.createdAt }
            val index = apps.indexOfFirst { it.id == currentApp?.id }
            if (apps.size > 1 && index >= 0) {
                switchTo(apps[(index + (if (next) 1 else -1) + apps.size) % apps.size])
            }
        }
    }

    private fun navigateHistory(forward: Boolean) {
        if (forward && binding.deckWebview.canGoForward()) binding.deckWebview.goForward()
        if (!forward && binding.deckWebview.canGoBack()) binding.deckWebview.goBack()
    }

    /** A sign-in that left for the in-app browser comes back here with where to continue. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_NAVIGATE_URL)?.let { binding.deckWebview.loadUrl(it) }
    }

    private fun openExternalUrl(uri: Uri) {
        ExternalLinks.open(this, uri, webViewClient.linkOwner())
    }

    /** Where a new window from the page goes: this page when it's the app's own, the in-app browser otherwise. */
    private fun openWindowLink(uri: Uri) {
        if (webViewClient.staysInApp(uri)) binding.deckWebview.loadUrl(uri.toString()) else openExternalUrl(uri)
    }

    /** A window the page opened on another site without a link being tapped. It only opens if asked. */
    private fun offerPopup(uri: Uri) {
        Snackbar.make(binding.containerRootLayout, "Blocked a popup to ${uri.host ?: uri.scheme}", Snackbar.LENGTH_LONG)
            .setAction("Open") { openWindowLink(uri) }
            .show()
    }

    private fun showScriptMenu() {
        PageTools.showScriptMenu(this, binding.deckWebview.url.orEmpty(), scriptRepository, scriptEngine, userscriptsOn)
    }

    private fun showCloudflareBlockedDialog(url: String) {
        if (isFinishing || isDestroyed || cfBlockDialog?.isShowing == true) return
        val host = Uri.parse(url).host?.lowercase().orEmpty()
        if (host.isEmpty() || host == cfBlockPromptedHost) return
        cfBlockPromptedHost = host

        val browsers = CustomTabLauncher.Browser.entries
        var selected = CustomTabLauncher.preferredBrowser(this)
        val tint = ColorStateList.valueOf(CosmicAccent.color)
        val density = resources.displayMetrics.density
        val padSm = (8 * density).toInt()

        val message = TextView(this).apply {
            text = "$host blocked Android WebView using Cloudflare WAF. Open it in Chrome, Brave, or Microsoft Edge instead:"
            setTextColor(ContextCompat.getColor(this@WebContainerActivity, R.color.text_secondary))
            textSize = 13f
            setPadding(0, 0, 0, padSm)
        }

        val radioGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            browsers.forEachIndexed { index, browser ->
                val installed = CustomTabLauncher.isInstalled(this@WebContainerActivity, browser)
                val radio = RadioButton(this@WebContainerActivity).apply {
                    id = View.generateViewId()
                    text = if (installed) "${browser.label} (${browser.note})" else "${browser.label} (not installed)"
                    setTextColor(ContextCompat.getColor(this@WebContainerActivity, R.color.text_primary))
                    buttonTintList = tint
                    tag = browser
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                addView(radio)
                if (browser == selected || (index == 0 && selected !in browsers)) {
                    check(radio.id)
                }
            }
            setOnCheckedChangeListener { group, checkedId ->
                val chosen = group.findViewById<RadioButton>(checkedId)?.tag as? CustomTabLauncher.Browser
                if (chosen != null) selected = chosen
            }
        }

        val alwaysOpen = CheckBox(this).apply {
            text = "Always open this app in this browser"
            isChecked = true
            setTextColor(ContextCompat.getColor(this@WebContainerActivity, R.color.text_primary))
            buttonTintList = tint
            setPadding(0, padSm, 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(message)
            addView(radioGroup)
            if (currentApp != null) addView(alwaysOpen)
        }

        cfBlockDialog = AlertDialog.Builder(this)
            .setTitle("Blocked by Cloudflare")
            .setView(dialogField(container))
            .setPositiveButton("Open Custom Tab") { _, _ ->
                CustomTabLauncher.setPreferredBrowser(this, selected)
                val remember = currentApp != null && alwaysOpen.isChecked
                if (remember) {
                    CustomTabLauncher.setUsesCustomTab(this, currentApp!!.id, true)
                }
                CustomTabLauncher.open(this, url, selected)
                if (remember) finishAndRemoveTask()
            }
            .setNeutralButton("Open full browser") { _, _ ->
                CustomTabLauncher.setPreferredBrowser(this, selected)
                CustomTabLauncher.openInFullBrowser(this, url, selected)
            }
            .setNegativeButton("Stay", null)
            .setOnDismissListener { cfBlockDialog = null }
            .showCosmic()
    }

    private fun loadAppData(appId: String, initialUrl: String) {
        lifecycleScope.launch {
            val app = webAppRepository.getWebAppById(appId).first() ?: WebAppEntity(id = appId, name = "", url = initialUrl)
            currentApp = app
            identity.showInRecents(app)
            // Android brought back the page as it was, so there's nothing to wait for behind a splash
            appLook.apply(app, showSplash = restoredState == null)
            val settings = app.effectiveSettings(this@WebContainerActivity)
            appliedSettings = settings
            binding.deckWebview.applySettings(settings, cookies)
            appliedForceDark = AppStyling.isForceDark(this@WebContainerActivity, appId)
            appliedCustomCss = AppStyling.customCss(this@WebContainerActivity, appId)
            customCssHandle = AppStyling.applyTo(binding.deckWebview, appId, customCssHandle)
            binding.deckWebview.settings.textZoom =
                PageTools.savedTextZoom(this@WebContainerActivity, appId)
            pageZoom.set(PageTools.savedPageZoom(this@WebContainerActivity, appId))
            webViewClient.updateWebApp(app, settings)
            webChromeClient.updateWebApp(app, settings)
            scriptEngine.bridge.linkOwner = webViewClient.linkOwner()

            val prefs = getSharedPreferences(SettingsActivity.PREFS_NAME, MODE_PRIVATE)
            softwareNav = prefs.getBoolean(SettingsActivity.KEY_SOFTWARE_NAV, false)

            // Configure True Fullscreen
            configureFullscreen(settings.fullscreen)

            showProgressBar = prefs.getBoolean(SettingsActivity.KEY_PROGRESS_BAR, true)
            clearCacheOnExit = prefs.getBoolean(SettingsActivity.KEY_CLEAR_CACHE_EXIT, false)

            // Load scripts and attach pre-DOM engine
            userscriptsOn = app.userscriptsEnabled
            val scripts = if (userscriptsOn) scriptRepository.getEnabledScriptsList() else emptyList()
            appliedScripts = scripts.map { it.id to it.updatedAt }
            scriptEngine.register(webView = binding.deckWebview, scripts = scripts)

            // Show HUD pill if matching userscripts are active
            val matching = scripts.count { it.id !in scriptEngine.failedScripts && UserscriptMeta.parse(it.code).appliesTo(app.url) }
            if (matching > 0) {
                showScriptHud(matching)
            }

            // A site's scriptlets have to be in place before its page starts
            if (settings.adblock) adBlockEngine.awaitLoaded()

            // Android ended this page while it was in the background: bring back its history too
            if (restoredState?.let(binding.deckWebview::restoreState) != null) return@launch

            // Start navigation
            val keepHttp = settings.allowHttp || app.url.startsWith("http://", ignoreCase = true)
            val target = lastPage ?: intent.getStringExtra(EXTRA_NAVIGATE_URL) ?: app.startUrl ?: app.url
            val startUrl = if (keepHttp) target else target.replaceFirst("http://", "https://")
            binding.deckWebview.loadUrl(startUrl)
        }
    }

    private fun configureFullscreen(enabled: Boolean) {
        isFullscreenEnabled = enabled
        ViewCompat.requestApplyInsets(binding.containerRootLayout)
        val windowInsetsController = WindowCompat.getInsetsController(window, window.decorView)
        if (enabled) {
            windowInsetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            windowInsetsController.hide(WindowInsetsCompat.Type.statusBars())
            // The setting keeps Android's back, home and recents buttons on screen even in fullscreen
            if (softwareNav) {
                windowInsetsController.show(WindowInsetsCompat.Type.navigationBars())
            } else {
                windowInsetsController.hide(WindowInsetsCompat.Type.navigationBars())
            }
        } else {
            windowInsetsController.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun showScriptHud(count: Int) {
        binding.tvScriptHud.visibility = View.VISIBLE
        binding.tvScriptHud.text = "[Scaffandor] $count Userscript(s) Active"

        lifecycleScope.launch {
            delay(2500)
            binding.tvScriptHud.animate()
                .alpha(0f)
                .setDuration(400)
                .withEndAction {
                    binding.tvScriptHud.visibility = View.GONE
                    binding.tvScriptHud.alpha = 1f
                }
                .start()
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (fullscreenVideo.isShowing) {
                    fullscreenVideo.exit()
                } else if (findInPage.isShowing) {
                    findInPage.hide()
                } else if (assistiveBall.isOpen) {
                    hideQuickMenu()
                } else if (binding.deckWebview.canGoBack()) {
                    binding.deckWebview.goBack()
                } else {
                    // Backing all the way out closes the app, so the next open starts fresh
                    goToShelf()
                    finishAndRemoveTask()
                }
            }
        })
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (fullscreenVideo.isShowing &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            runCatching {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .build()
                enterPictureInPictureMode(params)
            }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        binding.edgeDockBall.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
        if (isInPictureInPictureMode) {
            hideQuickMenu()
            if (findInPage.isShowing) findInPage.hide()
            binding.containerProgressBar.visibility = View.GONE
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.isCtrlPressed) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_R -> { binding.deckWebview.reload(); return true }
                    KeyEvent.KEYCODE_F -> { findInPage.show(); return true }
                }
            } else if (event.isAltPressed) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { if (binding.deckWebview.canGoBack()) binding.deckWebview.goBack(); return true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { if (binding.deckWebview.canGoForward()) binding.deckWebview.goForward(); return true }
                }
            } else if (event.keyCode == KeyEvent.KEYCODE_F5) {
                binding.deckWebview.reload()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onPause() {
        usage.stop()
        adBlockEngine.flushStats()
        // WebView only writes cookies to disk every so often, so a kill could otherwise lose a fresh login
        cookies.flush()
        rememberPage()
        if (!isInPictureInPictureMode) {
            binding.deckWebview.onPause()
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        binding.deckWebview.onResume()
        usage.start()
    }

    override fun onRestart() {
        super.onRestart()
        refreshIfChanged()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!rendererGone) binding.deckWebview.saveState(outState)
        lastPage?.let { outState.putString(KEY_LAST_PAGE, it) }
    }

    override fun onDestroy() {
        cfBlockDialog?.dismiss()
        cfBlockDialog = null
        customCssHandle?.remove()
        customCssHandle = null
        webNotifications?.detach()
        webNotifications = null
        if (clearCacheOnExit) binding.deckWebview.clearCache(true)
        scriptEngine.detach()
        binding.deckWebview.destroy()
        super.onDestroy()
    }
}
