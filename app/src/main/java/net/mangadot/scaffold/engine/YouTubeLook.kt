package net.mangadot.scaffold.engine

import android.annotation.SuppressLint
import android.content.Context
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import net.mangadot.scaffold.data.db.entity.WebAppEntity

/**
 * Has YouTube's mobile site behave more like an app: nothing that sends you to YouTube's own app, the
 * bottom bar on video pages and Shorts too, no flash or selected text from a tap, and videos that start
 * at a chosen size. Each app has its own switch, off until it's turned on.
 */
object YouTubeLook {

    /** The sizes a video can start at, by height, with YouTube's own names for them. */
    enum class Size(val height: Int, val id: String, val label: String) {
        AUTO(0, "", "Let YouTube choose"),
        P2160(2160, "hd2160", "2160p (4K)"),
        P1440(1440, "hd1440", "1440p"),
        P1080(1080, "hd1080", "1080p"),
        P720(720, "hd720", "720p"),
        P480(480, "large", "480p"),
        P360(360, "medium", "360p")
    }

    data class Look(val on: Boolean = false, val size: Size = Size.AUTO)

    const val PREFS_NAME = "scraffold_youtube_look"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // A switch and a number for each app, since those are what backups carry
    private fun onKey(appId: String) = "$appId on"
    private fun sizeKey(appId: String) = "$appId size"

    /** What applies to [app]. Always off once its address is no longer YouTube's. */
    fun of(context: Context, app: WebAppEntity): Look {
        if (!YouTubeModes.isYouTubeUrl(app.url)) return Look()
        val prefs = prefs(context)
        val height = prefs.getInt(sizeKey(app.id), 0)
        return Look(prefs.getBoolean(onKey(app.id), false), Size.entries.firstOrNull { it.height == height } ?: Size.AUTO)
    }

    fun set(context: Context, appId: String, look: Look) {
        val editor = prefs(context).edit()
        if (look.on) editor.putBoolean(onKey(appId), true) else editor.remove(onKey(appId))
        if (look.size != Size.AUTO) editor.putInt(sizeKey(appId), look.size.height) else editor.remove(sizeKey(appId))
        editor.apply()
    }

    fun clear(context: Context, appId: String) = set(context, appId, Look())

