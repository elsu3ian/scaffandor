package net.mangadot.scaffold.engine.userscript

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.mangadot.scaffold.data.db.entity.ScriptEntity
import net.mangadot.scaffold.data.repository.ScriptRepository
import net.mangadot.scaffold.engine.HttpClients
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Saving, installing and updating scripts, including their @require and @resource files. */
object ScriptInstaller {

    // Android can't read back a row over 2 MB, which would break the whole table's queries
    private const val MAX_SCRIPT_BYTES = 1_500_000
    // Stored as UTF-8, so this many characters always stays well under that limit
    private const val MAX_INLINE_VALUE_CHARS = 256 * 1024
    internal const val MAX_VALUE_BYTES = 4 * 1024 * 1024
    internal const val MAX_SCRIPT_STORAGE_BYTES = 16L * 1024 * 1024
    private const val VALUE_FILE_PREFIX = "value_"
    // Stored values are JSON, which can't start with a control character
    private const val VALUE_IN_FILE = "\u0001scraffold-value-in-file"

    private const val MAX_DEPENDENCY_BYTES = 10L * 1024 * 1024
    private const val UPDATE_PREFS = "scraffold_script_updates"
    private const val KEY_LAST_AUTO_CHECK = "last_auto_check"
    private const val AUTO_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

    data class PermissionDiff(
        val addedGrants: List<String>,
        val addedConnects: List<String>,
        val widenedConnectToAll: Boolean
    ) {
        val requiresApproval: Boolean
            get() = addedGrants.isNotEmpty() || addedConnects.isNotEmpty() || widenedConnectToAll
    }

    sealed class UpdateResult {
        data class Updated(val version: String) : UpdateResult()
        data class NeedsApproval(val version: String, val code: String, val diff: PermissionDiff) : UpdateResult()
        object UpToDate : UpdateResult()
        object NoUpdateUrl : UpdateResult()
    }

    internal fun isSafeUpdateUrl(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.scheme == "https"
    }

    internal fun permissionDiff(current: UserscriptMeta, candidate: UserscriptMeta): PermissionDiff {
        val oldGrants = current.grants.toSet()
        val addedGrants = candidate.grants
            .filter { it != "none" && it !in oldGrants }
            .distinct()

        val oldConnects = current.connects.map { it.lowercase() }.toSet()
        val newConnects = candidate.connects.map { it.lowercase() }.toSet()
        val hadRestriction = oldConnects.isNotEmpty() && "*" !in oldConnects
        val widenedToAll = hadRestriction && (newConnects.isEmpty() || "*" in newConnects)
        val addedConnects = if (widenedToAll) {
            emptyList()
        } else if (oldConnects.isEmpty() || "*" in oldConnects) {
            emptyList()
        } else {
            candidate.connects.filter { it.lowercase() !in oldConnects }.distinct()
        }
        return PermissionDiff(addedGrants, addedConnects, widenedToAll)
    }

