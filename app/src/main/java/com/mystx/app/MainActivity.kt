package com.mystx.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mystx.app.manager.AuthManager
import com.mystx.app.manager.ForceUpdateManager
import com.mystx.app.manager.UpdatePolicy
import com.mystx.app.model.PrefKeys
import com.mystx.app.service.MystxMessagingService
import com.mystx.app.ui.AppGuideScreen
import com.mystx.app.ui.AuthScreen
import com.mystx.app.ui.CommunityHubScreen
import com.mystx.app.ui.ForceUpdateScreen
import com.mystx.app.ui.MystxColdStartSplashOverlay
import com.mystx.app.ui.QuickStartScreen
import com.mystx.app.ui.billing.AdUnlockActivity
import com.mystx.app.ui.billing.ProUpgradeScreen
import com.mystx.app.ui.DashboardScreen
import com.mystx.app.ui.KeysScreen
import com.mystx.app.ui.SettingsScreen
import com.mystx.app.ui.VaultScreen
import com.mystx.app.ui.components.MystAuroraBackdrop
import com.mystx.app.ui.components.MystDock
import com.mystx.app.ui.components.InteractiveTourOverlay
import com.mystx.app.ui.components.MystDockItem
import com.mystx.app.ui.components.TourStep
import com.mystx.app.ui.studio.CommandEditorScreen
import com.mystx.app.ui.studio.CommandStudioScreen
import com.mystx.app.ui.theme.MystUiStyle
import com.mystx.app.ui.theme.MystxTheme

enum class Tab(@param:StringRes val titleRes: Int, val icon: ImageVector) {
    Dashboard(R.string.tab_home, Icons.Default.Home),
    Keys(R.string.tab_keys, Icons.Default.Lock),
    Commands(R.string.tab_studio, Icons.AutoMirrored.Filled.List),
    History(R.string.history_title, Icons.Default.DateRange),
    Settings(R.string.settings_title, Icons.Default.Settings)
}

class MainActivity : ComponentActivity() {
    private var incomingPdfUri by mutableStateOf<Uri?>(null)
    private var pendingOpenPro by mutableStateOf(false)

