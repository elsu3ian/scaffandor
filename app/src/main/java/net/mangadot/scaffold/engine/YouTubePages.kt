package net.mangadot.scaffold.engine

import android.annotation.SuppressLint
import android.graphics.Color
import android.net.Uri
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * Splits YouTube over two pages, as its own app does: one to browse, and one on top of it that only
 * plays videos. The site stops a video when its page is left, so a video that's to go on while you
 * browse needs a page of its own. Each page hands over the links that belong on the other.
 */
class YouTubePages private constructor(private val webView: DeckWebView, private val listener: Listener) {

    interface Listener {
        /** A video was picked on the page for browsing. */
        fun onVideo(url: String) {}
        /** Something that isn't a video was picked on the page for videos. */
        fun onBrowse(url: String) {}
        fun onState(state: State) {}
        /** Shorts were opened, which play by themselves and fill the screen. */
        fun onShorts() {}
        /** How much of the page's height the site's bottom bar takes, from 0 to 1. */
        fun onBottomBar(share: Float) {}
        /** The page's own background, which the space around it takes on. */
        fun onBackground(color: Int) {}
    }

    data class State(val id: String, val title: String, val channel: String, val playing: Boolean, val progress: Float)

    private var frame: JavaScriptReplyProxy? = null

    private fun onMessage(message: String, from: JavaScriptReplyProxy) {
        frame = from
        val body = message.substringAfter(' ', "")
        when (message.substringBefore(' ')) {
            "video" -> if (isVideo(body)) listener.onVideo(body)
            "browse" -> if (YouTubeModes.isYouTubeUrl(body) || body.startsWith("https://accounts.google.com/")) listener.onBrowse(body)
            "shorts" -> listener.onShorts()
            "bar" -> body.toFloatOrNull()?.let { listener.onBottomBar(it.coerceIn(0f, 0.5f)) }
            "back" -> parseColor(body)?.let(listener::onBackground)
            "state" -> runCatching { JSONObject(body) }.getOrNull()?.let {
                listener.onState(
                    State(it.optString("id"), it.optString("title"), it.optString("channel"), it.optBoolean("playing"), it.optDouble("at", 0.0).toFloat().coerceIn(0f, 1f))
                )
            }
        }
    }

    /** Has the page say again how high its bottom bar is. */
    fun measureBar() = send("bar")
    fun togglePlaying() = send("toggle")

    /** Stops the video, also one that is still on its way. False when the page isn't there yet to be told. */
    fun pause(): Boolean = send("pause")

    /** Whether a video lies over the page for browsing, which then holds its silent previews. */
    fun cover(covered: Boolean) = send(if (covered) "covered" else "uncovered")

    /** Moves the videos page on to another video without loading the site again. False when it isn't there yet. */
    fun open(url: String): Boolean {
        if (frame == null || !isVideo(webView.url.orEmpty())) return false
        return send("open $url")
    }

    /** Call when the page is loaded anew, since the old one no longer answers. */
    fun forgetPage() {
        frame = null
    }

    private fun send(command: String): Boolean = runCatching { frame?.postMessage(command) != null }.getOrDefault(false)

