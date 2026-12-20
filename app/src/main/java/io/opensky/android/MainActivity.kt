package io.opensky.android

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import io.opensky.android.accessibility.SkyAccessibilityService
import io.opensky.android.capture.ScreenCaptureService
import io.opensky.android.core.BarMode
import io.opensky.android.core.OpenSkyEngine
import io.opensky.android.design.DesignTokens
import io.opensky.android.overlay.SkyOverlayService
import io.opensky.android.providers.ConnectionTester
import io.opensky.android.providers.ModelCatalogFetcher
import io.opensky.android.ui.ActivityHelpers
import io.opensky.android.ui.MainViewModel
import io.opensky.android.ui.SetupWizardView
import io.opensky.android.ui.UiKit
import io.opensky.android.ui.UiKit.dp
import io.opensky.android.ui.screens.AiSettingsScreen
import io.opensky.android.ui.screens.HomeScreen
import io.opensky.android.ui.screens.MemoryScreen
import io.opensky.android.ui.screens.SafetyScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Skyhand MainActivity shell hosting MainViewModel, SetupWizardView,
 * and the four modular screen controllers (Home, Your AI, Safety, Memory).
 */
class MainActivity : AppCompatActivity() {
    private lateinit var engine: OpenSkyEngine
    private lateinit var viewModel: MainViewModel
    private val tester = ConnectionTester()
    private val catalogFetcher = ModelCatalogFetcher()

    private lateinit var rootContainer: LinearLayout
    private lateinit var contentSlot: LinearLayout
    private lateinit var tabBar: LinearLayout