    /**
     * Applies [look] to [webView]'s YouTube pages. Call before its first page loads. With [soundOnly]
     * the size is left alone, since nobody sees the video. [bar] adds the bottom bar to video pages, for
     * where they aren't a page of their own ([YouTubePages]). Shorts always get it.
     */
    @SuppressLint("RequiresFeature")
    fun attach(webView: DeckWebView, look: Look, soundOnly: Boolean, bar: Boolean = true) {
        if (!look.on || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val script = LOOK_SCRIPT.replace("@CHECK@", CheckPage.SCRIPT).replace("@SIZE@", if (soundOnly) "" else look.size.id)
            .replace("@BAR@", bar.toString())
        // YouTube Music has a bar and a player of its own
        WebViewCompat.addDocumentStartJavaScript(webView, script, setOf("https://m.youtube.com", "https://www.youtube.com"))
    }

    // Buttons for YouTube's app are known by where they lead, which is the same in every language
    private const val LOOK_SCRIPT = """
(function () {
  @CHECK@
  if (window !== window.top || onCheckPage(window)) return;
  var size = '@SIZE@', withBar = @BAR@;
  var css = '* { -webkit-tap-highlight-color: transparent !important; }' +
    'body { -webkit-user-select: none; user-select: none; }' +
    'input, textarea, [contenteditable], [class*="comment" i] [class*="AttributedString"], [class*="comment-text"],' +
    ' [class*="description" i] { -webkit-user-select: text; user-select: text; }' +
    'ytm-button-renderer:has(> a[href^="intent:"]), button-view-model:has(> a[href^="intent:"]) { display: none !important; }' +
    '#look-bar { position: fixed; left: 0; right: 0; bottom: 0; height: 56px; z-index: 3; display: none;' +
    ' color: inherit; border-top: 1px solid rgba(128,128,128,.25); }' +
    '#look-bar a { flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 3px;' +
    ' color: inherit; text-decoration: none; font: 11px Roboto, sans-serif; }' +
    '#look-bar a:active { opacity: .6; }' +
    '#look-bar svg { width: 24px; height: 24px; fill: none; stroke: currentColor; stroke-width: 1.6; stroke-linejoin: round; stroke-linecap: round; }' +
    '@media (orientation: portrait) {' +
    ' html.look-watch:not(.look-typing) #look-bar, html.look-shorts:not(.look-typing) #look-bar { display: flex; }' +
    ' html.look-watch .page-container { padding-bottom: 57px; }' +
    // Dark whatever the theme, as everything on Shorts is
    ' html.look-shorts #look-bar { color: #fff; }' +
    ' html.look-shorts #look-bar a[href="/shorts"] { font-weight: 500; }' +
    ' html.look-shorts #look-bar a[href="/shorts"] svg { stroke-width: 2.4; }' +
    ' html.look-shorts #player-container-id, html.look-shorts #player-shorts-container { bottom: 57px !important; height: auto !important; }' +
    ' html.look-shorts #player { max-height: calc(100vh - 57px) !important; } }' +
    '.look-save svg { width: 24px; height: 24px; fill: none; stroke: currentColor; stroke-width: 2; stroke-linejoin: round; }';
  function addStyle() {
    if (document.getElementById('look-style')) return;
    var style = document.createElement('style');
    style.id = 'look-style';
    style.textContent = css;
    (document.head || document.documentElement).appendChild(style);
  }

  var tabs = [
    ['Home', '/', 'M4 10.5 12 4l8 6.5V20h-5.5v-6h-5v6H4z'],
    ['Shorts', '/shorts', 'M7 3h10v18H7zM10.5 9v6l4.5-3z'],
    ['Subscriptions', '/feed/subscriptions', 'M4 10h16v10H4zM6 7h12M8 4h8M10.5 12.5v5l4-2.5z'],
    ['You', '/feed/library', 'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM4.5 20.5c.8-4 3.7-6 7.5-6s6.7 2 7.5 6']
  ];
  function drawing(d) {
    var svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    var path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
    path.setAttribute('d', d);
    svg.appendChild(path);
    return svg;
  }
  function addBar() {
    if (document.getElementById('look-bar') || !document.querySelector('ytm-app')) return;
    var bar = document.createElement('nav');
    bar.id = 'look-bar';
    tabs.forEach(function (tab) {
      var link = document.createElement('a');
      link.href = tab[1];
      var name = document.createElement('span');
      name.textContent = tab[0];
      link.append(drawing(tab[2]), name);
      bar.appendChild(link);
    });
    document.body.appendChild(bar);
  }

  // Shorts are laid out, and swiped, by the window's height, and their video is cropped to fill it. So
  // there the page is told the height that's left above the bar, or the video would lie under it.
  var height = Object.getOwnPropertyDescriptor(window, 'innerHeight'), upright = matchMedia('(orientation: portrait)');
  function onShorts() {
    return location.hostname === 'm.youtube.com' && /^\/shorts(\/|$)/.test(location.pathname);
  }
  if (height && height.get && height.configurable) {
    Object.defineProperty(window, 'innerHeight', {
      configurable: true, enumerable: true, set: height.set,
      get: function () { return height.get.call(window) - (onShorts() && upright.matches ? 57 : 0); }
    });
  }

  // The site has a bar on every page but a video's and Shorts
  var wasShorts = false;
  function place() {
    var shorts = onShorts(), root = document.documentElement;
    if (!withBar && !shorts && !wasShorts) return;
    root.classList.toggle('look-watch', withBar && location.pathname === '/watch');
    root.classList.toggle('look-shorts', shorts);
    addBar();
    // Its own colors, light or dark, are the page's
    var bar = document.getElementById('look-bar');
    if (bar) bar.style.backgroundColor = shorts ? '#0f0f0f' : getComputedStyle(root).backgroundColor;
    if (shorts !== wasShorts) {
      wasShorts = shorts;
      window.dispatchEvent(new Event('resize'));
    }
    if (shorts) watchShorts(); else shortsWatcher.disconnect();
  }

  // Save is in the site's menu for a Short, and YouTube's app has it beside the video
  var BOOKMARK = 'M19 2H5a2 2 0 00-2 2v16.887';
  var shortsWatcher = new MutationObserver(addSave);
  function watchShorts() {
    var list = document.querySelector('shorts-carousel');
    if (list) shortsWatcher.observe(list, { childList: true, subtree: true });
    addSave();
  }
  function addSave() {
    document.querySelectorAll('reel-action-bar-view-model:not(:has(> .look-save))').forEach(function (column) {
      // Above Share, which is the last of them, and made like it
      var share = column.querySelector(':scope > button-view-model:last-of-type');
      if (!share || !share.querySelector('button svg')) return;
      var save = share.cloneNode(true), button = save.querySelector('button'), name = save.querySelector('label span[role="text"]');
      save.classList.add('look-save');
      save.querySelector('button svg').replaceWith(drawing('M6 3.5h12v17l-6-4.5-6 4.5z'));
      button.setAttribute('aria-label', 'Save to playlist');
      if (name) name.textContent = 'Save';
      button.addEventListener('click', function (event) {
        event.preventDefault();
        event.stopPropagation();
        openSave();
      });
      share.before(save);
    });
  }
  // Goes by the site's own menu. When its row for saving isn't known, the menu stays open to pick it from.
  function openSave() {
    var more = document.querySelectorAll('yt-top-bar-view-model .ytTopBarViewModelTrailingButtons button');
    if (!more.length) return;
    more[more.length - 1].click();
    var tries = 0, timer = setInterval(function () {
      var row = Array.from(document.querySelectorAll('yt-sheet-view-model yt-list-item-view-model')).find(function (item) {
        var icon = item.querySelector('path');
        return (icon && icon.getAttribute('d').indexOf(BOOKMARK) === 0) || item.textContent.trim() === 'Save to playlist';
      });
      if (row) (row.querySelector('button, a') || row).click();
      if (row || ++tries > 30) clearInterval(timer);
    }, 100);
  }
  matchMedia('(prefers-color-scheme: dark)').addEventListener('change', function () { setTimeout(place, 300); });
  function typing(event) {
    var at = event.type === 'focusin' ? event.target : null;
    document.documentElement.classList.toggle('look-typing', !!at && !!at.closest && !!at.closest('input, textarea, [contenteditable]'));
  }
  document.addEventListener('focusin', typing, true);
  document.addEventListener('focusout', typing, true);

  // A dialog that leads to YouTube's app and offers no way to sign in is only an ad for it
  function closeAd(box) {
    box.querySelectorAll('dialog').forEach(function (dialog) {
      if (!dialog.querySelector('a[href^="intent:"]') || dialog.querySelector('a[href*="ServiceLogin"], a[href*="signin"]')) return;
      var buttons = dialog.querySelectorAll('button');
      if (buttons.length === 1) buttons[0].click();
    });
  }
  var watched = null;
  function watchDialogs() {
    var box = document.getElementById('dialog-container');
    if (!box || box === watched) return;
    watched = box;
    closeAd(box);
    new MutationObserver(function () { closeAd(box); }).observe(box, { childList: true, subtree: true, attributes: true, attributeFilter: ['href'] });
  }

  function start() {
    addStyle();
    place();
    watchDialogs();
    new MutationObserver(function () { place(); watchDialogs(); }).observe(document.body, { childList: true });
    var title = document.querySelector('title');
    if (title) new MutationObserver(place).observe(title, { childList: true });
  }
  // Shorts that open first are laid out before the page is done, and their video stays where that put it
  function early() {
    addStyle();
    wasShorts = onShorts();
    document.documentElement.classList.toggle('look-shorts', wasShorts);
  }
  if (document.documentElement) early();
  else new MutationObserver(function (changes, watcher) {
    if (!document.documentElement) return;
    watcher.disconnect();
    early();
  }).observe(document, { childList: true });
  if (document.body) start(); else document.addEventListener('DOMContentLoaded', start, { once: true });
  ['state-navigateend', 'yt-navigate-finish', 'popstate'].forEach(function (name) { window.addEventListener(name, place, true); });

  if (!size) return;
  // YouTube keeps a chosen size for a year. This one isn't its to keep, so it goes when the switch does.
  var asking = false, setItem = Storage.prototype.setItem, asked = new WeakMap();
  Storage.prototype.setItem = function (key) {
    if (asking && key === 'yt-player-quality') return;
    return setItem.apply(this, arguments);
  };
  function ask(event) {
    var video = event.target;
    if (!(video instanceof HTMLVideoElement)) return;
    var player = video.closest('.html5-video-player');
    if (!player || !player.setPlaybackQualityRange) return;
    var id = '';
    try { id = player.getVideoData().video_id; } catch (e) {}
    // Once for each video, so a size picked by hand stays
    if (!id || asked.get(player) === id) return;
    asked.set(player, id);
    asking = true;
    try { player.setPlaybackQualityRange(size, size); } catch (e) {}
    asking = false;
  }
  ['loadstart', 'loadedmetadata', 'playing'].forEach(function (name) { document.addEventListener(name, ask, true); });
})();
"""
}
