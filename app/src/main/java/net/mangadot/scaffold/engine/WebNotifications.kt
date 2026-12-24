package net.mangadot.scaffold.engine

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import net.mangadot.scaffold.R
import net.mangadot.scaffold.ui.container.AppTasks
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bridges standard web `window.Notification` calls from active web apps to Android local
 * notifications using a per-WebView secret token captured at document start.
 */
class WebNotifications private constructor(
    private val activity: Activity,
    private val appId: String,
    private val appNameProvider: () -> String
) {

    private val appContext = activity.applicationContext
    private val token = randomToken()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var scriptHandle: ScriptHandler? = null

    @Volatile
    private var lastPostedAt = 0L

    @JavascriptInterface
    fun permission(providedToken: String): String {
        if (providedToken != token) return "denied"
        return if (hasPermission(appContext)) "granted" else "default"
    }

    @JavascriptInterface
    fun requestPermission(providedToken: String): String {
        if (providedToken != token) return "denied"
        if (hasPermission(appContext)) return "granted"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            mainHandler.post {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    ActivityCompat.requestPermissions(
                        activity,
                        arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                        REQUEST_CODE
                    )
                }
            }
        }
        return if (hasPermission(appContext)) "granted" else "default"
    }

    @JavascriptInterface
    fun show(providedToken: String, title: String?, body: String?, tag: String?) {
        if (providedToken != token) return
        if (!hasPermission(appContext)) return
        val now = System.currentTimeMillis()
        if (now - lastPostedAt < MIN_INTERVAL_MS) return
        lastPostedAt = now

        val cleanTitle = title.orEmpty().trim().take(MAX_TITLE).ifEmpty { appNameProvider().ifEmpty { "Scaffandor" } }
        val cleanBody = body.orEmpty().trim().take(MAX_BODY)
        val cleanTag = tag.orEmpty().trim().take(64).ifEmpty { null }
        val notifId = cleanTag?.hashCode() ?: nextId.incrementAndGet()

        mainHandler.post {
            ensureChannel(appContext)
            val launchIntent = AppTasks.intent(appContext, appId)
            val pending = PendingIntent.getActivity(
                appContext,
                notifId,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(cleanTitle)
                .setContentText(cleanBody)
                .setStyle(NotificationCompat.BigTextStyle().bigText(cleanBody))
                .setAutoCancel(true)
                .setContentIntent(pending)
                .setSubText(appNameProvider().takeIf { it.isNotEmpty() })
                .build()
            runCatching {
                NotificationManagerCompat.from(appContext).notify(cleanTag, notifId, notification)
            }
        }
    }

    fun detach() {
        scriptHandle?.remove()
        scriptHandle = null
    }

    companion object {
        private const val BRIDGE_NAME = "__scraffoldNotify"
        private const val CHANNEL_ID = "scraffold_web_notifications"
        private const val REQUEST_CODE = 4107
        private const val MIN_INTERVAL_MS = 500L
        private const val MAX_TITLE = 120
        private const val MAX_BODY = 500
        private val nextId = AtomicInteger(9000)

        fun hasPermission(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Web app notifications",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifications sent by open web apps in Scaffandor"
            }
            manager.createNotificationChannel(channel)
        }

        private fun randomToken(): String {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        @SuppressLint("RequiresFeature", "JavascriptInterface")
        fun attach(
            activity: Activity,
            webView: DeckWebView,
            appId: String,
            appNameProvider: () -> String
        ): WebNotifications? {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return null
            val instance = WebNotifications(activity, appId, appNameProvider)
            webView.addJavascriptInterface(instance, BRIDGE_NAME)
            val js = """
                (function() {
                  ${CheckPage.SCRIPT}
                  var bridge = window.$BRIDGE_NAME;
                  if (!bridge) return;
                  try { delete window.$BRIDGE_NAME; } catch (_) {}
                  if (onCheckPage(window)) return;
                  var token = ${JSONObject.quote(instance.token)};
                  function ScraffoldNotification(title, options) {
                    options = options || {};
                    this.title = String(title || '');
                    this.body = options.body ? String(options.body) : '';
                    this.tag = options.tag ? String(options.tag) : '';
                    this.onclick = null;
                    this.onclose = null;
                    try { bridge.show(token, this.title, this.body, this.tag); } catch (_) {}
                  }
                  ScraffoldNotification.prototype.close = function() {};
                  Object.defineProperty(ScraffoldNotification, 'permission', {
                    get: function() {
                      try { return bridge.permission(token) || 'default'; } catch (_) { return 'denied'; }
                    },
                    configurable: true
                  });
                  ScraffoldNotification.requestPermission = function(cb) {
                    var result = 'default';
                    try { result = bridge.requestPermission(token) || 'default'; } catch (_) { result = 'denied'; }
                    if (typeof cb === 'function') { try { cb(result); } catch (_) {} }
                    return Promise.resolve(result);
                  };
                  try {
                    Object.defineProperty(window, 'Notification', {
                      value: ScraffoldNotification,
                      writable: true,
                      configurable: true
                    });
                  } catch (_) {
                    window.Notification = ScraffoldNotification;
                  }
                })();
            """.trimIndent()
            instance.scriptHandle = WebViewCompat.addDocumentStartJavaScript(webView, js, setOf("*"))
            return instance
        }
    }
}
