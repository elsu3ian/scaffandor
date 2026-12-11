package net.mangadot.scaffold.engine.userscript

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.Toast
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.mangadot.scaffold.data.db.entity.ScriptEntity
import net.mangadot.scaffold.data.repository.ScriptRepository
import net.mangadot.scaffold.engine.DeckWebView
import net.mangadot.scaffold.engine.HttpClients
import net.mangadot.scaffold.engine.WebDownloads
import net.mangadot.scaffold.ui.browser.ExternalLinks
import net.mangadot.scaffold.ui.browser.LinkOwner
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Native side of the GM_* API. Exposed to every frame, so each call must carry the random token
 * its script received: page code never sees one, and can't act as a script without it.
 */
class GmBridge(
    context: Context,
    private val repository: ScriptRepository,
    private val scope: CoroutineScope
) {

    data class MenuCommand(val id: Int, val caption: String, val callback: String, val scriptName: String)
    data class LogEntry(val timestamp: Long, val scriptName: String, val level: String, val message: String)

    private class Registered(val script: ScriptEntity, val meta: UserscriptMeta, val callback: String) {
        // GM_getValue must answer synchronously, so values are served from memory and written through
        val values = ConcurrentHashMap<String, String>()
    }

    // Never retain an Activity context across background writes or long-lived callbacks
    private val appContext: Context = context.applicationContext

    @Volatile
    var webView: WebView? = null
    var cookies: CookieManager = CookieManager.getInstance()
    var linkOwner: LinkOwner? = null
    val menuCommands = CopyOnWriteArrayList<MenuCommand>()
    val logs = CopyOnWriteArrayList<LogEntry>()
    private val registered = ConcurrentHashMap<String, Registered>()
    private val activeCalls = ConcurrentHashMap<String, okhttp3.Call>()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun reset() {
        activeCalls.values.forEach { runCatching { it.cancel() } }
        activeCalls.clear()
        registered.clear()
        menuCommands.clear()
        logs.clear()
    }

    fun clearLogs() {
        logs.clear()
    }

    fun detach() {
        reset()
        webView = null
        linkOwner = null
    }

    fun prepare(token: String, callback: String, script: ScriptEntity, meta: UserscriptMeta) {
        val entry = Registered(script, meta, callback)
        // Queues behind any write still pending from the previous page
        runBlocking(WRITES) {
            storageLock.withLock {
                repository.getAllStorageValues(script.id).forEach { row ->
                    ScriptInstaller.restoreValue(appContext, script.id, row.key, row.value)?.let { entry.values[row.key] = it }
                }
            }
        }
        registered[token] = entry
    }

    @JavascriptInterface
    fun call(token: String, op: String, argsJson: String): String? {
        val entry = registered[token] ?: return null
        if (!hasGrant(entry.meta, op)) {
            Log.w(TAG, "Denied ungranted op '$op' for ${entry.script.name}")
            return null
        }
        return try {
            val args = JSONArray(argsJson)
            when (op) {
                "getValue" -> entry.values[args.getString(0)]
                "setValue" -> {
                    val key = args.getString(0)
                    val value = args.getString(1)
                    if (value.toByteArray(Charsets.UTF_8).size > ScriptInstaller.MAX_VALUE_BYTES) {
                        Log.w(TAG, "Rejected oversized GM_setValue for ${entry.script.name} ($key)")
                    } else {
                        entry.values[key] = value
                        writes.launch { storageLock.withLock { ScriptInstaller.storeValue(appContext, repository, entry.script.id, key, value) } }
                    }
                    null
                }
                "deleteValue" -> {
                    val key = args.getString(0)
                    entry.values.remove(key)
                    writes.launch { storageLock.withLock { ScriptInstaller.removeValue(appContext, repository, entry.script.id, key) } }
                    null
                }
                "listValues" -> JSONArray(entry.values.keys.toList()).toString()
                "getValues" -> {
                    val keys = args.getJSONArray(0)
                    val out = JSONObject()
                    for (i in 0 until keys.length()) {
                        val k = keys.getString(i)
                        entry.values[k]?.let { out.put(k, it) }
                    }
                    out.toString()
                }
                "setValues" -> {
                    val map = args.getJSONObject(0)
                    val pairs = mutableListOf<Pair<String, String>>()
                    map.keys().forEach { k ->
                        val v = map.getString(k)
                        if (v.toByteArray(Charsets.UTF_8).size <= ScriptInstaller.MAX_VALUE_BYTES) {
                            entry.values[k] = v
                            pairs += k to v
                        } else {
                            Log.w(TAG, "Rejected oversized GM_setValues entry for ${entry.script.name} ($k)")
                        }
                    }
                    writes.launch {
                        storageLock.withLock {
                            pairs.forEach { (k, v) ->
                                ScriptInstaller.storeValue(appContext, repository, entry.script.id, k, v)
                            }
                        }
                    }
                    null
                }
                "deleteValues" -> {
                    val keys = args.getJSONArray(0)
                    val removed = mutableListOf<String>()
                    for (i in 0 until keys.length()) {
                        val k = keys.getString(i)
                        entry.values.remove(k)
                        removed += k
                    }
                    writes.launch {
                        storageLock.withLock {
                            removed.forEach { k ->
                                ScriptInstaller.removeValue(appContext, repository, entry.script.id, k)
                            }
                        }
                    }
                    null
                }
                "log" -> {
                    val level = args.optString(0, "log")
                    val message = args.optString(1, "").take(MAX_LOG_CHARS)
                    synchronized(logs) {
                        while (logs.size >= MAX_LOGS) logs.removeAt(0)
                        logs += LogEntry(System.currentTimeMillis(), entry.script.name, level, message)
                    }
                    null
                }
                "resourceText" -> ScriptInstaller.readResource(appContext, entry.script.id, args.getString(0))
                    ?.toString(Charsets.UTF_8)
                "resourceUrl" -> resourceDataUrl(entry, args.getString(0))
                "openInTab" -> {
                    val target = args.getString(0)
                    mainHandler.post { openExternally(target) }
                    null
                }
                "setClipboard" -> {
                    val text = args.getString(0)
                    mainHandler.post {
                        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText(entry.script.name, text))
                    }
                    null
                }
                "notification" -> {
                    val text = args.getString(0)
                    mainHandler.post { Toast.makeText(appContext, text, Toast.LENGTH_LONG).show() }
                    null
                }
                "download" -> {
                    val dlUrl = args.getString(0)
                    val dlName = args.optString(1, "")
                    val dlId = args.optInt(2, 0)
                    download(entry.callback, dlId, dlUrl, dlName)
                    null
                }
                "menuReset" -> {
                    menuCommands.removeAll { it.scriptName == entry.script.name }
                    null
                }
                "menuAdd" -> {
                    val id = args.getInt(0)
                    val caption = args.getString(1)
                    menuCommands.removeAll { it.id == id && it.scriptName == entry.script.name }
                    menuCommands += MenuCommand(id, caption, entry.callback, entry.script.name)
                    null
                }
                "menuRemove" -> {
                    val id = args.getInt(0)
                    menuCommands.removeAll { it.id == id && it.scriptName == entry.script.name }
                    null
                }
                "xhr" -> {
                    request(entry, args.getInt(0), JSONObject(args.getString(2)))
                    null
                }
                "xhrAbort" -> {
                    val callKey = "${entry.script.id}:${args.getInt(0)}"
                    activeCalls.remove(callKey)?.cancel()
                    null
                }
                else -> null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Rejected malformed bridge call '$op'", e)
            null
        }
    }

    fun runMenuCommand(command: MenuCommand) {
        if (!SAFE_CALLBACK.matches(command.callback)) return
        webView?.evaluateJavascript("window.${command.callback}('menu', ${command.id})", null)
    }

    private fun resourceDataUrl(entry: Registered, name: String): String? {
        val bytes = ScriptInstaller.readResource(appContext, entry.script.id, name) ?: return null
        val url = entry.meta.resources.firstOrNull { it.first == name }?.second.orEmpty()
        val mime = URLUtil.guessFileName(url, null, null).let {
            android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(it.substringAfterLast('.', "").lowercase())
        } ?: "application/octet-stream"
        return "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun openExternally(url: String) {
        ExternalLinks.open(webView?.context ?: appContext, Uri.parse(url), linkOwner)
    }

    private fun download(callback: String, id: Int, url: String, name: String) {
        mainHandler.post {
            val view = webView as? DeckWebView
            val outcome = runCatching {
                WebDownloads.start(view?.context ?: appContext, url, cookies, fileName = name, page = view)
            }
            if (id > 0 && SAFE_CALLBACK.matches(callback)) {
                val payload = JSONObject()
                    .put("ok", outcome.isSuccess)
                    .put("error", outcome.exceptionOrNull()?.message.orEmpty())
                webView?.evaluateJavascript("window.$callback('download', $id, ${JSONObject.quote(payload.toString())})", null)
            }
        }
    }

    private fun request(entry: Registered, id: Int, details: JSONObject) {
        val pageHost = (webView as? DeckWebView)?.currentPageHost
        scope.launch(Dispatchers.IO) {
            val initialUrl = details.optString("url")
            val result = JSONObject().put("finalUrl", initialUrl).put("status", 0).put("statusText", "")
                .put("responseHeaders", "").put("responseText", "")
            try {
                var currentUrl = initialUrl
                var method = details.optString("method", "GET").uppercase()
                val customHeaders = details.optJSONObject("headers") ?: JSONObject()
                val anonymous = details.optBoolean("anonymous", false)
                val initialOrigin = initialUrl.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}" }
                val rawData = if (details.isNull("data")) null else details.optString("data")
                var body = rawData?.toRequestBody(customHeaders.optString("Content-Type", "text/plain").toMediaTypeOrNull())
                    ?: if (method == "POST" || method == "PUT" || method == "PATCH") ByteArray(0).toRequestBody() else null

                val timeout = details.optLong("timeout", 0L)
                val callClient = HttpClients.shared.newBuilder()
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .apply { if (timeout > 0) callTimeout(timeout, TimeUnit.MILLISECONDS) }
                    .build()

                var redirects = 0
                val callKey = "${entry.script.id}:$id"
                while (true) {
                    if (!connectAllowed(entry.meta, currentUrl, pageHost)) {
                        throw SecurityException("$currentUrl is not in @connect")
                    }
                    val parsedUrl = currentUrl.toHttpUrlOrNull()
                        ?: throw IOException("Unsupported URL: $currentUrl")
                    val currentOrigin = "${parsedUrl.scheme}://${parsedUrl.host}:${parsedUrl.port}"
                    val sameOrigin = currentOrigin == initialOrigin

                    val builder = Request.Builder().url(parsedUrl)
                    var hasExplicitCookie = false
                    customHeaders.keys().forEach { headerName ->
                        val lower = headerName.lowercase()
                        if (!sameOrigin && (lower == "authorization" || lower == "cookie")) return@forEach
                        if (body == null && (lower == "content-type" || lower == "content-length")) return@forEach
                        if (lower == "cookie") hasExplicitCookie = true
                        builder.header(headerName, customHeaders.getString(headerName))
                    }
                    if (!anonymous && !hasExplicitCookie) {
                        cookies.getCookie(currentUrl)?.let { builder.header("Cookie", it) }
                    }
                    builder.method(method, body)

                    val call = callClient.newCall(builder.build())
                    activeCalls[callKey] = call
                    try {
                        call.execute().use { response ->
                            if (!anonymous) {
                                response.headers("Set-Cookie").forEach { cookies.setCookie(currentUrl, it) }
                            }
                            val location = response.header("Location")
                            if (response.code in REDIRECT_CODES && !location.isNullOrBlank()) {
                                if (++redirects > MAX_REDIRECTS) throw IOException("Too many redirects")
                                val next = response.request.url.resolve(location)
                                    ?: throw IOException("Invalid redirect target")
                                currentUrl = next.toString()
                                if (response.code == 303 || ((response.code == 301 || response.code == 302) && method == "POST")) {
                                    method = "GET"
                                    body = null
                                }
                                return@use
                            }
                            result.put("kind", "load")
                                .put("status", response.code)
                                .put("statusText", response.message)
                                .put("finalUrl", response.request.url.toString())
                                .put("responseHeaders", response.headers.toString())
                            val bytes = response.body?.let { HttpClients.readBoundedBytes(it, MAX_XHR_BYTES) } ?: ByteArray(0)
                            if (details.optBoolean("binary", false)) {
                                result.put("bodyBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                            } else {
                                result.put("responseText", bytes.toString(Charsets.UTF_8))
                            }
                            activeCalls.remove(callKey)
                            postXhrResult(entry.callback, id, result)
                            return@launch
                        }
                    } finally {
                        activeCalls.remove(callKey, call)
                    }
                }
            } catch (e: java.io.InterruptedIOException) {
                result.put("kind", "timeout").put("error", e.message.orEmpty())
            } catch (e: IOException) {
                if (e.message?.contains("Canceled", ignoreCase = true) == true) {
                    result.put("kind", "abort").put("error", "aborted")
                } else {
                    result.put("kind", "error").put("error", e.message.orEmpty())
                }
            } catch (e: Exception) {
                result.put("kind", "error").put("error", e.message.orEmpty())
            }
            postXhrResult(entry.callback, id, result)
        }
    }

    private fun postXhrResult(callback: String, id: Int, result: JSONObject) {
        if (!SAFE_CALLBACK.matches(callback)) return
        mainHandler.post {
            val payload = JSONObject.quote(result.toString())
            webView?.evaluateJavascript("window.$callback('xhr', $id, $payload)", null)
        }
    }

    companion object {
        const val INTERFACE_NAME = "__scraffoldGM"
        private const val TAG = "GmBridge"
        private const val MAX_REDIRECTS = 10
        private const val MAX_XHR_BYTES = 10L * 1024 * 1024
        private const val MAX_LOGS = 200
        private const val MAX_LOG_CHARS = 2000
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val SAFE_CALLBACK = Regex("^__sf[0-9a-f]{32}$")
        private val MATCH_HOST = Regex("""^(?:\*|https?)://([^/]+)""", RegexOption.IGNORE_CASE)

        internal fun hasGrant(meta: UserscriptMeta, op: String): Boolean {
            if (op == "menuReset" || op == "log") return true
            val required = OP_GRANTS[op] ?: return false
            return meta.grants.any { it in required }
        }

        internal fun connectAllowed(meta: UserscriptMeta, url: String, pageHost: String? = null): Boolean {
            val parsed = url.toHttpUrlOrNull() ?: return false
            if (parsed.scheme != "http" && parsed.scheme != "https") return false
            if (meta.connects.isEmpty()) return true
            val host = parsed.host.lowercase()
            val normalizedPage = pageHost?.lowercase()?.takeIf { it.isNotEmpty() }
            return meta.connects.any { rule ->
                val target = rule.lowercase()
                when {
                    target == "*" -> true
                    target == "self" -> matchesSelf(host, normalizedPage, meta.matches)
                    else -> host == target || host.endsWith(".$target")
                }
            }
        }

        private fun matchesSelf(host: String, pageHost: String?, matches: List<String>): Boolean {
            if (pageHost != null && (host == pageHost || host.endsWith(".$pageHost"))) return true
            return matches.any { pattern ->
                val patternHost = MATCH_HOST.find(pattern)?.groupValues?.get(1)?.lowercase() ?: return@any false
                when {
                    patternHost == "*" -> true
                    patternHost.startsWith("*.") -> {
                        val base = patternHost.removePrefix("*.")
                        host == base || host.endsWith(".$base")
                    }
                    else -> host == patternHost
                }
            }
        }

        private val OP_GRANTS = mapOf(
            "getValue" to setOf("GM_getValue", "GM.getValue"),
            "setValue" to setOf("GM_setValue", "GM.setValue"),
            "deleteValue" to setOf("GM_deleteValue", "GM.deleteValue"),
            "listValues" to setOf("GM_listValues", "GM.listValues"),
            "getValues" to setOf("GM_getValues", "GM.getValues"),
            "setValues" to setOf("GM_setValues", "GM.setValues"),
            "deleteValues" to setOf("GM_deleteValues", "GM.deleteValues"),
            "resourceText" to setOf("GM_getResourceText", "GM.getResourceText"),
            "resourceUrl" to setOf("GM_getResourceURL", "GM.getResourceURL", "GM.getResourceUrl"),
            "openInTab" to setOf("GM_openInTab", "GM.openInTab"),
            "setClipboard" to setOf("GM_setClipboard", "GM.setClipboard"),
            "notification" to setOf("GM_notification", "GM.notification"),
            "download" to setOf("GM_download", "GM.download"),
            "menuAdd" to setOf("GM_registerMenuCommand", "GM.registerMenuCommand"),
            "menuRemove" to setOf("GM_unregisterMenuCommand", "GM.unregisterMenuCommand"),
            "xhr" to setOf("GM_xmlhttpRequest", "GM.xmlhttpRequest", "GM.xmlHttpRequest"),
            "xhrAbort" to setOf("GM_xmlhttpRequest", "GM.xmlhttpRequest", "GM.xmlHttpRequest")
        )

        // One thread starts writes in call order and the fair lock keeps them in it across their suspensions.
        // Not the activity's scope, so closing a page can't drop them.
        private val WRITES = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        private val storageLock = Mutex()
        private val writes = CoroutineScope(
            SupervisorJob() + WRITES + CoroutineExceptionHandler { _, e -> Log.e(TAG, "Couldn't store a value", e) }
        )
    }
}
