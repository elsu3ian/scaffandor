package net.mangadot.scaffold.ui.shelf

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import net.mangadot.scaffold.ui.theme.CosmicBottomSheet
import net.mangadot.scaffold.R
import net.mangadot.scaffold.data.db.entity.WebAppEntity
import net.mangadot.scaffold.data.repository.WebAppRepository
import net.mangadot.scaffold.data.settings.WebAppSettings
import net.mangadot.scaffold.data.settings.effectiveSettings
import net.mangadot.scaffold.data.settings.withSettings
import net.mangadot.scaffold.databinding.LayoutBottomSheetAppActionsBinding
import net.mangadot.scaffold.engine.AppData
import net.mangadot.scaffold.engine.AppIcons
import net.mangadot.scaffold.engine.AppProfiles
import net.mangadot.scaffold.engine.CustomTabLauncher
import net.mangadot.scaffold.ui.container.AppTasks
import net.mangadot.scaffold.ui.theme.showCosmic
import net.mangadot.scaffold.ui.settings.WebAppSettingsActivity
import net.mangadot.scaffold.ui.userscript.UserscriptsActivity

/** An app's options, the same from the shelf and from the list of apps the ball opens. */
fun AppCompatActivity.showAppOptions(
    app: WebAppEntity,
    repository: WebAppRepository,
    onLaunch: (WebAppEntity) -> Unit,
    onUpdated: (WebAppEntity) -> Unit = {},
    onCategoryChanged: () -> Unit = {}
) {
    AppActionBottomSheetDialog(
        app = app,
        onLaunch = onLaunch,
        onDelete = { target -> lifecycleScope.launch { AppTasks.remove(this@showAppOptions, repository, target) } },
        onUpdate = { updated ->
            lifecycleScope.launch {
                repository.updateWebApp(updated)
                onUpdated(updated)
            }
        },
        onCategoryChanged = onCategoryChanged
    ).show(supportFragmentManager, AppActionBottomSheetDialog.TAG)
}

