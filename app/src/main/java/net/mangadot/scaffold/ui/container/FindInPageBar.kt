package net.mangadot.scaffold.ui.container

import android.app.Activity
import android.graphics.Color
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import net.mangadot.scaffold.R

/** Compact top overlay bar for WebView Find in Page (findAllAsync / findNext). */
class FindInPageBar(
    private val activity: Activity,
    private val host: ViewGroup,
    private val webViewProvider: () -> WebView?
) {

    private var bar: LinearLayout? = null
    private var input: EditText? = null
    private var counter: TextView? = null
    private var activeWeb: WebView? = null

    val isShowing: Boolean
        get() = bar?.visibility == View.VISIBLE

    fun show() {
        val web = webViewProvider() ?: return
        activeWeb = web
        val view = bar ?: createBar().also {
            bar = it
            host.addView(
                it,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        web.setFindListener { activeMatchOrdinal, numberOfMatches, _ ->
            counter?.text = if (numberOfMatches == 0) "0/0" else "${activeMatchOrdinal + 1}/$numberOfMatches"
        }
        view.visibility = View.VISIBLE
        view.bringToFront()
        input?.apply {
            requestFocus()
            selectAll()
            val imm = activity.getSystemService(InputMethodManager::class.java)
            imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
        }
        val query = input?.text?.toString().orEmpty()
        if (query.isNotEmpty()) web.findAllAsync(query)
    }

    fun hide() {
        activeWeb?.clearMatches()
        activeWeb?.setFindListener(null)
        activeWeb = null
        input?.let { field ->
            activity.getSystemService(InputMethodManager::class.java)
                .hideSoftInputFromWindow(field.windowToken, 0)
        }
        bar?.visibility = View.GONE
    }

    private fun createBar(): LinearLayout {
        val d = activity.resources.displayMetrics.density
        val padH = (10 * d).toInt()
        val padV = (6 * d).toInt()
        val btnSize = (36 * d).toInt()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_card_solid)
            elevation = 14 * d
            setPadding(padH, padV, padH, padV)
        }

        val edit = EditText(activity).apply {
            hint = "Find in page"
            setHintTextColor(ContextCompat.getColor(activity, R.color.text_muted))
            setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            textSize = 14f
            isSingleLine = true
            background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    val q = s?.toString().orEmpty()
                    val web = activeWeb ?: webViewProvider()
                    if (q.isEmpty()) {
                        web?.clearMatches()
                        counter?.text = ""
                    } else {
                        web?.findAllAsync(q)
                    }
                }
                override fun afterTextChanged(s: Editable?) {}
            })
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    (activeWeb ?: webViewProvider())?.findNext(true)
                    true
                } else false
            }
        }
        input = edit

        val countText = TextView(activity).apply {
            setTextColor(ContextCompat.getColor(activity, R.color.text_muted))
            textSize = 12f
            setPadding((6 * d).toInt(), 0, (6 * d).toInt(), 0)
        }
        counter = countText

        fun makeBtn(iconRes: Int, desc: String, rotationDeg: Float = 0f, onClick: () -> Unit): ImageButton {
            return ImageButton(activity).apply {
                layoutParams = LinearLayout.LayoutParams(btnSize, btnSize)
                setBackgroundColor(Color.TRANSPARENT)
                setImageResource(iconRes)
                setColorFilter(ContextCompat.getColor(activity, R.color.text_primary))
                rotation = rotationDeg
                contentDescription = desc
                setOnClickListener { onClick() }
            }
        }

        val prev = makeBtn(R.drawable.ic_arrow_back, "Previous match", 90f) {
            (activeWeb ?: webViewProvider())?.findNext(false)
        }
        val next = makeBtn(R.drawable.ic_arrow_forward, "Next match", 90f) {
            (activeWeb ?: webViewProvider())?.findNext(true)
        }
        val close = makeBtn(R.drawable.ic_close, "Close find") { hide() }

        root.addView(edit)
        root.addView(countText)
        root.addView(prev)
        root.addView(next)
        root.addView(close)
        return root
    }
}