    private var setupWizard: SetupWizardView? = null
    private var homeScreen: HomeScreen? = null
    private var safetyScreen: SafetyScreen? = null

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val intent = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_DATA, data)
            }
            try {
                ContextCompat.startForegroundService(this, intent)
            } catch (e: Exception) {
                showNotice(getString(R.string.safety_perm_screen), e.message ?: "Could not start Screen Vision.")
            }
        }
    }

    private val ragFilePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) importDocumentToMemory(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = SkyhandApp.container(this).engine
        viewModel = ViewModelProvider(this)[MainViewModel::class.java]
        buildShell()
        observeEngine()
        ScreenCaptureService.onRunningChanged = {
            runOnUiThread { if (!isFinishing && !isDestroyed) refreshPermissionsInPlace() }
        }
        renderScreen()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionsInPlace()
        if (engine.uiState.value.running && Settings.canDrawOverlays(this)) {
            val reattach = Intent(this, SkyOverlayService::class.java).apply { action = SkyOverlayService.ACTION_START }
            try { ContextCompat.startForegroundService(this, reattach) } catch (_: Exception) {}
        }
    }

    override fun onPause() {
        setupWizard?.cancelTrials()
        super.onPause()
    }

    override fun onDestroy() {
        ScreenCaptureService.onRunningChanged = null
        setupWizard?.cancelTrials()
        super.onDestroy()
    }

    private fun buildShell() {
        val basePad = dp(16)
        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(basePad, basePad, basePad, basePad)
            setBackgroundColor(DesignTokens.Color.BACKGROUND)
        }

        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            view.setPadding(basePad + bars.left, basePad + bars.top, basePad + bars.right, basePad + bars.bottom)
            insets
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(0, 0, 0, dp(10))
        }
        headerRow.addView(TextView(this).apply {
            text = "${getString(R.string.app_header_title)}  v${BuildConfig.VERSION_NAME}"
            textSize = DesignTokens.TextSizeSp.TITLE
            setTextColor(DesignTokens.Color.TEXT)
            paint.isFakeBoldText = true
            letterSpacing = 0.08f
        })
        headerRow.addView(UiKit.caption(this, getString(R.string.app_subtitle), DesignTokens.Color.TEXT_2))
        rootContainer.addView(headerRow)

        tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        rootContainer.addView(tabBar)

        contentSlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rootContainer.addView(contentSlot)

        setContentView(ScrollView(this).apply {
            setBackgroundColor(DesignTokens.Color.BACKGROUND)
            isFillViewport = true
            addView(rootContainer)
        })
    }

    private fun observeEngine() {
        lifecycleScope.launch {
            engine.uiState.collect { st -> homeScreen?.bindLiveState(st) }
        }
        lifecycleScope.launch {
            engine.voiceLevel.collect { lvl ->
                val st = engine.uiState.value
                homeScreen?.updateVoiceLevel(st.micActive && st.mode == BarMode.LISTENING, lvl)
            }
        }
    }

    private fun refreshPermissionsInPlace() {
        if (!engine.configStore.get().setupDone) {
            setupWizard?.refreshPermissionsOnly()
        } else {
            homeScreen?.refreshPermissions()
            homeScreen?.bindLiveState(engine.uiState.value)
            safetyScreen?.refreshPermissions()
        }
    }

    private fun renderScreen() {
        if (!engine.configStore.get().setupDone) {
            tabBar.visibility = View.GONE
            contentSlot.removeAllViews()
            homeScreen = null
            safetyScreen = null
            val wizard = SetupWizardView(
                context = this,
                engine = engine,
                scope = lifecycleScope,
                actions = object : SetupWizardView.HostActions {
                    override fun hasMicPermission() = ActivityHelpers.hasMicPermission(this@MainActivity)
                    override fun requestMicPermission() = ActivityHelpers.askRuntimePermissions(this@MainActivity)
                    override fun hasOverlayPermission() = Settings.canDrawOverlays(this@MainActivity)
                    override fun openOverlaySettings() = ActivityHelpers.openOverlaySettings(this@MainActivity) { showNotice(getString(R.string.safety_perm_overlay), it) }
                    override fun hasAccessibilityPermission() = SkyAccessibilityService.instance != null
                    override fun openAccessibilitySettings() = ActivityHelpers.openAccessibilitySettings(this@MainActivity) { showNotice(getString(R.string.safety_perm_acc), it) }
                    override fun hasScreenVision() = ScreenCaptureService.isRunning
                    override fun requestScreenVision() = launchScreenCapturePrompt()
                    override fun hasBatteryUnrestricted() = ActivityHelpers.isBatteryUnrestricted(this@MainActivity)
                    override fun openBatterySettings() = ActivityHelpers.openBatterySettings(this@MainActivity) { showNotice(getString(R.string.safety_perm_battery), it) }
                    override fun openAppInfoSettings() = ActivityHelpers.openAppInfoSettings(this@MainActivity) { showNotice(getString(R.string.tab_safety), it) }
                    override fun onSetupFinished(startImmediately: Boolean) {
                        setupWizard = null; viewModel.activeTab = 0; renderScreen()
                        if (startImmediately) startSkyhand()
                    }
                }
            )
            setupWizard = wizard
            contentSlot.addView(wizard.view())
        } else {
            tabBar.visibility = View.VISIBLE
            renderTabs()
            renderTabContent()
        }
    }

    private fun renderTabs() {
        tabBar.removeAllViews()
        val titles = listOf(
            getString(R.string.tab_home),
            getString(R.string.tab_ai),
            getString(R.string.tab_safety),
            getString(R.string.tab_memory)
        )
        titles.forEachIndexed { idx, label ->
            tabBar.addView(
                UiKit.tabPill(this, label, selected = viewModel.activeTab == idx, isLast = idx == titles.lastIndex) {
                    if (viewModel.activeTab != idx) {
                        viewModel.activeTab = idx
                        renderTabs()
                        renderTabContent()
                    }
                }
            )
        }
    }

    private fun isTabActive(tab: Int): Boolean =
        !isFinishing && !isDestroyed && engine.configStore.get().setupDone && viewModel.activeTab == tab

    private fun renderTabContent() {
        contentSlot.removeAllViews()
        homeScreen = null
        safetyScreen = null
        when (viewModel.activeTab) {
            0 -> {
                val home = HomeScreen(
                    context = this, engine = engine,
                    hasMicPermission = { ActivityHelpers.hasMicPermission(this) },
                    requestMicPermission = { ActivityHelpers.askRuntimePermissions(this) },
                    hasOverlayPermission = { Settings.canDrawOverlays(this) },
                    openOverlaySettings = { ActivityHelpers.openOverlaySettings(this) { showNotice(getString(R.string.safety_perm_overlay), it) } },
                    hasAccessibilityPermission = { SkyAccessibilityService.instance != null },
                    openAccessibilitySettings = { ActivityHelpers.openAccessibilitySettings(this) { showNotice(getString(R.string.safety_perm_acc), it) } },
                    onStartStop = { if (engine.uiState.value.running) stopSkyhand() else startSkyhand() }
                )
                homeScreen = home; home.renderInto(contentSlot)
            }
            1 -> AiSettingsScreen(this, engine, lifecycleScope, tester, catalogFetcher, ::renderTabContent, ::showNotice) { isTabActive(1) }.renderInto(contentSlot)
            2 -> {
                val safety = SafetyScreen(
                    this, engine, viewModel, lifecycleScope, permissionCallbacks, ::renderTabContent,
                    onRestartWizard = { engine.configStore.updateSettings { it.copy(setupDone = false, setupStep = 0) }; renderScreen() },
                    onNotice = ::showNotice, isStillActive = { isTabActive(2) }
                )
                safetyScreen = safety; safety.renderInto(contentSlot)
            }
            3 -> MemoryScreen(
                this, engine, lifecycleScope,
                onLaunchImportPicker = {
                    try { ragFilePicker.launch(arrayOf("text/*", "application/json", "application/octet-stream")) }
                    catch (_: Exception) { showNotice(getString(R.string.tab_memory), "No file picker available on this device.") }
                },
                onRunShortcut = { name -> engine.submitTextCommand("run workflow $name"); viewModel.activeTab = 0; renderTabs(); renderTabContent() },
                onRefresh = ::renderTabContent, onNotice = ::showNotice, isStillActive = { isTabActive(3) }
            ).renderInto(contentSlot)
        }
    }

    private val permissionCallbacks = object : SafetyScreen.PermissionCallbacks {
        override fun hasMic() = ActivityHelpers.hasMicPermission(this@MainActivity)
        override fun hasOverlay() = Settings.canDrawOverlays(this@MainActivity)
        override fun hasAccessibility() = SkyAccessibilityService.instance != null
        override fun hasScreenVision() = ScreenCaptureService.isRunning
        override fun hasBatteryUnrestricted() = ActivityHelpers.isBatteryUnrestricted(this@MainActivity)
        override fun hasNotifications() = ActivityHelpers.hasNotificationPermission(this@MainActivity)
        override fun requestRuntimePermissions() = ActivityHelpers.askRuntimePermissions(this@MainActivity)
        override fun openOverlaySettings() = ActivityHelpers.openOverlaySettings(this@MainActivity) { showNotice(getString(R.string.safety_perm_overlay), it) }
        override fun openAccessibilitySettings() = ActivityHelpers.openAccessibilitySettings(this@MainActivity) { showNotice(getString(R.string.safety_perm_acc), it) }
        override fun openAppInfoSettings() = ActivityHelpers.openAppInfoSettings(this@MainActivity) { showNotice(getString(R.string.tab_safety), it) }
        override fun requestScreenVision() = launchScreenCapturePrompt()
        override fun openBatterySettings() = ActivityHelpers.openBatterySettings(this@MainActivity) { showNotice(getString(R.string.safety_perm_battery), it) }
        override fun openAssistantSettings() =
            ActivityHelpers.openAssistantSettings(this@MainActivity) { showNotice(getString(R.string.tab_safety), it) }
    }

    private fun startSkyhand() {
        val overlayIntent = Intent(this, SkyOverlayService::class.java).apply { action = SkyOverlayService.ACTION_START }
        try {
            ContextCompat.startForegroundService(this, overlayIntent)
        } catch (e: Exception) {
            showNotice(getString(R.string.app_name), e.message ?: "Could not start Skyhand service.")
            return
        }
        engine.startSession()
        if (!Settings.canDrawOverlays(this)) {
            showNotice(
                title = getString(R.string.safety_perm_overlay),
                message = getString(R.string.home_fix_overlay_msg),
                actionLabel = getString(R.string.btn_fix_now)
            ) { ActivityHelpers.openOverlaySettings(this) { showNotice(getString(R.string.safety_perm_overlay), it) } }
        }
    }

    private fun stopSkyhand() {
        engine.stopSession()
        stopService(Intent(this, ScreenCaptureService::class.java))
        stopService(Intent(this, SkyOverlayService::class.java))
    }

    private fun importDocumentToMemory(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val (name, text) = ActivityHelpers.readPlainTextDocument(contentResolver, uri)
                val added = engine.ragStore.addDocument(name, text)
                withContext(Dispatchers.Main) {
                    showNotice(getString(R.string.tab_memory), "$name ($added)")
                    if (isTabActive(3)) renderTabContent()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { showNotice(getString(R.string.tab_memory), e.message ?: "Import failed.") }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshPermissionsInPlace()
    }

    private fun launchScreenCapturePrompt() {
        try {
            val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            screenCaptureLauncher.launch(mgr.createScreenCaptureIntent())
        } catch (_: Exception) {
            showNotice(getString(R.string.safety_perm_screen), "Screen capture prompt is unavailable on this device.")
        }
    }

    private fun showNotice(
        title: String,
        message: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ) {
        if (isFinishing || isDestroyed) return
        val builder = AlertDialog.Builder(this).setTitle(title).setMessage(message)
        if (actionLabel != null && onAction != null) {
            builder.setPositiveButton(actionLabel) { _, _ -> onAction() }
            builder.setNegativeButton(getString(R.string.btn_ok), null)
        } else {
            builder.setPositiveButton(getString(R.string.btn_ok), null)
        }
        try { builder.show() } catch (_: Exception) {}
    }
}
