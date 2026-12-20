package io.opensky.android

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import io.opensky.android.accessibility.SkyAccessibilityService
import io.opensky.android.capture.ScreenCaptureService
import io.opensky.android.core.OpenSkyEngine
import io.opensky.android.design.DesignTokens
import io.opensky.android.overlay.SkyOverlayService
import io.opensky.android.providers.ConnectionTester
import io.opensky.android.providers.ModelCatalogFetcher
import io.opensky.android.rag.RagBm25Engine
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
 * Skyhand MainActivity shell (<260 LOC) hosting MainViewModel, SetupWizardView,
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

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val intent = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_DATA, data)
            }
            ContextCompat.startForegroundService(this, intent)
            rootContainer.postDelayed({ refreshCurrentView() }, 350L)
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
        renderScreen()
    }

    override fun onResume() {
        super.onResume()
        refreshCurrentView()
    }

    override fun onDestroy() {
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
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(basePad + bars.left, basePad + bars.top, basePad + bars.right, basePad + bars.bottom)
            insets
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(0, 0, 0, dp(10))
        }
        headerRow.addView(TextView(this).apply {
            text = "${getString(R.string.app_header_title)}  v${BuildConfig.VERSION_NAME}"
            textSize = 22f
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
    }

    private fun refreshCurrentView() {
        if (!engine.configStore.get().setupDone) setupWizard?.refresh()
        else if (viewModel.activeTab == 0 || viewModel.activeTab == 2) renderTabContent()
        else homeScreen?.bindLiveState(engine.uiState.value)
    }

    private fun renderScreen() {
        if (!engine.configStore.get().setupDone) {
            tabBar.visibility = View.GONE
            contentSlot.removeAllViews()
            homeScreen = null
            val wizard = SetupWizardView(
                context = this,
                engine = engine,
                scope = lifecycleScope,
                actions = object : SetupWizardView.HostActions {
                    override fun hasMicPermission() = checkMicPermission()
                    override fun requestMicPermission() = askRuntimePermissions()
                    override fun hasOverlayPermission() = Settings.canDrawOverlays(this@MainActivity)
                    override fun openOverlaySettings() = launchOverlaySettings()
                    override fun hasAccessibilityPermission() = SkyAccessibilityService.instance != null
                    override fun openAccessibilitySettings() = launchAccessibilitySettings()
                    override fun hasScreenVision() = ScreenCaptureService.isRunning
                    override fun requestScreenVision() = launchScreenCapturePrompt()
                    override fun hasBatteryUnrestricted() = isBatteryUnrestricted()
                    override fun openBatterySettings() = launchBatterySettings()
                    override fun openAppInfoSettings() = launchAppInfoSettings()
                    override fun onSetupFinished(startImmediately: Boolean) {
                        setupWizard = null
                        viewModel.activeTab = 0
                        renderScreen()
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
            tabBar.addView(UiKit.tabPill(this, label, selected = viewModel.activeTab == idx) {
                if (viewModel.activeTab != idx) {
                    viewModel.activeTab = idx
                    renderTabs()
                    renderTabContent()
                }
            })
        }
    }

    private fun renderTabContent() {
        contentSlot.removeAllViews()
        homeScreen = null
        when (viewModel.activeTab) {
            0 -> {
                val home = HomeScreen(
                    context = this,
                    engine = engine,
                    hasMicPermission = ::checkMicPermission,
                    requestMicPermission = ::askRuntimePermissions,
                    hasOverlayPermission = { Settings.canDrawOverlays(this) },
                    openOverlaySettings = ::launchOverlaySettings,
                    hasAccessibilityPermission = { SkyAccessibilityService.instance != null },
                    openAccessibilitySettings = ::launchAccessibilitySettings,
                    onStartStop = { if (engine.uiState.value.running) stopSkyhand() else startSkyhand() }
                )
                homeScreen = home
                home.renderInto(contentSlot)
            }
            1 -> AiSettingsScreen(
                context = this,
                engine = engine,
                scope = lifecycleScope,
                tester = tester,
                catalogFetcher = catalogFetcher,
                onRefresh = ::renderTabContent,
                onNotice = ::showNotice
            ).renderInto(contentSlot)
            2 -> SafetyScreen(
                context = this,
                engine = engine,
                viewModel = viewModel,
                scope = lifecycleScope,
                callbacks = permissionCallbacks,
                onRefresh = ::renderTabContent,
                onRestartWizard = {
                    engine.configStore.updateSettings { it.copy(setupDone = false, setupStep = 0) }
                    renderScreen()
                },
                onNotice = ::showNotice
            ).renderInto(contentSlot)
            3 -> MemoryScreen(
                context = this,
                engine = engine,
                scope = lifecycleScope,
                onLaunchImportPicker = {
                    ragFilePicker.launch(arrayOf("text/*", "application/json", "application/octet-stream"))
                },
                onRunShortcut = { name ->
                    engine.submitTextCommand("run workflow $name")
                    viewModel.activeTab = 0
                    renderTabs()
                    renderTabContent()
                },
                onRefresh = ::renderTabContent,
                onNotice = ::showNotice
            ).renderInto(contentSlot)
        }
    }

    private val permissionCallbacks = object : SafetyScreen.PermissionCallbacks {
        override fun hasMic() = checkMicPermission()
        override fun hasOverlay() = Settings.canDrawOverlays(this@MainActivity)
        override fun hasAccessibility() = SkyAccessibilityService.instance != null
        override fun hasScreenVision() = ScreenCaptureService.isRunning
        override fun hasBatteryUnrestricted() = isBatteryUnrestricted()
        override fun hasNotifications() = checkNotificationPermission()
        override fun requestRuntimePermissions() = askRuntimePermissions()
        override fun openOverlaySettings() = launchOverlaySettings()
        override fun openAccessibilitySettings() = launchAccessibilitySettings()
        override fun openAppInfoSettings() = launchAppInfoSettings()
        override fun requestScreenVision() = launchScreenCapturePrompt()
        override fun openBatterySettings() = launchBatterySettings()
        override fun openAssistantSettings() {
            try { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
            catch (_: Exception) { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
        }
    }

    private fun startSkyhand() {
        val overlayIntent = Intent(this, SkyOverlayService::class.java).apply { action = SkyOverlayService.ACTION_START }
        ContextCompat.startForegroundService(this, overlayIntent)
        engine.startSession()
        if (!Settings.canDrawOverlays(this)) {
            showNotice(getString(R.string.safety_perm_overlay), getString(R.string.home_fix_overlay_msg))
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
                val name = resolveFileName(uri)
                val bytes = contentResolver.openInputStream(uri)?.use { input ->
                    val buf = ByteArray(RagBm25Engine.MAX_IMPORT_BYTES + 1)
                    var total = 0
                    while (total < buf.size) {
                        val n = input.read(buf, total, buf.size - total)
                        if (n <= 0) break
                        total += n
                    }
                    require(total <= RagBm25Engine.MAX_IMPORT_BYTES) { "File exceeds 2 MB limit." }
                    buf.copyOf(total)
                } ?: ByteArray(0)
                val text = String(bytes, Charsets.UTF_8)
                if (text.isBlank()) return@launch
                val added = engine.ragStore.addDocument(name, text)
                withContext(Dispatchers.Main) {
                    showNotice(getString(R.string.tab_memory), "$name ($added)")
                    if (viewModel.activeTab == 3) renderTabContent()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { showNotice(getString(R.string.tab_memory), e.message ?: "Import failed.") }
            }
        }
    }

    private fun resolveFileName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) return c.getString(idx)
        }
        return uri.lastPathSegment ?: "Document"
    }

    private fun checkMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun checkNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun isBatteryUnrestricted(): Boolean =
        (getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

    private fun askRuntimePermissions() {
        val needed = mutableListOf<String>()
        if (!checkMicPermission()) needed += Manifest.permission.RECORD_AUDIO
        if (!checkNotificationPermission() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isNotEmpty()) ActivityCompat.requestPermissions(this, needed.toTypedArray(), 100)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshCurrentView()
    }

    private fun launchOverlaySettings() =
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))

    private fun launchAccessibilitySettings() = startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

    private fun launchScreenCapturePrompt() {
        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(mgr.createScreenCaptureIntent())
    }

    private fun launchBatterySettings() {
        try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        catch (_: Exception) { launchAppInfoSettings() }
    }

    private fun launchAppInfoSettings() =
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))

    private fun showNotice(title: String, message: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(getString(R.string.btn_ok), null)
            .show()
    }
}
