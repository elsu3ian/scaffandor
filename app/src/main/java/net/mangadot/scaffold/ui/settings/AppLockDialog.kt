package net.mangadot.scaffold.ui.settings

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.google.android.material.materialswitch.MaterialSwitch
import net.mangadot.scaffold.R
import net.mangadot.scaffold.engine.AppLock
import net.mangadot.scaffold.ui.theme.showCosmic

/** Settings dialog for configuring global app lock, Recents privacy, and re-lock timeout. */
object AppLockDialog {

    fun show(activity: FragmentActivity, onChanged: () -> Unit) {
        val d = activity.resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, 0, pad, 0)
        }

        fun addSwitchRow(
            title: String,
            subtitle: String,
            checked: Boolean,
            onToggle: (MaterialSwitch, Boolean) -> Unit
        ) {
            val row = activity.layoutInflater.inflate(R.layout.item_settings_toggle, container, false)
            row.findViewById<TextView>(R.id.toggle_tv_title).text = title
            row.findViewById<TextView>(R.id.toggle_tv_subtitle).apply {
                text = subtitle
                visibility = View.VISIBLE
            }
            val sw = row.findViewById<MaterialSwitch>(R.id.toggle_switch)
            sw.isChecked = checked
            sw.setOnCheckedChangeListener { _, isChecked -> onToggle(sw, isChecked) }
            container.addView(row)
        }

        var ignoreGlobalChange = false
        addSwitchRow(
            "Lock Scaffandor",
            "Require biometrics or device PIN to open Scaffandor and all web apps.",
            AppLock.isGlobalEnabled(activity)
        ) { sw, checked ->
            if (ignoreGlobalChange) return@addSwitchRow
            if (checked) {
                if (!AppLock.canAuthenticate(activity)) {
                    ignoreGlobalChange = true
                    sw.isChecked = false
                    ignoreGlobalChange = false
                    Toast.makeText(
                        activity,
                        "Set up a screen lock (PIN, pattern, or fingerprint) in Android Settings first.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@addSwitchRow
                }
                AppLock.setGlobalEnabled(activity, true)
                AppLock.applyWindowPrivacy(activity, null)
                onChanged()
            } else {
                ignoreGlobalChange = true
                sw.isChecked = true
                ignoreGlobalChange = false
                AppLock.authenticateOnce(
                    activity,
                    title = "Turn off app lock",
                    subtitle = "Verify your identity before disabling lock",
                    onSuccess = {
                        ignoreGlobalChange = true
                        sw.isChecked = false
                        ignoreGlobalChange = false
                        AppLock.setGlobalEnabled(activity, false)
                        AppLock.applyWindowPrivacy(activity, null)
                        onChanged()
                    }
                )
            }
        }

        addSwitchRow(
            "Hide in Recents",
            "Blank out locked screens in Recent apps and block screenshots.",
            AppLock.hideInRecents(activity)
        ) { _, checked ->
            AppLock.setHideInRecents(activity, checked)
            AppLock.applyWindowPrivacy(activity, null)
        }

        val timeoutRow = activity.layoutInflater.inflate(R.layout.item_settings_toggle, container, false)
        timeoutRow.findViewById<View>(R.id.toggle_switch).visibility = View.GONE
        timeoutRow.findViewById<TextView>(R.id.toggle_tv_title).text = "Re-lock timeout"
        val timeoutSub = timeoutRow.findViewById<TextView>(R.id.toggle_tv_subtitle).apply {
            text = AppLock.timeoutLabel(AppLock.timeoutMs(activity))
            visibility = View.VISIBLE
        }
        timeoutRow.setOnClickListener {
            val labels = AppLock.TIMEOUT_OPTIONS.map { it.second }.toTypedArray()
            val currentIdx = AppLock.TIMEOUT_OPTIONS
                .indexOfFirst { it.first == AppLock.timeoutMs(activity) }
                .coerceAtLeast(0)
            AlertDialog.Builder(activity)
                .setTitle("Re-lock after leaving")
                .setSingleChoiceItems(labels, currentIdx) { dlg, which ->
                    val chosen = AppLock.TIMEOUT_OPTIONS[which].first
                    AppLock.setTimeoutMs(activity, chosen)
                    timeoutSub.text = AppLock.timeoutLabel(chosen)
                    dlg.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .showCosmic()
        }
        container.addView(timeoutRow)

        val lockedCount = AppLock.lockedAppCount(activity)
        val note = TextView(activity).apply {
            text = when (lockedCount) {
                0 -> "You can also lock individual apps from their Web App Settings."
                1 -> "1 individual app also requires unlock."
                else -> "$lockedCount individual apps also require unlock."
            }
            setTextColor(ContextCompat.getColor(activity, R.color.text_muted))
            textSize = 11f
            setPadding((4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt(), 0)
        }
        container.addView(note)

        AlertDialog.Builder(activity)
            .setTitle("App lock")
            .setView(container)
            .setPositiveButton("Done", null)
            .showCosmic()
    }
}
