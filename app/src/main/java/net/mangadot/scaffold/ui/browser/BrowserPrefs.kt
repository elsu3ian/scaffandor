package net.mangadot.scaffold.ui.browser

import android.content.Context
import android.net.Uri
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Where the address box looks things up. */
enum class SearchEngine(
    val id: String,
    val label: String,
    private val address: String,
    /** Where it answers with suggestions, for those that offer them to a browser. */
    private val suggestions: String? = null
) {
    GOOGLE("google", "Google", "https://www.google.com/search?q=",
        "https://suggestqueries.google.com/complete/search?client=firefox&oe=utf-8&q="),
    DUCKDUCKGO("duckduckgo", "DuckDuckGo", "https://duckduckgo.com/?q=", "https://duckduckgo.com/ac/?type=list&q="),
    BRAVE("brave", "Brave Search", "https://search.brave.com/search?q=", "https://search.brave.com/api/suggest?q="),
    BING("bing", "Bing", "https://www.bing.com/search?q="),
    STARTPAGE("startpage", "Startpage", "https://www.startpage.com/sp/search?query="),
    ECOSIA("ecosia", "Ecosia", "https://www.ecosia.org/search?q=", "https://ac.ecosia.org/autocomplete?type=list&q=");

    val canSuggest: Boolean
        get() = suggestions != null

    fun search(query: String) = address + Uri.encode(query)

    fun suggestAddress(query: String) = suggestions?.let { it + Uri.encode(query) }

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: GOOGLE
    }
}

data class Bookmark(
    @SerializedName("url") val url: String,
    @SerializedName("title") val title: String,
    @SerializedName("addedAt") val addedAt: Long
)

/** What the browser remembers besides history and tabs. */
object BrowserPrefs {

    const val PREFS_NAME = "scraffold_browser"
    const val KEY_BOOKMARKS = "bookmarks"
    const val KEY_SEARCH_ENGINE = "search_engine"
    private const val KEY_LIVE_SUGGESTIONS = "live_suggestions"
    private const val KEY_HIDDEN_SITES = "hidden_sites"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun searchEngine(context: Context) = SearchEngine.of(prefs(context).getString(KEY_SEARCH_ENGINE, null))

    fun setSearchEngine(context: Context, engine: SearchEngine) {
        prefs(context).edit().putString(KEY_SEARCH_ENGINE, engine.id).apply()
    }

    /** Whether what's typed may go to the search engine for suggestions. Null until someone has been asked. */
    fun liveSuggestions(context: Context): Boolean? =
        prefs(context).run { if (contains(KEY_LIVE_SUGGESTIONS)) getBoolean(KEY_LIVE_SUGGESTIONS, false) else null }

    fun setLiveSuggestions(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_LIVE_SUGGESTIONS, on).apply()
    }

    /** Sites taken off the start page's shortcuts. */
    fun hiddenSites(context: Context): Set<String> = prefs(context).getStringSet(KEY_HIDDEN_SITES, null).orEmpty().toSet()

    fun hideSite(context: Context, site: String) {
        prefs(context).edit().putStringSet(KEY_HIDDEN_SITES, hiddenSites(context) + site).apply()
    }

    private val bookmarkList = MutableStateFlow<List<Bookmark>?>(null)

    /** Newest first. */
    @Suppress("UNCHECKED_CAST")
    fun bookmarks(context: Context): StateFlow<List<Bookmark>> {
        if (bookmarkList.value == null) bookmarkList.value = readBookmarks(prefs(context).getString(KEY_BOOKMARKS, null))
        return bookmarkList as StateFlow<List<Bookmark>>
    }

    fun isBookmarked(context: Context, url: String) = bookmarks(context).value.any { PageText.samePage(it.url, url) }

    fun addBookmark(context: Context, url: String, title: String) {
        val others = bookmarks(context).value.filterNot { PageText.samePage(it.url, url) }
        saveBookmarks(context, listOf(Bookmark(url, title, System.currentTimeMillis())) + others)
    }

    fun removeBookmark(context: Context, url: String) =
        saveBookmarks(context, bookmarks(context).value.filterNot { PageText.samePage(it.url, url) })

    fun renameBookmark(context: Context, url: String, title: String) =
        saveBookmarks(context, bookmarks(context).value.map { if (it.url == url) it.copy(title = title) else it })

    /** Adds a backup's bookmarks to the ones here. A backup is a file anyone could have written, so each is checked. */
    @Suppress("USELESS_CAST")
    fun restoreBookmarks(context: Context, saved: List<Bookmark?>) {
        val here = bookmarks(context).value
        val valid = saved.filterNotNull().filter { BrowserAddress.isWebPage(it.url as String?) }
            .map { Bookmark(it.url, (it.title as String?).orEmpty(), it.addedAt) }
        if (valid.isEmpty()) return
        saveBookmarks(context, (here + valid).distinctBy { PageText.plain(it.url) }.sortedByDescending { it.addedAt })
    }

    private fun saveBookmarks(context: Context, list: List<Bookmark>) {
        val json = JSONArray()
        list.forEach { json.put(JSONObject().put("url", it.url).put("title", it.title).put("addedAt", it.addedAt)) }
        prefs(context).edit().putString(KEY_BOOKMARKS, json.toString()).apply()
        bookmarkList.value = list
    }

    private fun readBookmarks(json: String?): List<Bookmark> = runCatching {
        val saved = JSONArray(json ?: "[]")
        (0 until saved.length()).map { saved.getJSONObject(it) }
            .filter { BrowserAddress.isWebPage(it.optString("url")) }
            .map { Bookmark(it.getString("url"), it.optString("title"), it.optLong("addedAt")) }
    }.getOrDefault(emptyList())
}
