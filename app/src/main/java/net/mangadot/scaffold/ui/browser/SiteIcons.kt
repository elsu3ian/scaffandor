package net.mangadot.scaffold.ui.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import net.mangadot.scaffold.R
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** The icons sites hand the browser as they load, kept by site for tabs, history, bookmarks and shortcuts. */
object SiteIcons {

    private const val KEPT_IN_MEMORY = 120
    private const val KEPT_ON_DISK = 300
    private const val MAX_SIZE = 96

    private val memory = LruCache<String, Bitmap>(KEPT_IN_MEMORY)
    private val missing = ConcurrentHashMap.newKeySet<String>()
    private val disk = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private fun folder(context: Context) = File(context.cacheDir, "browser_icons")

    private fun file(context: Context, site: String) =
        File(folder(context), site.replace(Regex("[^a-z0-9.-]"), "_").take(100) + ".png")

    fun inMemory(site: String): Bitmap? = memory[site]

    fun load(context: Context, site: String, then: (Bitmap) -> Unit) {
        if (site.isEmpty() || site in missing) return
        val app = context.applicationContext
        disk.execute {
            val icon = memory[site] ?: BitmapFactory.decodeFile(file(app, site).path)?.also { memory.put(site, it) }
            if (icon == null) missing += site else main.post { then(icon) }
        }
    }

    /** A site may offer several sizes, one after the other, and the largest is worth keeping. */
    fun keep(context: Context, site: String, icon: Bitmap) {
        if (site.isEmpty() || icon.width <= 1 || (memory[site]?.width ?: 0) > icon.width) return
        val scaled = scaled(icon)
        memory.put(site, scaled)
        missing -= site
        val app = context.applicationContext
        disk.execute {
            runCatching {
                val folder = folder(app).apply { mkdirs() }
                file(app, site).outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
                val files = folder.listFiles().orEmpty()
                if (files.size > KEPT_ON_DISK) {
                    files.sortedBy { it.lastModified() }.take(files.size - KEPT_ON_DISK).forEach { it.delete() }
                }
            }
        }
    }

    fun scaled(icon: Bitmap): Bitmap {
        val largest = maxOf(icon.width, icon.height)
        if (largest <= MAX_SIZE) return icon
        val by = MAX_SIZE.toFloat() / largest
        return Bitmap.createScaledBitmap(icon, (icon.width * by).toInt().coerceAtLeast(1), (icon.height * by).toInt().coerceAtLeast(1), true)
    }

    /** They tell which sites were visited, so they go when history does. */
    fun clear(context: Context) {
        val app = context.applicationContext
        memory.evictAll()
        disk.execute {
            folder(app).deleteRecursively()
            memory.evictAll()
            missing.clear()
        }
    }
}

/** A site's icon, or the first letter of its name while there isn't one. */
class SiteIconView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {

    private val letter = TextView(context).apply {
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        setTypeface(typeface, Typeface.BOLD)
    }
    private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private var site: String? = null

    init {
        background = GradientDrawable().apply {
            cornerRadius = 8 * resources.displayMetrics.density
            setColor(ContextCompat.getColor(context, R.color.bg_surface_elevated))
            setStroke(resources.displayMetrics.density.toInt().coerceAtLeast(1), ContextCompat.getColor(context, R.color.border_primary))
        }
        addView(letter, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(image, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        letter.setTextSize(TypedValue.COMPLEX_UNIT_PX, h * 0.42f)
        val pad = (h * 0.2f).toInt()
        image.setPadding(pad, pad, pad, pad)
    }

    /** [icon] is a tab's own, which for an incognito one is kept nowhere else. */
    fun show(url: String?, icon: Bitmap? = null) {
        val name = url?.let(PageText::site).orEmpty()
        site = name
        if (name.isEmpty()) return picture(R.drawable.ic_home)
        val ready = icon ?: SiteIcons.inMemory(name)
        if (ready != null) return bitmap(ready)
        image.setImageDrawable(null)
        letter.text = name.first().uppercase()
        SiteIcons.load(context, name) { if (site == name) bitmap(it) }
    }

    fun picture(drawable: Int) {
        site = null
        letter.text = ""
        image.setImageResource(drawable)
        image.setColorFilter(ContextCompat.getColor(context, R.color.text_secondary))
    }

    private fun bitmap(icon: Bitmap) {
        letter.text = ""
        image.clearColorFilter()
        image.setImageBitmap(icon)
    }
}
