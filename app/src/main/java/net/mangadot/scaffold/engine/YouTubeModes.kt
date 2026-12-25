package net.mangadot.scaffold.engine

import android.annotation.SuppressLint
import android.content.Context
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import net.mangadot.scaffold.data.db.entity.WebAppEntity
import java.net.URI

/**
 * Two ways to have a YouTube app play sound without its video, each turned on in that app's settings.
 * Their switches stay out of sight until the version on the About screen has been tapped enough times.
 */
object YouTubeModes {

    enum class Mode {
        OFF,
        /** YouTube itself, with covers where its videos would be. */
        SOUND,
        /** YouTube Music in YouTube's place, with covers too. */
        MUSIC
    }

    const val MUSIC_HOME = "https://music.youtube.com/"
    const val SOUND_TAPS = 5
    const val MUSIC_TAPS = 9

    private const val MUSIC_HOST = "music.youtube.com"
    private const val PREFS_NAME = "scraffold_youtube"
    private const val KEY_MODE_PREFIX = "mode_"
    private const val KEY_BEFORE_PREFIX = "before_music_"
    private const val KEY_SOUND_FOUND = "sound_found"
    private const val KEY_MUSIC_FOUND = "music_found"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Which switch [taps] in a row on the version bring out, or null when it's none. */
    fun foundBy(taps: Int): Mode? = when (taps) {
        SOUND_TAPS -> Mode.SOUND
        MUSIC_TAPS -> Mode.MUSIC
        else -> null
    }

    fun setFound(context: Context, mode: Mode) {
        prefs(context).edit().putBoolean(if (mode == Mode.MUSIC) KEY_MUSIC_FOUND else KEY_SOUND_FOUND, true).apply()
    }

    /** The switches to show for an app at [url]. */
    fun offered(context: Context, url: String): List<Mode> {
        val host = hostOf(url)
        if (!isYouTube(host)) return emptyList()
        val prefs = prefs(context)
        return buildList {
            if (prefs.getBoolean(KEY_SOUND_FOUND, false)) add(Mode.SOUND)
            // An app that is YouTube Music already has nowhere else to go
            if (host != MUSIC_HOST && prefs.getBoolean(KEY_MUSIC_FOUND, false)) add(Mode.MUSIC)
        }
    }

    /** What applies to [app]. Always off once its address is no longer YouTube's. */
    fun of(context: Context, app: WebAppEntity): Mode {
        if (!isYouTube(hostOf(app.url))) return Mode.OFF
        val saved = prefs(context).getString(KEY_MODE_PREFIX + app.id, null)
        return Mode.entries.firstOrNull { it.name == saved } ?: Mode.OFF
    }

    /** Whether an app plays sound only, for where just its id is known. */
    fun isOn(context: Context, appId: String?) = appId != null && prefs(context).contains(KEY_MODE_PREFIX + appId)

    fun set(context: Context, appId: String, mode: Mode) {
        val editor = prefs(context).edit()
        if (mode == Mode.OFF) editor.remove(KEY_MODE_PREFIX + appId) else editor.putString(KEY_MODE_PREFIX + appId, mode.name)
        editor.apply()
    }

    fun clear(context: Context, appId: String) {
        prefs(context).edit().remove(KEY_MODE_PREFIX + appId).remove(KEY_BEFORE_PREFIX + appId).apply()
    }

    /** Goes to YouTube Music, or from there back to YouTube the way it was set before. */
    fun switchMusic(context: Context, app: WebAppEntity) {
        val now = of(context, app)
        val prefs = prefs(context)
        if (now != Mode.MUSIC) {
            prefs.edit().putString(KEY_BEFORE_PREFIX + app.id, now.name).apply()
            set(context, app.id, Mode.MUSIC)
        } else {
            val before = prefs.getString(KEY_BEFORE_PREFIX + app.id, null)
            set(context, app.id, if (before == Mode.SOUND.name) Mode.SOUND else Mode.OFF)
        }
    }

    /**
     * The page on YouTube Music for a page on YouTube: its home, a video or a playlist. Anything else,
     * such as a step of signing in, stays as it is.
     */
    fun toMusic(url: String): String {
        val uri = parse(url) ?: return url
        val host = uri.host?.lowercase()
        if (!isYouTube(host) || host == MUSIC_HOST) return url
        return when (uri.path.orEmpty().trimEnd('/')) {
            "" -> MUSIC_HOME
            "/watch", "/playlist" -> MUSIC_HOME.trimEnd('/') + uri.rawPath + uri.rawQuery?.let { "?$it" }.orEmpty()
            else -> url
        }
    }

    fun isYouTubeUrl(url: String) = isYouTube(hostOf(url))

    private fun isYouTube(host: String?) = host == "youtube.com" || host?.endsWith(".youtube.com") == true

    private fun hostOf(url: String) = parse(url)?.host?.lowercase()

    private fun parse(url: String) = runCatching { URI(url.trim()) }.getOrNull()

    /** Covers the videos on [webView]'s YouTube pages. Call before its first page loads. */
    @SuppressLint("RequiresFeature")
    fun attach(webView: DeckWebView, mode: Mode) {
        if (mode == Mode.OFF || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val script = COVER_SCRIPT.replace("@CHECK@", CheckPage.SCRIPT)
        WebViewCompat.addDocumentStartJavaScript(webView, script, setOf("https://youtube.com", "https://*.youtube.com"))
    }

    // The video goes on playing unseen, since its sound comes with it. It is asked for at its smallest
    // size, which leaves the sound as good as it was.
    private const val COVER_SCRIPT = """
(function () {
  @CHECK@
  if (window !== window.top || onCheckPage(window)) return;
  var css = 'video { opacity: 0 !important; }' +
    '.html5-video-player::before { content: ""; position: absolute; left: 0; right: 0; top: 50%;' +
    ' transform: translateY(-50%); aspect-ratio: 16 / 9; max-height: 100%; pointer-events: none;' +
    ' background: var(--sound-cover, none) center / cover no-repeat; }' +
    'ytmusic-mealbar-promo-renderer { display: none !important; }';
  function addStyle() {
    if (document.getElementById('sound-cover-style')) return;
    var style = document.createElement('style');
    style.id = 'sound-cover-style';
    style.textContent = css;
    (document.head || document.documentElement).appendChild(style);
  }
  if (document.documentElement) addStyle();
  document.addEventListener('DOMContentLoaded', addStyle, { once: true });

  // YouTube remembers a chosen size for a year, and videos would stay blurry once this is turned off
  var setItem = Storage.prototype.setItem;
  Storage.prototype.setItem = function (key) {
    if (key !== 'yt-player-quality') return setItem.apply(this, arguments);
  };

  var covered = new WeakMap();
  function cover(event) {
    var video = event.target;
    if (!(video instanceof HTMLVideoElement)) return;
    var player = video.closest('.html5-video-player');
    if (!player) return;
    var id = '';
    try { id = player.getVideoData().video_id; } catch (e) {}
    if (!id) id = new URLSearchParams(location.search).get('v') || '';
    if (!/^[\w-]{11}$/.test(id) || covered.get(player) === id) return;
    covered.set(player, id);
    player.style.setProperty('--sound-cover', 'url("https://i.ytimg.com/vi/' + id + '/hqdefault.jpg")');
    try { player.setPlaybackQualityRange('tiny', 'tiny'); } catch (e) {}
  }
  ['loadedmetadata', 'playing'].forEach(function (name) { document.addEventListener(name, cover, true); });
})();
"""
}
