package net.mangadot.scaffold.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/**
 * uBlock Origin's default public lists, plus AdGuard's for mobile ads, and Brave's scriptlet
 * resources, and uBlock Origin's scriptlets and redirect stand-ins. They are fetched from their
 * publishers and kept on the device, which leaves them under their own licenses (uBlock Origin's
 * being GPLv3) rather than shipped in the app.
 */
object FilterLists {

    private class FilterList(val fileName: String, val url: String, val trackers: Boolean = false, val trusted: Boolean = false)

    private val LISTS = listOf(
        FilterList("easylist.txt", "https://easylist.to/easylist/easylist.txt"),
        FilterList("easyprivacy.txt", "https://easylist.to/easylist/easyprivacy.txt", trackers = true),
        // uBlock Origin's own lists may use the scriptlets it marks as needing trust, as they can there
        FilterList("ublock.txt", "https://ublockorigin.github.io/uAssets/filters/filters.txt", trusted = true),
        FilterList("ublock-privacy.txt", "https://ublockorigin.github.io/uAssets/filters/privacy.txt", trackers = true, trusted = true),
        FilterList("ublock-badware.txt", "https://ublockorigin.github.io/uAssets/filters/badware.txt", trusted = true),
        FilterList("ublock-unbreak.txt", "https://ublockorigin.github.io/uAssets/filters/unbreak.txt", trusted = true),
        FilterList("ublock-quick-fixes.txt", "https://ublockorigin.github.io/uAssets/filters/quick-fixes.txt", trusted = true),
        FilterList("peter-lowe.txt", "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=adblockplus&showintro=1&mimetype=plaintext"),
        FilterList("adguard-mobile.txt", "https://filters.adtidy.org/extension/ublock/filters/11.txt")
    )

    // Brave's scriptlets that +js rules call on, under MPL-2.0
    private val RESOURCES = FilterList("resources.json", "https://raw.githubusercontent.com/brave/adblock-resources/master/dist/resources.json")

    /**
     * The scriptlets the lists' +js rules mostly call on, YouTube's among them: uBlock Origin's,
     * from its latest release. Any module exporting `builtinScriptlets` the same way can stand in.
     */
    const val SCRIPTLETS_SOURCE = "https://cdn.jsdelivr.net/gh/gorhill/uBlock/src/js/resources/scriptlets.js"
    private const val SCRIPTLETS_FILE = "scriptlets.json"

    /**
     * The harmless files $redirect rules hand pages in place of what they block: uBlock Origin's,
     * from the same release. Any module exporting the same map, beside a web_accessible_resources
     * folder holding the files it names, can stand in.
     */
    const val REDIRECTS_SOURCE = "https://cdn.jsdelivr.net/gh/gorhill/uBlock/src/js/redirect-resources.js"
    private const val REDIRECTS_FILE = "redirects.json"
    private val RESOURCE_FILES = listOf(RESOURCES.fileName, SCRIPTLETS_FILE, REDIRECTS_FILE)

    private const val PREFS_NAME = "scraffold_filter_lists"
    private const val KEY_UPDATED = "updated_at"
    private const val KEY_ATTEMPTED = "attempted_at"
    private const val KEY_ETAG_PREFIX = "etag_"
    private const val KEY_MODIFIED_PREFIX = "mod_"
    private val MAX_AGE_MS = TimeUnit.DAYS.toMillis(4)
    private val RETRY_AFTER_MS = TimeUnit.HOURS.toMillis(6)
    private const val MAX_LIST_BYTES = 20L * 1024 * 1024
    private const val MIN_LIST_LINES = 20

    data class UpdateResult(val reached: Int, val changed: Int)

    private enum class DownloadStatus { CHANGED, NOT_MODIFIED, FAILED }

    private fun folder(context: Context) = File(context.filesDir, "filters").apply { mkdirs() }
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun files(context: Context): List<File> {
        return LISTS.map { File(folder(context), it.fileName) }.filter { it.exists() }
    }

    /** The downloaded lists that are about tracking rather than ads, for telling the two apart. */
    fun trackerFiles(context: Context): List<File> {
        return LISTS.filter { it.trackers }.map { File(folder(context), it.fileName) }.filter { it.exists() }
    }

    fun trustedFiles(context: Context): List<File> {
        return LISTS.filter { it.trusted }.map { File(folder(context), it.fileName) }.filter { it.exists() }
    }

    /** Brave's resources, then the imported scriptlets and redirect stand-ins when there are any. */
    fun resources(context: Context): List<File> {
        return RESOURCE_FILES.map { File(folder(context), it) }.filter { it.exists() }
    }

    /** Keeps what [ScriptletImport] produced. Returns true if either file's content changed. */
    fun saveImport(context: Context, result: ScriptletImport.Result): Boolean {
        var changed = false
        result.scriptlets?.let { if (save(context, SCRIPTLETS_FILE, it)) changed = true }
        result.redirects?.let { if (save(context, REDIRECTS_FILE, it)) changed = true }
        return changed
    }

