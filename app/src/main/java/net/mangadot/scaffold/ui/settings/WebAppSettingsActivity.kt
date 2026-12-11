package net.mangadot.scaffold.ui.settings

import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import net.mangadot.scaffold.R
import net.mangadot.scaffold.data.db.AppDatabase
import net.mangadot.scaffold.data.db.entity.WebAppEntity
import net.mangadot.scaffold.data.repository.WebAppRepository
import net.mangadot.scaffold.data.settings.GlobalWebSettingsStore
import net.mangadot.scaffold.data.settings.WebAppSettings
import net.mangadot.scaffold.data.settings.ownSettings
import net.mangadot.scaffold.data.settings.withSettings
import net.mangadot.scaffold.databinding.ActivityWebAppSettingsBinding
import net.mangadot.scaffold.engine.AppDomains
import net.mangadot.scaffold.engine.AppIcons
import net.mangadot.scaffold.engine.AppLock
import net.mangadot.scaffold.engine.AppProfiles
import net.mangadot.scaffold.engine.AppStyling
import net.mangadot.scaffold.engine.CustomTabLauncher
import net.mangadot.scaffold.ui.container.AppTasks
import net.mangadot.scaffold.ui.theme.CosmicActivity
import net.mangadot.scaffold.ui.theme.CosmicThemeStore
import net.mangadot.scaffold.ui.theme.applyHeader
import net.mangadot.scaffold.ui.theme.dialogField
import net.mangadot.scaffold.ui.theme.showCosmic

/**
 * One app's settings, or the global defaults when no app id is passed.
 * Changes apply on Save and take effect the next time the app opens.
 */
class WebAppSettingsActivity : CosmicActivity() {

    private lateinit var binding: ActivityWebAppSettingsBinding
    private lateinit var repository: WebAppRepository
    private var app: WebAppEntity? = null
    private val toggles = mutableMapOf<String, MaterialSwitch>()
    private val toggleRows = mutableListOf<View>()
    private var ownLogin: MaterialSwitch? = null
    private var useCustomTab: MaterialSwitch? = null
    private var requireUnlock: MaterialSwitch? = null
    private var wasLockedInitially = false
    private var forceDark: MaterialSwitch? = null
    private var pendingCustomCss: String? = null
    private var customCssSubtitle: TextView? = null
    private var pendingAllowedDomains: String? = null
    private var pickedIcon: Bitmap? = null
    private var resetIcon = false

    private val pickIconLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val decoded = AppIcons.decode(this@WebAppSettingsActivity, uri)
            if (decoded == null) {
                Toast.makeText(this@WebAppSettingsActivity, "Couldn't read that image", Toast.LENGTH_SHORT).show()
            } else {
                pickedIcon = decoded
                resetIcon = false
                binding.appSettingsIvIcon.setImageBitmap(decoded)
                binding.appSettingsIvIcon.visibility = View.VISIBLE
                binding.appSettingsTvMonogram.visibility = View.GONE
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWebAppSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        CosmicThemeStore.load(this).let { theme ->
            theme.applyBackground(binding.appSettingsRootLayout)
            theme.applyHeader(binding.appSettingsHeaderLayout, binding.appSettingsScroll, overlay = true)
        }
        repository = WebAppRepository(AppDatabase.getInstance(this).webAppDao())

        ViewCompat.setOnApplyWindowInsetsListener(binding.appSettingsRootLayout) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val density = resources.displayMetrics.density
            binding.appSettingsHeaderLayout.setPadding(
                binding.appSettingsHeaderLayout.paddingLeft,
                bars.top + (12 * density).toInt(),
                binding.appSettingsHeaderLayout.paddingRight,
                (12 * density).toInt()
            )
            binding.appSettingsScroll.setPadding(
                binding.appSettingsScroll.paddingLeft,
                binding.appSettingsScroll.paddingTop,
                binding.appSettingsScroll.paddingRight,
                bars.bottom
            )
            insets
        }

