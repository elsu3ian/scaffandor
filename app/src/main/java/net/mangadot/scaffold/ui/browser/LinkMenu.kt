package net.mangadot.scaffold.ui.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import net.mangadot.scaffold.R
import net.mangadot.scaffold.engine.DeckWebView
import net.mangadot.scaffold.engine.WebDownloads

/** What a long press on a link, an image, or an image that's a link offers. */
class LinkMenu(
    private val activity: AppCompatActivity,
    private val web: DeckWebView,
    /** The page's own logins, which for an incognito tab aren't the browser's. */
    private val cookies: CookieManager,
    private val onNewTab: (String) -> Unit,
    /** Null where the page belongs to a web app, which has no incognito of its own. */
    private val onIncognito: ((String) -> Unit)?
) {

    /** Returns whether there was something under the finger; if not, the page selects text as usual. */
    fun show(): Boolean {
        val hit = web.hitTestResult
        val image = when (hit.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> null
            WebView.HitTestResult.IMAGE_TYPE, WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> hit.extra ?: return false
            else -> return false
        }
        if (hit.type == WebView.HitTestResult.IMAGE_TYPE) {
            offer(null, "", image)
            return true
        }
        // The hit names only the image, or leaves out what the link says, so the page has to be asked
        web.requestFocusNodeHref(Handler(Looper.getMainLooper()) { message ->
            val link = message.data.getString("url") ?: hit.extra.takeIf { image == null }
            if (!activity.isFinishing) offer(link, message.data.getString("title").orEmpty().trim(), image)
            true
        }.obtainMessage())
        return true
    }

    private fun offer(link: String?, name: String, image: String?) {
        val page = link?.takeIf(BrowserAddress::isWebPage)
        // A picture written into the page itself has no address worth opening or copying
        val picture = image?.takeIf(BrowserAddress::isWebPage)
        if (page == null && image == null) return
        val sheet = BrowserSheet(activity)
        val about = page ?: picture
        sheet.header(
            name.ifEmpty { about?.let(PageText::site) ?: "Image" }.take(MAX_TITLE),
            about?.take(MAX_TITLE),
            about
        ).divider()
        if (page != null) {
            sheet.row(R.drawable.ic_add, "Open in new tab") { onNewTab(page) }
            onIncognito?.let { open -> sheet.row(R.drawable.ic_incognito, "Open in incognito tab") { open(page) } }
            sheet.row(R.drawable.ic_link, "Copy link") { copy(activity, "Link", page) }
            sheet.row(R.drawable.ic_share, "Share link") { share(activity, page, name) }
            sheet.row(R.drawable.ic_download, "Download link") { WebDownloads.start(activity, page, cookies, page = web) }
        }
        if (image != null) {
            if (page != null) sheet.divider()
            if (picture != null) sheet.row(R.drawable.ic_image, "Open image") { onNewTab(picture) }
            sheet.row(R.drawable.ic_download, "Download image") { WebDownloads.start(activity, image, cookies, page = web) }
            if (picture != null) sheet.row(R.drawable.ic_link, "Copy image address") { copy(activity, "Image address", picture) }
        }
        sheet.show()
    }

    companion object {
        private const val MAX_TITLE = 200

        fun copy(context: Context, label: String, text: String) {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
            // Android 13 and newer show what was copied by themselves
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
            }
        }

        fun share(context: Context, url: String, title: String) {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
            if (title.isNotEmpty()) send.putExtra(Intent.EXTRA_SUBJECT, title)
            runCatching { context.startActivity(Intent.createChooser(send, null)) }
        }
    }
}
