package net.mangadot.scaffold.engine

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayInputStream

/**
 * Android System WebView does not implement SharedWorker, which breaks modern web apps such as
 * Matrix clients (e.g. Sable) that run their core/crypto engine in a module SharedWorker.
 *
 * When window.SharedWorker is missing, this provides a spec-compatible fallback backed by a
 * same-origin dedicated Worker + MessageChannel. Serving the bootstrapper on a same-origin URL
 * via shouldInterceptRequest keeps CSP worker-src 'self', relative imports, and self.location
 * working identically to a real SharedWorker.
 */
object SharedWorkerShim {

    private const val PARAM = "__sf_sw_shim"
    private const val TYPE_MODULE = "module"
    private const val TYPE_CLASSIC = "classic"

    @SuppressLint("RequiresFeature")
    fun attach(webView: DeckWebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        WebViewCompat.addDocumentStartJavaScript(webView, PAGE_SCRIPT, setOf("*"))
    }

    /**
     * Intercepts the same-origin shim worker request and returns a tiny bootstrapper that loads
     * the real worker script and dispatches 'connect' with the transferred MessagePort.
     */
    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        if (!request.method.equals("GET", ignoreCase = true)) return null
        val uri = request.url
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        val mode = uri.getQueryParameter(PARAM)
        if (mode != TYPE_MODULE && mode != TYPE_CLASSIC) return null

        // Enforce same-origin referer when present so cross-origin callers cannot trigger the shim
        val referer = request.requestHeaders.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
        if (referer != null) {
            val refUri = runCatching { Uri.parse(referer) }.getOrNull() ?: return null
            if (!refUri.scheme.equals(uri.scheme, ignoreCase = true) ||
                !refUri.host.equals(uri.host, ignoreCase = true) ||
                refUri.port != uri.port
            ) {
                return null
            }
        }

        val realUrl = stripShimParam(uri)
        val quotedUrl = JSONObject.quote(realUrl)
        val loader = if (mode == TYPE_MODULE) {
            """
            import($quotedUrl).then(function () {
              ready = true;
              while (queued.length) deliver(queued.shift());
            }, function (err) {
              setTimeout(function () { throw err; }, 0);
            });
            """.trimIndent()
        } else {
            """
            importScripts($quotedUrl);
            ready = true;
            while (queued.length) deliver(queued.shift());
            """.trimIndent()
        }

        val body = """
            (function () {
              var ready = false;
              var queued = [];
              function deliver(port) {
                var ev = new MessageEvent('connect', { ports: [port] });
                if (typeof self.onconnect === 'function') self.onconnect(ev);
                self.dispatchEvent(ev);
              }
              self.addEventListener('message', function (e) {
                if (e.data && e.data.__sfSwConnect && e.ports && e.ports[0]) {
                  e.stopImmediatePropagation();
                  if (ready) deliver(e.ports[0]); else queued.push(e.ports[0]);
                }
              });
              $loader
            })();
        """.trimIndent()

        return WebResourceResponse(
            "application/javascript",
            "UTF-8",
            200,
            "OK",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))
        )
    }

    private fun stripShimParam(uri: Uri): String {
        val builder = uri.buildUpon().clearQuery()
        for (name in uri.queryParameterNames) {
            if (name == PARAM) continue
            for (value in uri.getQueryParameters(name)) {
                builder.appendQueryParameter(name, value)
            }
        }
        return builder.build().toString()
    }

    private val PAGE_SCRIPT = """
        (function () {
          if (typeof window.SharedWorker !== 'undefined' || typeof window.Worker === 'undefined') return;
          var host = (location.hostname || '').toLowerCase();
          var path = location.pathname || '';
          if (host === 'challenges.cloudflare.com' || host.endsWith('.challenges.cloudflare.com') ||
              path.indexOf('/cdn-cgi/challenge-platform/') === 0 || path.indexOf('/cdn-cgi/turnstile/') === 0) return;

          function SharedWorker(scriptURL, options) {
            if (!(this instanceof SharedWorker)) {
              throw new TypeError("Failed to construct 'SharedWorker': Please use the 'new' operator.");
            }
            var opts = typeof options === 'string' ? { name: options } : (options || {});
            var resolved = new URL(String(scriptURL), location.href);
            if (resolved.origin !== location.origin) {
              throw new DOMException(
                "Failed to construct 'SharedWorker': Script at '" + resolved.href + "' cannot be accessed from origin '" + location.origin + "'.",
                'SecurityError'
              );
            }
            var type = opts.type === 'module' ? '$TYPE_MODULE' : '$TYPE_CLASSIC';
            var bridgeUrl = new URL(resolved.href);
            bridgeUrl.searchParams.set('$PARAM', type);

            var channel = new MessageChannel();
            var workerOpts = { type: type };
            if (opts.name) workerOpts.name = String(opts.name);
            if (opts.credentials) workerOpts.credentials = opts.credentials;
            var worker = new Worker(bridgeUrl.href, workerOpts);
            var self = this;
            this.port = channel.port1;
            this.onerror = null;

            this.addEventListener = function (t, fn, o) {
              if (t === 'error') worker.addEventListener(t, fn, o);
            };
            this.removeEventListener = function (t, fn, o) {
              if (t === 'error') worker.removeEventListener(t, fn, o);
            };
            this.dispatchEvent = function (ev) { return worker.dispatchEvent(ev); };

            worker.addEventListener('error', function (ev) {
              if (typeof self.onerror === 'function') self.onerror.call(self, ev);
            });
            worker.postMessage({ __sfSwConnect: true }, [channel.port2]);
          }
          Object.defineProperty(window, 'SharedWorker', {
            value: SharedWorker, writable: true, configurable: true, enumerable: false
          });
        })();
    """.trimIndent()
}
