package net.mangadot.scaffold.ui.browser

import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import net.mangadot.scaffold.ui.container.AppTasks

/**
 * Where Android sends links from other apps. It shows nothing itself: the browser has one task of its
 * own, and opening it on the link directly would start another for every address.
 */
class OpenLinkActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Any app can send this, so only a web address gets any further
        val url = intent?.data?.toString()
        if (intent?.action == Intent.ACTION_VIEW && BrowserAddress.isWebPage(url)) AppTasks.openBrowser(this, url)
        finish()
    }
}

/** Being the browser the phone opens links with. */
object DefaultBrowser {

    fun isThisApp(context: Context): Boolean {
        val link = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
        return context.packageManager.resolveActivity(link, 0)?.activityInfo?.packageName == context.packageName
    }

    /** Android's own question, or its page of default apps where it has no such question. */
    fun request(context: Context): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roles = context.getSystemService(RoleManager::class.java)
            if (roles.isRoleAvailable(RoleManager.ROLE_BROWSER)) return roles.createRequestRoleIntent(RoleManager.ROLE_BROWSER)
        }
        return Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
    }
}
