package net.mangadot.scaffold.engine

import android.content.Intent
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import net.mangadot.scaffold.ui.usage.UsageActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What the app's own page scripts do to an ordinary page, and that they leave Cloudflare's check alone. */
@RunWith(AndroidJUnit4::class)
class PageScriptsTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: android.app.Activity
    private lateinit var web: DeckWebView
    private var finished = CountDownLatch(1)

    @Before
    fun setUp() {
        activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, UsageActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        instrumentation.runOnMainSync { web = page() }
    }

    private fun page() = DeckWebView(activity).also { web ->
        web.settings.javaScriptEnabled = true
        BackgroundMedia.attach(web, "Test", Intent())
        web.presentAsBrowser()
        web.shield?.enabled = true
        WebNotifications.attach(activity, web, "test") { "Test" }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val check = request.url.path == "/check"
                val body = "<html><head></head><body><iframe id=f srcdoc='<p>x</p>'></iframe></body></html>"
                return WebResourceResponse(
                    "text/html", "utf-8", if (check) 403 else 200, if (check) "Forbidden" else "OK", emptyMap(), body.byteInputStream()
                )
            }

            override fun onPageFinished(view: WebView, url: String) = finished.countDown()
        }
    }

    @After
    fun tearDown() {
        instrumentation.runOnMainSync {
            web.destroy()
            activity.finish()
        }
        instrumentation.waitForIdleSync()
    }

    private fun open(url: String) {
        finished = CountDownLatch(1)
        instrumentation.runOnMainSync { web.loadUrl(url) }
        assertTrue("$url should load", finished.await(20, TimeUnit.SECONDS))
    }

    private fun run(script: String): String {
        val done = CountDownLatch(1)
        var answer = ""
        instrumentation.runOnMainSync {
            web.evaluateJavascript(script) {
                answer = JSONArray("[$it]").get(0).toString()
                done.countDown()
            }
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        return answer
    }

    // Everything of the browser's that no longer reads as its own, and everything of the app's in sight
    private fun changed(window: String) = JSONObject(
        run(
            """(function (w) {
              var made = { Notification: w.Notification, SharedWorker: w.SharedWorker, play: w.HTMLMediaElement.prototype.play,
                createObjectURL: w.URL.createObjectURL, revokeObjectURL: w.URL.revokeObjectURL,
                click: w.HTMLAnchorElement.prototype.click, showSaveFilePicker: w.showSaveFilePicker };
              return JSON.stringify({
                replaced: Object.keys(made).filter(function (k) { return made[k] && !/native code/.test(String(made[k])); }),
                left: Object.getOwnPropertyNames(w).filter(function (k) { return /^_|scraffold/i.test(k); })
              });
            })($window)"""
        )
    )

    @Test
    fun aPageCanPlayMedia() {
        open("https://site.example/")
        // Without a source it has nothing to play, but asking must reach the browser and come back
        assertEquals("asked", run("(function () { try { document.createElement('video').play().catch(function () {}); return 'asked'; } catch (e) { return String(e); } })()"))
    }

    /** A page's last report can arrive after it's gone, which must not take the app down with it. */
    @Test
    fun closingAPageAsItStartsPlayingIsSafe() {
        repeat(5) {
            open("https://site.example/$it")
            instrumentation.runOnMainSync {
                web.evaluateJavascript("document.createElement('video').play().catch(function () {})", null)
            }
            Thread.sleep(it * 15L)
            if (it == 4) return
            instrumentation.runOnMainSync {
                web.destroy()
                web = page()
            }
            instrumentation.waitForIdleSync()
        }
    }

    @Test
    fun anOrdinaryPageGetsTheScriptsButSeesNoBridge() {
        open("https://site.example/")
        val page = changed("window")
        assertTrue(page.toString(), page.getJSONArray("replaced").toString().contains("Notification"))
        assertEquals("[]", page.getJSONArray("left").toString())
    }

    @Test
    fun aCheckAndItsBlankFramesAreLeftAlone() {
        open("https://site.example/check")
        for (window in listOf("window", "document.getElementById('f').contentWindow")) {
            val page = changed(window)
            assertEquals(window, "[]", page.getJSONArray("replaced").toString())
            assertEquals(window, "[]", page.getJSONArray("left").toString())
        }
    }
}
