package com.stormpanda.megingiard

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.LocaleManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.hardware.display.DisplayManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.os.Process
import android.view.Display
import android.view.KeyEvent
import android.view.PixelCopy
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.stormpanda.megingiard.catalog.DisplayDetector
import com.stormpanda.megingiard.catalog.SystemRoleClassifier
import com.stormpanda.megingiard.config.ConfigManager
import com.stormpanda.megingiard.config.MGRD_MIME_TYPE
import com.stormpanda.megingiard.config.MegingiardExport
import com.stormpanda.megingiard.input.InjectorLifecycleManager
import com.stormpanda.megingiard.input.TouchInjector
import com.stormpanda.megingiard.log.LogReportManager
import com.stormpanda.megingiard.macropad.AppLauncherManager
import com.stormpanda.megingiard.macropad.BackgroundPickerManager
import com.stormpanda.megingiard.macropad.LayoutTransitionManager
import com.stormpanda.megingiard.macropad.MacroPadState
import com.stormpanda.megingiard.macropad.PadLayout
import com.stormpanda.megingiard.macropad.PadProfile
import com.stormpanda.megingiard.mirror.ACTION_START_PRIVD
import com.stormpanda.megingiard.mirror.ACTION_STOP
import com.stormpanda.megingiard.mirror.MirrorRuntimeAction
import com.stormpanda.megingiard.mirror.MirrorRuntimePolicyState
import com.stormpanda.megingiard.mirror.ScreenCaptureManager
import com.stormpanda.megingiard.mirror.ScreenCaptureService
import com.stormpanda.megingiard.mirror.ScreenshotTarget
import com.stormpanda.megingiard.mirror.decideMirrorRuntimeAction
import com.stormpanda.megingiard.mirror.isPrivdMirrorConnecting
import com.stormpanda.megingiard.onboarding.OnboardingWizardManager
import com.stormpanda.megingiard.privd.PrivdClient
import com.stormpanda.megingiard.privd.PrivdManager
import com.stormpanda.megingiard.privd.PrivdState
import com.stormpanda.megingiard.provider.MegingiardSettingsProvider
import com.stormpanda.megingiard.security.SignatureGuard
import com.stormpanda.megingiard.services.MegingiardAccessibilityService
import com.stormpanda.megingiard.settings.AppLanguage
import com.stormpanda.megingiard.settings.MacroPadSettings
import com.stormpanda.megingiard.settings.SettingsManager
import com.stormpanda.megingiard.settings.TouchpadSettings
import com.stormpanda.megingiard.ui.DialogToastManager
import com.stormpanda.megingiard.ui.LocalAppColors
import com.stormpanda.megingiard.ui.LocalFullscreenKeyboardRequester
import com.stormpanda.megingiard.ui.PrimaryOverlayManager
import com.stormpanda.megingiard.ui.ScreenshotPreviewOverlay
import com.stormpanda.megingiard.ui.colorSchemeFor
import com.stormpanda.megingiard.ui.megingiardTypography
import com.stormpanda.megingiard.ui.paletteFor
import com.stormpanda.megingiard.update.UpdateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume

private const val TAG = "MainActivity"
private const val SCREENSHOT_EXIT_DELAY_MS = 200L
private const val SCREENSHOT_COMPRESS_QUALITY = 100
private const val SHARE_SEND_MIME_TYPE = "application/octet-stream"

internal fun extractIncomingConfigUri(intent: Intent?): Uri? =
    when (intent?.action) {
        Intent.ACTION_VIEW -> {
            intent.data ?: intent.clipData
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.uri
        }

        Intent.ACTION_SEND -> {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                ?: intent.clipData
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.uri
        }

        else -> {
            null
        }
    }

private data class ExportedProfileMetadata(
    val id: String,
    val name: String,
    val associatedPackage: String?,
)

class MainActivity : ComponentActivity() {
    // ── File picker launchers ─────────────────────────────────────────────────
    // Registered here because ActivityResultLaunchers require an Activity context.
    // Settings screens post requests to ConfigManager and these launchers pick them up.

    private var pendingExportKind: ConfigManager.ExportKind? = null
    private var shareExportJob: Job? = null