    companion object {
        const val HOME = "https://m.youtube.com/"
        private const val PORT = "scraffoldPages"
        private val ORIGINS = setOf("https://m.youtube.com", "https://www.youtube.com")
        private val RGB = Regex("""rgba?\((\d+), (\d+), (\d+)""")

        val isSupported: Boolean
            get() = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

        /** Whether [url] is a video's page. */
        fun isVideo(url: String): Boolean {
            val uri = Uri.parse(url)
            return YouTubeModes.isYouTubeUrl(url) && uri.path?.trimEnd('/') == "/watch"
        }

        fun idOf(url: String): String? = Uri.parse(url).takeIf { it.isHierarchical }?.getQueryParameter("v")

        private fun parseColor(text: String): Int? =
            RGB.find(text)?.destructured?.let { (r, g, b) -> Color.rgb(r.toInt(), g.toInt(), b.toInt()) }

        /** Call before the page first loads. [forVideos] says which of the two pages it is. */
        @SuppressLint("RequiresFeature")
        fun attach(webView: DeckWebView, forVideos: Boolean, listener: Listener): YouTubePages {
            val pages = YouTubePages(webView, listener)
            WebViewCompat.addWebMessageListener(webView, PORT, ORIGINS) { _, message, _, isMainFrame, frame ->
                if (isMainFrame) message.data?.let { pages.onMessage(it, frame) }
            }
            val script = (if (forVideos) VIDEO_SCRIPT else BROWSE_SCRIPT).replace("@CHECK@", CheckPage.SCRIPT).replace("@PORT@", PORT)
            WebViewCompat.addDocumentStartJavaScript(webView, script, ORIGINS)
            return pages
        }

        private const val BROWSE_SCRIPT = """
(function () {
  @CHECK@
  var port = window.@PORT@;
  try { delete window.@PORT@; } catch (e) {}
  if (!port || window !== window.top || onCheckPage(window)) return;
  var last = '', lastAt = 0;
  function open(url) {
    // One tap can be told in two ways
    if (url === last && Date.now() - lastAt < 1500) return;
    last = url;
    lastAt = Date.now();
    port.postMessage('video ' + url);
  }
  window.addEventListener('click', function (event) {
    var link = event.target.closest && event.target.closest('a[href]');
    if (!link || link.origin !== location.origin || link.pathname !== '/watch') return;
    event.preventDefault();
    event.stopImmediatePropagation();
    open(link.href);
  }, true);

  // The small player rests on the site's bottom bar, whose height differs from page to page. The bar is
  // see-through and blurs what's under it, which goes wrong where a playing video has the screen redrawn
  // in part, so it's made solid, as in YouTube's app.
  var told = -1, watched = null;
  var sizes = new ResizeObserver(function () { measure(); });
  function measure() {
    var back = getComputedStyle(document.documentElement).backgroundColor;
    if (back.indexOf('rgb(') === 0) document.documentElement.style.setProperty('--pages-back', back);
    // Shorts have the app's own bar, and a height that's told without it
    var bar = document.querySelector('ytm-pivot-bar-renderer') || document.getElementById('look-bar');
    var high = document.documentElement.clientHeight;
    if (bar && bar !== watched) {
      sizes.disconnect();
      sizes.observe(bar);
      watched = bar;
    }
    var box = bar && bar.getBoundingClientRect();
    var share = box && box.height && box.top < high ? (high - box.top) / high : 0;
    if (Math.abs(share - told) < 0.0005) return;
    told = share;
    port.postMessage('bar ' + share.toFixed(5));
  }
  function measureSoon() { [0, 300, 1200].forEach(function (ms) { setTimeout(measure, ms); }); }
  // Previews behind a video would play for nobody
  var covered = false;
  function hold() { if (covered) document.querySelectorAll('video').forEach(function (video) { video.pause(); }); }
  document.addEventListener('playing', hold, true);
  port.onmessage = function (event) {
    var command = String(event.data);
    if (command === 'bar') { told = -1; measureSoon(); }
    else { covered = command === 'covered'; hold(); }
  };
  port.postMessage('here');
  window.addEventListener('resize', measureSoon);
  function solidBar() {
    var style = document.createElement('style');
    style.textContent = 'ytm-pivot-bar-renderer { -webkit-backdrop-filter: none !important; backdrop-filter: none !important;' +
      ' background-color: var(--pages-back, Canvas) !important; }';
    document.head.appendChild(style);
    measureSoon();
  }

  // The site also goes to videos by itself, from a preview that's playing or a playlist's play button
  var leaving = false, inShorts = false;
  function check() {
    var shorts = location.pathname.indexOf('/shorts/') === 0;
    if (shorts && !inShorts) port.postMessage('shorts');
    inShorts = shorts;
    measureSoon();
    if (location.pathname !== '/watch' || leaving) return;
    leaving = true;
    open(location.href);
    var player = document.querySelector('#movie_player');
    try { player.stopVideo(); } catch (e) {}
    if (history.length > 1) history.back(); else location.replace('/');
    setTimeout(function () { leaving = false; check(); }, 1200);
  }
  ['state-navigateend', 'yt-navigate-finish', 'popstate'].forEach(function (name) { window.addEventListener(name, check, true); });
  document.addEventListener('DOMContentLoaded', function () {
    solidBar();
    check();
    var title = document.querySelector('title');
    if (title) new MutationObserver(check).observe(title, { childList: true });
  }, { once: true });
  document.addEventListener('loadstart', check, true);
  matchMedia('(prefers-color-scheme: dark)').addEventListener('change', measureSoon);
})();
"""

        private const val VIDEO_SCRIPT = """
(function () {
  @CHECK@
  var port = window.@PORT@;
  try { delete window.@PORT@; } catch (e) {}
  if (!port || window !== window.top || onCheckPage(window)) return;
  // The site's own top bar stays, or everything placed below it would be off: VideoLayer keeps it out of view
  var css = 'ytm-pivot-bar-renderer { display: none !important; }' +
    '@media (orientation: landscape) {' +
    ' html.look-video ytm-mobile-topbar-renderer { display: none !important; }' +
    ' html.look-video #player-container-id { position: fixed !important; inset: 0 !important; width: 100vw !important; height: 100vh !important; z-index: 1000; background: #000; }' +
    ' html.look-video #player-container-id #player, html.look-video #player-container-id .player-size,' +
    ' html.look-video #movie_player { width: 100% !important; height: 100% !important; padding: 0 !important; }' +
    ' html.look-video, html.look-video body { overflow: hidden !important; } }';
  function addStyle() {
    if (document.getElementById('look-video-style')) return;
    var style = document.createElement('style');
    style.id = 'look-video-style';
    style.textContent = css;
    (document.head || document.documentElement).appendChild(style);
  }
  // Before the page draws anything, which is before it has a place for styles
  if (document.documentElement) addStyle();
  else new MutationObserver(function (changes, watcher) {
    if (!document.documentElement) return;
    watcher.disconnect();
    addStyle();
  }).observe(document, { childList: true });

  function player() { return document.querySelector('#movie_player'); }
  function isVideoPage(place) { return place.pathname === '/watch'; }

  window.addEventListener('click', function (event) {
    var link = event.target.closest && event.target.closest('a[href]');
    if (!link) return;
    var signIn = link.hostname === 'accounts.google.com';
    if (!signIn && (link.origin !== location.origin || isVideoPage(link) || link.pathname === '/redirect')) return;
    event.preventDefault();
    event.stopImmediatePropagation();
    port.postMessage('browse ' + link.href);
  }, true);

  var leaving = false;
  function check() {
    document.documentElement.classList.toggle('look-video', isVideoPage(location));
    if (isVideoPage(location) || leaving) return;
    leaving = true;
    port.postMessage('browse ' + location.href);
    history.back();
    setTimeout(function () { leaving = false; }, 1200);
  }
  ['state-navigateend', 'yt-navigate-finish', 'popstate'].forEach(function (name) { window.addEventListener(name, check, true); });

  var back = '';
  function tellBack() {
    var now = getComputedStyle(document.documentElement).backgroundColor;
    if (now === back) return;
    back = now;
    port.postMessage('back ' + now);
  }

  var told = '';
  function tell() {
    var at = player();
    var video = at && at.querySelector('video');
    if (!video || !at.getVideoData) return;
    var data = at.getVideoData();
    var text = JSON.stringify({
      id: data.video_id || '', title: data.title || '', channel: data.author || '', playing: !video.paused && !video.ended,
      at: video.duration > 0 && isFinite(video.duration) ? Math.round(video.currentTime / video.duration * 200) / 200 : 0
    });
    if (text === told) return;
    told = text;
    port.postMessage('state ' + text);
  }

  // Closed before its video had started, which must not start unseen
  var closed = false;
  document.addEventListener('playing', function () {
    var at = player();
    if (closed && at && at.pauseVideo) at.pauseVideo();
  }, true);

  // A page nobody has touched yet starts its first video muted, though it was opened to be heard
  var heard = false;
  document.addEventListener('playing', function () {
    var at = player();
    if (heard || !at || !at.unMute) return;
    heard = true;
    try { if (at.isMuted()) at.unMute(); } catch (e) {}
  }, true);
  ['playing', 'pause', 'ended', 'timeupdate', 'loadedmetadata'].forEach(function (name) { document.addEventListener(name, tell, true); });

  port.onmessage = function (event) {
    var command = String(event.data), at = player();
    closed = command === 'pause';
    if (command.indexOf('open ') === 0) {
      var link = document.createElement('a');
      link.href = command.slice(5);
      document.body.appendChild(link);
      link.click();
      link.remove();
      window.scrollTo(0, 0);
      return;
    }
    if (!at) return;
    var playing = false;
    try { playing = at.getPlayerState() === 1 || at.getPlayerState() === 3; } catch (e) {}
    if (command === 'pause' || (command === 'toggle' && playing)) at.pauseVideo();
    else if (command === 'toggle') at.playVideo();
  };

  document.addEventListener('DOMContentLoaded', function () {
    addStyle();
    check();
    // Before its styles are in, every page is white
    setTimeout(tellBack, 800);
    setTimeout(tellBack, 2500);
  }, { once: true });
  matchMedia('(prefers-color-scheme: dark)').addEventListener('change', function () { setTimeout(tellBack, 300); });
})();
"""
    }
}
