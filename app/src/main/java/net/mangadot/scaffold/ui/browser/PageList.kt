package net.mangadot.scaffold.ui.browser

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import net.mangadot.scaffold.R
import net.mangadot.scaffold.databinding.LayoutBrowserListBinding
import net.mangadot.scaffold.ui.theme.CosmicThemeStore

/** The screen History and Bookmarks share: a list of pages to search through. */
class PageList(
    private val binding: LayoutBrowserListBinding,
    private val scope: LifecycleCoroutineScope,
    private val onOpen: (String) -> Unit
) {

    data class Page(val url: String, val title: String, val heading: String? = null)

    /** What the screen lists, and what its rows and its corner button do. */
    class Contents(
        val title: String,
        val empty: String,
        val pages: Flow<List<Page>>,
        val clearLabel: String?,
        val onClear: () -> Unit,
        val rowIcon: Int,
        val rowLabel: String,
        val onRow: (Page) -> Unit
    )

    private sealed interface Row {
        data class Heading(val text: String) : Row
        data class Entry(val page: Page) : Row
    }

    private val query = MutableStateFlow("")
    private val adapter = Rows()
    private var contents: Contents? = null
    private var watch: Job? = null

    val isShowing: Boolean
        get() = binding.root.visibility == View.VISIBLE

    init {
        binding.listRvPages.layoutManager = LinearLayoutManager(binding.root.context)
        binding.listRvPages.adapter = adapter
        binding.listBtnBack.setOnClickListener { hide() }
        binding.listEtSearch.doAfterTextChanged { query.value = it?.toString().orEmpty() }
        binding.listBtnClear.setOnClickListener { contents?.onClear?.invoke() }
    }

    fun show(contents: Contents) {
        this.contents = contents
        val root = binding.root
        CosmicThemeStore.load(root.context).applyBackground(root)
        binding.listTvTitle.text = contents.title
        binding.listEtSearch.setText("")
        binding.listEtSearch.hint = "Search ${contents.title.lowercase()}"
        binding.listBtnClear.text = contents.clearLabel
        binding.listTvEmpty.visibility = View.GONE
        adapter.submitList(emptyList())
        root.animate().cancel()
        if (!isShowing) {
            root.visibility = View.VISIBLE
            root.alpha = 0f
            root.translationY = 24 * root.resources.displayMetrics.density
        }
        root.animate().alpha(1f).translationY(0f).setDuration(ANIM_MS).withEndAction(null).start()

        watch?.cancel()
        watch = scope.launch {
            combine(contents.pages, query) { pages, text -> Triple(rows(pages, text), pages.isEmpty(), text) }
                .flowOn(Dispatchers.Default)
                .collectLatest { (rows, nothing, text) ->
                    adapter.submitList(rows)
                    binding.listTvEmpty.text = if (nothing) contents.empty else "Nothing matches \"$text\"."
                    binding.listTvEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
                    binding.listBtnClear.visibility = if (nothing || contents.clearLabel == null) View.GONE else View.VISIBLE
                    binding.listEtSearch.visibility = if (nothing) View.GONE else View.VISIBLE
                }
        }
    }

    private fun rows(pages: List<Page>, text: String): List<Row> {
        val words = text.trim().lowercase().split(' ').filter { it.isNotEmpty() }
        val rows = mutableListOf<Row>()
        var heading: String? = null
        for (page in pages) {
            if (words.any { !page.title.contains(it, ignoreCase = true) && !page.url.contains(it, ignoreCase = true) }) continue
            if (page.heading != null && page.heading != heading) {
                heading = page.heading
                rows += Row.Heading(page.heading)
            }
            rows += Row.Entry(page)
        }
        return rows
    }

    fun hide() {
        if (!isShowing) return
        watch?.cancel()
        watch = null
        contents = null
        val root = binding.root
        root.context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken, 0)
        binding.listEtSearch.clearFocus()
        root.animate().alpha(0f).translationY(24 * root.resources.displayMetrics.density).setDuration(ANIM_MS)
            .withEndAction { root.visibility = View.GONE }.start()
    }

    private inner class Rows : ListAdapter<Row, RecyclerView.ViewHolder>(DIFF) {

        override fun getItemViewType(position: Int) = if (getItem(position) is Row.Heading) HEADING else ENTRY

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == HEADING) {
                HeadingHolder(inflater.inflate(R.layout.item_browser_heading, parent, false))
            } else {
                PageHolder(inflater.inflate(R.layout.item_browser_history, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = getItem(position)) {
                is Row.Heading -> (holder as HeadingHolder).text.text = row.text
                is Row.Entry -> (holder as PageHolder).bind(row.page) {
                    hide()
                    onOpen(row.page.url)
                }
            }
            val row = getItem(position) as? Row.Entry ?: return
            val shown = contents ?: return
            (holder as PageHolder).button.apply {
                visibility = View.VISIBLE
                setImageResource(shown.rowIcon)
                contentDescription = shown.rowLabel
                setOnClickListener { shown.onRow(row.page) }
            }
        }
    }

    private class HeadingHolder(view: View) : RecyclerView.ViewHolder(view) {
        val text: TextView = view.findViewById(R.id.heading_tv)
    }

    /** A page in a list, on this screen and on the start page. */
    class PageHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val icon: SiteIconView = view.findViewById(R.id.history_icon)
        private val title: TextView = view.findViewById(R.id.history_tv_title)
        private val url: TextView = view.findViewById(R.id.history_tv_url)
        val button: ImageButton = view.findViewById(R.id.history_btn_remove)

        fun bind(page: Page, onClick: () -> Unit) {
            icon.show(page.url)
            title.text = PageText.title(page.url, page.title)
            url.text = PageText.plain(page.url)
            itemView.setOnClickListener { onClick() }
        }
    }

    private companion object {
        const val HEADING = 0
        const val ENTRY = 1
        const val ANIM_MS = 160L

        val DIFF = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(old: Row, new: Row) =
                if (old is Row.Entry && new is Row.Entry) old.page.url == new.page.url else old == new

            override fun areContentsTheSame(old: Row, new: Row) = old == new
        }
    }
}