    private val createDocumentLauncher =
        registerForActivityResult(
            ActivityResultContracts.CreateDocument(MGRD_MIME_TYPE),
        ) { uri ->
            val kind = pendingExportKind ?: return@registerForActivityResult
            pendingExportKind = null
            if (uri == null) return@registerForActivityResult
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching {
                    val export = buildExportForKind(kind)
                    ConfigManager.writeToUri(this@MainActivity, uri, export, kind.includeBackgrounds)
                }.onSuccess {
                    AppLog.i(TAG, "Export written to $uri")
                    ConfigManager.setExportResult(ConfigManager.ExportResult.Success(kind))
                }.onFailure { e ->
                    AppLog.e(TAG, "Export failed", e)
                    ConfigManager.setExportResult(ConfigManager.ExportResult.Failure(e.message))
                }
            }
        }

    private suspend fun buildExportForKind(kind: ConfigManager.ExportKind): MegingiardExport =
        when (kind) {
            is ConfigManager.ExportKind.Backup -> {
                ConfigManager.buildExport(
                    kind.metadata,
                    this@MainActivity,
                    kind.includeBackgrounds,
                )
            }

            is ConfigManager.ExportKind.ProfileShare -> {
                ConfigManager.buildProfileExport(
                    kind.metadata,
                    kind.profile,
                    this@MainActivity,
                    kind.includeBackgrounds,
                )
            }
        }

    private fun launchShareSheetExport(kind: ConfigManager.ExportKind) {
        if (shareExportJob?.isActive == true) {
            AppLog.w(TAG, "launchShareSheetExport: share export already in progress, ignoring duplicate request")
            return
        }
        shareExportJob =
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching {
                    val export = buildExportForKind(kind)
                    val shareFile = ConfigManager.prepareShareFile(cacheDir, kind.suggestedFilename)
                    ConfigManager.writeToFile(this@MainActivity, shareFile, export, kind.includeBackgrounds)
                    val contentUri =
                        FileProvider.getUriForFile(
                            this@MainActivity,
                            "${BuildConfig.APPLICATION_ID}.fileprovider",
                            shareFile,
                        )
                    val sendIntent =
                        Intent(Intent.ACTION_SEND).apply {
                            type = SHARE_SEND_MIME_TYPE
                            putExtra(Intent.EXTRA_STREAM, contentUri)
                            putExtra(Intent.EXTRA_SUBJECT, shareFile.name)
                            clipData = ClipData.newRawUri(shareFile.name, contentUri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    val chooser =
                        Intent
                            .createChooser(
                                sendIntent,
                                getString(R.string.config_share_chooser_title),
                            ).apply {
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                    val options =
                        ActivityOptions.makeBasic().apply {
                            setLaunchDisplayId(Display.DEFAULT_DISPLAY)
                        }
                    withContext(Dispatchers.Main) {
                        // Close Display 0's WindowManager overlay so it does not obscure the Android Share Sheet.
                        AppStateManager.closePrimaryModal()
                        startActivity(chooser, options.toBundle())
                        ConfigManager.clearExportResult()
                    }
                }.onFailure { e ->
                    AppLog.e(TAG, "Share export failed", e)
                    if (AppStateManager.activePrimaryModal.value != null) {
                        ConfigManager.setExportResult(ConfigManager.ExportResult.Failure(e.message))
                    } else {
                        val errorMsg =
                            e.message?.takeIf { it.isNotBlank() }
                                ?: getString(R.string.config_error_unknown)
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@MainActivity, errorMsg, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
    }

    private val openDocumentLauncher =
        registerForActivityResult(
            ActivityResultContracts.GetContent(),
        ) { uri ->
            if (uri == null) {
                ConfigManager.clearInAppPendingImport()
                return@registerForActivityResult
            }
            ConfigManager.setPendingInAppUri(uri)
        }

    private val createLogDocumentLauncher =
        registerForActivityResult(
            ActivityResultContracts.CreateDocument("text/plain"),
        ) { uri ->
            if (uri == null) return@registerForActivityResult
            lifecycleScope.launch {
                LogReportManager
                    .writeReportToUri(
                        context = applicationContext,
                        uri = uri,
                        appVersion = BuildConfig.VERSION_NAME,
                    ).onSuccess {
                        DialogToastManager.show(getString(R.string.log_report_save_success))
                    }.onFailure {
                        DialogToastManager.show(
                            message = getString(R.string.log_report_save_error),
                            icon = Icons.Rounded.ErrorOutline,
                            isError = true,
                        )
                    }
            }
        }

    private val pickImageLauncher =
        registerForActivityResult(
            ActivityResultContracts.GetContent(),
        ) { uri ->
            BackgroundPickerManager.setPickedUri(uri)
        }

    private val primaryDisplayListener =
        object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit

            override fun onDisplayRemoved(displayId: Int) = Unit

            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    TouchInjector.updatePrimaryDisplayRotation(
                        DisplayDetector.resolvePrimaryDisplayRotation(this@MainActivity),
                    )
                }
                val currentDisplayId = display?.displayId ?: Display.DEFAULT_DISPLAY
                if (displayId == currentDisplayId) {
                    AppStateManager.setOnValidScreen(DisplayDetector.isValidScreen(currentDisplayId))
                }
            }
        }

    // The manifest declares configChanges that prevent activity recreation when the app
    // is moved between displays. Without this override, Compose never recomposes and
    // context.display retains the old display ID — the wrong-screen overlay would stay
    // visible even after moving to the correct display.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLog.i(TAG, "onConfigurationChanged")
        val currentDisplayId = display?.displayId ?: Display.DEFAULT_DISPLAY
        val isValid = DisplayDetector.isValidScreen(currentDisplayId)
        AppStateManager.setOnValidScreen(isValid)
        TouchInjector.updatePrimaryDisplayRotation(DisplayDetector.resolvePrimaryDisplayRotation(this))
        applyImmersiveSystemBars()
    }

    override fun onResume() {
        super.onResume()
        AppLog.i(TAG, "onResume")
        val currentDisplayId = display?.displayId ?: Display.DEFAULT_DISPLAY
        val isValid = DisplayDetector.isValidScreen(currentDisplayId)
        AppStateManager.setOnValidScreen(isValid)
        TouchInjector.updatePrimaryDisplayRotation(DisplayDetector.resolvePrimaryDisplayRotation(this))
        applyImmersiveSystemBars()
        AppStateManager.setActivityResumed(true)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveSystemBars()
        }
    }

    private fun applyImmersiveSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        AppLog.d(TAG, "onTopResumedActivityChanged: isTopResumedActivity=$isTopResumedActivity")
        if (isTopResumedActivity && (display?.displayId ?: Display.DEFAULT_DISPLAY) != Display.DEFAULT_DISPLAY) {
            PrimaryFocusAnchorActivity.anchorPrimaryFocus(this)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0 &&
            (display?.displayId ?: Display.DEFAULT_DISPLAY) != Display.DEFAULT_DISPLAY
        ) {
            PrimaryFocusAnchorActivity.anchorPrimaryFocus(this)
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        super.onStop()
        AppLog.i(TAG, "onStop")
        AppStateManager.setActivityResumed(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        AppLog.i(TAG, "onDestroy")
        getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(primaryDisplayListener)
        LayoutTransitionManager.unregisterWindowProvider()
        InjectorLifecycleManager.stopAll()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        super.onCreate(savedInstanceState)
        LayoutTransitionManager.registerWindowProvider { window }
        getSystemService(DisplayManager::class.java)?.registerDisplayListener(
            primaryDisplayListener,
            Handler(Looper.getMainLooper()),
        )

        // Init settings first so the persisted log level is active before anything
        // else runs (including SignatureGuard below). SettingsManager.init() reads
        // bootstrap settings (log level, theme, accent, MacroPad profiles) synchronously
        // from DataStore then continues async.
        SettingsManager.init(this)

        // Centralized input injector lifecycle watching (keeps Key, Mouse, Touch active while foregrounded)
        InjectorLifecycleManager.watch()

        // Initialize canonical home launcher and system role classifier
        SystemRoleClassifier.init(this)

        // Trigger session background update check on app launch
        UpdateManager.checkForUpdates(
            force = false,
            currentVersion = BuildConfig.VERSION_NAME,
        )

        // Load the per-install Privd pair key before any connect() attempt.
        // The Keystore decrypt is a short hardware-backed operation (~10 ms);
        // loading it here (before setContent) ensures the key is in place
        // before the auto-connect collector in GlobalSettingsViewModel fires.
        PrivdClient.loadKey(this)

        AppLog.i(TAG, "onCreate")

        // APK signature pinning — abort on tampered/re-signed release builds,
        // and refuse to run a release build that ships without a pinned hash
        // (fail-closed; this is the second line of defence behind the Gradle
        // guard in app/build.gradle.kts).
        when (val res = SignatureGuard.verify(this)) {
            is SignatureGuard.Result.Tampered -> {
                if (!BuildConfig.DEBUG) {
                    AppLog.e(TAG, "Aborting: APK signature does not match pinned hash")
                    finishAffinity()
                    Process.killProcess(Process.myPid())
                    return
                } else {
                    AppLog.w(TAG, "Debug build: signature mismatch ignored ($res)")
                }
            }

            is SignatureGuard.Result.Error -> {
                if (!BuildConfig.DEBUG) {
                    AppLog.e(TAG, "Aborting: signature verification failed (${res.message})")
                    finishAffinity()
                    Process.killProcess(Process.myPid())
                    return
                }
            }

            SignatureGuard.Result.Skipped -> {
                if (!BuildConfig.DEBUG) {
                    AppLog.e(TAG, "Aborting: release build ships without a pinned signing hash")
                    finishAffinity()
                    Process.killProcess(Process.myPid())
                    return
                }
            }

            SignatureGuard.Result.Ok -> {
                Unit
            }
        }

        PrimaryOverlayManager.init(application)

        SettingsManager.onThemeChangedListener = {
            MegingiardSettingsProvider.notifyThemeChanged(this)
        }
        SettingsManager.onSettingsChangedListener = {
            MegingiardSettingsProvider.notifySettingsChanged(this)
        }

        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                MacroPadState.profiles
                    .map { list ->
                        list.map { profile ->
                            ExportedProfileMetadata(
                                id = profile.id,
                                name = profile.name,
                                associatedPackage = profile.association?.packageName,
                            )
                        }
                    }.distinctUntilChanged()
                    .collect {
                        MegingiardSettingsProvider.notifyProfilesChanged(this@MainActivity)
                    }
            }
        }

        AppStateManager.resetPrivdPromptState()
        AppStateManager.setAccessibilityActive(MegingiardAccessibilityService.isEnabled(this))

        // Handle .mgrd config files opened from a file manager or share sheet.
        handleIncomingIntent(intent)

        // Collect export/import requests posted by settings / macro screens.
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                ConfigManager.exportRequest.collect { kind ->
                    when (kind.delivery) {
                        ConfigManager.ExportDelivery.SAVE_TO_FILE -> {
                            pendingExportKind = kind
                            createDocumentLauncher.launch(kind.suggestedFilename)
                        }

                        ConfigManager.ExportDelivery.SHARE_SHEET -> {
                            launchShareSheetExport(kind)
                        }
                    }
                }
            }
        }
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                ConfigManager.importRequest.collect {
                    openDocumentLauncher.launch("*/*")
                }
            }
        }
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                LogReportManager.saveRequest.collect {
                    createLogDocumentLauncher.launch(LogReportManager.buildReportFilename())
                }
            }
        }
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                BackgroundPickerManager.pickRequest.collect {
                    pickImageLauncher.launch("image/*")
                }
            }
        }
        // Auto-connect Privileged Mode if the user previously completed onboarding.
        // The daemon survives app restarts (it's a separate shell-UID process); we just
        // re-open the socket (or re-bootstrap via PServer/ADB). Suppressed while initial
        // onboarding or Accessibility setup is pending so activation requires user consent.
        lifecycleScope.launch {
            var triggered = false
            PrivdManager.state.collect { state ->
                when {
                    state == PrivdState.RUNNING -> {
                        triggered = false
                    }

                    (state == PrivdState.OFF || state == PrivdState.FAILED) && !triggered -> {
                        if (!OnboardingWizardManager.shouldAutoStartWizard() &&
                            !OnboardingWizardManager.isWizardActive.value &&
                            AppStateManager.isAccessibilityActive.value
                        ) {
                            triggered = true
                            AppLog.i(TAG, "Auto-connecting Privileged Mode")
                            withContext(Dispatchers.IO) { PrivdManager.connect(applicationContext) }
                        } else {
                            AppLog.d(
                                TAG,
                                "Skipping Privileged Mode auto-connect (onboardingPending=${OnboardingWizardManager.shouldAutoStartWizard()}, wizardActive=${OnboardingWizardManager.isWizardActive.value}, accessibilityActive=${AppStateManager.isAccessibilityActive.value})",
                            )
                        }
                    }
                }
            }
        }
        lifecycleScope.launch {
            SettingsManager.appLanguage.drop(1).collect { lang ->
                AppLog.d(TAG, "appLanguage changed to $lang → applying locales")
                val desired =
                    when (lang) {
                        AppLanguage.SYSTEM -> LocaleList.getEmptyLocaleList()
                        AppLanguage.EN -> LocaleList(Locale.ENGLISH)
                        AppLanguage.DE -> LocaleList(Locale.GERMAN)
                        AppLanguage.RU -> LocaleList(Locale.forLanguageTag("ru"))
                        AppLanguage.ZH_TW -> LocaleList(Locale.TRADITIONAL_CHINESE)
                    }
                val localeManager = getSystemService(LocaleManager::class.java)
                if (localeManager.applicationLocales != desired) {
                    localeManager.applicationLocales = desired
                }
            }
        }
        lifecycleScope.launch {
            SettingsManager.excludeFromRecents.collect { exclude ->
                AppLog.d(TAG, "excludeFromRecents changed to $exclude → updating task")
                val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                am.appTasks.firstOrNull()?.setExcludeFromRecents(exclude)
            }
        }
        val currentDisplayId = display?.displayId ?: Display.DEFAULT_DISPLAY
        AppStateManager.setOnValidScreen(DisplayDetector.isValidScreen(currentDisplayId))
        TouchInjector.updatePrimaryDisplayRotation(DisplayDetector.resolvePrimaryDisplayRotation(this))
        enableEdgeToEdge()
        applyImmersiveSystemBars()
        setContent {
            val isOnValidScreen by AppStateManager.isOnValidScreen.collectAsStateWithLifecycle()

            // Reconcile the running mirror session with the active layout's persisted
            // desired state. PadLayout.mirrorAutoStart is the single source of truth:
            // true means this layout should mirror (subject to the global auto-start
            // gate when not already running), false means this layout should not mirror.
            LaunchedEffect(isOnValidScreen) {
                var lastPolicyLayoutId: String? = null
                // True while privd mirror daemon is still connecting
                // (CONNECTING, BOOTSTRAPPING, or OFF-but-auto-connect-pending). Blocks
                // auto-start so the strategy decision waits for the daemon to settle.
                val privdMirrorConnectingFlow =
                    combine(
                        PrivdManager.state,
                        AppStateManager.isPrivdPromptActive,
                        AppStateManager.isPrivdPromptDismissed,
                    ) { privdState, promptActive, dismissed ->
                        isPrivdMirrorConnecting(
                            privdState = privdState,
                            promptActive = promptActive,
                            dismissed = dismissed,
                        )
                    }
                val policyLayoutFlow =
                    MacroPadState.activeLayout.distinctUntilChanged { old, new ->
                        old?.id == new?.id && old?.mirrorAutoStart == new?.mirrorAutoStart
                    }
                val policyProfileFlow =
                    MacroPadState.activeProfile.distinctUntilChanged { old, new ->
                        old?.id == new?.id &&
                            old?.autoLayoutSwitching == new?.autoLayoutSwitching &&
                            old?.layouts?.any { it.visualAnchor.enabled } == new?.layouts?.any { it.visualAnchor.enabled }
                    }
                combine(
                    AppStateManager.promptInFlight,
                    ScreenCaptureManager.isCapturing,
                    policyLayoutFlow,
                    policyProfileFlow,
                    AppStateManager.companionViewMode,
                    AppStateManager.isOnValidScreen,
                    OnboardingWizardManager.isWizardActive,
                    AppStateManager.isFullscreenMouseActive,
                    TouchpadSettings.touchpadUseMouse,
                    TouchpadSettings.touchpadMirroringEnabled,
                ) { values ->
                    val promptInFlight = values[0] as Boolean
                    val capturing = values[1] as Boolean
                    val currentLayout = values[2] as? PadLayout
                    val profile = values[3] as? PadProfile
                    val viewMode = values[4] as CompanionViewMode
                    val onValidScreen = values[5] as Boolean
                    val wizardActive = values[6] as Boolean
                    val isFullscreenMouseActive = values[7] as Boolean
                    val touchpadUseMouse = values[8] as Boolean
                    val touchpadMirroringEnabled = values[9] as Boolean

                    val isAutoSwitchEligible =
                        viewMode == CompanionViewMode.AUTO &&
                            profile?.autoLayoutSwitching == true
                    val hasAnyAnchoredLayout =
                        profile?.layouts?.any { it.visualAnchor.enabled } == true

                    MirrorRuntimePolicyState(
                        promptInFlight = promptInFlight,
                        isOnValidScreen = onValidScreen,
                        isCapturing = capturing,
                        layoutId = currentLayout?.id,
                        layoutWantsMirror = currentLayout?.mirrorAutoStart == true,
                        autoSwitchWantsMirror = isAutoSwitchEligible && hasAnyAnchoredLayout,
                        tutorialsActive = wizardActive,
                        touchpadWantsMirror = isFullscreenMouseActive && !touchpadUseMouse && touchpadMirroringEnabled,
                    )
                }.combine(privdMirrorConnectingFlow) { policy, connecting ->
                    policy.copy(privdMirrorConnecting = connecting)
                }.distinctUntilChanged()
                    .collect { policy ->
                        val action = decideMirrorRuntimeAction(policy)
                        AppLog.d(TAG, "mirror policy evaluated: action=$action policy=$policy")
                        if (policy.layoutId != lastPolicyLayoutId) {
                            AppLog.i(
                                TAG,
                                "mirror policy: active layout changed ${lastPolicyLayoutId ?: "<none>"} -> ${policy.layoutId ?: "<none>"} wantsMirror=${policy.layoutWantsMirror} isCapturing=${policy.isCapturing}",
                            )
                            lastPolicyLayoutId = policy.layoutId
                        }
                        when (action) {
                            MirrorRuntimeAction.START -> {
                                AppLog.i(TAG, "mirror policy: layout=${policy.layoutId} wants ON → start")
                                startMirrorService()
                            }

                            MirrorRuntimeAction.STOP -> {
                                AppLog.i(TAG, "mirror policy: layout=${policy.layoutId} wants OFF → stop")
                                stopMirrorService()
                            }

                            MirrorRuntimeAction.NONE -> {
                                Unit
                            }
                        }
                    }
            }

            // ── One-shot imperative commands from AppStateManager ─────────────────
            LaunchedEffect(Unit) {
                AppStateManager.commands.collect { command ->
                    when (command) {
                        CompanionCommand.StartMirror -> {
                            AppLog.i(TAG, "CompanionCommand.StartMirror → triggering capture flow")
                            MacroPadState.activeLayout.value?.id?.let { layoutId ->
                                MacroPadState.setLayoutMirrorAutoStart(layoutId, true)
                            }
                            // Manual start bypasses the global auto-start gate — launch directly.
                            if (AppStateManager.isOnValidScreen.value) {
                                startMirrorService()
                            }
                        }

                        CompanionCommand.StopMirror -> {
                            AppLog.i(TAG, "CompanionCommand.StopMirror → sending STOP to ScreenCaptureService")
                            MacroPadState.activeLayout.value?.id?.let { layoutId ->
                                MacroPadState.setLayoutMirrorAutoStart(layoutId, false)
                            }
                            if (ScreenCaptureManager.isCapturing.value) {
                                stopMirrorService()
                            }
                        }

                        CompanionCommand.ShutOff -> {
                            AppLog.i(TAG, "CompanionCommand.ShutOff → performing graceful shutdown")
                            if (ScreenCaptureManager.isCapturing.value) {
                                stopMirrorService()
                            }
                            PrivdClient.disconnect()
                            finishAndRemoveTask()
                        }

                        is CompanionCommand.LaunchApp -> {
                            AppLog.i(
                                TAG,
                                "CompanionCommand.LaunchApp → launching ${command.packageName} at (${command.touchX}, ${command.touchY})",
                            )
                            AppLauncherManager.launchApp(
                                context = this@MainActivity,
                                packageName = command.packageName,
                                touchX = command.touchX,
                                touchY = command.touchY,
                            )
                        }
                    }
                }
            }

            LaunchedEffect(Unit) {
                AppStateManager.autoSwitchOffToastEvent.collect {
                    AppLog.i(TAG, "autoSwitchOffToastEvent received -> showing Toast")
                    Toast.makeText(this@MainActivity, R.string.toast_auto_switch_off, Toast.LENGTH_SHORT).show()
                }
            }

            LaunchedEffect(Unit) {
                ScreenCaptureManager.screenshotRequested.collect { requested ->
                    if (!requested) return@collect
                    val target = ScreenCaptureManager.pendingScreenshotTarget.value ?: ScreenshotTarget.TOP
                    AppLog.i(TAG, "screenshotRequested received for target: $target")

                    launch(Dispatchers.IO) {
                        try {
                            when (target) {
                                ScreenshotTarget.TOP -> {
                                    val pngBytes = PrivdClient.captureScreenshotPng()
                                    val bitmap = pngBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                                    if (bitmap != null) {
                                        val saved = saveBitmapToPictures(bitmap, "Top") != null
                                        if (!saved) bitmap.recycle()
                                        notifyScreenshotResult(saved, if (saved) bitmap else null)
                                    } else {
                                        AppLog.e(TAG, "Privileged screenshot failed via privd client")
                                        notifyScreenshotResult(false)
                                    }
                                }

                                ScreenshotTarget.BOTTOM -> {
                                    withContext(Dispatchers.Main) {
                                        if (AppStateManager.isQuickMenuOpen.value) {
                                            AppStateManager.closeQuickMenu()
                                        }
                                    }
                                    delay(SCREENSHOT_EXIT_DELAY_MS)
                                    val bottomBitmap = withContext(Dispatchers.Main) { captureWindowBitmap(window) }
                                    val saved = bottomBitmap?.let { saveBitmapToPictures(it, "Bottom") != null } ?: false
                                    if (!saved) bottomBitmap?.recycle()
                                    notifyScreenshotResult(saved, if (saved) bottomBitmap else null)
                                }

                                ScreenshotTarget.BOTH -> {
                                    withContext(Dispatchers.Main) {
                                        if (AppStateManager.isQuickMenuOpen.value) {
                                            AppStateManager.closeQuickMenu()
                                        }
                                    }
                                    delay(SCREENSHOT_EXIT_DELAY_MS)
                                    var topBitmap: Bitmap? = null
                                    if (PrivdClient.isConnected) {
                                        val pngBytes = PrivdClient.captureScreenshotPng()
                                        if (pngBytes != null) {
                                            topBitmap = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)
                                        }
                                    }
                                    if (topBitmap == null && ScreenCaptureManager.isFrozen.value) {
                                        topBitmap =
                                            ScreenCaptureManager.frozenBitmap.value?.let {
                                                it.copy(Bitmap.Config.ARGB_8888, false)
                                            }
                                    }
                                    val bottomBitmap = withContext(Dispatchers.Main) { captureWindowBitmap(window) }
                                    if (topBitmap != null && bottomBitmap != null) {
                                        val stitched = stitchVertical(topBitmap, bottomBitmap)
                                        topBitmap.recycle()
                                        bottomBitmap.recycle()
                                        val saved = saveBitmapToPictures(stitched, "Both") != null
                                        if (!saved) stitched.recycle()
                                        notifyScreenshotResult(saved, if (saved) stitched else null)
                                    } else {
                                        topBitmap?.recycle()
                                        bottomBitmap?.recycle()
                                        AppLog.w(TAG, "ScreenshotTarget.BOTH failed: topBitmap=$topBitmap, bottomBitmap=$bottomBitmap")
                                        notifyScreenshotResult(false)
                                    }
                                }
                            }
                        } catch (t: Throwable) {
                            AppLog.e(TAG, "Exception during screenshot capture", t)
                            notifyScreenshotResult(false)
                        } finally {
                            ScreenCaptureManager.consumeScreenshotRequest()
                        }
                    }
                }
            }

            val themeMode by SettingsManager.themeMode.collectAsStateWithLifecycle()
            val userAccentArgb by SettingsManager.accentColor.collectAsStateWithLifecycle()
            val appColors = remember(themeMode, userAccentArgb) { paletteFor(themeMode, Color(userAccentArgb)) }
            val colorScheme = remember(appColors) { colorSchemeFor(appColors) }
            val fullscreenKeyboardRequester = remember { { active: Boolean -> AppStateManager.setFullscreenKeyboardActive(active) } }

            MaterialTheme(
                colorScheme = colorScheme,
                typography = megingiardTypography,
            ) {
                CompositionLocalProvider(
                    LocalAppColors provides appColors,
                    LocalFullscreenKeyboardRequester provides fullscreenKeyboardRequester,
                ) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = appColors.appBackground,
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            MainAppScreen()
                        }
                    }
                }
            }
        }
    }

    private fun startMirrorService() {
        if (AppStateManager.promptInFlight.value || ScreenCaptureManager.isCapturing.value) {
            AppLog.d(
                TAG,
                "startMirrorService: skipping (promptInFlight=${AppStateManager.promptInFlight.value}, isCapturing=${ScreenCaptureManager.isCapturing.value})",
            )
            return
        }
        AppLog.i(TAG, "startMirrorService: starting ScreenCaptureService")
        AppStateManager.setPromptInFlight(true)
        val intent =
            Intent(this, ScreenCaptureService::class.java).apply {
                action = ACTION_START_PRIVD
            }
        startForegroundService(intent)
    }

    private fun stopMirrorService() {
        val stopIntent =
            Intent(this, ScreenCaptureService::class.java).apply {
                action = ACTION_STOP
            }
        startService(stopIntent)
    }

    /** Called when the app is already running and receives a new ACTION_VIEW or launch intent. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val currentDisplayId = display?.displayId ?: Display.DEFAULT_DISPLAY
        val isValid = DisplayDetector.isValidScreen(currentDisplayId)
        AppLog.i(TAG, "onNewIntent: displayId=$currentDisplayId isValid=$isValid action=${intent.action}")
        AppStateManager.setOnValidScreen(isValid)
        if (currentDisplayId != Display.DEFAULT_DISPLAY) {
            PrimaryFocusAnchorActivity.anchorPrimaryFocus(this)
        }
        handleIncomingIntent(intent)
    }

    /**
     * Checks whether [intent] carries a `.mgrd` URI (via ACTION_VIEW or ACTION_SEND) and, if so,
     * notifies [ConfigManager] so the Compose UI can show the import preview dialog.
     */
    private fun handleIncomingIntent(intent: Intent?) {
        val uri = extractIncomingConfigUri(intent) ?: return
        AppLog.i(TAG, "handleIncomingIntent: .mgrd URI received (action=${intent?.action}): $uri")
        ConfigManager.setPendingUri(uri)
    }

    private suspend fun captureWindowBitmap(targetWindow: Window): Bitmap? =
        suspendCancellableCoroutine { cont ->
            val view = targetWindow.decorView
            if (view.width <= 0 || view.height <= 0) {
                cont.resume(null)
                return@suspendCancellableCoroutine
            }
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                PixelCopy.request(
                    targetWindow,
                    bitmap,
                    { result ->
                        if (result == PixelCopy.SUCCESS) {
                            cont.resume(bitmap)
                        } else {
                            bitmap.recycle()
                            cont.resume(null)
                        }
                    },
                    Handler(Looper.getMainLooper()),
                )
            } catch (e: Exception) {
                AppLog.e(TAG, "PixelCopy error", e)
                bitmap.recycle()
                cont.resume(null)
            }
        }

    private fun getScreenshotsDir(): File =
        File(Environment.getExternalStorageDirectory(), ScreenCaptureManager.SCREENSHOT_SUBDIR).apply {
            if (!exists()) mkdirs()
        }

    private suspend fun notifyScreenshotResult(
        saved: Boolean,
        bitmap: Bitmap? = null,
    ) {
        if (saved && bitmap != null) {
            ScreenCaptureManager.showScreenshotPreview(bitmap)
        }
        withContext(Dispatchers.Main) {
            Toast
                .makeText(
                    this@MainActivity,
                    if (saved) R.string.screenshot_saved else R.string.screenshot_failed,
                    Toast.LENGTH_SHORT,
                ).show()
        }
    }

    private fun saveBitmapToPictures(
        bitmap: Bitmap,
        targetName: String,
    ): File? =
        try {
            val timestamp = System.currentTimeMillis()
            val filename = "Megingiard_Screenshot_${targetName}_$timestamp.png"
            val file = File(getScreenshotsDir(), filename)
            file.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, SCREENSHOT_COMPRESS_QUALITY, out)
            }
            MediaScannerConnection.scanFile(this, arrayOf(file.absolutePath), null, null)
            file
        } catch (e: Exception) {
            AppLog.e(TAG, "Failed to save bitmap to pictures", e)
            null
        }

    private fun stitchVertical(
        top: Bitmap,
        bottom: Bitmap,
    ): Bitmap {
        val width = maxOf(top.width, bottom.width)
        val height = top.height + bottom.height
        val combined = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(combined)
        canvas.drawARGB(255, 0, 0, 0)
        canvas.drawBitmap(top, (width - top.width) / 2f, 0f, null)
        canvas.drawBitmap(bottom, (width - bottom.width) / 2f, top.height.toFloat(), null)
        return combined
    }
}
