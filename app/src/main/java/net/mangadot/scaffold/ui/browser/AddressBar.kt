package net.mangadot.scaffold.ui.browser

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.mangadot.scaffold.R
import net.mangadot.scaffold.databinding.ActivityQuickBrowserBinding
import net.mangadot.scaffold.engine.DeckWebView
import net.mangadot.scaffold.ui.theme.CosmicThemeStore

/**
 * The address box. At rest it names the site; tapped, it takes the bar's whole width, holds the full
 * address and lists what's typed might mean.
 */
class AddressBar(
    private val binding: ActivityQuickBrowserBinding,
    private val scope: LifecycleCoroutineScope,
    /** Everything it may suggest, newest first, read once each time typing starts. */
    private val knownPages: suspend () -> List<KnownPage>,
    private val onOpen: (String) -> Unit,
    private val onReload: () -> Unit,
    private val onStop: () -> Unit,
    /** Asks whether typing may be sent to the search engine, and reports back once that's settled. */
    private val onOfferSuggestions: (then: () -> Unit) -> Unit
) {

    private val context: Context = binding.root.context
    private val box = binding.browserEtAddress
    private val adapter = SuggestionAdapter()
    private var url: String? = null
    private var loading = false
    private var failed = false
    private var known: List<KnownPage> = emptyList()
    private var lookup: Job? = null
    private var asking: Job? = null
    private var incognito = false
    private var filling = false

    /** What gives way to the address while it's typed. */
    private val neighbours = listOf(binding.browserBtnClose, binding.browserBtnBack, binding.browserBtnTabs, binding.browserBtnMenu)

    val isEditing: Boolean
        get() = box.hasFocus()

    /** Forward takes up room only while there's somewhere to go. */
    var canGoForward = false
        set(value) {
            field = value
            showForward()
        }

    private fun showForward() {
        binding.browserBtnForward.visibility = if (canGoForward && !isEditing) View.VISIBLE else View.GONE
    }

    init {
        binding.browserSuggestions.layoutManager = LinearLayoutManager(context)
        binding.browserSuggestions.adapter = adapter
        binding.browserSuggestions.itemAnimator = null
        // Below the last suggestion, a tap goes back to the page
        binding.browserSuggestionsPanel.setOnClickListener { stopEditing() }
        box.setOnFocusChangeListener { _, focused -> if (focused) startedEditing() else endedEditing() }
        box.setOnEditorActionListener { _, action, event ->
            val go = action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_ACTION_DONE || event != null
            if (go && event?.action != KeyEvent.ACTION_UP) submit(box.text.toString())
            go
        }
        box.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!isEditing || filling) return
                showButton()
                suggest()
            }
        })
        binding.browserBtnReload.setOnClickListener {
            when {
                isEditing -> box.setText("")
                loading -> onStop()
                else -> onReload()
            }
        }
    }

    fun setIncognito(incognito: Boolean) {
        this.incognito = incognito
        box.hint = if (incognito) "Search in incognito" else "Search or enter address"
        // Keyboards learn new words from what's typed unless told not to
        box.imeOptions = EditorInfo.IME_ACTION_GO or
            if (incognito) EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else 0
    }

    /** The page on screen, or null for the start page. One that [failed] has no connection to vouch for. */
    fun show(url: String?, loading: Boolean, failed: Boolean) {
        this.failed = failed
        this.url = url
        this.loading = loading
        if (!isEditing) rest()
    }

    private fun rest() {
        val url = url
        box.setText(url?.let { PageText.site(it).ifEmpty { it } }.orEmpty())
        binding.browserIvSite.setImageResource(
            when {
                url == null -> R.drawable.ic_search
                failed -> R.drawable.ic_globe
                PageText.isSecure(url) -> R.drawable.ic_lock
                else -> R.drawable.ic_warning
            }
        )
        binding.browserIvSite.contentDescription = when {
            url == null || failed -> null
            PageText.isSecure(url) -> "Secure connection"
            else -> "Connection isn't secure"
        }
        showButton()
    }

    private fun showButton() {
        val button = binding.browserBtnReload
        val clear = isEditing
        button.setImageResource(if (clear || loading) R.drawable.ic_close else R.drawable.ic_refresh)
        button.contentDescription = if (clear) "Clear" else if (loading) "Stop" else "Reload"
        val shown = if (clear) box.text.isNotEmpty() else url != null
        button.visibility = if (shown) View.VISIBLE else View.INVISIBLE
    }

    fun startEditing() {
        box.requestFocus()
        context.getSystemService(InputMethodManager::class.java).showSoftInput(box, 0)
    }

    private fun startedEditing() {
        neighbours.forEach { it.visibility = View.GONE }
        showForward()
        fill(url.orEmpty())
        // Once the tap that got here is over, or it would put the cursor down and drop the selection
        box.post { if (isEditing) box.selectAll() }
        binding.browserIvSite.setImageResource(R.drawable.ic_search)
        CosmicThemeStore.load(context).applyBackground(binding.browserSuggestionsPanel)
        adapter.rows = emptyList()
        binding.browserSuggestionsPanel.alpha = 0f
        binding.browserSuggestionsPanel.visibility = View.VISIBLE
        binding.browserSuggestionsPanel.animate().alpha(1f).setDuration(FADE_MS).start()
        showButton()
        lookup?.cancel()
        lookup = scope.launch {
            known = knownPages()
            suggest()
        }
    }

    private fun endedEditing() {
        lookup?.cancel()
        asking?.cancel()
        known = emptyList()
        neighbours.forEach { it.visibility = View.VISIBLE }
        showForward()
        binding.browserSuggestionsPanel.animate().cancel()
        binding.browserSuggestionsPanel.visibility = View.GONE
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(box.windowToken, 0)
        rest()
    }

    /** Leaves the box as it was. */
    fun stopEditing() {
        // Clearing focus alone would hand it to the next button, which a hardware Enter key then presses
        if (isEditing) binding.browserPages.requestFocus()
        if (isEditing) box.clearFocus()
    }

    private fun fill(text: String) {
        filling = true
        box.setText(text)
        filling = false
    }

    private fun submit(text: String) {
        val typed = text.trim()
        if (typed.isNotEmpty()) open(BrowserAddress.addressFor(typed, BrowserPrefs.searchEngine(context)))
    }

    private fun open(address: String) {
        stopEditing()
        onOpen(address)
    }

    private fun suggest() {
        val typed = box.text.toString().trim()
        val pages = known
        val previous = lookup
        asking?.cancel()
        lookup = scope.launch {
            previous?.join()
            // The page's own address, still untouched, isn't a search
            val query = if (typed == url) "" else typed
            // An incognito tab opens without a list of what was visited outside it
            val found = if (query.isEmpty() && incognito) emptyList() else withContext(Dispatchers.Default) {
                PageText.suggest(query, pages.ifEmpty { known }, MAX_PAGES)
            }
            if (!isEditing || box.text.toString().trim() != typed) return@launch
            val rows = mutableListOf<Suggestion>()
            if (query.isNotEmpty()) {
                val engine = BrowserPrefs.searchEngine(context)
                if (BrowserAddress.isAddress(query)) {
                    rows += Suggestion(R.drawable.ic_globe, query, "Open this address") { submit(query) }
                }
                rows += Suggestion(R.drawable.ic_search, query, "Search ${engine.label}", fill = query) { open(engine.search(query)) }
            }
            found.forEach { page ->
                rows += Suggestion(
                    if (page.bookmarked) R.drawable.ic_star_filled else null,
                    PageText.title(page.url, page.title),
                    PageText.plain(page.url),
                    page.url,
                    fill = page.url
                ) { open(page.url) }
            }
            adapter.rows = rows
            if (query.isNotEmpty()) suggestFromWeb(typed, query, rows)
        }
    }

    /** Adds the search engine's own suggestions below the rest, where they push nothing from under a finger. */
    private fun suggestFromWeb(typed: String, query: String, rows: List<Suggestion>) {
        val engine = BrowserPrefs.searchEngine(context)
        if (incognito || !engine.canSuggest || !SearchSuggestions.mayAsk(query)) return
        val on = BrowserPrefs.liveSuggestions(context)
        if (on == null) {
            adapter.rows = rows + Suggestion(
                R.drawable.ic_tune, "Suggest searches as you type?", "This sends what you type to ${engine.label}. Tap to choose."
            ) { onOfferSuggestions { if (isEditing) suggest() } }
            return
        }
        if (!on) return
        asking = scope.launch {
            // Not for every letter of a word typed quickly
            delay(PAUSE_MS)
            val found = SearchSuggestions.fetch(engine, query, DeckWebView.mobileUserAgent(context))
            if (!isEditing || box.text.toString().trim() != typed) return@launch
            adapter.rows = rows + found.filterNot { it.equals(query, ignoreCase = true) }.take(MAX_SEARCHES).map { search ->
                Suggestion(R.drawable.ic_search, search, "Search ${engine.label}", fill = search) { open(engine.search(search)) }
            }
        }
    }

    private class Suggestion(
        val icon: Int?,
        val title: String,
        val detail: String,
        val site: String? = null,
        val fill: String? = null,
        val onClick: () -> Unit
    )

    private inner class SuggestionAdapter : RecyclerView.Adapter<Row>() {

        var rows: List<Suggestion> = emptyList()
            @Suppress("NotifyDataSetChanged")
            set(value) {
                field = value
                notifyDataSetChanged()
            }

        override fun getItemCount() = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Row(LayoutInflater.from(parent.context).inflate(R.layout.item_browser_suggestion, parent, false))

        override fun onBindViewHolder(holder: Row, position: Int) {
            val row = rows[position]
            holder.title.text = row.title
            holder.detail.text = row.detail
            if (row.site != null) holder.icon.show(row.site) else holder.icon.picture(row.icon ?: R.drawable.ic_globe)
            holder.star.visibility = if (row.icon == R.drawable.ic_star_filled) View.VISIBLE else View.GONE
            holder.itemView.setOnClickListener { row.onClick() }
            holder.fill.visibility = if (row.fill != null) View.VISIBLE else View.GONE
            holder.fill.setOnClickListener {
                binding.browserEtAddress.setText(row.fill)
                binding.browserEtAddress.setSelection(binding.browserEtAddress.text.length)
            }
        }
    }

    private class Row(view: View) : RecyclerView.ViewHolder(view) {
        val icon: SiteIconView = view.findViewById(R.id.suggestion_icon)
        val title: TextView = view.findViewById(R.id.suggestion_tv_title)
        val detail: TextView = view.findViewById(R.id.suggestion_tv_detail)
        val star: ImageView = view.findViewById(R.id.suggestion_iv_star)
        val fill: ImageButton = view.findViewById(R.id.suggestion_btn_fill)
    }

    private companion object {
        const val MAX_PAGES = 5
        const val MAX_SEARCHES = 5
        const val PAUSE_MS = 150L
        const val FADE_MS = 120L
    }
}
