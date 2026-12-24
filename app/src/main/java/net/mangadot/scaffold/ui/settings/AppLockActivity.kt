package net.mangadot.scaffold.ui.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import net.mangadot.scaffold.R
import net.mangadot.scaffold.engine.AppLock
import net.mangadot.scaffold.engine.CustomTabLauncher
import net.mangadot.scaffold.ui.theme.CosmicActivity

/**
 * Gatekeeper activity for locked launches that leave Scaffandor's own WebView (such as Custom Tab
 * launches from the shelf or home-screen folder widget).
 */
class AppLockActivity : CosmicActivity() {

    override fun bypassAppLock(): Boolean = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appId = intent.getStringExtra(EXTRA_APP_ID)
        val url = intent.getStringExtra(EXTRA_URL)
        AppLock.applyWindowPrivacy(this, appId)
        setContentView(View(this).apply { setBackgroundResource(R.color.bg_primary) })

        if (url.isNullOrBlank()) {
            finish()
            return
        }
        if (!AppLock.requiresUnlock(this, appId)) {
            CustomTabLauncher.open(this, url)
            finish()
            return
        }
        AppLock.authenticateOnce(
            activity = this,
            title = "Unlock ${intent.getStringExtra(EXTRA_APP_NAME).orEmpty().ifBlank { "app" }}",
            subtitle = "Verify before opening in external browser",
            onSuccess = {
                AppLock.markUnlocked(appId)
                CustomTabLauncher.open(this, url)
                finish()
            },
            onCancel = { finish() }
        )
    }

    companion object {
        private const val EXTRA_APP_ID = "extra_lock_app_id"
        private const val EXTRA_URL = "extra_lock_url"
        private const val EXTRA_APP_NAME = "extra_lock_app_name"

        fun intentForCustomTab(context: Context, appId: String, url: String, name: String): Intent {
            return Intent(context, AppLockActivity::class.java).apply {
                putExtra(EXTRA_APP_ID, appId)
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_APP_NAME, name)
            }
        }
    }
}