        buildToggles()
        binding.appSettingsBtnBack.setOnClickListener { finish() }
        binding.appSettingsBtnSave.setOnClickListener { save() }
        binding.appSettingsSwitchOverride.setOnCheckedChangeListener { _, _ -> updateEnabledState() }

        val appId = intent.getStringExtra(EXTRA_APP_ID)
        if (appId == null) {
            binding.appSettingsEtUrl.setText("https://*")
            binding.appSettingsEtUrl.isEnabled = false
            binding.appSettingsEtLabel.setText("All apps")
            binding.appSettingsEtLabel.isEnabled = false
            binding.appSettingsRowIcon.visibility = View.GONE
            binding.appSettingsRowOverride.visibility = View.GONE
            show(GlobalWebSettingsStore.load(this))
        } else {
            if (AppProfiles.supported) addOwnLoginToggle(appId)
            addCustomTabToggle(appId)
            addLockAppToggle(appId)
            addAllowedDomainsRow(appId)
            if (AppStyling.forceDarkSupported) addForceDarkToggle(appId)
            addCustomCssRow(appId)
            binding.appSettingsBtnChangeIcon.setOnClickListener { pickIconLauncher.launch("image/*") }
            binding.appSettingsBtnResetIcon.setOnClickListener {
                pickedIcon = null
                resetIcon = true
                binding.appSettingsIvIcon.visibility = View.GONE
                binding.appSettingsTvMonogram.visibility = View.VISIBLE
                Toast.makeText(this, "Icon will reset when saved", Toast.LENGTH_SHORT).show()
            }
            lifecycleScope.launch {
                val loaded = repository.getWebAppById(appId).firstOrNull()
                if (loaded == null) {
                    finish()
                    return@launch
                }
                app = loaded
                binding.appSettingsEtUrl.setText(loaded.url)
                binding.appSettingsEtLabel.setText(loaded.name)
                binding.appSettingsTvMonogram.text = loaded.name.take(2).uppercase().ifEmpty { "SC" }
                AppIcons.bind(binding.appSettingsIvIcon, binding.appSettingsTvMonogram, loaded)
                binding.appSettingsSwitchOverride.isChecked = loaded.overrideGlobal
                show(if (loaded.overrideGlobal) loaded.ownSettings() else GlobalWebSettingsStore.load(this@WebAppSettingsActivity))
            }
        }
        updateEnabledState()
    }

    private fun buildToggles() {
        addToggle(binding.appSettingsGroupSecurity, KEY_JS, "Run JavaScript")
        addToggle(binding.appSettingsGroupSecurity, KEY_THIRD_PARTY, "Block files from other sites", "Can break sites that load their images or videos from elsewhere")
        addToggle(binding.appSettingsGroupSecurity, KEY_HTTP, "Allow insecure pages", "When off, links open the secure version")
        addToggle(binding.appSettingsGroupSecurity, KEY_LOCATION, "Allow location")
        addToggle(binding.appSettingsGroupSecurity, KEY_DRM, "Allow protected video", "Needed by some streaming sites")
        addToggle(binding.appSettingsGroupSecurity, KEY_CAMERA, "Allow camera", "Android asks for permission the first time")
        addToggle(binding.appSettingsGroupSecurity, KEY_MIC, "Allow microphone", "Android asks for permission the first time")
        addToggle(binding.appSettingsGroupCookies, KEY_COOKIES, "Accept cookies")
        addToggle(binding.appSettingsGroupCookies, KEY_THIRD_COOKIES, "Accept cookies from other sites")
        addToggle(binding.appSettingsGroupCookies, KEY_ADBLOCK, "Block ads")
        addToggle(binding.appSettingsGroupDisplay, KEY_FULLSCREEN, "Fullscreen", "Hides the status and navigation bars")
        addToggle(binding.appSettingsGroupDisplay, KEY_ZOOM, "Pinch to zoom")
        addToggle(binding.appSettingsGroupDisplay, KEY_DESKTOP, "Ask for the desktop site")
        addToggle(binding.appSettingsGroupDisplay, KEY_DATA_SAVER, "Don't load images", "Saves data")
    }

    private fun addToggle(group: LinearLayout, key: String, title: String, subtitle: String? = null) {
        val row = layoutInflater.inflate(R.layout.item_settings_toggle, group, false)
        row.findViewById<TextView>(R.id.toggle_tv_title).text = title
        row.findViewById<TextView>(R.id.toggle_tv_subtitle).apply {
            text = subtitle
            visibility = if (subtitle == null) View.GONE else View.VISIBLE
        }
        toggles[key] = row.findViewById(R.id.toggle_switch)
        toggleRows += row
        group.addView(row)
    }

    // Not one of the switches the global defaults cover: whose login an app uses is always its own choice
    private fun addOwnLoginToggle(appId: String) {
        val group = binding.appSettingsGroupCookies
        val row = layoutInflater.inflate(R.layout.item_settings_toggle, group, false)
        row.findViewById<TextView>(R.id.toggle_tv_title).text = "Separate login"
        row.findViewById<TextView>(R.id.toggle_tv_subtitle).text =
            "Keep this app's own sign-ins instead of sharing them with the browser and other apps. For a second account."
        ownLogin = row.findViewById<MaterialSwitch>(R.id.toggle_switch).apply {
            isChecked = AppProfiles.keepsOwnLogin(this@WebAppSettingsActivity, appId)
        }
        group.addView(row, 0)
    }

    private fun addCustomTabToggle(appId: String) {
        val group = binding.appSettingsGroupCookies
        val row = layoutInflater.inflate(R.layout.item_settings_toggle, group, false)
        val browser = CustomTabLauncher.preferredBrowser(this)
        row.findViewById<TextView>(R.id.toggle_tv_title).text = "Open in ${browser.label}"
        row.findViewById<TextView>(R.id.toggle_tv_subtitle).text =
            "Uses Chrome, Brave, or Edge instead of WebView for sites that block WebView (like Cloudflare WAF)."
        useCustomTab = row.findViewById<MaterialSwitch>(R.id.toggle_switch).apply {
            isChecked = CustomTabLauncher.usesCustomTab(this@WebAppSettingsActivity, appId)
        }
        val insertIndex = if (ownLogin != null) 1 else 0
        group.addView(row, insertIndex)
    }

    private fun addLockAppToggle(appId: String) {
        val group = binding.appSettingsGroupSecurity
        val row = layoutInflater.inflate(R.layout.item_settings_toggle, group, false)
        row.findViewById<TextView>(R.id.toggle_tv_title).text = "Require unlock"
        row.findViewById<TextView>(R.id.toggle_tv_subtitle).text =
            "Ask for biometrics or device PIN when opening this app."
        wasLockedInitially = AppLock.isAppLocked(this, appId)
        var ignore = false
        requireUnlock = row.findViewById<MaterialSwitch>(R.id.toggle_switch).apply {
            isChecked = wasLockedInitially
            setOnCheckedChangeListener { _, checked ->
                if (ignore) return@setOnCheckedChangeListener
                if (checked && !AppLock.canAuthenticate(this@WebAppSettingsActivity)) {
                    ignore = true
                    isChecked = false
                    ignore = false
                    Toast.makeText(
                        this@WebAppSettingsActivity,
                        "Set up a screen lock (PIN, pattern, or fingerprint) in Android Settings first.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        group.addView(row, 0)
    }

    private fun addAllowedDomainsRow(appId: String) {
        val group = binding.appSettingsGroupSecurity
        val row = layoutInflater.inflate(R.layout.item_settings_toggle, group, false)
        row.findViewById<View>(R.id.toggle_switch).visibility = View.GONE
        row.findViewById<TextView>(R.id.toggle_tv_title).text = "Allowed extra domains"
        val current = AppDomains.rawText(this, appId)
        pendingAllowedDomains = current
        val subtitle = row.findViewById<TextView>(R.id.toggle_tv_subtitle).apply {
            val count = AppDomains.parseRules(current).size
            text = if (count == 0) "Stay in-app for extra SSO or companion hosts" else "$count extra host(s) stay inside this app"
            visibility = View.VISIBLE
        }
        row.setOnClickListener {
            val editor = android.widget.EditText(this).apply {
                setText(pendingAllowedDomains.orEmpty())
                hint = "login.example.com\n*.cdn.example.net"
                typeface = android.graphics.Typeface.MONOSPACE
                textSize = 12f
                minLines = 4
                maxLines = 10
                gravity = android.view.Gravity.TOP or android.view.Gravity.START
                setTextColor(androidx.core.content.ContextCompat.getColor(this@WebAppSettingsActivity, R.color.text_primary))
                setHintTextColor(androidx.core.content.ContextCompat.getColor(this@WebAppSettingsActivity, R.color.text_muted))
            }
            AlertDialog.Builder(this)
                .setTitle("Allowed extra domains")
                .setMessage("Hosts listed here (one per line) open inside this app instead of the in-app browser.")
                .setView(dialogField(editor))
                .setPositiveButton("Apply") { _, _ ->
                    val next = editor.text.toString()
                    pendingAllowedDomains = next
                    val count = AppDomains.parseRules(next).size
                    subtitle.text = if (count == 0) "Stay in-app for extra SSO or companion hosts" else "$count extra host(s) stay inside this app"
                }
                .setNeutralButton("Clear") { _, _ ->
                    pendingAllowedDomains = ""
                    subtitle.text = "Stay in-app for extra SSO or companion hosts"
                }
                .setNegativeButton(android.R.string.cancel, null)
                .showCosmic()
        }
        group.addView(row)
    }

    private fun addForceDarkToggle(appId: String) {
        val group = binding.appSettingsGroupDisplay
        val row = layoutInflater.inflate(R.layout.item_settings_toggle, group, false)
        row.findViewById<TextView>(R.id.toggle_tv_title).text = "Force dark mode"
        row.findViewById<TextView>(R.id.toggle_tv_subtitle).text =
            "Darkens light-only websites automatically using Android WebView algorithmic darkening."
        forceDark = row.findViewById<MaterialSwitch>(R.id.toggle_switch).apply {
            isChecked = AppStyling.isForceDark(this@WebAppSettingsActivity, appId)
        }
        group.addView(row)
    }

    private fun addCustomCssRow(appId: String) {
        val group = binding.appSettingsGroupDisplay
        val row = layoutInflater.inflate(R.layout.item_settings_toggle, group, false)
        row.findViewById<View>(R.id.toggle_switch).visibility = View.GONE
        row.findViewById<TextView>(R.id.toggle_tv_title).text = "Custom CSS"
        val currentCss = AppStyling.customCss(this, appId)
        pendingCustomCss = currentCss
        val subtitle = row.findViewById<TextView>(R.id.toggle_tv_subtitle).apply {
            text = if (currentCss.isBlank()) "None (tap to add CSS overrides)" else "${currentCss.lines().size} line(s) configured"
            visibility = View.VISIBLE
        }
        customCssSubtitle = subtitle
        row.setOnClickListener {
            val editor = android.widget.EditText(this).apply {
                setText(pendingCustomCss.orEmpty())
                hint = "body { background: #000 !important; }"
                typeface = android.graphics.Typeface.MONOSPACE
                textSize = 12f
                minLines = 5
                maxLines = 12
                gravity = android.view.Gravity.TOP or android.view.Gravity.START
                setTextColor(androidx.core.content.ContextCompat.getColor(this@WebAppSettingsActivity, R.color.text_primary))
                setHintTextColor(androidx.core.content.ContextCompat.getColor(this@WebAppSettingsActivity, R.color.text_muted))
            }
            AlertDialog.Builder(this)
                .setTitle("Custom CSS")
                .setView(dialogField(editor))
                .setPositiveButton("Apply") { _, _ ->
                    val next = editor.text.toString().trim()
                    pendingCustomCss = next
                    subtitle.text = if (next.isEmpty()) "None (tap to add CSS overrides)" else "${next.lines().size} line(s) configured"
                }
                .setNeutralButton("Clear") { _, _ ->
                    pendingCustomCss = ""
                    subtitle.text = "None (tap to add CSS overrides)"
                }
                .setNegativeButton(android.R.string.cancel, null)
                .showCosmic()
        }
        group.addView(row)
    }

    private fun updateEnabledState() {
        val editable = intent.getStringExtra(EXTRA_APP_ID) == null || binding.appSettingsSwitchOverride.isChecked
        toggleRows.forEach { it.alpha = if (editable) 1f else 0.45f }
        toggles.values.forEach { it.isEnabled = editable }
    }

    private fun show(settings: WebAppSettings) {
        toggles.getValue(KEY_JS).isChecked = settings.javascript
        toggles.getValue(KEY_THIRD_PARTY).isChecked = settings.blockThirdParty
        toggles.getValue(KEY_HTTP).isChecked = settings.allowHttp
        toggles.getValue(KEY_LOCATION).isChecked = settings.allowLocation
        toggles.getValue(KEY_DRM).isChecked = settings.allowDrm
        toggles.getValue(KEY_CAMERA).isChecked = settings.allowCamera
        toggles.getValue(KEY_MIC).isChecked = settings.allowMic
        toggles.getValue(KEY_COOKIES).isChecked = settings.acceptCookies
        toggles.getValue(KEY_THIRD_COOKIES).isChecked = settings.thirdPartyCookies
        toggles.getValue(KEY_ADBLOCK).isChecked = settings.adblock
        toggles.getValue(KEY_FULLSCREEN).isChecked = settings.fullscreen
        toggles.getValue(KEY_ZOOM).isChecked = settings.pinchZoom
        toggles.getValue(KEY_DESKTOP).isChecked = settings.desktop
        toggles.getValue(KEY_DATA_SAVER).isChecked = settings.dataSaver
    }

    private fun current() = WebAppSettings(
        javascript = toggles.getValue(KEY_JS).isChecked,
        blockThirdParty = toggles.getValue(KEY_THIRD_PARTY).isChecked,
        allowHttp = toggles.getValue(KEY_HTTP).isChecked,
        allowLocation = toggles.getValue(KEY_LOCATION).isChecked,
        allowDrm = toggles.getValue(KEY_DRM).isChecked,
        allowCamera = toggles.getValue(KEY_CAMERA).isChecked,
        allowMic = toggles.getValue(KEY_MIC).isChecked,
        acceptCookies = toggles.getValue(KEY_COOKIES).isChecked,
        thirdPartyCookies = toggles.getValue(KEY_THIRD_COOKIES).isChecked,
        adblock = toggles.getValue(KEY_ADBLOCK).isChecked,
        fullscreen = toggles.getValue(KEY_FULLSCREEN).isChecked,
        pinchZoom = toggles.getValue(KEY_ZOOM).isChecked,
        desktop = toggles.getValue(KEY_DESKTOP).isChecked,
        dataSaver = toggles.getValue(KEY_DATA_SAVER).isChecked
    )

    private fun save() {
        val existing = app
        if (existing == null) {
            GlobalWebSettingsStore.save(this, current())
            Toast.makeText(this, "Saved for all apps", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val rawUrl = binding.appSettingsEtUrl.text.toString().trim()
        val normalizedUrl = normalizeUrl(rawUrl)
        if (normalizedUrl == null) {
            Toast.makeText(this, "Please enter a valid http:// or https:// address", Toast.LENGTH_SHORT).show()
            return
        }
        val urlChanged = normalizedUrl != existing.url

        val lockSwitch = requireUnlock
        if (wasLockedInitially && lockSwitch != null && !lockSwitch.isChecked) {
            AppLock.authenticateOnce(
                activity = this,
                title = "Remove lock from ${existing.name}",
                subtitle = "Verify your identity before disabling app lock",
                onSuccess = {
                    wasLockedInitially = false
                    finishSave(existing, normalizedUrl, urlChanged)
                }
            )
            return
        }
        finishSave(existing, normalizedUrl, urlChanged)
    }

    private fun finishSave(existing: WebAppEntity, normalizedUrl: String, urlChanged: Boolean) {
        ownLogin?.let { switch ->
            val wasOwn = AppProfiles.keepsOwnLogin(this, existing.id)
            if (wasOwn && !switch.isChecked) {
                AppTasks.restart(this, existing.id)
                AppProfiles.delete(this, existing.id)
            } else {
                AppProfiles.setKeepsOwnLogin(this, existing.id, switch.isChecked)
            }
        }
        requireUnlock?.let { AppLock.setAppLocked(this, existing.id, it.isChecked) }
        forceDark?.let { AppStyling.setForceDark(this, existing.id, it.isChecked) }
        pendingCustomCss?.let { AppStyling.setCustomCss(this, existing.id, it) }
        pendingAllowedDomains?.let { AppDomains.save(this, existing.id, it) }
        useCustomTab?.let { switch ->
            CustomTabLauncher.setUsesCustomTab(this, existing.id, switch.isChecked)
            if (switch.isChecked) AppTasks.restart(this, existing.id)
        }
        val label = binding.appSettingsEtLabel.text.toString().trim().ifEmpty { existing.name }
        val override = binding.appSettingsSwitchOverride.isChecked
        lifecycleScope.launch {
            val newIconUrl = when {
                pickedIcon != null -> AppIcons.save(this@WebAppSettingsActivity, existing.id, pickedIcon!!, custom = true)
                resetIcon -> {
                    AppIcons.delete(this@WebAppSettingsActivity, existing.id)
                    null
                }
                else -> existing.iconUrl
            }
            var updated = existing.copy(
                name = label,
                url = normalizedUrl,
                iconUrl = newIconUrl,
                startUrl = if (urlChanged) null else existing.startUrl,
                scope = if (urlChanged) null else existing.scope,
                overrideGlobal = override
            ).let {
                if (override) it.withSettings(current()) else it
            }
            repository.updateWebApp(updated)
            if (urlChanged) AppTasks.restart(this@WebAppSettingsActivity, existing.id)
            Toast.makeText(this@WebAppSettingsActivity, "Saved ${updated.name} settings", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun normalizeUrl(raw: String): String? {
        if (raw.isEmpty()) return null
        val withScheme = if (raw.contains("://")) raw else "https://$raw"
        val parsed = runCatching { Uri.parse(withScheme) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase()
        if ((scheme != "http" && scheme != "https") || parsed.host.isNullOrBlank()) return null
        return withScheme
    }

    companion object {
        const val EXTRA_APP_ID = "extra_app_id"
        private const val KEY_JS = "js"
        private const val KEY_THIRD_PARTY = "third_party"
        private const val KEY_HTTP = "http"
        private const val KEY_LOCATION = "location"
        private const val KEY_DRM = "drm"
        private const val KEY_CAMERA = "camera"
        private const val KEY_MIC = "mic"
        private const val KEY_COOKIES = "cookies"
        private const val KEY_THIRD_COOKIES = "third_cookies"
        private const val KEY_ADBLOCK = "adblock"
        private const val KEY_FULLSCREEN = "fullscreen"
        private const val KEY_ZOOM = "zoom"
        private const val KEY_DESKTOP = "desktop"
        private const val KEY_DATA_SAVER = "data_saver"
    }
}