    private fun extractPdfUri(intent: Intent?): Uri? =
        if (intent?.action == Intent.ACTION_VIEW &&
            intent.type == "application/pdf" &&
            intent.data?.scheme == android.content.ContentResolver.SCHEME_CONTENT
        ) {
            intent.data
        } else {
            null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (savedInstanceState == null) {
            incomingPdfUri = extractPdfUri(intent)
            pendingOpenPro = intent?.getBooleanExtra(AdUnlockActivity.EXTRA_OPEN_PRO, false) == true
        }

        setContent {
            val appPrefs = remember { getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
            var currentUiStyle by remember {
                mutableStateOf(MystUiStyle.fromKey(appPrefs.getString(PrefKeys.APP_UI_STYLE, PrefKeys.DEFAULT_UI_STYLE)))
            }
            DisposableEffect(appPrefs) {
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
                    if (key == PrefKeys.APP_UI_STYLE) {
                        currentUiStyle = MystUiStyle.fromKey(sp.getString(PrefKeys.APP_UI_STYLE, PrefKeys.DEFAULT_UI_STYLE))
                    }
                }
                appPrefs.registerOnSharedPreferenceChangeListener(listener)
                onDispose { appPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
            }
            MystxTheme(uiStyle = currentUiStyle) {
                MystxMainScreen(
                    incomingPdfUri = incomingPdfUri,
                    onIncomingPdfConsumed = { incomingPdfUri = null },
                    incomingOpenPro = pendingOpenPro,
                    onIncomingOpenProConsumed = { pendingOpenPro = false }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractPdfUri(intent)?.let { incomingPdfUri = it }
        if (intent.getBooleanExtra(AdUnlockActivity.EXTRA_OPEN_PRO, false)) { pendingOpenPro = true }
    }
}

@Composable
fun MystxMainScreen(
    vm: MystxViewModel = viewModel(),
    incomingPdfUri: Uri? = null,
    onIncomingPdfConsumed: () -> Unit = {},
    incomingOpenPro: Boolean = false,
    onIncomingOpenProConsumed: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var requiredUpdatePolicy by remember {
        mutableStateOf(
            ForceUpdateManager.getCachedPolicy(context)?.takeIf { it.isUpdateRequired }
        )
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                ForceUpdateManager.isAppInForeground = true
                requiredUpdatePolicy = ForceUpdateManager.getCachedPolicy(context)?.takeIf { it.isUpdateRequired }
            } else if (event == Lifecycle.Event.ON_PAUSE) {
                ForceUpdateManager.isAppInForeground = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        val listener = ForceUpdateManager.observeUpdatePolicy(context) { policy ->
            requiredUpdatePolicy = policy?.takeIf { it.isUpdateRequired }
        }
        onDispose {
            ForceUpdateManager.isAppInForeground = false
            listener?.remove()
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    LaunchedEffect(Unit) {
        if (BuildConfig.ENABLE_UPDATER) {
            MystxMessagingService.subscribeToUpdatesTopic()
        }
        val fresh = ForceUpdateManager.fetchUpdatePolicy(context)
        requiredUpdatePolicy = fresh?.takeIf { it.isUpdateRequired }
    }
    val blockingPolicy = requiredUpdatePolicy
    if (blockingPolicy != null && blockingPolicy.isUpdateRequired) {
        ForceUpdateScreen(policy = blockingPolicy)
        return
    }
    var showAuthScreen by rememberSaveable {
        mutableStateOf(
            AuthManager.currentUser(context) == null &&
                !vm.prefs.getBoolean(PrefKeys.AUTH_SKIPPED_GUEST, false)
        )
    }
    var showQuickStart by rememberSaveable {
        mutableStateOf(!vm.prefs.getBoolean(PrefKeys.QUICK_START_COMPLETED, false))
    }
    var showColdStartSplash by rememberSaveable {
        mutableStateOf(!showAuthScreen && incomingPdfUri == null)
    }
    if (showAuthScreen && incomingPdfUri == null) {
        AuthScreen(
            onAuthSuccess = {
                vm.prefs.edit().putBoolean(PrefKeys.AUTH_SKIPPED_GUEST, false).apply()
                showAuthScreen = false
                if (!vm.prefs.getBoolean(PrefKeys.QUICK_START_COMPLETED, false)) {
                    showQuickStart = true
                }
            },
            onContinueAsGuest = {
                vm.prefs.edit().putBoolean(PrefKeys.AUTH_SKIPPED_GUEST, true).apply()
                showAuthScreen = false
                if (!vm.prefs.getBoolean(PrefKeys.QUICK_START_COMPLETED, false)) {
                    showQuickStart = true
                }
            }
        )
        return
    }
    var selectedTab by rememberSaveable { mutableStateOf(Tab.Dashboard) }
    var tourStep by rememberSaveable { mutableIntStateOf(-1) }
    val tourSteps = remember {
        listOf(
            TourStep(
                title = "1. Enable Mystx Service",
                description = "Tap this card to turn on Mystx Accessibility so slash commands work inside WhatsApp, Chrome, Notes, or any app.",
                tapHint = "Tap the highlighted area or Next to continue",
                spotlightTopDp = 96.dp,
                spotlightStartDp = 14.dp,
                spotlightEndDp = 14.dp,
                spotlightHeightDp = 82.dp,
                cardAtBottom = true
            ),
            TourStep(
                title = "2. Free 6-Hour Pass or Pro",
                description = "Watch a short rewarded video to unlock 6 hours of free AI anytime, or upgrade to Pro for ad-free unlimited access.",
                tapHint = "Tap the highlighted area or Next to continue",
                spotlightTopDp = 190.dp,
                spotlightStartDp = 14.dp,
                spotlightEndDp = 14.dp,
                spotlightHeightDp = 118.dp,
                cardAtBottom = true
            ),
            TourStep(
                title = "3. Add Gemini & Groq Keys",
                description = "Pick Gemini or Groq, paste your key, and tap Add. Multiple Gemini keys auto-split requests and fail over to Groq if rate-limited.",
                tapHint = "Tap the highlighted area or Next to see how to add commands",
                spotlightTopDp = 156.dp,
                spotlightStartDp = 14.dp,
                spotlightEndDp = 14.dp,
                spotlightHeightDp = 196.dp,
                cardAtBottom = true
            ),
            TourStep(
                title = "4. Create Custom Commands",
                description = "Tap '+ New' in Command Studio to create your own slash triggers like /heng, /reply, or /fix with custom AI prompts.",
                tapHint = "Tap the highlighted '+ New' button or Next to continue",
                spotlightTopDp = 38.dp,
                spotlightStartDp = 210.dp,
                spotlightEndDp = 14.dp,
                spotlightHeightDp = 50.dp,
                cardAtBottom = true
            ),
            TourStep(
                title = "5. You're All Set!",
                description = "Customize AI models, themes, or failover anytime in Settings. You can replay this tour anytime from Home → Guide.",
                tapHint = "Tap Got It to start using Mystx",
                spotlightTopDp = 42.dp,
                spotlightStartDp = 14.dp,
                spotlightEndDp = 14.dp,
                spotlightHeightDp = 64.dp,
                cardAtBottom = true
            )
        )
    }

    fun advanceTour(nextStep: Int) {
        if (nextStep >= tourSteps.size) {
            vm.prefs.edit().putBoolean(PrefKeys.WALKTHROUGH_COMPLETED, true).apply()
            tourStep = -1
            selectedTab = Tab.Dashboard
        } else {
            tourStep = nextStep
            selectedTab = when (nextStep) {
                0, 1 -> Tab.Dashboard
                2 -> Tab.Keys
                3 -> Tab.Commands
                else -> Tab.Settings
            }
        }
    }

    if (showQuickStart && incomingPdfUri == null) {
        QuickStartScreen(
            keyManager = vm.keyManager,
            prefs = vm.prefs,
            onComplete = {
                vm.prefs.edit().putBoolean(PrefKeys.QUICK_START_COMPLETED, true).apply()
                showQuickStart = false
                if (!vm.prefs.getBoolean(PrefKeys.WALKTHROUGH_COMPLETED, false)) {
                    advanceTour(0)
                }
            }
        )
        return
    }

    var studioSubScreen by rememberSaveable { mutableStateOf<String?>(null) }
    var showProScreen by rememberSaveable { mutableStateOf(false) }
    var showGuideScreen by rememberSaveable { mutableStateOf(false) }
    var showVaultScreen by rememberSaveable { mutableStateOf(false) }
    var showCommunityScreen by rememberSaveable { mutableStateOf(false) }
    var optionalUpdatePolicy by remember { mutableStateOf<UpdatePolicy?>(null) }
    var pdfUriString by rememberSaveable { mutableStateOf<String?>(null) }
    val pdfUri = remember(pdfUriString) { pdfUriString?.let { Uri.parse(it) } }

    LaunchedEffect(incomingOpenPro) {
        if (incomingOpenPro) {
            showProScreen = true
            onIncomingOpenProConsumed()
        }
    }

    LaunchedEffect(incomingPdfUri) {
        if (incomingPdfUri != null) {
            pdfUriString = incomingPdfUri.toString()
            onIncomingPdfConsumed()
        }
    }

    val isEditing = studioSubScreen?.startsWith("editor") == true
    val editingCommand = remember(studioSubScreen) {
        val sub = studioSubScreen
        if (sub != null && sub.startsWith("editor_") && sub != "editor_new") {
            val id = sub.removePrefix("editor_")
            vm.commandStudioStore.getRichCommands().firstOrNull { it.id == id }
        } else {
            null
        }
    }

    BackHandler(enabled = tourStep >= 0 || optionalUpdatePolicy != null || showCommunityScreen || showVaultScreen || showGuideScreen || showProScreen || pdfUri != null || studioSubScreen != null || (selectedTab == Tab.Commands && isEditing)) {
        if (tourStep >= 0) {
            vm.prefs.edit().putBoolean(PrefKeys.WALKTHROUGH_COMPLETED, true).apply()
            tourStep = -1
        } else if (optionalUpdatePolicy != null) {
            optionalUpdatePolicy = null
        } else if (showCommunityScreen) {
            showCommunityScreen = false
        } else if (showVaultScreen) {
            showVaultScreen = false
        } else if (showGuideScreen) {
            showGuideScreen = false
        } else if (showProScreen) {
            showProScreen = false
        } else if (pdfUri != null) {
            pdfUriString = null
        } else if (isEditing) {
            if (selectedTab == Tab.Settings) {
                studioSubScreen = "studio_from_settings"
            } else {
                studioSubScreen = null
            }
        } else if (studioSubScreen == "studio_from_settings") {
            studioSubScreen = null
        } else if (selectedTab == Tab.Commands) {
            selectedTab = Tab.Dashboard
        }
    }

    // Request notification permission on first launch (Android 13+)
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> // Result not needed — we just need to prompt once
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit().putBoolean("notification_permission_requested", true).apply()
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                val alreadyRequested = prefs.getBoolean("notification_permission_requested", false)
                if (!alreadyRequested) {
                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            } catch (_: Exception) {
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        MystAuroraBackdrop()
        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0.dp),
            bottomBar = {
                if (!isEditing && pdfUri == null && !showProScreen && !showGuideScreen && !showVaultScreen && !showCommunityScreen && optionalUpdatePolicy == null) {
                    MystDock(
                        items = Tab.entries.map { MystDockItem(icon = it.icon, labelRes = it.titleRes) },
                        selected = selectedTab.ordinal,
                        onSelect = { index ->
                            studioSubScreen = null
                            selectedTab = Tab.entries[index]
                        },
                        modifier = Modifier.navigationBarsPadding()
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .padding(innerPadding)
                    .statusBarsPadding()
                    .imePadding()
            ) {
                val activeOptionalUpdate = optionalUpdatePolicy
                if (activeOptionalUpdate != null) {
                    ForceUpdateScreen(
                        policy = activeOptionalUpdate,
                        onDismissOptional = { optionalUpdatePolicy = null }
                    )
                } else if (showCommunityScreen) {
                    CommunityHubScreen(commandManager = vm.commandManager, onBack = { showCommunityScreen = false })
                } else if (showVaultScreen) {
                    VaultScreen(onBack = { showVaultScreen = false })
                } else if (showGuideScreen) {
                    AppGuideScreen(
                        onBack = { showGuideScreen = false },
                        onStartTour = {
                            showGuideScreen = false
                            advanceTour(0)
                        }
                    )
                } else if (showProScreen) {
                    ProUpgradeScreen(
                        onBack = { showProScreen = false },
                        onRequireSignIn = {
                            showProScreen = false
                            vm.prefs.edit().putBoolean(PrefKeys.AUTH_SKIPPED_GUEST, false).apply()
                            showAuthScreen = true
                        }
                    )
                } else if (pdfUri != null) {
                    com.mystx.app.ui.PdfReaderScreen(pdfUri = pdfUri) {
                        pdfUriString = null
                    }
                } else when {
                    isEditing -> {
                        CommandEditorScreen(
                            initialCommand = editingCommand,
                            store = vm.commandStudioStore,
                            keyManager = vm.keyManager,
                            geminiClient = vm.geminiClient,
                            openAIClient = vm.openAIClient,
                            prefs = vm.prefs,
                            onBack = {
                                if (selectedTab == Tab.Settings) {
                                    studioSubScreen = "studio_from_settings"
                                } else {
                                    studioSubScreen = null
                                }
                            }
                        )
                    }
                    selectedTab == Tab.Settings && studioSubScreen == "studio_from_settings" -> {
                        CommandStudioScreen(
                            store = vm.commandStudioStore,
                            globalTemperature = vm.prefs.getFloat(PrefKeys.TEMPERATURE, 0.5f),
                            onEditCommand = { cmd ->
                                studioSubScreen = "editor_${cmd.id}"
                            },
                            onCreateCommand = {
                                studioSubScreen = "editor_new"
                            },
                            onBack = { studioSubScreen = null }
                        )
                    }
                    selectedTab == Tab.Commands -> {
                        CommandStudioScreen(
                            store = vm.commandStudioStore,
                            globalTemperature = vm.prefs.getFloat(PrefKeys.TEMPERATURE, 0.5f),
                            onEditCommand = { cmd ->
                                studioSubScreen = "editor_${cmd.id}"
                            },
                            onCreateCommand = {
                                studioSubScreen = "editor_new"
                            },
                            onBack = null
                        )
                    }
                    selectedTab == Tab.Dashboard -> {
                        DashboardScreen(
                            keyManager = vm.keyManager,
                            commandManager = vm.commandManager,
                            statsManager = vm.statsManager,
                            onOpenPdf = { uri -> pdfUriString = uri.toString() },
                            onOpenPro = { showProScreen = true },
                            onOpenGuide = { showGuideScreen = true },
                            onOpenVault = { showVaultScreen = true },
                            onOpenCommunity = { showCommunityScreen = true },
                            onOpenOptionalUpdate = { optionalUpdatePolicy = it }
                        )
                    }
                    selectedTab == Tab.History -> {
                        com.mystx.app.ui.HistoryScreen()
                    }
                    selectedTab == Tab.Keys -> {
                        KeysScreen(vm.keyManager, vm.prefs)
                    }
                    selectedTab == Tab.Settings -> {
                        SettingsScreen(
                            commandManager = vm.commandManager,
                            commandStudioStore = vm.commandStudioStore,
                            prefs = vm.prefs,
                            keyManager = vm.keyManager,
                            onNavigateToCommandStudio = { studioSubScreen = "studio_from_settings" },
                            onOpenPro = { showProScreen = true },
                            onOpenGuide = { showGuideScreen = true },
                            onOpenAuth = {
                                vm.prefs.edit().putBoolean(PrefKeys.AUTH_SKIPPED_GUEST, false).apply()
                                showAuthScreen = true
                            },
                            onOpenOptionalUpdate = { optionalUpdatePolicy = it }
                        )
                    }
                }
            }
        }

        if (tourStep in tourSteps.indices && !isEditing && pdfUri == null && !showProScreen && !showGuideScreen && !showVaultScreen && !showCommunityScreen && optionalUpdatePolicy == null) {
            InteractiveTourOverlay(
                stepIndex = tourStep,
                steps = tourSteps,
                onNext = { advanceTour(tourStep + 1) },
                onSkip = {
                    vm.prefs.edit().putBoolean(PrefKeys.WALKTHROUGH_COMPLETED, true).apply()
                    tourStep = -1
                }
            )
        }

        if (showColdStartSplash && incomingPdfUri == null) {
            MystxColdStartSplashOverlay(
                onFinished = { showColdStartSplash = false }
            )
        }
    }
}
