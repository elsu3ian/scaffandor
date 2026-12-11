package net.mangadot.scaffold.engine

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import androidx.appcompat.app.AlertDialog
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import net.mangadot.scaffold.data.db.AppDatabase
import net.mangadot.scaffold.data.db.entity.DownloadEntity
import net.mangadot.scaffold.ui.downloads.DownloadFiles
import net.mangadot.scaffold.ui.theme.showCosmic
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Saves files a page makes itself, straight to Downloads. Two ways in:
 *
 * - A blob: or data: link, which only exists inside the page, so the download manager can't fetch
 *   it. The page reads the file out and hands it over in pieces.
 * - The save picker desktop Chrome has, which sites that put a file together (a video joined from
 *   its stream, say) write to piece by piece as it arrives. Android's WebView lacks it, so this
 *   stands in, with Downloads for the place picked. Nothing has to fit in the page's own storage first.
 */
class PageFiles private constructor(
    private val webView: DeckWebView,
    private val token: String,
    private val event: String,
    private val pickEvent: String
) {

    private class Asked(val contentDisposition: String?, val mimeType: String?, val site: String, val appId: String?)

    /**
     * Where the file goes: a Downloads entry from Android 10, a file in the Downloads folder before.
     * Pieces may land anywhere in it, as the save picker allows. [done] gives the name it ended up with.
     */
    private class Target(
        val name: String,
        val location: String,
        val channel: FileChannel,
        val closeAll: () -> Unit,
        val done: (Boolean) -> String
    )

    private class Saving(val target: Target, val mimeType: String, val row: Long) {
        /** The end of the furthest piece, which is the file's size so far. */
        var written = 0L
        var lastProgressAt = 0L
        var closed = false
    }

    private val appContext: Context = webView.context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val downloads = AppDatabase.getInstance(appContext).downloadDao()
    private val asked = ConcurrentHashMap<String, Asked>()
    private val saving = ConcurrentHashMap<String, Saving>()
    private val releaseScreenOnStall = Runnable { webView.keepScreenOn = false }

    fun save(context: Context, url: String, contentDisposition: String?, mimeType: String?) {
        if (!WebDownloads.canWrite(context)) return
        // The page's address can only be read here, on the main thread
        asked[url] = Asked(contentDisposition, mimeType, WebDownloads.siteOf(webView.url).orEmpty(), webView.appId)
        webView.evaluateJavascript(
            "window.dispatchEvent(new CustomEvent(${JSONObject.quote(event)},{detail:${JSONObject.quote(url)}}))",
            null
        )
    }

    /** A new page: whatever the last one was still writing won't be finished, so it goes. */
    fun pageStarted() {
        saving.keys.toList().forEach { end(it, false, quietly = true) }
    }

    private fun authorized(given: String?): Boolean {
        if (given.isNullOrEmpty()) return false
        return MessageDigest.isEqual(given.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8))
    }

    private fun hostActivity(): Activity? {
        var current: Context? = webView.context
        while (current is ContextWrapper && current !is Activity) current = current.baseContext
        val activity = current as? Activity ?: return null
        return activity.takeIf { !it.isFinishing && !it.isDestroyed }
    }

    private fun deliverPick(reqId: Int, id: String, name: String) {
        val detail = JSONObject()
            .put("reqId", reqId)
            .put("id", id)
            .put("name", name)
            .toString()
        webView.evaluateJavascript(
            "window.dispatchEvent(new CustomEvent(${JSONObject.quote(pickEvent)},{detail:$detail}))",
            null
        )
    }

    // Called from the page, on WebView's own thread for it, so writing to storage here keeps the screen free
    private inner class Bridge {

        /** A blob: or data: link the person clicked. */
        @JavascriptInterface
        fun begin(token: String, url: String, name: String, type: String, size: Double): String {
            if (!authorized(token) || saving.size >= MAX_ACTIVE_SAVES) return ""
            // Only a file the person started downloading, never one a page asks to save by itself
            val request = asked.remove(url) ?: return ""
            val safeSize = if (size.isFinite() && size >= 0.0) size.toLong().coerceAtMost(MAX_FILE_BYTES) else 0L
            return start(
                fileName(name, type, url, request), type.ifEmpty { request.mimeType.orEmpty() },
                request.site, request.appId, safeSize
            )
        }

        /**
         * The save picker, from a page at [page]. Asks the user to confirm before creating a file
         * in Downloads, then resolves the page's promise asynchronously without blocking WebView.
         */
        @JavascriptInterface
        fun requestPick(token: String, reqId: Int, page: String, name: String, type: String) {
            if (!authorized(token) || reqId <= 0) return
            if (saving.size >= MAX_ACTIVE_SAVES || !WebDownloads.canWrite(webView.context)) {
                main.post { deliverPick(reqId, "", "") }
                return
            }
            val request = Asked(null, type, WebDownloads.siteOf(page).orEmpty(), webView.appId)
            val safeName = fileName(name, type, page, request)
            val siteLabel = request.site.ifEmpty { "This page" }
            main.post {
                val activity = hostActivity()
                if (activity == null) {
                    deliverPick(reqId, "", "")
                    return@post
                }
                var settled = false
                fun reject() {
                    if (settled) return
                    settled = true
                    deliverPick(reqId, "", "")
                }
                AlertDialog.Builder(activity)
                    .setTitle("Save file?")
                    .setMessage("$siteLabel wants to save \"$safeName\" to Downloads.")
                    .setNegativeButton("Cancel") { _, _ -> reject() }
                    .setPositiveButton("Save") { _, _ ->
                        if (settled) return@setPositiveButton
                        settled = true
                        ioExecutor.execute {
                            val id = if (saving.size < MAX_ACTIVE_SAVES) {
                                start(safeName, type, request.site, request.appId, 0)
                            } else {
                                ""
                            }
                            main.post { deliverPick(reqId, id, safeName) }
                        }
                    }
                    .setOnCancelListener { reject() }
                    .setOnDismissListener { reject() }
                    .showCosmic()
            }
        }

        /** A piece at [position], or after the last one when it's negative. */
        @JavascriptInterface
        fun write(token: String, id: String, position: Double, base64: String): Boolean {
            if (!authorized(token) || !position.isFinite() || base64.length > MAX_CHUNK_BASE64) return false
            val file = saving[id] ?: return false
            return try {
                val bytes = Base64.decode(base64, Base64.DEFAULT)
                synchronized(file) {
                    if (file.closed) return false
                    val offset = if (position < 0) file.written else position.toLong()
                    if (offset < 0L || offset > MAX_FILE_BYTES - bytes.size) {
                        end(id, false)
                        return false
                    }
                    val channel = file.target.channel
                    val buffer = ByteBuffer.wrap(bytes)
                    var cursor = offset
                    while (buffer.hasRemaining()) cursor += channel.write(buffer, cursor)
                    if (cursor > file.written) {
                        file.written = cursor
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - file.lastProgressAt >= PROGRESS_INTERVAL_MS) {
                            file.lastProgressAt = now
                            downloads.progress(file.row, file.written)
                        }
                    }
                }
                touchScreenOn()
                true
            } catch (e: Exception) {
                end(id, false)
                false
            }
        }

        @JavascriptInterface
        fun truncate(token: String, id: String, size: Double): Boolean {
            if (!authorized(token) || !size.isFinite() || size < 0.0 || size > MAX_FILE_BYTES.toDouble()) return false
            val file = saving[id] ?: return false
            return runCatching {
                val targetSize = size.toLong()
                synchronized(file) {
                    if (file.closed) return false
                    file.target.channel.truncate(targetSize)
                    file.written = minOf(file.written, targetSize)
                }
            }.isSuccess
        }

        @JavascriptInterface
        fun end(token: String, id: String, ok: Boolean) {
            if (!authorized(token)) return
            this@PageFiles.end(id, ok)
        }

        @JavascriptInterface
        fun failed(token: String, url: String) {
            if (!authorized(token)) return
            if (asked.remove(url) != null) notice("This file can't be saved, the page no longer has it")
        }
    }

    private fun start(fileName: String, type: String, site: String, appId: String?, size: Long): String {
        val mime = mimeOf(fileName, type)
        val target = try {
            open(fileName, mime)
        } catch (e: Exception) {
            null
        }
        if (target == null) {
            notice("Couldn't save $fileName")
            return ""
        }
        val row = downloads.insert(
            DownloadEntity(
                name = target.name, mimeType = mime, site = site, url = "", appId = appId,
                fileUri = target.location, size = size.coerceAtLeast(0)
            )
        )
        DownloadFiles.writing += row
        val id = UUID.randomUUID().toString()
        saving[id] = Saving(target, mime, row)
        main.post {
            keepScreenOn()
            WebDownloads.started(webView, target.name)
        }
        return id
    }

    private fun end(id: String, ok: Boolean, quietly: Boolean = false) {
        val file = saving.remove(id) ?: return
        // Room and MediaStore I/O must never run on the main thread (pageStarted/destroy arrive there)
        ioExecutor.execute {
            val saved: Boolean
            val written: Long
            synchronized(file) {
                file.closed = true
                saved = ok && runCatching { file.target.channel.force(true) }.isSuccess
                written = file.written
                runCatching { file.target.closeAll() }
            }
            val name = runCatching { file.target.done(saved) }.getOrDefault(file.target.name)
            runCatching {
                downloads.finish(
                    file.row,
                    if (saved) DownloadEntity.DONE else DownloadEntity.FAILED,
                    written,
                    if (saved) file.target.location else null,
                    name
                )
            }
            DownloadFiles.writing -= file.row
            main.post {
                keepScreenOn()
                when {
                    saved -> WebDownloads.saved(webView, name) {
                        DownloadFiles.open(webView.context, Uri.parse(file.target.location), file.mimeType)
                    }
                    !quietly -> WebDownloads.notice(webView, "Couldn't save $name")
                }
            }
        }
    }

    /** Keeps the screen awake while chunks are actively arriving, releasing after a stall timeout. */
    private fun keepScreenOn() {
        main.removeCallbacks(releaseScreenOnStall)
        val active = saving.isNotEmpty()
        webView.keepScreenOn = active
        if (active) main.postDelayed(releaseScreenOnStall, STALL_TIMEOUT_MS)
    }

    private fun touchScreenOn() {
        main.post { keepScreenOn() }
    }

    /** The name the page gave the file, else one from the download itself, with an extension that fits. */
    private fun fileName(given: String, type: String, url: String, request: Asked): String {
        val mime = type.ifEmpty { request.mimeType.orEmpty() }
        var name = given.substringAfterLast('/').substringAfterLast('\\').trim()
        if (name.isEmpty() && request.contentDisposition != null) {
            name = URLUtil.guessFileName(url, request.contentDisposition, mime)
        }
        name = name.replace("..", "_").replace(Regex("[\\u0000-\\u001f\"*:<>?|/\\\\]"), "_").trimStart('.').trim().take(MAX_NAME)
        if (name.isEmpty()) name = "download"
        if (!name.contains('.')) {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { name += ".$it" }
        }
        return name
    }

    private fun mimeOf(name: String, type: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: type.ifEmpty { "application/octet-stream" }

    private fun open(name: String, mime: String): Target =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) openInMediaStore(name, mime) else openInFolder(name, mime)

    @SuppressLint("NewApi")
    private fun openInMediaStore(name: String, mime: String): Target {
        val resolver = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            // Hidden from other apps until the whole file is there
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("No place in Downloads")
        val descriptor = resolver.openFileDescriptor(uri, "rw") ?: run {
            resolver.delete(uri, null, null)
            error("Downloads can't be written")
        }
        val stream = ParcelFileDescriptor.AutoCloseOutputStream(descriptor)
        return Target(name, uri.toString(), stream.channel, { stream.close() }) { ok ->
            if (ok) {
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                // A name already taken in Downloads gets a number added once the file is finished
                resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: name
            } else {
                resolver.delete(uri, null, null)
                name
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun openInFolder(name: String, mime: String): Target {
        val folder = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        folder.mkdirs()
        val base = name.substringBeforeLast('.', name)
        val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var file = File(folder, name)
        var copy = 1
        while (file.exists()) file = File(folder, "$base (${copy++})$extension")
        val access = RandomAccessFile(file, "rw")
        return Target(file.name, Uri.fromFile(file).toString(), access.channel, { access.close() }) { ok ->
            if (ok) MediaScannerConnection.scanFile(appContext, arrayOf(file.path), arrayOf(mime), null) else file.delete()
            file.name
        }
    }

    private fun notice(text: String) = main.post { WebDownloads.notice(webView, text) }

    companion object {
        private const val MAX_NAME = 120
        private const val MAX_ACTIVE_SAVES = 4
        private const val MAX_FILE_BYTES = 4L * 1024L * 1024L * 1024L
        private const val MAX_CHUNK_BASE64 = 4 * 1024 * 1024
        private const val PROGRESS_INTERVAL_MS = 1000L
        private const val STALL_TIMEOUT_MS = 60_000L
        private val ioExecutor = Executors.newSingleThreadExecutor()

        /** Call after [AppProfiles.attach], which an added interface or script would block. */
        @SuppressLint("RequiresFeature", "JavascriptInterface")
        fun attach(webView: DeckWebView): PageFiles? {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return null
            // Random names plus a closed-over secret token so page scripts cannot invoke the bridge directly
            val name = "_" + (1..12).map { ('a'..'z').random() }.joinToString("")
            val event = "_" + (1..12).map { ('a'..'z').random() }.joinToString("")
            val pickEvent = "_" + (1..12).map { ('a'..'z').random() }.joinToString("")
            val token = UUID.randomUUID().toString()
            val files = PageFiles(webView, token, event, pickEvent)
            webView.addJavascriptInterface(files.Bridge(), name)
            WebViewCompat.addDocumentStartJavaScript(webView, script(name, token, event, pickEvent), setOf("*"))
            return files
        }

        private fun script(name: String, token: String, event: String, pickEvent: String) = """
(function () {
  var host = (location.hostname || '').toLowerCase();
  var path = location.pathname || '';
  if (host === 'challenges.cloudflare.com' || host.endsWith('.challenges.cloudflare.com') ||
      path.indexOf('/cdn-cgi/challenge-platform/') === 0 || path.indexOf('/cdn-cgi/turnstile/') === 0) return;
  var bridge = window[${JSONObject.quote(name)}];
  if (!bridge) return;
  try { delete window[${JSONObject.quote(name)}]; } catch (e) {}
  var token = ${JSONObject.quote(token)};
  var STEP = 2097152, KEEP = 60000, NAMES = 50, MAX_MADE = 20;
  var made = new Map(), names = new Map(), picks = new Map();
  var pickSeq = 0;

  // A page often lets go of the link as soon as it's clicked, before the file can be read through it.
  // Bounded so pages that never revoke object URLs cannot pin large Blobs in blob_storage forever.
  var create = URL.createObjectURL, revoke = URL.revokeObjectURL;
  URL.createObjectURL = function (thing) {
    var url = create.apply(this, arguments);
    if (thing instanceof Blob) {
      made.delete(url);
      made.set(url, thing);
      if (made.size > MAX_MADE) made.delete(made.keys().next().value);
    }
    return url;
  };
  URL.revokeObjectURL = function (url) {
    if (made.has(url)) setTimeout(function () { made.delete(url); }, KEEP);
    return revoke.apply(this, arguments);
  };
  addEventListener('pagehide', function () { made.clear(); });

  // The name a page gives a download lives on its link, which the download itself doesn't carry
  function remember(a) {
    try {
      var href = a.href;
      if (typeof href !== 'string' || !a.hasAttribute('download') || !/^(blob|data):/i.test(href)) return;
      names.delete(href);
      names.set(href, a.getAttribute('download'));
      if (names.size > NAMES) names.delete(names.keys().next().value);
    } catch (e) {}
  }
  addEventListener('click', function (e) {
    var a = e.target && e.target.closest ? e.target.closest('a') : null;
    if (a) remember(a);
  }, true);
  var click = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function () {
    remember(this);
    return click.apply(this, arguments);
  };

  function read(part) {
    return new Promise(function (done, fail) {
      var reader = new FileReader();
      reader.onload = function () { done(reader.result); };
      reader.onerror = function () { fail(reader.error); };
      reader.readAsDataURL(part);
    });
  }

  // Hands a file over in pieces small enough for the bridge, starting at [at], or after the last piece when it's -1
  async function send(id, blob, at) {
    for (var offset = 0; offset < blob.size; offset += STEP) {
      var text = await read(blob.slice(offset, offset + STEP));
      if (!bridge.write(token, id, at < 0 ? -1 : at + offset, text.slice(text.indexOf(',') + 1))) {
        throw new DOMException('The file could not be written.', 'InvalidStateError');
      }
    }
  }

  addEventListener(${JSONObject.quote(event)}, function (e) {
    var url = e.detail;
    if (typeof url !== 'string') return;
    (async function () {
      var id = '';
      try {
        var blob = made.get(url) || await (await fetch(url)).blob();
        id = bridge.begin(token, url, names.get(url) || '', blob.type || '', blob.size);
        if (!id) return;
        await send(id, blob, 0);
        bridge.end(token, id, true);
      } catch (err) {
        if (id) bridge.end(token, id, false); else bridge.failed(token, url);
      }
    })();
  });

  // Desktop Chrome's save picker, which sites that put a file together write to as it comes in.
  // Newer WebViews have one of their own, but inside an app it has nowhere to save and answers
  // as if the person cancelled, so this one always takes its place (top-level secure contexts only).
  if (window.top !== window || !window.isSecureContext || !window.WritableStream) return;

  function asBlob(data) {
    if (data instanceof Blob) return data;
    if (data === undefined || data === null) throw new TypeError('Nothing to write.');
    return new Blob([data]);
  }

  function writable(id) {
    var at = 0, queue = Promise.resolve();
    function apply(chunk) {
      if (chunk && typeof chunk === 'object' && !(chunk instanceof Blob) && !(chunk instanceof ArrayBuffer) &&
          !ArrayBuffer.isView(chunk) && typeof chunk.type === 'string') {
        if (chunk.type === 'seek') { at = Number(chunk.position) || 0; return Promise.resolve(); }
        if (chunk.type === 'truncate') {
          var size = Number(chunk.size) || 0;
          if (!bridge.truncate(token, id, size)) return Promise.reject(new DOMException('The file could not be written.', 'InvalidStateError'));
          if (at > size) at = size;
          return Promise.resolve();
        }
        if (chunk.position !== undefined && chunk.position !== null) at = Number(chunk.position) || 0;
        chunk = chunk.data;
      }
      var blob = asBlob(chunk), start = at;
      at = start + blob.size;
      return send(id, blob, start);
    }
    function queued(work) {
      var next = queue.then(work);
      queue = next.catch(function () {});
      return next;
    }
    var stream = new WritableStream({
      write: function (chunk) { return queued(function () { return apply(chunk); }); },
      close: function () { return queued(function () { bridge.end(token, id, true); }); },
      abort: function () { bridge.end(token, id, false); }
    });
    stream.write = function (chunk) { return queued(function () { return apply(chunk); }); };
    stream.seek = function (position) { return stream.write({ type: 'seek', position: position }); };
    stream.truncate = function (size) { return stream.write({ type: 'truncate', size: size }); };
    stream.close = function () { return queued(function () { bridge.end(token, id, true); }); };
    stream.abort = function () { bridge.end(token, id, false); return Promise.resolve(); };
    return stream;
  }

  function fileHandle(id, name, type) {
    var handle = {
      kind: 'file',
      name: name,
      getFile: function () { return Promise.resolve(new File([], name, { type: type })); },
      createWritable: function () { return Promise.resolve(writable(id)); },
      remove: function () { bridge.end(token, id, false); return Promise.resolve(); },
      isSameEntry: function (other) { return Promise.resolve(other === handle); },
      queryPermission: function () { return Promise.resolve('granted'); },
      requestPermission: function () { return Promise.resolve('granted'); }
    };
    return handle;
  }

  addEventListener(${JSONObject.quote(pickEvent)}, function (e) {
    var detail = e.detail;
    if (!detail || typeof detail.reqId !== 'number') return;
    var entry = picks.get(detail.reqId);
    if (!entry) return;
    picks.delete(detail.reqId);
    if (!detail.id) {
      entry.fail(new DOMException('The user aborted a request.', 'AbortError'));
      return;
    }
    entry.done(fileHandle(detail.id, detail.name || entry.name, entry.type));
  });

  window.showSaveFilePicker = function showSaveFilePicker(options) {
    return new Promise(function (done, fail) {
      // As in Chrome, only right after a tap, so no page saves files nobody asked for
      if (!navigator.userActivation || !navigator.userActivation.isActive) {
        fail(new DOMException('Must be handling a user gesture to show a file picker.', 'SecurityError'));
        return;
      }
      var name = options && options.suggestedName ? String(options.suggestedName) : '';
      var type = '';
      try { type = Object.keys(options.types[0].accept)[0] || ''; } catch (e) {}
      var reqId = ++pickSeq;
      picks.set(reqId, { done: done, fail: fail, name: name, type: type });
      bridge.requestPick(token, reqId, location.href, name, type);
    });
  };
})();
"""
    }
}
