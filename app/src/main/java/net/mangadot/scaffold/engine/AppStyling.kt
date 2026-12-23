package net.mangadot.scaffold.engine

import android.annotation.SuppressLint
import android.content.Context
import androidx.webkit.ScriptHandler
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * Per-app visual overrides: algorithmic force-dark mode and user-authored CSS injected at document start.
 */
object AppStyling {

    private const val PREFS_NAME = "scraffold_app_styling"
    private const val KEY_DARK_PREFIX = "dark_"
    private const val KEY_CSS_PREFIX = "css_"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val forceDarkSupported: Boolean
        get() = WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)

    fun isForceDark(context: Context, appId: String?): Boolean {
        if (appId.isNullOrEmpty()) return false
        return prefs(context).getBoolean(KEY_DARK_PREFIX + appId, false)
    }

    fun setForceDark(context: Context, appId: String, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DARK_PREFIX + appId, enabled).apply()
    }

    fun customCss(context: Context, appId: String?): String {
        if (appId.isNullOrEmpty()) return ""
        return prefs(context).getString(KEY_CSS_PREFIX + appId, "").orEmpty()
    }

    fun setCustomCss(context: Context, appId: String, css: String) {
        val trimmed = css.trim()
        val editor = prefs(context).edit()
        if (trimmed.isEmpty()) editor.remove(KEY_CSS_PREFIX + appId)
        else editor.putString(KEY_CSS_PREFIX + appId, trimmed)
        editor.apply()
    }

    fun clear(context: Context, appId: String) {
        prefs(context).edit()
            .remove(KEY_DARK_PREFIX + appId)
            .remove(KEY_CSS_PREFIX + appId)
            .apply()
    }

    /** Applies force-dark and per-app custom CSS to [webView], returning any registered script handle. */
    @SuppressLint("RequiresFeature")
    fun applyTo(webView: DeckWebView, appId: String?, previousHandle: ScriptHandler?): ScriptHandler? {
        previousHandle?.remove()
        val context = webView.context
        if (forceDarkSupported) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(webView.settings, isForceDark(context, appId))
        }
        val css = customCss(context, appId)
        if (css.isEmpty() || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            return null
        }
        val encoded = JSONObject.quote(css)
        val js = """
            (function() {
              ${CheckPage.SCRIPT}
              if (onCheckPage(window)) return;
              var css = $encoded;
              function inject() {
                if (document.getElementById('__scraffold_custom_css')) return;
                var style = document.createElement('style');
                style.id = '__scraffold_custom_css';
                style.textContent = css;
                (document.head || document.documentElement).appendChild(style);
              }
              if (document.documentElement) inject();
              document.addEventListener('DOMContentLoaded', inject, { once: true });
            })();
        """.trimIndent()
        return WebViewCompat.addDocumentStartJavaScript(webView, js, setOf("*"))
    }
}
