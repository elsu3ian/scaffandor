package net.mangadot.scaffold.ui.shelf

import android.content.Context

/**
 * Lightweight user-defined shelf categories (e.g. Social, Media, Work) stored per appId.
 */
object ShelfCategories {

    private const val PREFS_NAME = "scraffold_shelf_categories"
    val SUGGESTIONS = listOf("Social", "Media", "Work", "Tools", "Reading")

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun categoryOf(context: Context, appId: String): String? =
        prefs(context).getString(appId, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setCategory(context: Context, appId: String, category: String?) {
        val clean = category?.trim()?.take(24).orEmpty()
        val editor = prefs(context).edit()
        if (clean.isEmpty()) editor.remove(appId) else editor.putString(appId, clean)
        editor.apply()
    }

    fun clear(context: Context, appId: String) {
        prefs(context).edit().remove(appId).apply()
    }

    fun allCategories(context: Context, appIds: Set<String>? = null): List<String> {
        return prefs(context).all.entries
            .filter { appIds == null || it.key in appIds }
            .mapNotNull { (it.value as? String)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .distinct()
            .sortedBy { it.lowercase() }
    }
}
