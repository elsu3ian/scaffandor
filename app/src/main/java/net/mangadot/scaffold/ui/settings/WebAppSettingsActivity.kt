package net.mangadot.scaffold.ui.settings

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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
import net.mangadot.scaffold.engine.SponsorBlock
import net.mangadot.scaffold.engine.YouTubeLook
import net.mangadot.scaffold.engine.YouTubeModes
import net.mangadot.scaffold.ui.container.AppTasks
import net.mangadot.scaffold.ui.theme.CosmicActivity
import net.mangadot.scaffold.ui.theme.CosmicThemeStore
import net.mangadot.scaffold.ui.theme.applyHeader
import net.mangadot.scaffold.ui.theme.dialogField
import net.mangadot.scaffold.ui.theme.showCosmic

/**
 * One app's settings, or the global defaults when no app id is passed.
 * Each change is saved as it is made. An app that is open takes it over when it is next shown.
 */
class WebAppSettingsActivity : CosmicActivity() {

    private lateinit var binding: ActivityWebAppSettingsBinding
    private lateinit var repository: WebAppRepository
    private var app: WebAppEntity? = null
    private val toggles = mutableMapOf<String, MaterialSwitch>()
    private val toggleRows = mutableListOf<View>()
    private var ownLogin: MaterialSwitch? = null
    private val youTubeModes = mutableMapOf<YouTubeModes.Mode, MaterialSwitch>()
    private var pendingSkips: Set<SponsorBlock.Part>? = null
    private var pendingCustomCss: String? = null
    private var customCssSubtitle: TextView? = null
    private var pendingAllowedDomains: String? = null
    private val saves = Mutex()

    /** The switches are being set to what's stored, which is nothing to save. */
    private var loading = true
    /** A switch is being put back, or off because another took its place. */
    private var settling = false
    private var pickingIcon = false
    /** The page the app has open can't take a change over, so it closes once this screen is left. */
    private var closePageOnLeave = false
    private var modeAtStart: YouTubeModes.Mode? = null

