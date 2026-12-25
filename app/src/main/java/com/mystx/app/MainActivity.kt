package com.mystx.app

import androidx.core.net.toUri
import androidx.core.content.edit
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mystx.app.manager.AuthManager
import com.mystx.app.api.UpdateChecker
import com.mystx.app.manager.UpdatePolicy
import com.mystx.app.manager.ForceUpdateManager
import com.mystx.app.model.PrefKeys
import com.mystx.app.service.MystxMessagingService
import com.mystx.app.ui.AppGuideScreen
import com.mystx.app.ui.AuthScreen
import com.mystx.app.ui.CommunityHubScreen
import com.mystx.app.ui.DashboardScreen
import com.mystx.app.ui.ForceUpdateScreen
import com.mystx.app.ui.KeysScreen
import com.mystx.app.ui.MystxColdStartSplashOverlay
import com.mystx.app.ui.QuickStartScreen
import com.mystx.app.ui.RequireMystxAccess
import com.mystx.app.ui.SettingsScreen
import com.mystx.app.ui.VaultScreen
import com.mystx.app.ui.billing.AdUnlockActivity
import com.mystx.app.ui.billing.ProUpgradeScreen
import com.mystx.app.ui.components.*
import com.mystx.app.ui.components.InteractiveTourOverlay
import com.mystx.app.ui.components.MystAuroraBackdrop
import com.mystx.app.ui.components.MystDock
import com.mystx.app.ui.components.MystDockItem
import com.mystx.app.ui.components.TourStep
import com.mystx.app.ui.studio.CommandEditorScreen
import com.mystx.app.ui.studio.CommandStudioScreen
import com.mystx.app.ui.theme.MystUiStyle
import com.mystx.app.ui.theme.MystxTheme

enum class Tab(@param:StringRes val titleRes: Int, val icon: ImageVector) {
    Dashboard(R.string.tab_home, Icons.Outlined.Home),
    Keys(R.string.tab_keys, Icons.Outlined.Key),
    Commands(R.string.tab_studio, Icons.Outlined.AutoAwesome),
    History(R.string.history_title, Icons.Outlined.History),
    Settings(R.string.settings_title, Icons.Outlined.Settings),
}

class MainActivity : ComponentActivity() {
    private var incomingPdfUri by mutableStateOf<Uri?>(null)
    private var updateCheck by mutableIntStateOf(0)
    private var pendingOpenPro by mutableStateOf(false)