    fun isAutoCheckDue(context: Context): Boolean {
        val last = context.applicationContext
            .getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_AUTO_CHECK, 0L)
        return System.currentTimeMillis() - last >= AUTO_CHECK_INTERVAL_MS
    }

    fun markAutoChecked(context: Context) {
        context.applicationContext
            .getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_AUTO_CHECK, System.currentTimeMillis())
            .apply()
    }

    suspend fun fetchText(url: String): String = String(fetchBytes(url), Charsets.UTF_8)

    private suspend fun fetchBytes(url: String): ByteArray = withContext(Dispatchers.IO) {
        HttpClients.shared.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} for $url")
            response.body?.let { HttpClients.readBoundedBytes(it, MAX_DEPENDENCY_BYTES) } ?: ByteArray(0)
        }
    }

    /**
     * Stores [code] under [existing]'s identity when given. Throws if a @require or @resource
     * can't be downloaded, because the script would break at runtime without it.
     */
    suspend fun save(
        context: Context,
        repository: ScriptRepository,
        rawCode: String,
        existing: ScriptEntity? = null,
        sourceUrl: String? = existing?.sourceUrl,
        fallbackName: String = "Untitled Script"
    ): ScriptEntity {
        val code = rawCode.replace("\r\n", "\n")
        if (!fitsInDatabase(code)) {
            throw IOException("script is over 1.5 MB; move large libraries to @require")
        }
        val meta = UserscriptMeta.parse(code)
        val base = existing ?: ScriptEntity(name = "", code = "", matchPattern = "")
        val script = base.copy(
            name = meta.name.ifEmpty { fallbackName },
            code = code,
            matchPattern = (meta.matches + meta.includes).joinToString(" "),
            runAt = meta.runAt,
            sourceUrl = sourceUrl,
            updatedAt = System.currentTimeMillis()
        )
        downloadDependencies(context, script.id, meta)
        repository.insertScript(script)
        return script
    }

    suspend fun delete(context: Context, repository: ScriptRepository, id: String) {
        repository.deleteScriptById(id)
        repository.clearScriptStorage(id)
        withContext(Dispatchers.IO) { scriptDir(context, id).deleteRecursively() }
    }

    fun fitsInDatabase(text: String) = text.toByteArray().size <= MAX_SCRIPT_BYTES

    /** Everything stored beside a script, for backups. */
    fun scriptFiles(context: Context, id: String): List<File> {
        return scriptDir(context, id).listFiles { file -> file.isFile }?.toList().orEmpty()
    }

    fun writeScriptFile(context: Context, id: String, name: String, bytes: ByteArray) {
        val dir = scriptDir(context, id)
        dir.mkdirs()
        File(dir, name).writeBytes(bytes)
    }

    /** Saves a GM value, keeping large ones in a file beside the script within per-script quotas. */
    suspend fun storeValue(context: Context, repository: ScriptRepository, id: String, key: String, value: String): Boolean {
        val valueBytes = value.toByteArray(Charsets.UTF_8).size
        val file = valueFile(context, id, key)
        val otherBytes = withContext(Dispatchers.IO) {
            valueFiles(context, id).filter { it.name != file.name }.sumOf { it.length() }
        }
        if (!fitsInValueQuota(valueBytes, otherBytes)) {
            return false
        }
        if (value.length > MAX_INLINE_VALUE_CHARS) {
            withContext(Dispatchers.IO) {
                file.parentFile?.mkdirs()
                // Replaced in one step, so a crash mid-write can't leave half a value
                val partial = File(file.path + ".tmp")
                partial.writeText(value)
                if (!partial.renameTo(file)) partial.delete()
            }
            repository.setStorageValue(id, key, VALUE_IN_FILE)
        } else {
            repository.setStorageValue(id, key, value)
            withContext(Dispatchers.IO) { file.delete() }
        }
        return true
    }

    internal fun fitsInValueQuota(valueBytes: Int, otherStoredBytes: Long): Boolean {
        return valueBytes <= MAX_VALUE_BYTES && (otherStoredBytes + valueBytes) <= MAX_SCRIPT_STORAGE_BYTES
    }

    /** What a stored row really holds, or null if its file has gone. */
    fun restoreValue(context: Context, id: String, key: String, stored: String): String? {
        if (stored != VALUE_IN_FILE) return stored
        return valueFile(context, id, key).takeIf { it.exists() }?.readText()
    }

    suspend fun removeValue(context: Context, repository: ScriptRepository, id: String, key: String) {
        repository.deleteStorageValue(id, key)
        withContext(Dispatchers.IO) { valueFile(context, id, key).delete() }
    }

    suspend fun clearValues(context: Context, repository: ScriptRepository, id: String) {
        repository.clearScriptStorage(id)
        withContext(Dispatchers.IO) { valueFiles(context, id).forEach { it.delete() } }
    }

    fun hasValueFiles(context: Context, id: String) = valueFiles(context, id).isNotEmpty()

    private fun valueFiles(context: Context, id: String): List<File> {
        return scriptDir(context, id).listFiles { file -> file.name.startsWith(VALUE_FILE_PREFIX) }?.toList().orEmpty()
    }

    private fun valueFile(context: Context, id: String, key: String) =
        File(scriptDir(context, id), VALUE_FILE_PREFIX + hash(key))

    suspend fun checkForUpdate(
        context: Context,
        repository: ScriptRepository,
        script: ScriptEntity,
        allowPermissionEscalation: Boolean = false
    ): UpdateResult {
        val meta = UserscriptMeta.parse(script.code)
        val checkUrl = meta.updateUrl ?: meta.downloadUrl ?: script.sourceUrl ?: return UpdateResult.NoUpdateUrl
        if (!isSafeUpdateUrl(checkUrl)) {
            throw IOException("Update link must use HTTPS")
        }
        val remote = UserscriptMeta.parse(fetchText(checkUrl))
        if (!UserscriptMeta.isNewerVersion(remote.version, meta.version)) return UpdateResult.UpToDate
        val downloadTarget = remote.downloadUrl ?: meta.downloadUrl ?: script.sourceUrl ?: checkUrl
        if (!isSafeUpdateUrl(downloadTarget)) {
            throw IOException("Download link must use HTTPS")
        }
        val code = fetchText(downloadTarget)
        val newMeta = UserscriptMeta.parse(code)
        val diff = permissionDiff(meta, newMeta)
        val version = newMeta.version.ifEmpty { remote.version }
        if (diff.requiresApproval && !allowPermissionEscalation) {
            return UpdateResult.NeedsApproval(version, code, diff)
        }
        save(context, repository, code, script)
        return UpdateResult.Updated(version)
    }

    private suspend fun downloadDependencies(context: Context, id: String, meta: UserscriptMeta) {
        val dir = scriptDir(context, id)
        val expected = HashSet<String>()
        meta.requires.forEach { url ->
            val name = "require_" + hash(url)
            expected += name
            val bytes = fetchBytes(url)
            withContext(Dispatchers.IO) {
                dir.mkdirs()
                File(dir, name).writeBytes(bytes)
            }
        }
        meta.resources.forEach { (resName, url) ->
            val name = "resource_" + hash(resName)
            expected += name
            val bytes = fetchBytes(url)
            withContext(Dispatchers.IO) {
                dir.mkdirs()
                File(dir, name).writeBytes(bytes)
            }
        }
        withContext(Dispatchers.IO) {
            pruneStaleDeps(dir, expected)
        }
    }

    /** Removes old require_* and resource_* files no longer referenced by the updated script. */
    internal fun pruneStaleDeps(dir: File, expectedNames: Set<String>): Int {
        if (!dir.isDirectory) return 0
        var removed = 0
        dir.listFiles()?.forEach { file ->
            if ((file.name.startsWith("require_") || file.name.startsWith("resource_")) && file.name !in expectedNames) {
                if (file.delete()) removed++
            }
        }
        return removed
    }

    /** Removes orphaned userscripts/<id> folders whose script no longer exists in the database. */
    fun pruneOrphans(context: Context, validScriptIds: Set<String>) {
        val root = File(context.filesDir, "userscripts")
        if (!root.isDirectory) return
        root.listFiles()?.forEach { child ->
            if (child.isDirectory && child.name !in validScriptIds) {
                child.deleteRecursively()
            }
        }
    }

    fun readRequires(context: Context, id: String, meta: UserscriptMeta): List<String> {
        return meta.requires.mapNotNull { url ->
            File(scriptDir(context, id), "require_" + hash(url)).takeIf { it.exists() }?.readText()
        }
    }

    fun readResource(context: Context, id: String, name: String): ByteArray? {
        return File(scriptDir(context, id), "resource_" + hash(name)).takeIf { it.exists() }?.readBytes()
    }

    private fun scriptDir(context: Context, id: String) = File(context.filesDir, "userscripts/$id")

    private fun hash(text: String): String {
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .take(12).joinToString("") { "%02x".format(it) }
    }
}
