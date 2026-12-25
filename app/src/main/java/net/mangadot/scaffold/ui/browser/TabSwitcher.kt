package net.mangadot.scaffold.ui.browser

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import net.mangadot.scaffold.R
import net.mangadot.scaffold.databinding.LayoutTabSwitcherBinding
import net.mangadot.scaffold.ui.theme.CosmicAccent
import net.mangadot.scaffold.ui.theme.CosmicThemeStore
import kotlin.math.abs

/** Every open tab as a card, with incognito ones on a side of their own. */
class TabSwitcher(
    private val binding: LayoutTabSwitcherBinding,
    private val tabs: () -> List<BrowserTab>,
    private val current: () -> BrowserTab,
    private val onSelect: (BrowserTab) -> Unit,
    private val onClose: (BrowserTab) -> Unit,
    private val onNew: (incognito: Boolean) -> Unit,
    private val onCloseAll: (incognito: Boolean) -> Unit
) {

    private val context = binding.root.context
    private val density = context.resources.displayMetrics.density
    private val adapter = Cards()
    private val grid = GridLayoutManager(context, 2)
    private var incognito = false

    val isShowing: Boolean
        get() = binding.root.visibility == View.VISIBLE

    init {
        binding.switcherRvTabs.layoutManager = grid
        binding.switcherRvTabs.adapter = adapter
        binding.switcherBtnBack.setOnClickListener { hide() }
        binding.switcherBtnNormal.setOnClickListener { pick(incognito = false) }
        binding.switcherBtnIncognito.setOnClickListener { pick(incognito = true) }
        binding.switcherBtnNew.setOnClickListener { onNew(incognito) }
        binding.switcherBtnCloseAll.setOnClickListener { onCloseAll(incognito) }
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            override fun onMove(list: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder) = false

            // Measured against the whole list's width, where half a card is what feels like enough
            override fun getSwipeThreshold(holder: RecyclerView.ViewHolder) = 0.5f / grid.spanCount

            override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) {
                adapter.shown.getOrNull(holder.adapterPosition)?.let(onClose)
            }

            override fun onChildDraw(
                canvas: android.graphics.Canvas, list: RecyclerView, holder: RecyclerView.ViewHolder,
                dX: Float, dY: Float, state: Int, active: Boolean
            ) {
                super.onChildDraw(canvas, list, holder, dX, dY, state, active)
                holder.itemView.alpha = 1f - (abs(dX) / holder.itemView.width).coerceIn(0f, 1f) * 0.8f
            }

            override fun clearView(list: RecyclerView, holder: RecyclerView.ViewHolder) {
                super.clearView(list, holder)
                holder.itemView.alpha = 1f
            }
        }).attachToRecyclerView(binding.switcherRvTabs)
    }

    fun show() {
        incognito = current().incognito
        CosmicThemeStore.load(context).applyBackground(binding.root)
        // As many as fit at a readable width, so a turned phone or a tablet shows more
        grid.spanCount = ((binding.root.rootView.width / density) / CARD_DP).toInt().coerceIn(2, 5)
        refresh()
        grid.scrollToPosition(adapter.shown.indexOf(current()).coerceAtLeast(0))
        binding.root.animate().cancel()
        binding.root.visibility = View.VISIBLE
        binding.root.alpha = 0f
        binding.switcherRvTabs.scaleX = GROWN
        binding.switcherRvTabs.scaleY = GROWN
        binding.root.animate().alpha(1f).setDuration(ANIM_MS).withEndAction(null).start()
        binding.switcherRvTabs.animate().scaleX(1f).scaleY(1f).setDuration(ANIM_MS).setInterpolator(DecelerateInterpolator()).start()
    }

    fun hide() {
        if (!isShowing) return
        binding.root.animate().alpha(0f).setDuration(ANIM_MS).withEndAction { binding.root.visibility = View.GONE }.start()
        binding.switcherRvTabs.animate().scaleX(GROWN).scaleY(GROWN).setDuration(ANIM_MS).start()
    }

    private fun pick(incognito: Boolean) {
        this.incognito = incognito
        refresh()
    }

    /** After a tab opened, closed or came back. */
    fun refresh() {
        val (hidden, normal) = tabs().partition { it.incognito }
        if (hidden.isEmpty()) incognito = false
        val accent = CosmicAccent.color
        val quiet = ContextCompat.getColor(context, R.color.text_muted)
        binding.switcherBtnNormal.text = if (normal.size == 1) "1 tab" else "${normal.size} tabs"
        binding.switcherBtnNormal.setTextColor(if (incognito) quiet else accent)
        binding.switcherBtnIncognito.text = "Incognito ${hidden.size}"
        binding.switcherBtnIncognito.visibility = if (hidden.isEmpty()) View.GONE else View.VISIBLE
        binding.switcherBtnIncognito.setTextColor(if (incognito) accent else quiet)
        binding.switcherTvNew.text = if (incognito) "New incognito tab" else "New tab"
        binding.switcherBtnNew.background = GradientDrawable().apply {
            cornerRadius = 24 * density
            setColor(accent)
        }
        val shown = if (incognito) hidden else normal
        adapter.show(shown)
        binding.switcherTvEmpty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        binding.switcherBtnCloseAll.visibility = if (shown.isEmpty()) View.INVISIBLE else View.VISIBLE
    }

    private inner class Cards : RecyclerView.Adapter<Card>() {

        var shown: List<BrowserTab> = emptyList()
            private set

        fun show(tabs: List<BrowserTab>) {
            val old = shown
            shown = tabs
            val change = androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
                override fun getOldListSize() = old.size
                override fun getNewListSize() = tabs.size
                override fun areItemsTheSame(from: Int, to: Int) = old[from] === tabs[to]
                // A tab changes in place, title and picture alike, so what a card shows can't be compared
                override fun areContentsTheSame(from: Int, to: Int) = false
            })
            change.dispatchUpdatesTo(this)
        }

        override fun getItemCount() = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Card(LayoutInflater.from(parent.context).inflate(R.layout.item_browser_tab, parent, false)).also { card ->
                card.preview.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ -> fitTop(view as ImageView) }
            }

        override fun onBindViewHolder(card: Card, position: Int) {
            val tab = shown[position]
            val name = tab.url?.let { PageText.title(it, tab.title) } ?: "New tab"
            card.itemView.alpha = 1f
            card.title.text = name
            if (tab.url == null) card.icon.picture(R.drawable.ic_home) else card.icon.show(tab.url, tab.icon)
            card.preview.setImageBitmap(tab.preview)
            fitTop(card.preview)
            card.site.visibility = if (tab.preview == null) View.VISIBLE else View.GONE
            card.site.text = tab.url?.let(PageText::site) ?: "Start page"
            val selected = tab === current()
            card.itemView.foreground = GradientDrawable().apply {
                cornerRadius = 14 * density
                setStroke(
                    ((if (selected) 2 else 1) * density).toInt().coerceAtLeast(1),
                    if (selected) CosmicAccent.color else ContextCompat.getColor(context, R.color.border_primary)
                )
            }
            card.itemView.contentDescription = if (selected) "$name, open now" else name
            card.itemView.setOnClickListener { onSelect(tab) }
            card.close.contentDescription = "Close $name"
            card.close.setOnClickListener { onClose(tab) }
        }
    }

    /** Lines a page's picture up with the top of its card, where a page says what it is. */
    private fun fitTop(view: ImageView) {
        val picture = view.drawable ?: return
        if (view.width == 0 || picture.intrinsicWidth <= 0) return
        val scale = maxOf(view.width.toFloat() / picture.intrinsicWidth, view.height.toFloat() / picture.intrinsicHeight)
        view.imageMatrix = Matrix().apply { setScale(scale, scale) }
    }

    private class Card(view: View) : RecyclerView.ViewHolder(view) {
        val icon: SiteIconView = view.findViewById(R.id.tab_icon)
        val title: TextView = view.findViewById(R.id.tab_tv_title)
        val site: TextView = view.findViewById(R.id.tab_tv_site)
        val preview: ImageView = view.findViewById(R.id.tab_iv_preview)
        val close: ImageButton = view.findViewById(R.id.tab_btn_close)

        init {
            view.clipToOutline = true
        }
    }

    companion object {
        private const val CARD_DP = 190
        private const val ANIM_MS = 160L
        private const val GROWN = 1.06f
        private const val PREVIEW_WIDTH = 360

        /** A picture of [page] as it stands on screen, for its card. Null when Android won't take one. */
        fun picture(activity: Activity, page: View, then: (Bitmap?) -> Unit) {
            val at = IntArray(2).also(page::getLocationInWindow)
            // Cards are a little taller than they're wide, and show a page from the top of the screen
            val height = minOf(page.height, (page.width * PREVIEW_SHAPE).toInt())
            if (page.width <= 0 || height <= 0) return then(null)
            val picture = Bitmap.createBitmap(PREVIEW_WIDTH, (PREVIEW_WIDTH * height / page.width).coerceAtLeast(1), Bitmap.Config.RGB_565)
            val area = Rect(at[0], at[1], at[0] + page.width, at[1] + height)
            runCatching {
                PixelCopy.request(activity.window, area, picture, { result ->
                    then(picture.takeIf { result == PixelCopy.SUCCESS })
                }, Handler(Looper.getMainLooper()))
            }.onFailure { then(null) }
        }

        private const val PREVIEW_SHAPE = 1.2f
    }
}