    private fun extractPdfUri(intent: Intent?): Uri? =
        if (
            intent?.action == Intent.ACTION_VIEW &&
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
        MystxMessagingService.syncPreference(applicationContext)

        // Settings can recreate this Activity before the original request reaches navigation.
        if (savedInstanceState == null || savedInstanceState.getBoolean("pendingPdf")) {
            incomingPdfUri = extractPdfUri(intent)
        }
        pendingOpenPro =
            savedInstanceState?.getBoolean("pendingPro")
                ?: (intent?.getBooleanExtra(AdUnlockActivity.EXTRA_OPEN_PRO, false) == true)

        setContent {
            val appPrefs = remember {
                getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
            }
            var currentUiStyle by remember {
                mutableStateOf(
                    MystUiStyle.fromKey(
                        appPrefs.getString(PrefKeys.APP_UI_STYLE, PrefKeys.DEFAULT_UI_STYLE)
                    )
                )
            }
            DisposableEffect(appPrefs) {
                val listener =
                    SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
                        if (key == PrefKeys.APP_UI_STYLE) {
                            currentUiStyle =
                                MystUiStyle.fromKey(
                                    sp.getString(PrefKeys.APP_UI_STYLE, PrefKeys.DEFAULT_UI_STYLE)
                                )
                        }
                    }
                appPrefs.registerOnSharedPreferenceChangeListener(listener)
                onDispose { appPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
            }
            MystxTheme(uiStyle = currentUiStyle) {
                RequireMystxAccess {
                    var updatePolicy by remember {
                        mutableStateOf(ForceUpdateManager.getCachedPolicy(this@MainActivity))
                    }
                    DisposableEffect(Unit) {
                        ForceUpdateManager.isAppInForeground = true
                        val reg =
                            ForceUpdateManager.observeUpdatePolicy(this@MainActivity) { policy ->
                                updatePolicy = policy
                            }
                        onDispose {
                            ForceUpdateManager.isAppInForeground = false
                            reg.remove()
                        }
                    }
                    val activePolicy = updatePolicy
                    if (activePolicy != null && activePolicy.isUpdateRequired) {
                        ForceUpdateScreen(policy = activePolicy)
                    } else {
                        var optional by remember { mutableStateOf<UpdatePolicy?>(null) }
                        LaunchedEffect(updateCheck) {
                            if (optional == null && BuildConfig.ENABLE_UPDATER) {
                                optional = UpdateChecker.checkForUpdates(BuildConfig.VERSION_NAME)
                            }
                        }
                        optional?.let { policy ->
                            androidx.compose.ui.window.Dialog(
                                onDismissRequest = { optional = null },
                                properties = androidx.compose.ui.window.DialogProperties(
                                    usePlatformDefaultWidth = false,
                                    dismissOnClickOutside = false,
                                ),
                            ) {
                                ForceUpdateScreen(policy, onDismissOptional = { optional = null })
                            }
                        }
                        MystxMainScreen(
                            incomingPdfUri = incomingPdfUri,
                            onIncomingPdfConsumed = { incomingPdfUri = null },
                            incomingOpenPro = pendingOpenPro,
                            onIncomingOpenProConsumed = { pendingOpenPro = false },
                        )
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("pendingPdf", incomingPdfUri != null)
        outState.putBoolean("pendingPro", pendingOpenPro)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("from_update_notification", false)) updateCheck++
        (application as MystxApp).requiredAccess.refresh()
        extractPdfUri(intent)?.let { incomingPdfUri = it }
        if (intent.getBooleanExtra(AdUnlockActivity.EXTRA_OPEN_PRO, false)) {
            pendingOpenPro = true
        }
    }
}

@Composable
fun MystxMainScreen(
    vm: MystxViewModel = viewModel(),
    incomingPdfUri: Uri? = null,
    onIncomingPdfConsumed: () -> Unit = {},
    incomingOpenPro: Boolean = false,
    onIncomingOpenProConsumed: () -> Unit = {},
) {
    val context = LocalContext.current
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
        MystxTheme(original = true) {
            AuthScreen(
                onAuthSuccess = {
                    vm.prefs.edit { putBoolean(PrefKeys.AUTH_SKIPPED_GUEST, false) }
                    showAuthScreen = false
                    if (!vm.prefs.getBoolean(PrefKeys.QUICK_START_COMPLETED, false)) {
                        showQuickStart = true
                    }
                },
                onContinueAsGuest = {
                    vm.prefs.edit { putBoolean(PrefKeys.AUTH_SKIPPED_GUEST, true) }
                    showAuthScreen = false
                    if (!vm.prefs.getBoolean(PrefKeys.QUICK_START_COMPLETED, false)) {
                        showQuickStart = true
                    }
                },
            )
        }
        return
    }
    var selectedTab by rememberSaveable { mutableStateOf(Tab.Dashboard) }
    var tourStep by rememberSaveable { mutableIntStateOf(-1) }
    val tourSteps = remember {
        listOf(
            TourStep(
                title = "1. Manage Mystx access",
                description =
                    "Pause shortcuts and Lens on Home, or open Settings to choose which apps they can use.",
                tapHint = "Tap the highlighted area or Next to continue",
                spotlightTopDp = 96.dp,
                spotlightStartDp = 14.dp,
                spotlightEndDp = 14.dp,
                spotlightHeightDp = 82.dp,
                cardAtBottom = true,
            ),
            TourStep(
                title = "2. Free 6-Hour Pass or Pro",
                description =
                    "A rewarded video unlocks six hours with your provider. Pro includes a daily allowance of built-in text AI.",
                tapHint = "Tap the highlighted area or Next to continue",
                spotlightTopDp = 190.dp,
                spotlightStartDp = 14.dp,
                spotlightEndDp = 14.dp,
                spotlightHeightDp = 118.dp,
                cardAtBottom = true,
            ),
            TourStep(
                title = "3. Choose a provider",
                description =
                    "If you use your own provider, select it and add your key. You can enable backup providers in Settings.",
                tapHint = "Tap the highlighted area or Next to see how to add commands",
                spotlightTopDp = 156.dp,
                spotlightStartDp = 14.dp,
                spotlightEndDp = 14.dp,
                spotlightHeightDp = 196.dp,
                cardAtBottom = true,
            ),
            TourStep(
                title = "4. Create Custom Commands",
                description =
                    "Tap New in Command Studio to try a template or create a shortcut. Type a message first and the trigger at the end.",
                tapHint = "Tap the highlighted '+ New' button or Next to continue",
                spotlightTopDp = 38.dp,
                spotlightStartDp = 210.dp,
                spotlightEndDp = 14.dp,
                spotlightHeightDp = 50.dp,
                cardAtBottom = true,
            ),
            TourStep(
                title = "5. You're All Set!",
                description =
                    "Customize AI models, themes, or failover anytime in Settings. You can replay this tour anytime from Home → Guide.",
                tapHint = "Tap Got It to start using Mystx",
                spotlightTopDp = 42.dp,
                spotlightStartDp = 14.dp,
                spotlightEndDp = 14.dp,
                spotlightHeightDp = 64.dp,
                cardAtBottom = true,
            ),
        )
    }

    fun advanceTour(nextStep: Int) {
        if (nextStep >= tourSteps.size) {
            vm.prefs.edit { putBoolean(PrefKeys.WALKTHROUGH_COMPLETED, true) }
            tourStep = -1
            selectedTab = Tab.Dashboard
        } else {
            tourStep = nextStep
            selectedTab =
                when (nextStep) {
                    0,
                    1 -> Tab.Dashboard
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
                vm.prefs.edit { putBoolean(PrefKeys.QUICK_START_COMPLETED, true) }
                showQuickStart = false
            },
        )
        return
    }

    var studioSubScreen by rememberSaveable { mutableStateOf<String?>(null) }
    var showProScreen by rememberSaveable { mutableStateOf(false) }
    var showGuideScreen by rememberSaveable { mutableStateOf(false) }
    var showVaultScreen by rememberSaveable { mutableStateOf(false) }
    var showCommunityScreen by rememberSaveable { mutableStateOf(false) }
    var pdfUriString by rememberSaveable { mutableStateOf<String?>(null) }
    val pdfUri = remember(pdfUriString) { pdfUriString?.let { it.toUri() } }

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
    val editingCommand =
        remember(studioSubScreen) {
            val sub = studioSubScreen
            if (sub != null && sub.startsWith("editor_") && sub != "editor_new") {
                val id = sub.removePrefix("editor_")
                vm.commandStudioStore.getRichCommands().firstOrNull { it.id == id }
            } else {
                null
            }
        }

    val detail =
        when {
            showCommunityScreen -> "Community"
            showVaultScreen -> "Vault"
            showGuideScreen -> "Guide"
            showProScreen -> "Pro"
            pdfUri != null -> "PDF"
            else -> studioSubScreen.orEmpty()
        }
    val page = Destination(selectedTab, detail, pdfUri)
    val saved = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var tabTap by remember { mutableIntStateOf(0) }
    var backFraction by remember { mutableFloatStateOf(0f) }
    fun navigateBack() {
        if (tourStep >= 0) {
            vm.prefs.edit { putBoolean(PrefKeys.WALKTHROUGH_COMPLETED, true) }
            tourStep = -1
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
        } else {
            selectedTab = Tab.Dashboard
        }
    }

    androidx.activity.compose.PredictiveBackHandler(
        enabled = tourStep >= 0 || detail.isNotEmpty() || selectedTab != Tab.Dashboard
    ) { events ->
        try {
            events.collect { if (detail.isNotEmpty() && tourStep < 0) backFraction = it.progress }
            navigateBack()
        } finally {
            backFraction = 0f
        }
    }
    Box(modifier = Modifier.fillMaxSize()) {
        MystAuroraBackdrop()
        Scaffold(
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onBackground,
            contentWindowInsets = WindowInsets(0.dp),
            bottomBar = {
                if (detail.isEmpty() || detail == "Vault" || detail == "Pro") {
                    MystDock(
                        items =
                            Tab.entries.map {
                                MystDockItem(icon = it.icon, labelRes = it.titleRes)
                            },
                        selected = if (detail.isEmpty()) selectedTab.ordinal else -1,
                        onSelect = { index ->
                            if (selectedTab.ordinal == index) tabTap++
                            showProScreen = false
                            showVaultScreen = false
                            studioSubScreen = null
                            selectedTab = Tab.entries[index]
                        },
                        modifier = Modifier.navigationBarsPadding(),
                    )
                }
            },
        ) { innerPadding ->
            Box(modifier = Modifier.padding(innerPadding).statusBarsPadding().imePadding()) {
                val rise =
                    with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.roundToPx() }
                val drag by
                    animateFloatAsState(
                        backFraction,
                        if (backFraction == 0f) tween(200) else snap(),
                        label = "Back gesture",
                    )
                AnimatedContent(
                    page,
                    transitionSpec = {
                        when {
                            initialState.depth == targetState.depth ->
                                (fadeIn(tween(200)) +
                                    slideInVertically(tween(200)) { rise }) togetherWith
                                    fadeOut(tween(150))
                            targetState.depth > initialState.depth ->
                                slideInHorizontally(tween(280, easing = DepthCurve)) {
                                    it
                                } togetherWith
                                    (slideOutHorizontally(tween(280, easing = DepthCurve)) {
                                        -it * 3 / 10
                                    } + fadeOut(tween(280), .7f))
                            else ->
                                ((slideInHorizontally(tween(280, easing = DepthCurve)) {
                                        -it * 3 / 10
                                    } + fadeIn(tween(280), .7f)) togetherWith
                                        slideOutHorizontally(tween(280, easing = DepthCurve)) {
                                            it
                                        })
                                    .apply { targetContentZIndex = -1f }
                        }.using(null)
                    },
                    label = "Navigation",
                ) { route ->
                    val homeTab = route.tab
                    val section = route.section
                    val editing = remember(route) { editingCommand }
                    val tap = tabTap
                    val key = homeTab.name + ":" + section
                    saved.SaveableStateProvider(key) {
                        androidx.compose.runtime.DisposableEffect(key) {
                            onDispose { if (section.isNotEmpty()) saved.removeState(key) }
                        }
                        CompositionLocalProvider(LocalTabTap provides tap) {
                            Box(
                                Modifier.fillMaxSize()
                                    .graphicsLayer {
                                        if (route.depth > 0 && route == page)
                                            translationX = size.width * drag
                                    }
                                    .background(MaterialTheme.colorScheme.background)
                            ) {
                                if (section == "Community") {
                                    CommunityHubScreen(
                                        commandManager = vm.commandManager,
                                        onBack = { showCommunityScreen = false },
                                    )
                                } else if (section == "Vault") {
                                    VaultScreen(onBack = { showVaultScreen = false })
                                } else if (section == "Guide") {
                                    AppGuideScreen(
                                        onBack = { showGuideScreen = false },
                                        onStartTour = {
                                            showGuideScreen = false
                                            advanceTour(0)
                                        },
                                    )
                                } else if (section == "Pro") {
                                    ProUpgradeScreen(
                                        onBack = { showProScreen = false },
                                        onRequireSignIn = {
                                            showProScreen = false
                                            vm.prefs
                                                .edit {
                                                    putBoolean(PrefKeys.AUTH_SKIPPED_GUEST, false)
                                                }
                                            showAuthScreen = true
                                        },
                                    )
                                } else if (route.pdf != null) {
                                    com.mystx.app.ui.PdfReaderScreen(pdfUri = route.pdf) {
                                        pdfUriString = null
                                    }
                                } else
                                    when {
                                        section.startsWith("editor") -> {
                                            CommandEditorScreen(
                                                initialCommand = editing,
                                                store = vm.commandStudioStore,
                                                keyManager = vm.keyManager,
                                                geminiClient = vm.geminiClient,
                                                openAIClient = vm.openAIClient,
                                                prefs = vm.prefs,
                                                onBack = {
                                                    if (homeTab == Tab.Settings) {
                                                        studioSubScreen = "studio_from_settings"
                                                    } else {
                                                        studioSubScreen = null
                                                    }
                                                },
                                            )
                                        }
                                        homeTab == Tab.Settings &&
                                            section == "studio_from_settings" -> {
                                            CommandStudioScreen(
                                                store = vm.commandStudioStore,
                                                onEditCommand = { cmd ->
                                                    studioSubScreen = "editor_${cmd.id}"
                                                },
                                                onCreateCommand = {
                                                    studioSubScreen = "editor_new"
                                                },
                                                onBack = { studioSubScreen = null },
                                            )
                                        }
                                        homeTab == Tab.Commands -> {
                                            CommandStudioScreen(
                                                store = vm.commandStudioStore,
                                                onEditCommand = { cmd ->
                                                    studioSubScreen = "editor_${cmd.id}"
                                                },
                                                onCreateCommand = {
                                                    studioSubScreen = "editor_new"
                                                },
                                                onBack = null,
                                            )
                                        }
                                        homeTab == Tab.Dashboard -> {
                                            DashboardScreen(
                                                keyManager = vm.keyManager,
                                                commandManager = vm.commandManager,
                                                statsManager = vm.statsManager,
                                                onKeys = { selectedTab = Tab.Keys },
                                                onOpenPdf = { uri ->
                                                    pdfUriString = uri.toString()
                                                },
                                                onOpenPro = { showProScreen = true },
                                                onOpenGuide = { showGuideScreen = true },
                                                onOpenVault = { showVaultScreen = true },
                                                onOpenCommunity = { showCommunityScreen = true },
                                            )
                                        }
                                        homeTab == Tab.History -> {
                                            com.mystx.app.ui.HistoryScreen()
                                        }
                                        homeTab == Tab.Keys -> {
                                            KeysScreen(vm.keyManager, vm.prefs) {
                                                showProScreen = true
                                            }
                                        }
                                        homeTab == Tab.Settings -> {
                                            SettingsScreen(
                                                commandManager = vm.commandManager,
                                                commandStudioStore = vm.commandStudioStore,
                                                prefs = vm.prefs,
                                                keyManager = vm.keyManager,
                                                onKeys = { selectedTab = Tab.Keys },
                                                onNavigateToCommandStudio = {
                                                    studioSubScreen = "studio_from_settings"
                                                },
                                                onOpenPro = { showProScreen = true },
                                                onOpenGuide = { showGuideScreen = true },
                                                onOpenAuth = {
                                                    vm.prefs
                                                        .edit {
                                                            putBoolean(
                                                                PrefKeys.AUTH_SKIPPED_GUEST,
                                                                false,
                                                            )
                                                        }
                                                    showAuthScreen = true
                                                },
                                            )
                                        }
                                    }
                            }
                        }
                    }
                }
            }
        }

        if (
            tourStep in tourSteps.indices &&
                !isEditing &&
                pdfUri == null &&
                !showProScreen &&
                !showGuideScreen
        ) {
            InteractiveTourOverlay(
                stepIndex = tourStep,
                steps = tourSteps,
                onNext = { advanceTour(tourStep + 1) },
                onSkip = {
                    vm.prefs.edit { putBoolean(PrefKeys.WALKTHROUGH_COMPLETED, true) }
                    tourStep = -1
                },
            )
        }

        if (showColdStartSplash && incomingPdfUri == null) {
            MystxTheme(original = true) {
                MystxColdStartSplashOverlay(onFinished = { showColdStartSplash = false })
            }
        }
    }
}

private data class Destination(val tab: Tab, val section: String, val pdf: Uri?) {
    val depth
        get() =
            when {
                section.isEmpty() -> 0
                section.startsWith("editor") && tab == Tab.Settings -> 2
                else -> 1
            }
}
