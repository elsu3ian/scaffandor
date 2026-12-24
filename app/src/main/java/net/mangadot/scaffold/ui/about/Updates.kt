package net.mangadot.scaffold.ui.about

import android.app.Activity
import android.app.Dialog
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Environment
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.mangadot.scaffold.BuildConfig
import net.mangadot.scaffold.R
import net.mangadot.scaffold.engine.HttpClients
import net.mangadot.scaffold.ui.browser.ExternalLinks
import net.mangadot.scaffold.ui.theme.CosmicCard
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.lang.ref.WeakReference

/**
 * Finds newer builds, says what's new in them, and installs them. Builds are published from main rather than
 * looked up as GitHub Releases, so the latest version is the one main's build file declares, its notes are its
 * section of main's changelog, and the download is wherever the README's Download APK button points. All three
 * are plain files on raw.githubusercontent.com, which isn't held to the GitHub API's 60 anonymous requests an hour.
 */
object Updates {

    sealed class Check {
        data class Available(val version: String, val code: Int, val url: String, val notes: CharSequence?) : Check()
        object Current : Check()
        object Failed : Check()
    }

    suspend fun latest(context: Context): Check = withContext(Dispatchers.IO) {
        try {
            val repository = Uri.parse(context.getString(R.string.github_repo_url)).path.orEmpty().trim('/')
            val raw = "https://raw.githubusercontent.com/$repository/$BRANCH"
            val build = download("$raw/app/build.gradle.kts") ?: return@withContext Check.Failed
            val latestName = VERSION_NAME.find(build)?.groupValues?.get(1) ?: return@withContext Check.Failed
            val latestCode = versionCodeOf(latestName) ?: return@withContext Check.Failed
            if (latestCode <= BuildConfig.VERSION_CODE) return@withContext Check.Current
            val readmeLink = download("$raw/README.md")?.let { DOWNLOAD_BUTTON.find(it)?.groupValues?.get(1) }
            val releaseApk = releaseApkUrl(repository, latestName)
            val link = when {
                readmeLink != null && isTrustedApkUrl(readmeLink) -> readmeLink
                headExists(releaseApk) -> releaseApk
                readmeLink != null -> readmeLink
                else -> context.getString(R.string.github_repo_url)
            }
            val notes = download("$raw/CHANGELOG.md")?.let { releaseNotes(it, latestName) }
            Check.Available(latestName, latestCode, link, notes)
        } catch (e: Exception) {
            Check.Failed
        }
    }

    private var looking: Job? = null
    private var offered: WeakReference<Dialog>? = null