    private fun save(context: Context, fileName: String, json: String): Boolean {
        val target = File(folder(context), fileName)
        val bytes = json.toByteArray(Charsets.UTF_8)
        if (target.isFile && target.length() == bytes.size.toLong() && target.readBytes().contentEquals(bytes)) {
            return false
        }
        val partial = File(folder(context), "$fileName.part")
        partial.writeBytes(bytes)
        return if (partial.renameTo(target)) true else {
            partial.delete()
            false
        }
    }

    /** How many block lists there are to download. */
    val listCount: Int
        get() = LISTS.size

    /** How many of the block lists are on the phone. */
    fun downloadedCount(context: Context): Int = files(context).size

    fun lastUpdated(context: Context): Long = prefs(context).getLong(KEY_UPDATED, 0L)

    fun isDue(context: Context): Boolean {
        val now = System.currentTimeMillis()
        val stale = now - lastUpdated(context) > MAX_AGE_MS || files(context).size < LISTS.size || resources(context).size < RESOURCE_FILES.size
        return stale && now - prefs(context).getLong(KEY_ATTEMPTED, 0L) > RETRY_AFTER_MS
    }

    /** A list that fails keeps its last good copy. Uses ETag / Last-Modified to skip unchanged lists. */
    suspend fun update(context: Context): UpdateResult = withContext(Dispatchers.IO) {
        val prefs = prefs(context)
        prefs.edit().putLong(KEY_ATTEMPTED, System.currentTimeMillis()).apply()
        val client = HttpClients.shared.newBuilder().callTimeout(90, TimeUnit.SECONDS).build()
        var reached = 0
        var changed = 0
        for (list in LISTS + RESOURCES) {
            when (download(client, prefs, list, folder(context))) {
                DownloadStatus.CHANGED -> {
                    reached++
                    changed++
                }
                DownloadStatus.NOT_MODIFIED -> reached++
                DownloadStatus.FAILED -> {}
            }
        }
        if (reached > 0) prefs.edit().putLong(KEY_UPDATED, System.currentTimeMillis()).apply()
        UpdateResult(reached = reached, changed = changed)
    }

    private fun download(
        client: OkHttpClient,
        prefs: android.content.SharedPreferences,
        list: FilterList,
        folder: File
    ): DownloadStatus {
        val target = File(folder, list.fileName)
        val partial = File(folder, list.fileName + ".part")
        return try {
            val req = Request.Builder().url(list.url)
            if (target.isFile && target.length() > 0L) {
                prefs.getString(KEY_ETAG_PREFIX + list.fileName, null)?.let { req.header("If-None-Match", it) }
                prefs.getString(KEY_MODIFIED_PREFIX + list.fileName, null)?.let { req.header("If-Modified-Since", it) }
            }
            var newEtag: String? = null
            var newModified: String? = null
            var notModified = false
            client.newCall(req.build()).execute().use { response ->
                if (response.code == 304 && target.isFile && target.length() > 0L) {
                    notModified = true
                    return@use
                }
                val body = response.body
                if (!response.isSuccessful || body == null) throw IOException("HTTP ${response.code}")
                if (body.contentLength() > MAX_LIST_BYTES) throw IOException("Too large")
                newEtag = response.header("ETag")
                newModified = response.header("Last-Modified")
                partial.outputStream().use { out ->
                    copyBounded(body.byteStream(), out, MAX_LIST_BYTES)
                }
            }
            if (notModified) return DownloadStatus.NOT_MODIFIED
            // An error page served with a success code must not replace a good list
            if (list === RESOURCES) {
                val start = partial.bufferedReader().use { reader -> CharArray(64).let { String(it, 0, maxOf(reader.read(it), 0)) } }
                if (!start.trimStart().startsWith("[{")) throw IOException("Not a resource list")
            } else {
                val lines = partial.useLines { it.take(MIN_LIST_LINES).toList() }
                if (lines.size < MIN_LIST_LINES || lines.any { it.contains("<html", ignoreCase = true) }) throw IOException("Not a filter list")
            }
            if (!partial.renameTo(target)) throw IOException("Couldn't save")
            prefs.edit().apply {
                if (newEtag != null) putString(KEY_ETAG_PREFIX + list.fileName, newEtag) else remove(KEY_ETAG_PREFIX + list.fileName)
                if (newModified != null) putString(KEY_MODIFIED_PREFIX + list.fileName, newModified) else remove(KEY_MODIFIED_PREFIX + list.fileName)
            }.apply()
            DownloadStatus.CHANGED
        } catch (e: IOException) {
            DownloadStatus.FAILED
        } finally {
            partial.delete()
        }
    }

    private fun copyBounded(input: InputStream, output: OutputStream, maxBytes: Long) {
        val buffer = ByteArray(8192)
        var total = 0L
        input.use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) throw IOException("Too large")
                output.write(buffer, 0, read)
            }
        }
    }
}