    private val pickIconLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        pickingIcon = false
        val appId = intent.getStringExtra(EXTRA_APP_ID)
        if (uri == null || appId == null) return@registerForActivityResult
        lifecycleScope.launch {
            val decoded = AppIcons.decode(this@WebAppSettingsActivity, uri)
            if (decoded == null) {
                Toast.makeText(this@WebAppSettingsActivity, "Couldn't read that image", Toast.LENGTH_SHORT).show()
            } else {
                binding.appSettingsIvIcon.setImageBitmap(decoded)
                binding.appSettingsIvIcon.visibility = View.VISIBLE
                binding.appSettingsTvMonogram.visibility = View.GONE
                saveApp { it.copy(iconUrl = AppIcons.save(this@WebAppSettingsActivity, appId, decoded, custom = true)) }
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
        binding.appSettingsSwitchOverride.setOnCheckedChangeListener { _, _ ->
            updateEnabledState()
            saveSettings()
        }
        listOf(binding.appSettingsEtUrl, binding.appSettingsEtLabel).forEach { field ->
            field.setOnFocusChangeListener { _, focused -> if (!focused) saveTexts() }
        }
        closePageOnLeave = savedInstanceState?.getBoolean(KEY_CLOSE_PAGE) == true

        val appId = intent.getStringExtra(EXTRA_APP_ID)
        if (appId == null) {
            binding.appSettingsEtUrl.setText("https://*")
            binding.appSettingsEtUrl.isEnabled = false
            binding.appSettingsEtLabel.setText("All apps")
            binding.appSettingsEtLabel.isEnabled = false
            binding.appSettingsRowIcon.visibility = View.GONE
            binding.appSettingsRowOverride.visibility = View.GONE
            show(GlobalWebSettingsStore.load(this))
            loading = false
        } else {
            if (AppProfiles.supported) addOwnLoginToggle(appId)
            addCustomTabToggle(appId)
            addLockAppToggle(appId)
            addAllowedDomainsRow(appId)
            if (AppStyling.forceDarkSupported) addForceDarkToggle(appId)
            addCustomCssRow(appId)
            binding.appSettingsBtnChangeIcon.setOnClickListener {
                pickingIcon = true
                pickIconLauncher.launch("image/*")
            }
            binding.appSettingsBtnResetIcon.setOnClickListener {
                binding.appSettingsIvIcon.visibility = View.GONE
                binding.appSettingsTvMonogram.visibility = View.VISIBLE
                saveApp {
                    AppIcons.delete(this@WebAppSettingsActivity, appId)
                    it.copy(iconUrl = null)
                }
            }
            lifecycleScope.launch {
                val loaded = repository.getWebAppById(appId).firstOrNull()
                if (loaded == null) {
                    finish()
                    return@launch
                }
                app = loaded
                modeAtStart = YouTubeModes.of(this@WebAppSettingsActivity, loaded)
                addSkippedPartsRow(loaded)
                addYouTubeLookRows(loaded)
                addYouTubeToggles(loaded)
                binding.appSettingsEtUrl.setText(loaded.url)
                binding.appSettingsEtLabel.setText(loaded.name)
                binding.appSettingsTvMonogram.text = loaded.name.take(2).uppercase().ifEmpty { "SC" }
                AppIcons.bind(binding.appSettingsIvIcon, binding.appSettingsTvMonogram, loaded)
                binding.appSettingsSwitchOverride.isChecked = loaded.overrideGlobal
                show(if (loaded.overrideGlobal) loaded.ownSettings() else GlobalWebSettingsStore.load(this@WebAppSettingsActivity))
                loading = false
            }
        }
        updateEnabledState()
    }

    override fun onPause() {
        saveTexts()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        val current = app ?: return
        // Opened from inside the app, this screen would close along with its page
        if (!pickingIcon && !isChangingConfigurations && mustClosePage()) {
            closePageOnLeave = false
            modeAtStart = YouTubeModes.of(this, current)
            AppTasks.restart(this, current.id)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_CLOSE_PAGE, mustClosePage())
    }

    // YouTube Music and YouTube are different sites, so a page of one can't become the other
    private fun mustClosePage() =
        closePageOnLeave || app?.let { modeAtStart != null && YouTubeModes.of(this, it) != modeAtStart } == true

    private fun newRow(group: LinearLayout): View {
        val row = layoutInflater.inflate(R.layout.item_settings_toggle, group, false)
        // They all go by one id, so Android would bring every switch back as the last one was, and that would be saved
        row.findViewById<View>(R.id.toggle_switch).isSaveEnabled = false
        return row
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
        val row = newRow(group)
        row.findViewById<TextView>(R.id.toggle_tv_title).text = title
        row.findViewById<TextView>(R.id.toggle_tv_subtitle).apply {
            text = subtitle
            visibility = if (subtitle == null) View.GONE else View.VISIBLE
        }
        toggles[key] = row.findViewById<MaterialSwitch>(R.id.toggle_switch).apply { setOnCheckedChangeListener { _, _ -> saveSettings() } }
        toggleRows += row
        group.addView(row)
    }

    // Not one of the switches the global defaults cover: whose login an app uses is always its own choice
    private fun addOwnLoginToggle(appId: String) {
        val group = binding.appSettingsGroupCookies
        val row = newRow(group)
        row.findViewById<TextView>(R.id.toggle_tv_title).text = "Separate login"
        row.findViewById<TextView>(R.id.toggle_tv_subtitle).text =
            "Keep this app's own sign-ins instead of sharing them with the browser and other apps. For a second account."
        ownLogin = row.findViewById<MaterialSwitch>(R.id.toggle_switch).apply {
            isChecked = AppProfiles.keepsOwnLogin(this@WebAppSettingsActivity, appId)
            setOnCheckedChangeListener { switch, own ->
                when {
                    settling -> {}
                    own -> AppProfiles.setKeepsOwnLogin(this@WebAppSettingsActivity, appId, true)
                    else -> confirmSharedLogin(appId, onCancel = { settle { switch.isChecked = true } })
                }
            }
        }
        group.addView(row, 0)
    }

    /** The one switch that asks, since the sign-ins it erases can't be brought back. */
    private fun confirmSharedLogin(appId: String, onCancel: () -> Unit) {
        var confirmed = false
        AlertDialog.Builder(this)
            .setTitle("Erase this app's sign-ins?")
            .setMessage("It goes back to the sign-ins shared with the browser and other apps. The ones it kept for itself are erased, and its page closes.")
            .setPositiveButton("Erase") { _, _ ->
                confirmed = true
                AppTasks.restart(this, appId)
                AppProfiles.delete(this, appId)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { if (!confirmed) onCancel() }
            .showCosmic()
    }

    private fun settle(change: () -> Unit) {
        settling = true
        change()
        settling = false
    }

    private fun addCustomTabToggle(appId: String) {
        val group = binding.appSettingsGroupCookies
        val row = newRow(group)
        val browser = CustomTabLauncher.preferredBrowser(this)
        row.findViewById<TextView>(R.id.toggle_tv_title).text = "Open in ${browser.label}"
        row.findViewById<TextView>(R.id.toggle_tv_subtitle).text =
            "Uses Chrome, Brave, or Edge instead of WebView for sites that block WebView (like Cloudflare WAF)."
        row.findViewById<MaterialSwitch>(R.id.toggle_switch).apply {
            isChecked = CustomTabLauncher.usesCustomTab(this@WebAppSettingsActivity, appId)
            setOnCheckedChangeListener { _, checked ->
                CustomTabLauncher.setUsesCustomTab(this@WebAppSettingsActivity, appId, checked)
                if (checked) closePageOnLeave = true
            }
        }
        val insertIndex = if (ownLogin != null) 1 else 0
        group.addView(row, insertIndex)
    }

    private fun addLockAppToggle(appId: String) {
        val group = binding.appSettingsGroupSecurity
        val row = newRow(group)
        row.findViewById<TextView>(R.id.toggle_tv_title).text = "Require unlock"
        row.findViewById<TextView>(R.id.toggle_tv_subtitle).text =
            "Ask for biometrics or device PIN when opening this app."
        row.findViewById<MaterialSwitch>(R.id.toggle_switch).apply {
            isChecked = AppLock.isAppLocked(this@WebAppSettingsActivity, appId)
            setOnCheckedChangeListener { _, checked ->
                if (settling) return@setOnCheckedChangeListener
                if (!checked) {
                    AppLock.authenticateOnce(
                        activity = this@WebAppSettingsActivity,
                        title = "Remove lock from ${app?.name ?: "this app"}",
                        subtitle = "Verify your identity before disabling app lock",
                        onSuccess = { AppLock.setAppLocked(this@WebAppSettingsActivity, appId, false) },
                        onCancel = { settle { isChecked = true } }
                    )
                } else if (AppLock.canAuthenticate(this@WebAppSettingsActivity)) {
                    AppLock.setAppLocked(this@WebAppSettingsActivity, appId, true)
                } else {
                    settle { isChecked = false }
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
        val row = newRow(group)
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
                    AppDomains.save(this, appId, next)
                    val count = AppDomains.parseRules(next).size
                    subtitle.text = if (count == 0) "Stay in-app for extra SSO or companion hosts" else "$count extra host(s) stay inside this app"
                }
                .setNeutralButton("Clear") { _, _ ->
                    pendingAllowedDomains = ""
                    AppDomains.save(this, appId, "")
                    subtitle.text = "Stay in-app for extra SSO or companion hosts"
                }
                .setNegativeButton(android.R.string.cancel, null)
                .showCosmic()
        }
        group.addView(row)
    }

    private fun addForceDarkToggle(appId: String) {
        val group = binding.appSettingsGroupDisplay
        val row = newRow(group)
        row.findViewById<TextView>(R.id.toggle_tv_title).text = "Force dark mode"
        row.findViewById<TextView>(R.id.toggle_tv_subtitle).text =
            "Darkens light-only websites automatically using Android WebView algorithmic darkening."
        row.findViewById<MaterialSwitch>(R.id.toggle_switch).apply {
            isChecked = AppStyling.isForceDark(this@WebAppSettingsActivity, appId)
            setOnCheckedChangeListener { _, checked -> AppStyling.setForceDark(this@WebAppSettingsActivity, appId, checked) }
        }
        group.addView(row)
    }

    /** Only for a YouTube app, and only the ones found on the About screen. At most one is on. */
    private fun addYouTubeToggles(app: WebAppEntity) {
        val group = binding.appSettingsGroupDisplay
        val current = YouTubeModes.of(this, app)
        YouTubeModes.offered(this, app.url).forEachIndexed { index, mode ->
            val row = newRow(group)
            val music = mode == YouTubeModes.Mode.MUSIC
            row.findViewById<TextView>(R.id.toggle_tv_title).text = if (music) "YouTube Music" else "Sound only"
            row.findViewById<TextView>(R.id.toggle_tv_subtitle).text =
                if (music) "Opens YouTube Music instead, with covers in place of videos. Blocks ads too."
                else "Shows a video's cover in place of the video. Blocks ads too."
            youTubeModes[mode] = row.findViewById<MaterialSwitch>(R.id.toggle_switch).apply {
                isChecked = mode == current
                setOnCheckedChangeListener { _, checked ->
                    if (settling) return@setOnCheckedChangeListener
                    if (checked) settle { youTubeModes.forEach { (other, switch) -> if (other != mode) switch.isChecked = false } }
                    YouTubeModes.set(this@WebAppSettingsActivity, app.id, if (checked) mode else YouTubeModes.Mode.OFF)
                }
            }
            group.addView(row, index)
        }
    }

    /** The app-like switch, with the size videos start at under it while it's on. */
    private fun addYouTubeLookRows(app: WebAppEntity) {
        if (!YouTubeModes.isYouTubeUrl(app.url)) return
        val group = binding.appSettingsGroupDisplay
        var look = YouTubeLook.of(this, app)

        val sizeRow = newRow(group)
        sizeRow.findViewById<View>(R.id.toggle_switch).visibility = View.GONE
        sizeRow.findViewById<TextView>(R.id.toggle_tv_title).text = "Starting video quality"
        val sizeText = sizeRow.findViewById<TextView>(R.id.toggle_tv_subtitle)
        fun update(next: YouTubeLook.Look) {
            look = next
            YouTubeLook.set(this, app.id, next)
            sizeRow.visibility = if (next.on) View.VISIBLE else View.GONE
            sizeText.text = next.size.label
        }
        sizeRow.setOnClickListener {
            val sizes = YouTubeLook.Size.entries
            AlertDialog.Builder(this)
                .setTitle("Starting video quality")
                .setSingleChoiceItems(sizes.map { it.label }.toTypedArray(), look.size.ordinal) { dialog, which ->
                    update(look.copy(size = sizes[which]))
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .showCosmic()
        }

        val switchRow = newRow(group)
        switchRow.findViewById<TextView>(R.id.toggle_tv_title).text = "App-like YouTube"
        switchRow.findViewById<TextView>(R.id.toggle_tv_subtitle).text =
            "Videos slide up over the page and shrink to a small player while you browse. Also hides the Open App buttons and starts videos at the quality you choose."
        switchRow.findViewById<MaterialSwitch>(R.id.toggle_switch).apply {
            isChecked = look.on
            setOnCheckedChangeListener { _, checked -> update(look.copy(on = checked)) }
        }
        update(look)
        group.addView(switchRow, 0)
        group.addView(sizeRow, 1)
    }

    private fun addSkippedPartsRow(app: WebAppEntity) {
        if (!YouTubeModes.isYouTubeUrl(app.url)) return
        val group = binding.appSettingsGroupDisplay
        val row = newRow(group)
        row.findViewById<View>(R.id.toggle_switch).visibility = View.GONE
        row.findViewById<TextView>(R.id.toggle_tv_title).text = "Skip parts of videos"
        val subtitle = row.findViewById<TextView>(R.id.toggle_tv_subtitle)
        fun describe(parts: Set<SponsorBlock.Part>) {
            subtitle.text = if (parts.isEmpty()) "Off. Can skip sponsors, intros and more, as marked by viewers on SponsorBlock."
            else "Skips: " + parts.joinToString { it.label.replaceFirstChar(Char::lowercase) }
        }
        val saved = SponsorBlock.of(this, app)
        pendingSkips = saved
        describe(saved)
        row.setOnClickListener {
            val parts = SponsorBlock.Part.entries
            val picked = BooleanArray(parts.size) { parts[it] in pendingSkips.orEmpty() }
            AlertDialog.Builder(this)
                .setTitle("Skip parts of videos")
                .setMultiChoiceItems(parts.map { it.label }.toTypedArray(), picked) { _, which, checked -> picked[which] = checked }
                .setPositiveButton("Apply") { _, _ ->
                    val next = parts.filterIndexedTo(LinkedHashSet()) { index, _ -> picked[index] }
                    pendingSkips = next
                    SponsorBlock.set(this, app.id, next)
                    describe(next)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .showCosmic()
        }
        group.addView(row, 0)
    }

    private fun addCustomCssRow(appId: String) {
        val group = binding.appSettingsGroupDisplay
        val row = newRow(group)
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
                    AppStyling.setCustomCss(this, appId, next)
                    subtitle.text = if (next.isEmpty()) "None (tap to add CSS overrides)" else "${next.lines().size} line(s) configured"
                }
                .setNeutralButton("Clear") { _, _ ->
                    pendingCustomCss = ""
                    AppStyling.setCustomCss(this, appId, "")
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

    /** The switches the global defaults cover, for this app or, without one, for all of them. */
    private fun saveSettings() {
        if (loading) return
        val settings = current()
        if (intent.getStringExtra(EXTRA_APP_ID) == null) {
            GlobalWebSettingsStore.save(this, settings)
            return
        }
        val own = binding.appSettingsSwitchOverride.isChecked
        saveApp { stored -> stored.copy(overrideGlobal = own).let { if (own) it.withSettings(settings) else it } }
    }

    /** The name and address, once their field or this screen is left. */
    private fun saveTexts() {
        val existing = app ?: return
        if (loading) return
        val label = binding.appSettingsEtLabel.text.toString().trim().ifEmpty { existing.name }
        val typed = normalizeUrl(binding.appSettingsEtUrl.text.toString().trim())
        if (typed == null) {
            Toast.makeText(this, "That isn't a valid http:// or https:// address, so the old one stays", Toast.LENGTH_LONG).show()
            binding.appSettingsEtUrl.setText(existing.url)
        }
        val url = typed ?: existing.url
        val moved = url != existing.url
        if (label == existing.name && !moved) return
        if (moved) {
            closePageOnLeave = true
            // An address that isn't YouTube's any more takes its mode with it
            if (YouTubeModes.of(this, existing) !in YouTubeModes.offered(this, url)) YouTubeModes.clear(this, existing.id)
        }
        app = existing.copy(name = label, url = url)
        saveApp {
            it.copy(
                name = label,
                url = url,
                startUrl = if (moved) null else it.startUrl,
                scope = if (moved) null else it.scope
            )
        }
    }

    /** Changes what is stored for this app, also when the screen closes right after. */
    private fun saveApp(change: suspend (WebAppEntity) -> WebAppEntity) {
        val appId = intent.getStringExtra(EXTRA_APP_ID) ?: return
        lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                // One at a time, each starting from what the one before it left
                saves.withLock {
                    val stored = repository.getWebAppById(appId).firstOrNull() ?: return@withLock
                    repository.updateWebApp(change(stored))
                }
            }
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
        private const val KEY_CLOSE_PAGE = "close_page"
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