    /**
     * Looks each time the home screen comes up, at most every [CHECK_EVERY_MS], quietly, and offers a newer build
     * unless it was skipped or put off. Only a look that got an answer counts: one that failed, or whose card went
     * away with its screen, is made again next time.
     */
    fun offerIfDue(activity: Activity, scope: LifecycleCoroutineScope) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!isDue(System.currentTimeMillis(), prefs.getLong(KEY_LAST_CHECK, 0), CHECK_EVERY_MS)) return
        if (looking?.isActive == true) return
        // The card is still up from last time. One left by a screen that's gone, after a rotation say, doesn't count.
        if (offered?.get()?.let { it.isShowing && it.ownerActivity === activity } == true) return
        looking = scope.launch {
            val result = latest(activity)
            if (result is Check.Failed || activity.isFinishing || activity.isDestroyed) return@launch
            val now = System.currentTimeMillis()
            if (result is Check.Available && isWanted(
                    result.code, prefs.getInt(KEY_SKIPPED, 0), prefs.getInt(KEY_LATER, 0), prefs.getLong(KEY_LATER_AT, 0), now
                )
            ) {
                offer(activity, result, canSkip = true)
            } else {
                prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
            }
        }
    }

    /** Whether [every] has passed since [last]. A [last] in the future, from a clock set back, is due too. */
    internal fun isDue(now: Long, last: Long, every: Long): Boolean = now - last !in 0 until every

    /** Whether to offer version [code] by itself: not when it was skipped, nor within [LATER_MS] of putting it off. */
    internal fun isWanted(code: Int, skipped: Int, later: Int, laterAt: Long, now: Long): Boolean =
        code != skipped && (code != later || isDue(now, laterAt, LATER_MS))

    /** Says what's new in [found] and offers to install it, on the same card as the shelf guide. */
    fun offer(activity: Activity, found: Check.Available, canSkip: Boolean) {
        val density = activity.resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setOwnerActivity(activity)
        // However it's closed, the home screen leaves this version alone for a while
        dialog.setOnDismissListener {
            activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(KEY_LATER, found.code).putLong(KEY_LATER_AT, System.currentTimeMillis()).apply()
        }

        val notes = CosmicCard.body(activity).apply {
            text = found.notes ?: "A new version is ready to install."
            setPadding(0, (8 * density).toInt(), 0, (8 * density).toInt())
        }
        // However long the notes, the card stays the guide's size and they scroll inside it
        val maxNotes = (activity.resources.displayMetrics.heightPixels * NOTES_SHARE).toInt()
        val scroller = object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(maxNotes, View.MeasureSpec.AT_MOST))
        }.apply {
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(pad * 2)
            addView(notes)
        }
        val buttons = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(View(activity), LinearLayout.LayoutParams(0, 0, 1f))
            if (canSkip) {
                addView(CosmicCard.button(activity, "Skip this version", main = false) {
                    activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_SKIPPED, found.code).apply()
                    dialog.dismiss()
                })
            }
            addView(CosmicCard.button(activity, "Later", main = false) { dialog.dismiss() })
            addView(CosmicCard.button(activity, "Install", main = true) {
                dialog.dismiss()
                install(activity, found)
            })
        }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, (8 * density).toInt())
            background = CosmicCard.background(activity)
            addView(CosmicCard.title(activity, "Scaffandor v${found.version} is out"))
            if (found.notes != null) {
                addView(TextView(activity).apply {
                    text = "What's new"
                    setTextColor(ContextCompat.getColor(activity, R.color.text_muted))
                    textSize = 11f
                    letterSpacing = 0.08f
                    isAllCaps = true
                    setPadding(0, (8 * density).toInt(), 0, 0)
                })
            }
            addView(scroller)
            addView(buttons)
        }
        dialog.setContentView(card)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            // As wide as the guide's card: the screen less its margins
            val width = activity.resources.displayMetrics.widthPixels - (2 * CARD_MARGIN_DP * density).toInt()
            setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
        offered = WeakReference(dialog)
    }

    private var activeReceiver: BroadcastReceiver? = null

    private fun clearReceiver(context: Context) {
        val old = synchronized(this) {
            activeReceiver.also { activeReceiver = null }
        }
        if (old != null) runCatching { context.unregisterReceiver(old) }
    }

    /** Only HTTPS GitHub APK URLs may be downloaded directly by the self-updater. */
    internal fun isTrustedApkUrl(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        if (parsed.scheme != "https") return false
        if (!parsed.encodedPath.endsWith(".apk", ignoreCase = true)) return false
        val host = parsed.host.lowercase()
        return host == "github.com" || host.endsWith(".github.com") || host.endsWith(".githubusercontent.com")
    }

    /**
     * Downloads the APK and hands it to Android's installer once it's in. Android asks, the first time, to let
     * Scaffandor install apps. A link that isn't a trusted HTTPS APK opens in the browser instead.
     */
    private fun install(activity: Activity, found: Check.Available) {
        if (!isTrustedApkUrl(found.url)) {
            ExternalLinks.open(activity, Uri.parse(found.url))
            return
        }
        val context = activity.applicationContext
        val downloads = context.getSystemService(DownloadManager::class.java)
        val request = DownloadManager.Request(Uri.parse(found.url))
            .setTitle("Scaffandor v${found.version}")
            .setMimeType(APK_TYPE)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, "Scaffandor-v${found.version}.apk")
        val id = try {
            downloads.enqueue(request)
        } catch (e: Exception) {
            ExternalLinks.open(activity, Uri.parse(found.url))
            return
        }
        Toast.makeText(activity, "Downloading Scaffandor v${found.version}…", Toast.LENGTH_SHORT).show()

        clearReceiver(context)
        // Registered on the app rather than the screen, so leaving the screen doesn't lose the download
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(received: Context, intent: Intent) {
                if (intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != id) return
                clearReceiver(context)
                val apk = if (succeeded(downloads, id)) downloads.getUriForDownloadedFile(id) else null
                if (apk == null) {
                    Toast.makeText(context, "The update didn't download. Try again from About.", Toast.LENGTH_LONG).show()
                    return
                }
                val installer = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(apk, APK_TYPE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(installer)
                } catch (e: Exception) {
                    Toast.makeText(context, "Open the download from your notifications to install it.", Toast.LENGTH_LONG).show()
                }
            }
        }
        synchronized(this) { activeReceiver = receiver }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), ContextCompat.RECEIVER_EXPORTED
        )
    }

    private fun succeeded(downloads: DownloadManager, id: Long): Boolean =
        downloads.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
            cursor.moveToFirst() &&
                cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL
        } ?: false

    /**
     * The changelog's section for [version], under a "## [version]" heading: its "### Added" and the like as
     * bold headings, each entry a paragraph of its own with its bold name kept bold, and other Markdown marks gone.
     */
    internal fun releaseNotes(changelog: String, version: String): CharSequence? {
        val lines = changelog.lines()
        val start = lines.indexOfFirst { it.trim().startsWith("## [$version]") }
        if (start < 0) return null
        val section = lines.drop(start + 1).takeWhile { !it.startsWith("## ") && it.trim() != "---" }
        val notes = SpannableStringBuilder()
        for (line in section.map { it.trim().removePrefix("> ") }.filter { it.isNotEmpty() }) {
            if (notes.isNotEmpty()) notes.append("\n\n")
            when {
                line.startsWith("### ") -> bold(notes, line.removePrefix("### "))
                line.startsWith("- ") -> {
                    notes.append("• ")
                    val entry = line.removePrefix("- ").replace("`", "")
                    val name = BOLD_NAME.find(entry)?.takeIf { it.range.first == 0 }
                    if (name != null) {
                        bold(notes, name.groupValues[1])
                        notes.append(entry.substring(name.range.last + 1).replace("**", ""))
                    } else {
                        notes.append(entry.replace("**", ""))
                    }
                }
                else -> notes.append(line.replace("**", "").replace("`", ""))
            }
        }
        return notes.takeIf { it.isNotEmpty() }
    }

    private fun bold(into: SpannableStringBuilder, text: String) {
        val from = into.length
        into.append(text)
        into.setSpan(StyleSpan(Typeface.BOLD), from, into.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** Direct GitHub Release APK asset URL for [version] in [repository]. */
    internal fun releaseApkUrl(repository: String, version: String): String =
        "https://github.com/$repository/releases/download/v$version/Scaffandor-app-release.apk"

    private fun headExists(url: String): Boolean = runCatching {
        HttpClients.shared.newCall(Request.Builder().url(url).head().build()).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    private fun download(url: String): String? {
        HttpClients.shared.newCall(Request.Builder().url(url).build()).execute().use { response ->
            return if (response.isSuccessful) response.body?.string() else null
        }
    }

    /**
     * The version code a version name stands for, worked out as the build file does: x.y.z gives
     * (x * 10000 + y * 100 + z) * 10, and a final release 9 more than its betas. Null for a name that
     * doesn't fit.
     */
    fun versionCodeOf(name: String): Int? {
        val parts = name.substringBefore('-').split('.').map { it.toIntOrNull() ?: return null }
        if (parts.size != 3 || parts[1] >= 100 || parts[2] >= 100) return null
        val final = if (name.contains('-')) 0 else 9
        return (parts[0] * 10000 + parts[1] * 100 + parts[2]) * 10 + final
    }

    /** Deletes already-installed or stale update APKs left inside externalFilesDir/Download. */
    fun cleanupOldApks(context: Context) {
        val dir = context.applicationContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return
        val cutoff = System.currentTimeMillis() - STALE_APK_AGE_MS
        dir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            if (shouldDeleteUpdateApk(file.name, BuildConfig.VERSION_CODE) ||
                (updateVersionIn(file.name) != null && file.lastModified() < cutoff)
            ) {
                file.delete()
            }
        }
    }

    internal fun shouldDeleteUpdateApk(fileName: String, currentVersionCode: Int): Boolean {
        val version = updateVersionIn(fileName) ?: return false
        val apkCode = versionCodeOf(version) ?: return true
        return apkCode <= currentVersionCode
    }

    /** The version in an update APK's file name, or null for any other file. */
    private fun updateVersionIn(fileName: String): String? {
        if (!fileName.endsWith(".apk", ignoreCase = true)) return null
        val prefix = APK_PREFIXES.firstOrNull { fileName.startsWith(it) } ?: return null
        return fileName.removePrefix(prefix).dropLast(4)
    }

    /** Update APKs downloaded up to 1.1.0-beta carry the app's old name. */
    private val APK_PREFIXES = listOf("Scaffandor-v", "Scraffold-v")
    private const val BRANCH = "main"
    private const val APK_TYPE = "application/vnd.android.package-archive"
    private const val PREFS = "updates"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_SKIPPED = "skipped_version_code"
    private const val KEY_LATER = "later_version_code"
    private const val KEY_LATER_AT = "later_at"
    /** As long as GitHub keeps serving a copy of the build file, so looking more often would find nothing newer. */
    internal const val CHECK_EVERY_MS = 5 * 60 * 1000L
    internal const val LATER_MS = 12 * 60 * 60 * 1000L
    private const val STALE_APK_AGE_MS = 7L * 24 * 60 * 60 * 1000L
    private const val NOTES_SHARE = 0.4f
    private const val CARD_MARGIN_DP = 20
    private val BOLD_NAME = Regex("""\*\*([^*]+)\*\*""")
    private val VERSION_NAME = Regex("""\bversionName\s*=\s*"([^"]+)"""")
    /** The README's Download APK badge: [![Download APK](badge)](link) */
    private val DOWNLOAD_BUTTON = Regex("""\[!\[Download APK]\([^)]*\)]\(([^)\s]+)\)""")
}
