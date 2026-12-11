package net.mangadot.scaffold.engine

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import net.mangadot.scaffold.R

/**
 * Launches sites that hard-block Android WebView's X-Requested-With header (such as strict
 * Cloudflare WAF sites) in a Custom Tab or full browser tab powered by Chrome, Brave, or
 * Microsoft Edge.
 */
object CustomTabLauncher {

    enum class Browser(val id: String, val label: String, val pkg: String, val note: String) {
        CHROME("chrome", "Chrome", "com.android.chrome", "Fast Chromium browser"),
        BRAVE("brave", "Brave", "com.brave.browser", "Built-in ad blocking works inside Custom Tabs"),
        EDGE("edge", "Microsoft Edge", "com.microsoft.emmx", "Supports extensions and PWA install")
    }

    private const val PREFS_NAME = "scraffold_custom_tabs"
    private const val KEY_BROWSER = "preferred_browser"
    private const val KEY_APPS = "custom_tab_apps"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isInstalled(context: Context, browser: Browser): Boolean {
        return runCatching {
            context.packageManager.getPackageInfo(browser.pkg, 0)
            true
        }.getOrDefault(false)
    }

    fun installedBrowsers(context: Context): List<Browser> =
        Browser.entries.filter { isInstalled(context, it) }

    /** Selected browser among Chrome, Brave, and Edge; defaults to first installed if unset. */
    fun preferredBrowser(context: Context): Browser {
        val saved = prefs(context).getString(KEY_BROWSER, null)
        Browser.entries.firstOrNull { it.id == saved }?.let { return it }
        return listOf(Browser.EDGE, Browser.BRAVE, Browser.CHROME)
            .firstOrNull { isInstalled(context, it) }
            ?: Browser.CHROME
    }

    fun setPreferredBrowser(context: Context, browser: Browser) {
        prefs(context).edit().putString(KEY_BROWSER, browser.id).apply()
    }

    fun usesCustomTab(context: Context, appId: String?): Boolean {
        if (appId.isNullOrEmpty()) return false
        return appId in prefs(context).getStringSet(KEY_APPS, emptySet()).orEmpty()
    }

    fun setUsesCustomTab(context: Context, appId: String, enabled: Boolean) {
        val current = prefs(context).getStringSet(KEY_APPS, emptySet()).orEmpty()
        prefs(context).edit().putStringSet(KEY_APPS, if (enabled) current + appId else current - appId).apply()
    }

    fun appCount(context: Context): Int =
        prefs(context).getStringSet(KEY_APPS, emptySet()).orEmpty().size

    fun forgetApp(context: Context, appId: String) = setUsesCustomTab(context, appId, false)

    fun allCustomTabApps(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_APPS, emptySet()).orEmpty().toSet()

    fun restoreCustomTabApps(context: Context, appIds: Collection<String>) {
        if (appIds.isEmpty()) return
        val next = allCustomTabApps(context) + appIds
        prefs(context).edit().putStringSet(KEY_APPS, next).apply()
    }

    fun restorePreferredBrowser(context: Context, id: String?) {
        val match = Browser.entries.firstOrNull { it.id == id } ?: return
        setPreferredBrowser(context, match)
    }

    fun forgetAllApps(context: Context) {
        prefs(context).edit().remove(KEY_APPS).apply()
    }

    /** Resolves an installed package among Chrome/Brave/Edge, preferring [chosen] or the saved pick. */
    fun resolveBrowser(context: Context, chosen: Browser? = null): Browser? {
        val target = chosen ?: preferredBrowser(context)
        if (isInstalled(context, target)) return target
        return installedBrowsers(context).firstOrNull()
    }

    /** Opens [url] in a dark-themed Custom Tab using Chrome, Brave, or Microsoft Edge. */
    fun open(context: Context, url: String, browser: Browser? = null) {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return

        val resolved = resolveBrowser(context, browser)
        val toolbarColor = ContextCompat.getColor(context, R.color.bg_primary)
        val colors = CustomTabColorSchemeParams.Builder()
            .setToolbarColor(toolbarColor)
            .setNavigationBarColor(toolbarColor)
            .build()

        val customTabs = CustomTabsIntent.Builder()
            .setColorScheme(CustomTabsIntent.COLOR_SCHEME_DARK)
            .setDefaultColorSchemeParams(colors)
            .setShowTitle(true)
            .setUrlBarHidingEnabled(true)
            .build()

        val intent = customTabs.intent
        if (resolved != null) intent.setPackage(resolved.pkg)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        try {
            customTabs.launchUrl(context, uri)
        } catch (e: Exception) {
            openFallback(context, uri)
        }
    }

    /**
     * Opens [url] directly in the full Chrome/Brave/Edge browser so the user can install a
     * standalone browser PWA ("Add to phone / Install app") or run full Edge extensions.
     */
    fun openInFullBrowser(context: Context, url: String, browser: Browser? = null) {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return

        val resolved = resolveBrowser(context, browser)
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            if (resolved != null) setPackage(resolved.pkg)
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
            if (resolved != null) {
                Toast.makeText(
                    context,
                    "In ${resolved.label}, tap menu -> Install / Add to phone to create a standalone PWA",
                    Toast.LENGTH_LONG
                ).show()
            }
        } catch (e: Exception) {
            openFallback(context, uri)
        }
    }

    private fun openFallback(context: Context, uri: Uri) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, uri)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, "No browser available on this device", Toast.LENGTH_SHORT).show()
        }
    }
}