class AppActionBottomSheetDialog(
    private val app: WebAppEntity,
    private val onLaunch: (WebAppEntity) -> Unit,
    private val onDelete: (WebAppEntity) -> Unit,
    private val onUpdate: (WebAppEntity) -> Unit,
    private val onCategoryChanged: () -> Unit = {}
) : CosmicBottomSheet() {

    private var _binding: LayoutBottomSheetAppActionsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = LayoutBottomSheetAppActionsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.sheetTvAppName.text = app.name
        binding.sheetTvAppUrl.text = app.url
        binding.sheetTvIconMonogram.text = extractMonogram(app.name)
        AppIcons.bind(binding.sheetIvAppIcon, binding.sheetTvIconMonogram, app)
        val settings = app.effectiveSettings(requireContext())
        binding.sheetSwitchFullscreen.isChecked = settings.fullscreen
        binding.sheetSwitchAdblock.isChecked = settings.adblock

        // Pick gradient based on app hash
        val drawables = listOf(
            R.drawable.bg_squircle_emerald,
            R.drawable.bg_squircle_purple,
            R.drawable.bg_squircle_orange,
            R.drawable.bg_squircle_cyan,
            R.drawable.bg_squircle_rose
        )
        val bgIndex = Math.abs(app.name.hashCode()) % drawables.size
        binding.sheetIconContainer.setBackgroundResource(drawables[bgIndex])

        // Action 1: Launch
        binding.sheetBtnLaunch.setOnClickListener {
            dismiss()
            onLaunch(app)
        }

        if (CustomTabLauncher.usesCustomTab(requireContext(), app.id)) {
            binding.sheetBtnOpenWebview.visibility = View.VISIBLE
            binding.sheetBtnOpenWebview.setOnClickListener {
                dismiss()
                activity?.let { AppTasks.openInWebView(it, app) }
            }
        }

        // Action 2: Fullscreen Toggle
        binding.sheetSwitchFullscreen.setOnCheckedChangeListener { _, isChecked ->
            applyOverride { it.copy(fullscreen = isChecked) }
        }

        binding.sheetSwitchAdblock.setOnCheckedChangeListener { _, isChecked ->
            applyOverride { it.copy(adblock = isChecked) }
        }

        binding.sheetBtnSettings.setOnClickListener {
            dismiss()
            startActivity(Intent(requireContext(), WebAppSettingsActivity::class.java).apply {
                putExtra(WebAppSettingsActivity.EXTRA_APP_ID, app.id)
            })
        }

        binding.sheetBtnPinShortcut.setOnClickListener {
            pinHomeShortcut()
            dismiss()
        }

        binding.sheetTvCategory.text = ShelfCategories.categoryOf(requireContext(), app.id) ?: "None"
        binding.sheetBtnCategory.setOnClickListener { showCategoryPicker() }

        // Action 3: Userscripts
        binding.sheetBtnUserscripts.setOnClickListener {
            dismiss()
            val intent = Intent(requireContext(), UserscriptsActivity::class.java).apply {
                putExtra(UserscriptsActivity.EXTRA_FILTER_DOMAIN, Uri.parse(app.url).host ?: "")
            }
            startActivity(intent)
        }

        binding.sheetBtnClearCache.setOnClickListener {
            val context = requireContext().applicationContext
            AppData.clearCache(context, app)
            Toast.makeText(context, "Cache cleared for ${app.name}", Toast.LENGTH_SHORT).show()
        }

        binding.sheetBtnClearData.setOnClickListener {
            val context = requireContext()
            dismiss()
            val sharesLogin = !AppProfiles.keepsOwnLogin(context, app.id)
            val message = "${app.name} will be signed out, and what its site saved on this phone is erased. " +
                "It stays on your shelf with its settings." +
                if (sharesLogin) " Apps that share sign-ins stay signed in to their own sites." else ""
            AlertDialog.Builder(context)
                .setTitle("Clear ${app.name}'s data?")
                .setMessage(message)
                .setPositiveButton("Clear data") { _, _ ->
                    AppData.clearData(context.applicationContext, app)
                    Toast.makeText(context, "${app.name}'s data cleared", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .showCosmic()
        }

        // Action 4: Delete
        binding.sheetBtnDelete.setOnClickListener {
            dismiss()
            onDelete(app)
        }
    }

    private fun showCategoryPicker() {
        val ctx = requireContext()
        val existing = (ShelfCategories.allCategories(ctx) + ShelfCategories.SUGGESTIONS).distinct()
        val options = (listOf("None") + existing + "New category...").toTypedArray()
        AlertDialog.Builder(ctx)
            .setTitle("Category for ${app.name}")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        ShelfCategories.setCategory(ctx, app.id, null)
                        binding.sheetTvCategory.text = "None"
                        onCategoryChanged()
                    }
                    options.lastIndex -> {
                        val input = android.widget.EditText(ctx).apply {
                            hint = "e.g. Social, Media, Work"
                            isSingleLine = true
                            setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.text_primary))
                            setHintTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.text_muted))
                        }
                        AlertDialog.Builder(ctx)
                            .setTitle("New category")
                            .setView(net.mangadot.scaffold.ui.theme.dialogField(input))
                            .setPositiveButton("Save") { _, _ ->
                                val name = input.text.toString().trim()
                                if (name.isNotEmpty()) {
                                    ShelfCategories.setCategory(ctx, app.id, name)
                                    binding.sheetTvCategory.text = name
                                    onCategoryChanged()
                                }
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .showCosmic()
                    }
                    else -> {
                        val chosen = options[which]
                        ShelfCategories.setCategory(ctx, app.id, chosen)
                        binding.sheetTvCategory.text = chosen
                        onCategoryChanged()
                    }
                }
            }
            .showCosmic()
    }

    private fun pinHomeShortcut() {
        val context = requireContext().applicationContext
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
            Toast.makeText(context, "Your launcher doesn't support pinned shortcuts", Toast.LENGTH_SHORT).show()
            return
        }
        val icon = app.iconUrl?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { BitmapFactory.decodeFile(it) }.getOrNull() }
            ?.let { IconCompat.createWithBitmap(it) }
            ?: IconCompat.createWithResource(context, R.mipmap.ic_launcher)

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse("scraffold://shortcut/${app.id}")
            putExtra(MainActivity.EXTRA_LAUNCH_APP_ID, app.id)
        }
        val shortcut = ShortcutInfoCompat.Builder(context, "scraffold_app_${app.id}")
            .setShortLabel(app.name.ifBlank { "Web App" })
            .setLongLabel(app.name.ifBlank { app.url })
            .setIcon(icon)
            .setIntent(launchIntent)
            .build()
        ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
        Toast.makeText(context, "Shortcut requested for ${app.name}", Toast.LENGTH_SHORT).show()
    }

    /** A switch flipped here makes this app stop following the global defaults. */
    private fun applyOverride(change: (WebAppSettings) -> WebAppSettings) {
        val current = app.effectiveSettings(requireContext())
        val switches = current.copy(
            fullscreen = binding.sheetSwitchFullscreen.isChecked,
            adblock = binding.sheetSwitchAdblock.isChecked
        )
        onUpdate(app.copy(overrideGlobal = true).withSettings(change(switches)))
    }

    private fun extractMonogram(name: String): String {
        val words = name.trim().split("\\s+".toRegex())
        return when {
            words.size >= 2 -> "${words[0].firstOrNull() ?: 'S'}${words[1].firstOrNull() ?: 'C'}".uppercase()
            name.length >= 2 -> name.take(2).uppercase()
            name.isNotEmpty() -> name.first().uppercase()
            else -> "SC"
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "AppActionBottomSheetDialog"
    }
}
