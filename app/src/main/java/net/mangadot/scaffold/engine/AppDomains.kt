package net.mangadot.scaffold.engine

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-app extra allowed domains so companion hosts (SSO, OAuth, CDNs, subdomains) stay inside the
 * app's WebView container instead of bouncing to the in-app browser.
 */
object AppDomains {

    private const val PREFS_NAME = "scraffold_app_domains"
    private val cache = ConcurrentHashMap<String, List<String>>()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun rules(context: Context, appId: String?): List<String> {
        if (appId.isNullOrEmpty()) return emptyList()
        return cache.computeIfAbsent(appId) {
            parseRules(prefs(context).getString(appId, "").orEmpty())
        }
    }

    fun rawText(context: Context, appId: String?): String {
        if (appId.isNullOrEmpty()) return ""
        return prefs(context).getString(appId, "").orEmpty()
    }

    fun save(context: Context, appId: String, raw: String) {
        val parsed = parseRules(raw)
        val cleaned = parsed.joinToString("\n")
        val editor = prefs(context).edit()
        if (cleaned.isEmpty()) editor.remove(appId) else editor.putString(appId, cleaned)
        editor.apply()
        cache[appId] = parsed
    }

    fun clear(context: Context, appId: String) {
        prefs(context).edit().remove(appId).apply()
        cache.remove(appId)
    }

    fun isAllowed(context: Context, appId: String?, host: String?): Boolean {
        if (appId.isNullOrEmpty() || host.isNullOrBlank()) return false
        val normalizedHost = normalize(host)
        if (normalizedHost.isEmpty()) return false
        return rules(context, appId).any { matchesHost(normalizedHost, it) }
    }

    internal fun parseRules(raw: String): List<String> {
        return raw.split('\n', ',', ';', ' ')
            .map { normalizePattern(it) }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    internal fun matchesHost(host: String, pattern: String): Boolean {
        val cleanHost = normalize(host)
        val cleanPattern = normalizePattern(pattern)
        if (cleanHost.isEmpty() || cleanPattern.isEmpty()) return false
        return if (cleanPattern.startsWith("*.")) {
            val base = cleanPattern.removePrefix("*.")
            cleanHost == base || cleanHost.endsWith(".$base")
        } else {
            cleanHost == cleanPattern || cleanHost.endsWith(".$cleanPattern")
        }
    }

    private fun normalize(host: String): String =
        host.trim().lowercase().removePrefix("www.").trimEnd('.')

    private fun normalizePattern(raw: String): String {
        var s = raw.trim().lowercase()
        if (s.isEmpty()) return ""
        if (s.contains("://")) s = s.substringAfter("://")
        s = s.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
        val wildcard = s.startsWith("*.")
        val core = (if (wildcard) s.removePrefix("*.") else s).removePrefix("www.").trimEnd('.')
        if (core.isEmpty() || !core.contains('.')) return ""
        return if (wildcard) "*.$core" else core
    }
}
