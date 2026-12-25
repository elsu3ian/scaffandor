package net.mangadot.scaffold.engine

import android.annotation.SuppressLint
import android.content.Context
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import net.mangadot.scaffold.data.db.entity.WebAppEntity
import org.json.JSONObject

/**
 * Skips the parts of YouTube videos an app's owner doesn't want to hear, going by what viewers have
 * marked on SponsorBlock (https://sponsor.ajay.app, data under CC BY-NC-SA 4.0). Each app has its own
 * choice of parts, and none until some are picked.
 */
object SponsorBlock {

    /** The kinds of parts viewers mark. [id] is SponsorBlock's name for it, [skipped] what the page says after a skip. */
    enum class Part(val id: String, val label: String, val skipped: String) {
        SPONSOR("sponsor", "Sponsors", "sponsor"),
        NOT_MUSIC("music_offtopic", "Parts of music videos that aren't music", "part without music"),
        SELF_PROMO("selfpromo", "Self-promotion and merch", "self-promotion"),
        REMINDER("interaction", "Reminders to like and subscribe", "reminder"),
        INTRO("intro", "Intros and pauses", "intro"),
        OUTRO("outro", "End cards and credits", "end cards"),
        PREVIEW("preview", "Previews and recaps", "preview"),
        FILLER("filler", "Jokes and side stories", "side story")
    }

    const val PREFS_NAME = "scraffold_sponsorblock"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // One switch for each app and part, since backups carry switches
    private fun key(appId: String, part: Part) = "$appId ${part.id}"

    /** What to skip in [app]. Always nothing once its address is no longer YouTube's. */
    fun of(context: Context, app: WebAppEntity): Set<Part> {
        if (!YouTubeModes.isYouTubeUrl(app.url)) return emptySet()
        val prefs = prefs(context)
        return Part.entries.filterTo(LinkedHashSet()) { prefs.getBoolean(key(app.id, it), false) }
    }

    fun set(context: Context, appId: String, parts: Set<Part>) {
        val editor = prefs(context).edit()
        Part.entries.forEach { if (it in parts) editor.putBoolean(key(appId, it), true) else editor.remove(key(appId, it)) }
        editor.apply()
    }

    fun clear(context: Context, appId: String) = set(context, appId, emptySet())

    /** Skips [parts] on [webView]'s YouTube pages. Call before its first page loads. */
    @SuppressLint("RequiresFeature")
    fun attach(webView: DeckWebView, parts: Set<Part>) {
        if (parts.isEmpty() || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val wanted = JSONObject()
        parts.forEach { wanted.put(it.id, it.skipped) }
        val script = SKIP_SCRIPT.replace("@CHECK@", CheckPage.SCRIPT).replace("@WANTED@", wanted.toString())
        WebViewCompat.addDocumentStartJavaScript(webView, script, setOf("https://youtube.com", "https://*.youtube.com"))
    }

    // Asks by the first four characters of the video's hash, which over a hundred videos share, so
    // SponsorBlock isn't told which one is playing
    private const val SKIP_SCRIPT = """
(function () {
  @CHECK@
  if (window !== window.top || onCheckPage(window)) return;
  var wanted = @WANTED@;
  var current = '', parts = [], retryAt = 0;

  function idOf(player) {
    var id = '';
    try { id = player.getVideoData().video_id; } catch (e) {}
    return /^[\w-]{11}$/.test(id) ? id : '';
  }

  // Parts that touch or overlap are skipped in one go
  function join(found) {
    var joined = [];
    found.sort(function (a, b) { return a.start - b.start; }).forEach(function (part) {
      var before = joined[joined.length - 1];
      if (before && part.start <= before.end + 0.5) before.end = Math.max(before.end, part.end);
      else joined.push(part);
    });
    return joined;
  }

  function look(id) {
    current = id;
    parts = [];
    crypto.subtle.digest('SHA-256', new TextEncoder().encode(id)).then(function (hash) {
      var start = Array.prototype.map.call(new Uint8Array(hash, 0, 2), function (b) { return ('0' + b.toString(16)).slice(-2); }).join('');
      return fetch('https://sponsor.ajay.app/api/skipSegments/' + start +
        '?categories=' + encodeURIComponent(JSON.stringify(Object.keys(wanted))) +
        '&actionTypes=' + encodeURIComponent('["skip"]'), { credentials: 'omit', referrerPolicy: 'no-referrer' });
    }).then(function (answer) {
      if (answer.status === 404) return [];
      if (!answer.ok) throw new Error(answer.status);
      return answer.json();
    }).then(function (videos) {
      if (id !== current) return;
      var mine = videos.filter(function (v) { return v.videoID === id; })[0];
      parts = join((mine ? mine.segments : []).filter(function (s) { return wanted.hasOwnProperty(s.category); }).map(function (s) {
        return { start: s.segment[0], end: s.segment[1], length: s.videoDuration, name: wanted[s.category], kept: false };
      }));
    }).catch(function () {
      if (id !== current) return;
      current = '';
      retryAt = Date.now() + 30000;
    });
  }

  var note = null, hide = 0;
  function say(video, part) {
    if (note) note.remove();
    note = document.createElement('div');
    note.style.cssText = 'position:fixed;left:50%;bottom:76px;transform:translateX(-50%);z-index:2147483647;display:flex;' +
      'align-items:center;gap:14px;padding:10px 16px;border-radius:20px;background:rgba(20,20,20,.92);color:#fff;' +
      'font:14px sans-serif;white-space:nowrap';
    var text = document.createElement('span');
    text.textContent = 'Skipped ' + part.name;
    var undo = document.createElement('button');
    undo.textContent = 'Undo';
    undo.style.cssText = 'border:0;background:none;color:#8ab4f8;font:600 14px sans-serif;padding:4px';
    undo.addEventListener('click', function (event) {
      event.stopPropagation();
      part.kept = true;
      video.currentTime = part.start;
      note.remove();
    });
    note.append(text, undo);
    (document.fullscreenElement || document.body).appendChild(note);
    clearTimeout(hide);
    hide = setTimeout(function () { note.remove(); }, 4000);
  }

  document.addEventListener('timeupdate', function (event) {
    var video = event.target;
    if (!(video instanceof HTMLVideoElement)) return;
    var player = video.closest('#movie_player');
    if (!player || player.classList.contains('ad-showing')) return;
    var id = idOf(player);
    if (!id) return;
    if (id !== current) {
      if (Date.now() >= retryAt) look(id);
      return;
    }
    var now = video.currentTime;
    for (var i = 0; i < parts.length; i++) {
      var part = parts[i];
      // A different length means it was marked on another cut of the video
      if (part.kept || (part.length && Math.abs(part.length - video.duration) > 2)) continue;
      if (now >= part.start && now < part.end - 0.5) {
        video.currentTime = Math.min(part.end, video.duration);
        say(video, part);
        return;
      }
    }
  }, true);
})();
"""
}
