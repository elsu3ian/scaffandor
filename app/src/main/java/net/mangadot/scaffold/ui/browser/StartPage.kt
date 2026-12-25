package net.mangadot.scaffold.ui.browser

import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import net.mangadot.scaffold.R
import net.mangadot.scaffold.data.db.entity.BrowserHistoryEntity
import net.mangadot.scaffold.databinding.LayoutBrowserStartBinding

/** What a new tab opens on: a search box, the sites used most and the last few pages. Incognito gets neither list. */
class StartPage(
    private val activity: AppCompatActivity,
    private val binding: LayoutBrowserStartBinding,
    private val onOpen: (String) -> Unit,
    private val onNewTab: (String, Boolean) -> Unit,
    onSearch: () -> Unit,
    onAllHistory: () -> Unit
) {

    private val density = activity.resources.displayMetrics.density
    private var sites: List<KnownPage> = emptyList()
    private var recent: List<BrowserHistoryEntity> = emptyList()

    init {
        binding.startBtnSearch.setOnClickListener { onSearch() }
        binding.startBtnAllHistory.setOnClickListener { onAllHistory() }
        // Turning the phone makes room for more of them in a row
        binding.startSites.addOnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) view.post { layOutSites() }
        }
    }

    fun show(visible: Boolean, incognito: Boolean) {
        binding.root.visibility = if (visible) View.VISIBLE else View.GONE
        binding.startNormal.visibility = if (incognito) View.GONE else View.VISIBLE
        binding.startIncognito.visibility = if (incognito) View.VISIBLE else View.GONE
        // A site's icon may have come in since the shortcuts were drawn
        if (visible && !incognito) layOutSites()
    }

    fun update(sites: List<KnownPage>, recent: List<BrowserHistoryEntity>) {
        this.recent = recent
        if (sites != this.sites) {
            this.sites = sites
            layOutSites()
        }
        binding.startSitesTitle.visibility = if (sites.isEmpty()) View.GONE else View.VISIBLE
        binding.startSites.visibility = if (sites.isEmpty()) View.GONE else View.VISIBLE
        binding.startTvEmpty.visibility = if (recent.isEmpty()) View.VISIBLE else View.GONE
        binding.startBtnAllHistory.visibility = if (recent.isEmpty()) View.GONE else View.VISIBLE
        val inflater = LayoutInflater.from(activity)
        // Rows are filled again rather than built again, as this runs with every page visited
        while (binding.startRecent.childCount > recent.size) binding.startRecent.removeViewAt(binding.startRecent.childCount - 1)
        recent.forEachIndexed { index, visit ->
            val row = binding.startRecent.getChildAt(index)
                ?: inflater.inflate(R.layout.item_browser_history, binding.startRecent, false).also(binding.startRecent::addView)
            PageList.PageHolder(row).bind(PageList.Page(visit.url, visit.title)) { onOpen(visit.url) }
        }
    }

    private fun layOutSites() {
        binding.startSites.removeAllViews()
        val width = binding.startSites.width.takeIf { it > 0 } ?: return
        val across = (width / (CELL_DP * density)).toInt().coerceIn(4, 8)
        sites.chunked(across).forEach { line ->
            val row = LinearLayout(activity)
            for (i in 0 until across) {
                val params = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                row.addView(line.getOrNull(i)?.let(::cell) ?: Space(activity), params)
            }
            binding.startSites.addView(row)
        }
    }

    private fun cell(site: KnownPage) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(4), dp(8), dp(4), dp(8))
        contentDescription = site.title
        addView(SiteIconView(activity).apply { show(site.url) }, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(TextView(activity).apply {
            text = site.title
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
            setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
        })
        setOnClickListener { onOpen(site.url) }
        setOnLongClickListener {
            BrowserSheet(activity).header(site.title, null, site.url).divider()
                .row(R.drawable.ic_add, "Open in new tab") { onNewTab(site.url, false) }
                .row(R.drawable.ic_incognito, "Open in incognito tab") { onNewTab(site.url, true) }
                .row(R.drawable.ic_close, "Remove shortcut") {
                    BrowserPrefs.hideSite(activity, PageText.site(site.url))
                    update(sites - site, recent)
                }
                .show()
            true
        }
    }

    private fun dp(value: Int) = (value * density).toInt()

    private companion object {
        const val CELL_DP = 84
    }
}
