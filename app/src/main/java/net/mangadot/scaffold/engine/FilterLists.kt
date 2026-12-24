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
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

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
    // Without the scriptlets, ads inside videos on YouTube and the like get through, so those are tried for sooner
    private val RETRY_MISSING_MS = TimeUnit.MINUTES.toMillis(15)
    private const val MAX_LIST_BYTES = 20L * 1024 * 1024
    private const val MIN_LIST_LINES = 20

    data class UpdateResult(val reached: Int, val changed: Int)

    private enum class DownloadStatus { CHANGED, NOT_MODIFIED, FAILED }

    private fun folder(context: Context) = File(context.filesDir, "filters").apply { mkdirs() }
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun storedFile(folder: File, fileName: String): File? {
        val gz = File(folder, "$fileName.gz")
        if (gz.isFile) return gz
        val plain = File(folder, fileName)
        return if (plain.isFile) plain else null
    }

    fun files(context: Context): List<File> {
        val dir = folder(context)
        return LISTS.mapNotNull { storedFile(dir, it.fileName) }
    }

    /** The downloaded lists that are about tracking rather than ads, for telling the two apart. */
    fun trackerFiles(context: Context): List<File> {
        val dir = folder(context)
        return LISTS.filter { it.trackers }.mapNotNull { storedFile(dir, it.fileName) }
    }

    fun trustedFiles(context: Context): List<File> {
        val dir = folder(context)
        return LISTS.filter { it.trusted }.mapNotNull { storedFile(dir, it.fileName) }
    }

    /** Brave's resources, then the imported scriptlets and redirect stand-ins when there are any. */
    fun resources(context: Context): List<File> {
        val dir = folder(context)
        return RESOURCE_FILES.mapNotNull { storedFile(dir, it) }
    }

    /** Losslessly compresses legacy plain-text filter/resource files on disk to .gz copies. */
    fun compressLegacyFiles(context: Context) {
        val dir = folder(context)
        val allNames = LISTS.map { it.fileName } + RESOURCE_FILES
        for (name in allNames) {
            val plain = File(dir, name)
            if (!plain.isFile) continue
            val gz = File(dir, "$name.gz")
            if (gz.isFile) {
                plain.delete()
                continue
            }
            val partial = File(dir, "$name.gz.part")
            try {
                compressFileToGzip(plain, partial)
                if (partial.renameTo(gz)) plain.delete() else partial.delete()
            } catch (_: IOException) {
                partial.delete()
            }
        }
    }

    /** Keeps what [ScriptletImport] produced. Returns true if either file's content changed. */
    fun saveImport(context: Context, result: ScriptletImport.Result): Boolean {
        var changed = false
        result.scriptlets?.let { if (save(context, SCRIPTLETS_FILE, it)) changed = true }
        result.redirects?.let { if (save(context, REDIRECTS_FILE, it)) changed = true }
        return changed
    }

    private fun save(context: Context, fileName: String, json: String): Boolean {
        val dir = folder(context)
        val gzTarget = File(dir, "$fileName.gz")
        val plainLegacy = File(dir, fileName)
        val bytes = json.toByteArray(Charsets.UTF_8)
        val existing = storedFile(dir, fileName)?.let { runCatching { readAutoBytes(it) }.getOrNull() }
        if (existing != null && existing.contentEquals(bytes) && gzTarget.isFile) {
            return false
        }
        val partial = File(dir, "$fileName.gz.part")
        return try {
            GZIPOutputStream(partial.outputStream().buffered()).use { it.write(bytes) }
            if (partial.renameTo(gzTarget)) {
                plainLegacy.delete()
                existing == null || !existing.contentEquals(bytes)
            } else {
                partial.delete()
                false
            }
        } catch (_: IOException) {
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
        val missing = files(context).size < LISTS.size || resources(context).size < RESOURCE_FILES.size
        val stale = missing || now - lastUpdated(context) > MAX_AGE_MS
        return stale && now - prefs(context).getLong(KEY_ATTEMPTED, 0L) > if (missing) RETRY_MISSING_MS else RETRY_AFTER_MS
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
        val targetGz = File(folder, "${list.fileName}.gz")
        val legacyPlain = File(folder, list.fileName)
        val hasLocal = (targetGz.isFile && targetGz.length() > 0L) || (legacyPlain.isFile && legacyPlain.length() > 0L)
        val partial = File(folder, list.fileName + ".part")
        val gzPart = File(folder, list.fileName + ".gz.part")
        return try {
            val req = Request.Builder().url(list.url)
            if (hasLocal) {
                prefs.getString(KEY_ETAG_PREFIX + list.fileName, null)?.let { req.header("If-None-Match", it) }
                prefs.getString(KEY_MODIFIED_PREFIX + list.fileName, null)?.let { req.header("If-Modified-Since", it) }
            }
            var newEtag: String? = null
            var newModified: String? = null
            var notModified = false
            client.newCall(req.build()).execute().use { response ->
                if (response.code == 304 && hasLocal) {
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
            compressFileToGzip(partial, gzPart)
            if (!gzPart.renameTo(targetGz)) throw IOException("Couldn't save")
            legacyPlain.delete()
            prefs.edit().apply {
                if (newEtag != null) putString(KEY_ETAG_PREFIX + list.fileName, newEtag) else remove(KEY_ETAG_PREFIX + list.fileName)
                if (newModified != null) putString(KEY_MODIFIED_PREFIX + list.fileName, newModified) else remove(KEY_MODIFIED_PREFIX + list.fileName)
            }.apply()
            DownloadStatus.CHANGED
        } catch (e: IOException) {
            DownloadStatus.FAILED
        } finally {
            partial.delete()
            gzPart.delete()
        }
    }

    internal fun compressFileToGzip(source: File, dest: File) {
        source.inputStream().buffered().use { input ->
            GZIPOutputStream(dest.outputStream().buffered()).use { out ->
                input.copyTo(out, 8192)
            }
        }
    }

    internal fun readAutoBytes(file: File): ByteArray {
        val raw = file.readBytes()
        if (raw.size >= 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) {
            return GZIPInputStream(raw.inputStream()).use { it.readBytes() }
        }
        return raw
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
