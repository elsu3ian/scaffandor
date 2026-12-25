package net.mangadot.scaffold.engine

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * YouTube while its app is left or the screen is off. Nobody sees the picture then, so it's asked for at its
 * smallest size, which uses far less data and leaves the sound as good as it was. The size it had comes back
 * with the app. YouTube also stops or mutes videos when the page hasn't been touched for long, so it's kept
 * from counting the time spent only listening, and the next video in a list keeps its sound.
 */
class YouTubeBackground private constructor(private val webView: DeckWebView) {

    private val handler = Handler(Looper.getMainLooper())
    private var frame: JavaScriptReplyProxy? = null
    private var away = false
    private val leave = Runnable { if (!webView.isOnScreen) tell(true) }

    /** The page came on screen or left it. */
    fun onWindowChanged() {
        handler.removeCallbacks(leave)
        // A quick look at something else shouldn't have the video load twice
        if (webView.isOnScreen) tell(false) else handler.postDelayed(leave, LEAVE_MS)
    }

    fun forget() = handler.removeCallbacks(leave)

    private fun tell(isAway: Boolean) {
        if (away == isAway) return
        away = isAway
        send()
    }

    private fun send() {
        runCatching { frame?.postMessage(if (away) "away" else "here") }
    }

    companion object {
        private const val PORT = "scraffoldAway"
        private const val LEAVE_MS = 5000L
        private val ORIGINS = setOf("https://youtube.com", "https://*.youtube.com")

        /**
         * Call before the first page loads, and after [YouTubeLook.attach], whose size for a new video this
         * one's has to come after. With [soundOnly] the picture is at its smallest already.
         */
        @SuppressLint("RequiresFeature")
        fun attach(webView: DeckWebView, soundOnly: Boolean) {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
                !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            ) {
                return
            }
            val background = YouTubeBackground(webView)
            WebViewCompat.addWebMessageListener(webView, PORT, ORIGINS) { _, _, _, isMainFrame, frame ->
                if (!isMainFrame) return@addWebMessageListener
                // A page that loads while nobody is looking has to hear it as well
                background.frame = frame
                if (background.away) background.send()
            }
            val script = SCRIPT.replace("@CHECK@", CheckPage.SCRIPT).replace("@PORT@", PORT).replace("@SMALL@", soundOnly.toString())
            WebViewCompat.addDocumentStartJavaScript(webView, script, ORIGINS)
            webView.youTubeBackground = background
        }

        private const val SCRIPT = """
(function () {
  @CHECK@
  var port = window.@PORT@;
  try { delete window.@PORT@; } catch (e) {}
  if (!port || window !== window.top || onCheckPage(window)) return;
  var alwaysSmall = @SMALL@, away = false, asking = false, clock = 0;
  var before = new Map();

  // YouTube keeps a chosen size for a year, and this one is only for while nobody looks
  var setItem = Storage.prototype.setItem;
  Storage.prototype.setItem = function (key) {
    if (asking && key === 'yt-player-quality') return;
    return setItem.apply(this, arguments);
  };
  function ask(player, size) {
    asking = true;
    try { player.setPlaybackQualityRange(size, size); } catch (e) {}
    asking = false;
  }
  // The player of the video the page is about, rather than a preview's
  function watched(video) {
    var player = location.pathname === '/watch' && video instanceof HTMLVideoElement && video.closest('#movie_player');
    return player && player.unMute ? player : null;
  }
  function shrink(video) {
    if (!away || alwaysSmall || !(video instanceof HTMLVideoElement) || (video.muted && !watched(video))) return;
    var player = video.closest('.html5-video-player');
    if (!player || !player.setPlaybackQualityRange || !player.getPreferredQuality) return;
    var size = player.getPreferredQuality() || 'auto';
    if (size === 'tiny') return;
    if (!before.has(player)) before.set(player, size);
    ask(player, 'tiny');
  }
  // The next video too, before it has loaded much
  ['loadstart', 'loadedmetadata', 'playing'].forEach(function (name) {
    document.addEventListener(name, function (event) { shrink(event.target); }, true);
  });

  // Going on to the next video by itself, YouTube mutes it when nobody has touched the page for a while, and
  // the sound would end there. Only someone's own tap keeps it muted.
  var tappedAt = 0, heard = false, chosen = false, fixedAt = 0, loadedAt = 0;
  ['pointerdown', 'click', 'keydown'].forEach(function (name) {
    window.addEventListener(name, function (event) { if (event.isTrusted) tappedAt = Date.now(); }, true);
  });
  function listen(event) {
    var video = event.target, player = watched(video);
    if (!player) return;
    if (event.type === 'loadstart') { loadedAt = Date.now(); return; }
    // A tap on the next video can be followed by the page muting it, which isn't what the tap was for
    if (event.type === 'volumechange' && Date.now() - tappedAt < 1500 && tappedAt - loadedAt > 0 && Date.now() - loadedAt > 1500) chosen = video.muted;
    if (!video.muted) { if (!video.paused) heard = true; return; }
    if (!heard || chosen || Date.now() - fixedAt < 1000) return;
    fixedAt = Date.now();
    try { player.unMute(); } catch (e) {}
  }
  ['loadstart', 'playing', 'volumechange'].forEach(function (name) { document.addEventListener(name, listen, true); });

  function playing() {
    return Array.prototype.filter.call(document.querySelectorAll('video'), function (video) { return !video.paused && !video.ended; });
  }
  function touch() { if (typeof window._lact === 'number' && playing().length) window._lact = Date.now(); }

  port.onmessage = function (event) {
    var now = String(event.data) === 'away';
    if (now === away) return;
    away = now;
    clearInterval(clock);
    if (away) {
      touch();
      clock = setInterval(touch, 60000);
      playing().forEach(shrink);
    } else {
      touch();
      before.forEach(function (size, player) { if (player.isConnected) ask(player, size); });
      before.clear();
    }
  };
  // Said again when a page comes back from the history. Naming the port in here also keeps it: with nothing
  // on the page holding on to it, it would be cleared away, and what the app says would never arrive.
  window.addEventListener('pageshow', function () { port.postMessage('ready'); });
  port.postMessage('ready');
})();
"""
    }
}
