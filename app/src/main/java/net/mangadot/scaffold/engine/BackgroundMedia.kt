package net.mangadot.scaffold.engine

import android.annotation.SuppressLint
import android.content.Intent
import android.os.SystemClock
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * Keeps a page's audio and video going after the app is left. Sites pause themselves when told they
 * went to the background, so the page is always told it's on screen. It reports whether it's playing,
 * what (the title, artist and cover a site gives the phone's media controls, or failing those the
 * page's own title and preview image), and how far along. [MediaPlaybackService] goes by all three.
 */
class BackgroundMedia private constructor(
    val webView: DeckWebView,
    val appName: String,
    val reopen: Intent
) {

    private val playingFrames = HashMap<String, JavaScriptReplyProxy>()
    private val pendingPings = HashSet<String>()
    private val missedPings = HashMap<String, Int>()
    private val mainFrames = HashSet<String>()
    private var lastFrame: JavaScriptReplyProxy? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val evictUnresponsive = Runnable {
        if (pendingPings.isEmpty()) return@Runnable
        var removed = false
        pendingPings.forEach { id ->
            // A busy phone can answer late, so only a frame that keeps quiet is taken for gone
            val missed = (missedPings[id] ?: 0) + 1
            missedPings[id] = missed
            if (missed >= PINGS_MISSED && playingFrames.remove(id) != null) removed = true
        }
        pendingPings.clear()
        if (removed) MediaPlaybackService.onChanged(webView.context, this, ended = playingFrames.isEmpty())
    }

    val isPlaying: Boolean
        get() = playingFrames.isNotEmpty()

    private val watchedFrames = HashSet<String>()

    /** Whether a video someone chose to watch is playing, rather than a silent one that started by itself. */
    val isWatched: Boolean
        get() = watchedFrames.isNotEmpty()

    /** A new page: what the last one was playing has gone with it. */
    fun pageStarted() {
        if (watchedFrames.isEmpty()) return
        watchedFrames.clear()
        webView.updateScreenHold()
    }

    /** What's playing, as the page names it. Empty until the page says. */
    var title = ""
        private set
    var artist = ""
        private set
    /** The cover's address, or empty when the page has none. */
    var artwork = ""
        private set
    /** Whether the site has tracks to skip between, like a playlist, rather than one video to seek through. */
    var hasTracks = false
        private set

    /** How far along, in milliseconds, as of [positionAt] on the [SystemClock.elapsedRealtime] clock. */
    var positionMs = -1L
        private set
    var positionAt = 0L
        private set
    /** How long it is, or 0 when it isn't known or it's a live stream. */
    var durationMs = 0L
        private set
    var rate = 1f
        private set

    private fun onReport(message: String, frame: JavaScriptReplyProxy, isMainFrame: Boolean) {
        // Sent just as its page was closed, and there's no page left to keep playing
        if (webView.media !== this) return
        when {
            message.startsWith(META) -> {
                val meta = runCatching { JSONObject(message.removePrefix(META)) }.getOrNull() ?: return
                title = meta.optString("title").trim()
                artist = meta.optString("artist").trim()
                artwork = meta.optString("artwork").takeIf { it.startsWith("https://") || it.startsWith("http://") }.orEmpty()
                hasTracks = meta.optBoolean("tracks")
                MediaPlaybackService.onMetadata(this)
            }
            message.startsWith(POSITION) -> {
                val position = runCatching { JSONObject(message.removePrefix(POSITION)) }.getOrNull() ?: return
                val at = position.optDouble("at", -1.0)
                val length = position.optDouble("length", 0.0)
                positionMs = if (at.isFinite() && at >= 0) (at * 1000).toLong() else -1L
                positionAt = SystemClock.elapsedRealtime()
                durationMs = if (length.isFinite() && length > 0) (length * 1000).toLong() else 0L
                rate = position.optDouble("rate", 1.0).toFloat().takeIf { it > 0f } ?: 1f
                MediaPlaybackService.onPosition(this)
            }
            message.startsWith(WATCH) -> {
                val id = message.removePrefix(WATCH).substringBefore(' ')
                if (message.endsWith(" 1")) watchedFrames += id else watchedFrames -= id
                webView.updateScreenHold()
            }
            message.startsWith(PONG) -> {
                val id = message.removePrefix(PONG)
                pendingPings.remove(id)
                missedPings.remove(id)
            }
            else -> {
                val id = message.substringBefore(' ')
                val ended = message.endsWith(" end")
                if (message.endsWith(" 1")) {
                    playingFrames[id] = frame
                    if (isMainFrame) mainFrames += id
                    pendingPings.remove(id)
                    missedPings.remove(id)
                    lastFrame = frame
                } else {
                    playingFrames.remove(id)
                    mainFrames.remove(id)
                    pendingPings.remove(id)
                    missedPings.remove(id)
                }
                MediaPlaybackService.onChanged(webView.context, this, ended = ended && playingFrames.isEmpty())
            }
        }
    }

    fun pause() {
        playingFrames.values.toList().forEach { send(it, "pause") }
    }

    fun play() {
        lastFrame?.let { send(it, "play") }
    }

    /** The previous track, or 10 seconds back where the site has no tracks. */
    fun previous() = lastFrame?.let { send(it, "previous") }

    /** The next track, or 10 seconds on. */
    fun next() = lastFrame?.let { send(it, "next") }

    fun seekTo(ms: Long) = lastFrame?.let { send(it, "seek ${ms / 1000.0}") }

    /** Probes active frames so detached iframes that skipped pagehide cannot pin playback forever. */
    fun probeAlive() {
        if (playingFrames.isEmpty()) return
        mainHandler.removeCallbacks(evictUnresponsive)
        pendingPings.clear()
        var removedAny = false
        for ((id, frame) in playingFrames.entries.toList()) {
            // The page itself can't be detached, and closing or leaving it is told in other ways
            if (id in mainFrames) continue
            val sent = runCatching { frame.postMessage("ping") }.isSuccess
            if (!sent) {
                playingFrames.remove(id)
                removedAny = true
            } else {
                pendingPings.add(id)
            }
        }
        if (removedAny && playingFrames.isEmpty()) {
            pendingPings.clear()
            MediaPlaybackService.onChanged(webView.context, this, ended = true)
        } else if (pendingPings.isNotEmpty()) {
            mainHandler.postDelayed(evictUnresponsive, PING_TIMEOUT_MS)
        }
    }

    fun cancelProbe() {
        mainHandler.removeCallbacks(evictUnresponsive)
        pendingPings.clear()
    }

    private fun send(frame: JavaScriptReplyProxy, command: String) {
        // The frame may be gone by now, and then there is nothing left to tell
        runCatching { frame.postMessage(command) }
    }

    companion object {
        private const val PORT = "scraffoldMedia"
        private const val META = "meta "
        private const val POSITION = "pos "
        private const val PONG = "pong "
        private const val WATCH = "watch "
        private const val PING_TIMEOUT_MS = 5000L
        private const val PINGS_MISSED = 3

        @SuppressLint("RequiresFeature")
        fun attach(webView: DeckWebView, appName: String, reopen: Intent) {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
                !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            ) {
                return
            }
            val media = BackgroundMedia(webView, appName, reopen)
            WebViewCompat.addWebMessageListener(webView, PORT, setOf("*")) { _, message, _, isMainFrame, frame ->
                message.data?.let { media.onReport(it, frame, isMainFrame) }
            }
            WebViewCompat.addDocumentStartJavaScript(webView, SCRIPT, setOf("*"))
            webView.media = media
        }

        // Only media that can be heard counts, or every silent preview and video banner would raise a notification
        private val SCRIPT = """
            (function () {
              ${CheckPage.SCRIPT}
              var port = window.$PORT;
              // Out of the page's sight; the reference kept here goes on working
              try { delete window.$PORT; } catch (e) {}
              if (!port || port.__seen || onCheckPage(window)) return;
              try { Object.defineProperty(port, '__seen', { value: true }); } catch (e) {}

              var id = Math.random().toString(36).slice(2);
              var live = new Set();
              var seen = new WeakSet();
              var reported = false;
              var last = null;

              // Only suppress visibility/blur pauses while audible media is actively playing
              ['visibilitychange', 'webkitvisibilitychange'].forEach(function (name) {
                window.addEventListener(name, function (event) { if (reported) event.stopImmediatePropagation(); }, true);
              });
              window.addEventListener('blur', function (event) {
                if (reported && event.target === window) event.stopImmediatePropagation();
              }, true);

              // Sites tell a phone's media controls what's playing, and what its buttons do, through
              // navigator.mediaSession. WebView leaves it out, so sites stay quiet; this puts it in place
              // before they look. Where it's there already, its buttons are noted on their way through.
              var handlers = {};
              var given = null;
              var soon = 0;
              function describeSoon() {
                clearTimeout(soon);
                soon = setTimeout(describe, 50);
              }
              function keep(action, handler) {
                if (handler) handlers[action] = handler; else delete handlers[action];
                describeSoon();
              }
              if (!('mediaSession' in navigator)) {
                var session = {
                  playbackState: 'none',
                  setActionHandler(action, handler) { keep(action, handler); },
                  setPositionState() {},
                  setMicrophoneActive() {},
                  setCameraActive() {},
                  get metadata() { return given; },
                  set metadata(value) { given = value || null; describeSoon(); }
                };
                Object.defineProperty(Navigator.prototype, 'mediaSession', {
                  get: function () { return session; }, set: undefined, configurable: true, enumerable: true
                });
                if (!window.MediaMetadata) {
                  var MediaMetadata = function MediaMetadata(init) {
                    init = init || {};
                    this.title = String(init.title || '');
                    this.artist = String(init.artist || '');
                    this.album = String(init.album || '');
                    this.artwork = Array.prototype.map.call(init.artwork || [], function (a) {
                      return { src: String(a.src || ''), sizes: String(a.sizes || ''), type: String(a.type || '') };
                    });
                  };
                  Object.defineProperty(window, 'MediaMetadata', { value: MediaMetadata, writable: true, configurable: true, enumerable: false });
                }
              } else {
                var real = navigator.mediaSession;
                var setHandler = real.setActionHandler.bind(real);
                real.setActionHandler = function setActionHandler(action, handler) {
                  keep(action, handler);
                  try { setHandler(action, handler); } catch (e) {}
                };
              }
              function act(action, extra) {
                var handler = handlers[action];
                if (!handler) return false;
                var details = { action: action };
                for (var key in extra || {}) details[key] = extra[key];
                try { handler(details); } catch (e) {}
                return true;
              }

              // What the phone's media controls show: the site's own media details where it gives them,
              // its largest cover among them, and the page's title and preview image otherwise
              function details() {
                var meta = navigator.mediaSession && navigator.mediaSession.metadata;
                var art = '', size = -1;
                if (meta && meta.artwork) {
                  Array.prototype.forEach.call(meta.artwork, function (a) {
                    var side = parseInt(String(a.sizes || '').split('x')[0], 10) || 0;
                    if (a.src && side > size) { size = side; art = a.src; }
                  });
                }
                var og = function (name) {
                  var tag = document.querySelector('meta[property="og:' + name + '"]');
                  return tag ? tag.content : '';
                };
                if (!art) art = og('image') || (last && last.poster) || '';
                try { art = art ? new URL(art, location.href).href : ''; } catch (e) { art = ''; }
                return {
                  title: (meta && meta.title) || document.title || og('title') || '',
                  artist: (meta && meta.artist) || '',
                  artwork: art,
                  tracks: !!(handlers.nexttrack || handlers.previoustrack)
                };
              }
              var sent = '';
              function describe() {
                var text = JSON.stringify(details());
                if (text === sent) return;
                sent = text;
                port.postMessage('$META' + text);
              }

              // How far along, so the phone can draw a seek bar; it moves the bar on by itself in between
              function position() {
                if (!last) return;
                port.postMessage('$POSITION' + JSON.stringify({
                  at: last.currentTime, length: isFinite(last.duration) ? last.duration : 0, rate: last.playbackRate
                }));
              }

              // Sites fill these in a moment after playing starts, and change them for the next track.
              // Only poll while audible media is actively playing so idle frames stay asleep.
              var ticks = 0;
              var poll = 0;
              function startPolling() {
                if (poll) return;
                ticks = 0;
                poll = setInterval(function () {
                  if (!reported) { stopPolling(); return; }
                  describe();
                  if (++ticks % 5 === 0) position();
                }, 2000);
              }
              function stopPolling() {
                if (!poll) return;
                clearInterval(poll);
                poll = 0;
              }

              // A video being watched keeps the screen on: one that's heard, was heard until it was muted,
              // was tapped to start, is a call, or fills the screen. Silent ones that start by themselves don't.
              var heard = new WeakSet();
              var tapped = new WeakSet();
              var tap = null;
              var watched = false;
              window.addEventListener('click', function (event) {
                tap = { x: event.clientX, y: event.clientY, at: Date.now() };
              }, true);
              function noteStart(el) {
                if (!tap || Date.now() - tap.at > 3000) return;
                var box = el.getBoundingClientRect();
                if (tap.x >= box.left && tap.x <= box.right && tap.y >= box.top && tap.y <= box.bottom) tapped.add(el);
              }
              function isWatched(el) {
                if (!(el instanceof HTMLVideoElement)) return false;
                if (!el.muted && el.volume > 0) heard.add(el);
                var full = document.fullscreenElement;
                if (!heard.has(el) && !tapped.has(el) && !el.srcObject && !(full && full.contains(el))) return false;
                // Hidden behind something else, with only its sound wanted
                return getComputedStyle(el).opacity !== '0';
              }
              document.addEventListener('fullscreenchange', function () { report(false); });

              function report(ended) {
                var audible = false;
                var seeing = false;
                live.forEach(function (el) {
                  if (el.paused || el.ended) { live.delete(el); return; }
                  if (!seeing && isWatched(el)) seeing = true;
                  if (!el.muted && el.volume > 0) { audible = true; last = el; }
                });
                if (audible) {
                  describe();
                  startPolling();
                } else {
                  stopPolling();
                }
                if (seeing !== watched) {
                  watched = seeing;
                  port.postMessage('$WATCH' + id + (seeing ? ' 1' : ' 0'));
                }
                if (audible !== reported) {
                  reported = audible;
                  port.postMessage(id + (audible ? ' 1' : (ended ? ' end' : ' 0')));
                }
              }
              function update(event) {
                if (event.type === 'emptied') { heard.delete(event.target); tapped.delete(event.target); }
                if (event.type === 'play') noteStart(event.target);
                if (!event.target.paused) live.add(event.target);
                report(event.type === 'ended');
                if (event.target === last) position();
              }
              function watch(el) {
                if (seen.has(el)) return;
                seen.add(el);
                ['play', 'playing', 'pause', 'ended', 'emptied', 'volumechange', 'seeked', 'ratechange', 'durationchange'].forEach(function (name) {
                  el.addEventListener(name, update);
                });
              }

              // Media events don't bubble, and an element made in script may never join the page
              // The browser's own goes by another name, or the function below would call itself forever
              var startPlaying = HTMLMediaElement.prototype.play;
              HTMLMediaElement.prototype.play = function play() {
                watch(this);
                return startPlaying.apply(this, arguments);
              };
              document.addEventListener('play', function (event) {
                if (event.target instanceof HTMLMediaElement) {
                  watch(event.target);
                  update(event);
                }
              }, true);

              function clearOnLeave() {
                live.clear();
                stopPolling();
                report(true);
              }
              window.addEventListener('pagehide', clearOnLeave);
              window.addEventListener('unload', clearOnLeave);

              // The buttons on the notification: the site's own where it has them, the media itself otherwise
              function jump(by) {
                if (!last) return;
                var end = isFinite(last.duration) ? last.duration : Infinity;
                last.currentTime = Math.max(0, Math.min(end, last.currentTime + by));
              }
              port.onmessage = function (event) {
                var command = String(event.data);
                if (command === 'ping') { if (reported) port.postMessage('$PONG' + id); }
                else if (command === 'pause') live.forEach(function (el) { el.pause(); });
                else if (command === 'play' && last) last.play();
                else if (command === 'previous') { if (!act('previoustrack')) jump(-10); }
                else if (command === 'next') { if (!act('nexttrack')) jump(10); }
                else if (command.indexOf('seek ') === 0) {
                  var to = parseFloat(command.slice(5));
                  if (isFinite(to) && !act('seekto', { seekTime: to }) && last) last.currentTime = to;
                }
              };
            })();
        """.trimIndent()
    }
}
