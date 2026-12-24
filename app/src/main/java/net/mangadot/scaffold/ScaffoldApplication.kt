package net.mangadot.scaffold

import android.app.Application
import android.content.Context
import android.webkit.WebView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.mangadot.scaffold.data.db.AppDatabase
import net.mangadot.scaffold.engine.AppIcons
import net.mangadot.scaffold.engine.AppProfiles
import net.mangadot.scaffold.engine.WebLifecycle
import net.mangadot.scaffold.engine.cache.CacheManager
import net.mangadot.scaffold.engine.userscript.ScriptInstaller
import net.mangadot.scaffold.ui.about.Updates
import net.mangadot.scaffold.ui.downloads.DownloadFiles
import net.mangadot.scaffold.ui.settings.SettingsActivity

class ScaffoldApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        net.mangadot.scaffold.ui.theme.CosmicAccent.load(this)
        // Left by the theme before it moved to scraffold_cosmic
        deleteSharedPreferences("scraffold_cosmic_theme")
        // Kept by versions that opened a closed app on its last page
        deleteSharedPreferences("scraffold_last_page")
        // Safe cold-start cache maintenance runs before any WebView opens Chromium SimpleCache FDs
        val autoPurge = getSharedPreferences(SettingsActivity.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(SettingsActivity.KEY_AUTO_PURGE, true)
        CacheManager.runStartupMaintenance(this, autoPurge)
        // Lets chrome://inspect see pages in debug builds
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
        WebLifecycle.install(this)
        WebLifecycle.addBackgroundListener {
            val enabled = getSharedPreferences(SettingsActivity.PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(SettingsActivity.KEY_AUTO_PURGE, true)
            appScope.launch { CacheManager.checkOnBackgroundIfDue(this@ScaffoldApplication, enabled) }
        }
        appScope.launch {
            val db = AppDatabase.getInstance(this@ScaffoldApplication)
            val validAppIds = db.webAppDao().getAll().map { it.id }.toSet()
            val validScriptIds = db.scriptDao().getAll().map { it.id }.toSet()
            db.scriptStorageDao().deleteOrphans()
            db.downloadDao().keepRecent(DownloadFiles.HISTORY_LIMIT)
            ScriptInstaller.pruneOrphans(this@ScaffoldApplication, validScriptIds)
            AppIcons.pruneOrphans(this@ScaffoldApplication, validAppIds)
            Updates.cleanupOldApks(this@ScaffoldApplication)
            db.runMaintenance(forceVacuum = false)
            // ProfileStore requires the main thread
            withContext(Dispatchers.Main) {
                AppProfiles.reconcileProfiles(this@ScaffoldApplication, validAppIds)
            }
        }
        net.mangadot.scaffold.ui.folder.FolderWidgetProvider.watchApps(this)
    }
}
