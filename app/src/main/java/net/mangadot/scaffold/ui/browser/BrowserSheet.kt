package net.mangadot.scaffold.ui.browser

import android.content.res.ColorStateList
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import net.mangadot.scaffold.R
import net.mangadot.scaffold.ui.theme.CosmicAccent
import net.mangadot.scaffold.ui.theme.CosmicThemeStore
import net.mangadot.scaffold.ui.theme.applyDialogSurface

/** The browser's menus: a sheet of rows with icons, on the same surface as the app's other sheets. */
class BrowserSheet(private val activity: AppCompatActivity) {

    class Button(val icon: Int, val label: String, val enabled: Boolean = true, val lit: Boolean = false, val onClick: () -> Unit)

    private val density = activity.resources.displayMetrics.density
    private val dialog = BottomSheetDialog(activity)
    private val column = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(10), 0, dp(14))
    }

    /** What the sheet is about: a page, a link or a picture. */
    fun header(title: String, detail: String? = null, url: String? = null) = apply {
        val texts = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(title, 15f, R.color.text_primary).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) })
        if (!detail.isNullOrEmpty()) {
            texts.addView(text(detail, 12f, R.color.text_muted).apply { ellipsize = TextUtils.TruncateAt.MIDDLE })
        }
        val row = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(10))
        }
        if (url != null) {
            row.addView(SiteIconView(activity).apply { show(url) }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(14) })
        }
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(row)
    }

    /** Side by side along the top, for what gets used most. */
    fun buttons(buttons: List<Button>) = apply {
        val row = LinearLayout(activity).apply { setPadding(dp(8), dp(2), dp(8), dp(4)) }
        buttons.forEach { button ->
            val cell = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, dp(10))
                setBackgroundResource(selectable(borderless = true))
                contentDescription = button.label
                isEnabled = button.enabled
                alpha = if (button.enabled) 1f else DIMMED
                if (button.enabled) setOnClickListener { choose(button.onClick) }
            }
            cell.addView(icon(button.icon, button.lit), LinearLayout.LayoutParams(dp(22), dp(22)))
            cell.addView(text(button.label, 11f, R.color.text_secondary).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, 0)
            })
            row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        column.addView(row)
    }

    /** [on] makes it a choice that's switched on or off. */
    fun row(icon: Int, label: String, detail: String? = null, on: Boolean? = null, onClick: () -> Unit) = apply {
        val row = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(22), 0, dp(22), 0)
            setBackgroundResource(selectable(borderless = false))
            setOnClickListener { choose(onClick) }
        }
        row.addView(icon(icon, on == true), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(20) })
        row.addView(text(label, 15f, R.color.text_primary), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (detail != null) row.addView(text(detail, 12f, R.color.text_muted))
        if (on != null) {
            row.contentDescription = "$label, ${if (on) "on" else "off"}"
            if (on) row.addView(icon(R.drawable.ic_check, true), LinearLayout.LayoutParams(dp(20), dp(20)))
        }
        column.addView(row)
    }

    fun divider() = apply {
        column.addView(View(activity).apply {
            setBackgroundColor(ContextCompat.getColor(activity, R.color.border_primary))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1)).apply {
            setMargins(dp(20), dp(6), dp(20), dp(6))
        })
    }

    fun show() {
        val root = NestedScrollView(activity).apply { addView(column) }
        dialog.setContentView(root)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
        // Material's own opaque container would hide the rounded, translucent sheet
        dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.background = null
        CosmicThemeStore.load(activity).applyDialogSurface(dialog.window, root, R.drawable.bg_bottom_sheet, isSheet = true)
    }

    private fun choose(action: () -> Unit) {
        dialog.dismiss()
        action()
    }

    private fun text(value: String, size: Float, color: Int) = TextView(activity).apply {
        text = value
        textSize = size
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(ContextCompat.getColor(activity, color))
    }

    private fun icon(drawable: Int, lit: Boolean) = ImageView(activity).apply {
        setImageResource(drawable)
        imageTintList = ColorStateList.valueOf(if (lit) CosmicAccent.color else ContextCompat.getColor(activity, R.color.text_primary))
    }

    private fun selectable(borderless: Boolean): Int {
        val value = TypedValue()
        val name = if (borderless) android.R.attr.selectableItemBackgroundBorderless else android.R.attr.selectableItemBackground
        activity.theme.resolveAttribute(name, value, true)
        return value.resourceId
    }

    private fun dp(value: Int) = (value * density).toInt()

    private companion object {
        const val DIMMED = 0.35f
    }
}
