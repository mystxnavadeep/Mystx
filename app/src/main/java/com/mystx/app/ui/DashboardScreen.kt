package com.mystx.app.ui

import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.core.net.toUri
import androidx.core.content.edit
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.mystx.app.BuildConfig
import com.mystx.app.MystxApp
import com.mystx.app.R
import com.mystx.app.api.CloudAnnouncement
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.api.UpdateChecker
import com.mystx.app.manager.AccessGateManager
import com.mystx.app.manager.CommandManager
import com.mystx.app.manager.KeyManager
import com.mystx.app.manager.StatsManager
import com.mystx.app.model.PrefKeys
import com.mystx.app.model.checkServiceEnabled
import com.mystx.app.model.isBatteryUnrestricted
import com.mystx.app.service.AssistantService
import com.mystx.app.ui.components.*
import com.mystx.app.ui.components.MystCard
import com.mystx.app.ui.components.MystDialog
import com.mystx.app.ui.components.MystGradientButton
import com.mystx.app.ui.components.MystPill
import com.mystx.app.ui.components.MystStatTile
import com.mystx.app.ui.components.MystTonalButton
import java.text.SimpleDateFormat
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun isXiaomiOrPoco(): Boolean {
    val m = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase(Locale.ROOT)
    return m.contains("xiaomi") || m.contains("poco") || m.contains("redmi")
}

private fun readCrashMarker(context: Context): Long =
    try {
        context
            .getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getLong(MystxApp.PREF_SERVICE_DIED_AT, 0L)
    } catch (_: Exception) {
        0L
    }

private fun clearCrashMarker(context: Context) {
    try {
        context
            .getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit {
                remove(MystxApp.PREF_SERVICE_DIED_AT)
            }
    } catch (_: Exception) {}
}

private fun openXiaomiAutostartSettings(context: Context) {
    val intents =
        listOf(
            Intent()
                .setClassName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity",
                ),
            Intent()
                .setClassName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity",
                )
                .putExtra("package_name", context.packageName),
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ),
        )
    for (intent in intents) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: Throwable) {}
    }
}

@Composable
fun DashboardScreen(
    keyManager: KeyManager,
    commandManager: CommandManager,
    statsManager: StatsManager,
    onOpenPdf: (Uri) -> Unit = {},
    onOpenPro: () -> Unit = {},
    onOpenGuide: () -> Unit = {},
    onOpenVault: () -> Unit = {},
    onKeys: () -> Unit = {},
    onOpenCommunity: () -> Unit = {},
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val settingsPrefs = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    val (_, typingPaused) = rememberAccessFlags(settingsPrefs)
    var isServiceEnabled by remember { mutableStateOf(checkServiceEnabled(context)) }
    var keyCount by remember { mutableIntStateOf(0) }
    var showKilledBanner by remember { mutableStateOf(false) }
    var batteryUnrestricted by remember { mutableStateOf(isBatteryUnrestricted(context)) }

    var monthlyRequests by remember { mutableIntStateOf(statsManager.monthlyRequests) }
    var favoriteCommand by remember { mutableStateOf(statsManager.favoriteCommand) }
    var dailyCounts by remember { mutableStateOf(statsManager.dailyCounts()) }

    var updateInfo by remember { mutableStateOf<UpdateChecker.UpdateInfo?>(null) }
    val uriHandler = LocalUriHandler.current
    var showAccessibilityDisclosure by remember { mutableStateOf(false) }

    val pdfPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
            onResult = { uri ->
                if (uri != null) {
                    onOpenPdf(uri)
                }
            },
        )

    var latestAnnouncement by remember { mutableStateOf<CloudAnnouncement?>(null) }
    var activePopupAnnouncement by remember { mutableStateOf<CloudAnnouncement?>(null) }
    var mystxAiUsage by remember { mutableStateOf(MystxCloudClient.getDailyUsage(context)) }
    var liveAppCfg by remember { mutableStateOf(MystxCloudClient.getCachedAppConfig(context)) }

    LaunchedEffect(Unit) {
        try {
            liveAppCfg = MystxCloudClient.fetchLiveAppConfig(context)
            val allAnns = MystxCloudClient.fetchAnnouncements()
            // The update gate handles required upgrades separately. Don't advertise an
            // older build or repeat a dismissed popup in the Home feed.
            latestAnnouncement =
                allAnns.firstOrNull {
                    when (it.kind.lowercase(Locale.ROOT)) {
                        "popup" -> false
                        "update",
                        "force_update" -> it.minVersionCode > com.mystx.app.BuildConfig.VERSION_CODE
                        else -> true
                    }
                }
            val popup =
                allAnns.firstOrNull {
                    (it.kind == "popup" || it.kind == "banner_popup") &&
                        !MystxCloudClient.hasSeenPopup(context, it.id)
                }
            if (popup != null) activePopupAnnouncement = popup
        } catch (_: Throwable) {}
        if (BuildConfig.ENABLE_UPDATER) {
            val info = UpdateChecker.checkForUpdates(BuildConfig.VERSION_NAME)
            if (info != null) {
                updateInfo = info
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current

    var accessStatus by
        remember(context) { mutableStateOf(AccessGateManager.snapshot(context).statusNow()) }
    var verifyingPro by remember { mutableStateOf(false) }
    var verificationMessage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(lifecycleOwner, context) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            AccessGateManager.changes.collectLatest {
                val snapshot = withContext(Dispatchers.IO) { AccessGateManager.snapshot(context) }
                while (currentCoroutineContext().isActive) {
                    val current = snapshot.statusNow()
                    accessStatus = current
                    if (snapshot.needsExpiryCheckpoint(current)) {
                        // Persist expiry once. Ordinary ticks use only the in-memory clock
                        // snapshot; no polling of preferences, profile, or the ad service.
                        withContext(Dispatchers.IO) { AccessGateManager.snapshot(context) }
                        break
                    }
                    if (!snapshot.hasCountdown) break
                    delay(1_000L)
                }
            }
        }
    }

    DisposableEffect(context) {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val listener =
            AccessibilityManager.AccessibilityStateChangeListener {
                isServiceEnabled = checkServiceEnabled(context)
            }
        am?.addAccessibilityStateChangeListener(listener)
        onDispose { am?.removeAccessibilityStateChangeListener(listener) }
    }

    LaunchedEffect(lifecycleOwner) {
        val lifecycle = lifecycleOwner.lifecycle
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val (newEnabled, newKeyCount, killed) =
                withContext(Dispatchers.IO) {
                    Triple(
                        checkServiceEnabled(context),
                        keyManager.getKeys().size,
                        readCrashMarker(context) > 0L,
                    )
                }
            isServiceEnabled = newEnabled
            keyCount = newKeyCount
            monthlyRequests = statsManager.monthlyRequests
            favoriteCommand = statsManager.favoriteCommand
            dailyCounts = statsManager.dailyCounts()
            showKilledBanner = killed
            batteryUnrestricted = isBatteryUnrestricted(context)
            withContext(Dispatchers.IO) { MystxCloudClient.syncProfile(context) }
            mystxAiUsage = MystxCloudClient.getDailyUsage(context)
        }
    }

    val noData = stringResource(R.string.dashboard_no_data)
    val isProUser = accessStatus.isPro
    val passRemaining = AccessGateManager.formatRemainingPass(accessStatus.remainingPassMs)

    activePopupAnnouncement?.let { pop ->
        AlertDialog(
            onDismissRequest = {
                MystxCloudClient.markPopupSeen(context, pop.id)
                activePopupAnnouncement = null
            },
            title = { Text(pop.title, fontWeight = FontWeight.Bold) },
            text = { Text(pop.body, fontSize = 13.5.sp, lineHeight = 19.sp) },
            confirmButton = {
                val url = pop.actionUrl ?: pop.apkUrl
                if (!url.isNullOrBlank() && url.startsWith("https://")) {
                    TextButton(
                        onClick = {
                            MystxCloudClient.markPopupSeen(context, pop.id)
                            activePopupAnnouncement = null
                            try {
                                uriHandler.openUri(url)
                            } catch (_: Exception) {}
                        }
                    ) {
                        Text(
                            pop.actionLabel?.ifBlank { "Open Link" } ?: "Open Link",
                            fontWeight = FontWeight.Bold,
                        )
                    }
                } else {
                    TextButton(
                        onClick = {
                            MystxCloudClient.markPopupSeen(context, pop.id)
                            activePopupAnnouncement = null
                        }
                    ) {
                        Text("Got It", fontWeight = FontWeight.Bold)
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        MystxCloudClient.markPopupSeen(context, pop.id)
                        activePopupAnnouncement = null
                    }
                ) {
                    Text("Close")
                }
            },
        )
    }

    var panel by remember { mutableStateOf("") }
    val active = isServiceEnabled && !typingPaused && AssistantService.isConnectedLive
    val quota = mystxAiUsage.isProActive || mystxAiUsage.usedToday > 0
    val used by animateIntAsState(mystxAiUsage.usedToday, tween(300), label = "Used today")
    val progress by
        animateFloatAsState(
            (used.toFloat() / mystxAiUsage.dailyLimit.coerceAtLeast(1)).coerceIn(0f, 1f),
            tween(300),
            label = "Usage",
        )
    if (panel.isNotEmpty())
        DetailSheet(panel, { panel = "" }) {
            when (panel) {
                "Screen text" -> OcrShortcutSettings(settingsPrefs)
                "App access" -> PrivacyControls(settingsPrefs)
                "Mystx Omni" -> {
                    Text(
                        "Type // or /omni after a draft to open commands, flows and Vault items in the current app."
                    )
                    PrivacySwitch(
                        settingsPrefs,
                        PrefKeys.OMNI_DOUBLE_SLASH_ENABLED,
                        true,
                        "Omni shortcut",
                        "Enable the inline command palette.",
                    )
                }
                "Keep Mystx running" -> {
                    Text(
                        if (batteryUnrestricted) "Battery optimization is off for Mystx."
                        else "Allow unrestricted battery use to keep shortcuts available."
                    )
                    MystTonalButton(
                        "Battery settings",
                        { openBatteryUnrestrictedSettings(context) },
                    )
                }
            }
        }
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(tabScroll())
            .padding(horizontal = 16.dp)
            .padding(top = 14.dp, bottom = 24.dp)
    ) {
        Text(
            if (isProUser) "MYSTX PRO" else "MYSTX FREE",
            color = MaterialTheme.colorScheme.primary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.4.sp,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { ScreenTitle("Mystx") }
            TextButton(onClick = onOpenGuide) {
                Icon(Icons.AutoMirrored.Filled.HelpOutline, null)
                Text("  Guide")
            }
        }
        Spacer(Modifier.height(8.dp))
        val drift =
            if (active) {
                val motion = rememberInfiniteTransition(label = "Active")
                motion.animateFloat(
                    0f,
                    1f,
                    infiniteRepeatable(tween(8000, easing = LinearEasing), RepeatMode.Reverse),
                    label = "Light",
                )
            } else null
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .drawBehind {
                    drawRect(
                        Brush.linearGradient(
                            if (active)
                                listOf(Color(0xFF086F78), Color(0xFF006CCF), Color(0xFF182493))
                            else listOf(Color(0xFF745327), Color(0xFF323235))
                        )
                    )
                    if (drift != null) {
                        val glow =
                            androidx.compose.ui.geometry.Offset(
                                size.width * (.78f + drift.value * .08f),
                                size.height * .22f,
                            )
                        drawCircle(
                            Brush.radialGradient(
                                listOf(Color(0x508DE8FF), Color.Transparent),
                                glow,
                                size.width * .38f,
                            ),
                            radius = size.width * .38f,
                            center = glow,
                        )
                        drawCircle(
                            Brush.radialGradient(
                                listOf(Color.Transparent, Color(0x557DDFFF), Color.Transparent),
                                glow,
                                size.width * .24f,
                            ),
                            radius = size.width * .48f,
                            center =
                                androidx.compose.ui.geometry.Offset(
                                    size.width * .55f,
                                    size.height * 1.12f,
                                ),
                            style =
                                androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()),
                        )
                        drawRect(
                            Brush.radialGradient(
                                listOf(Color(0x554EC9FF), Color.Transparent),
                                androidx.compose.ui.geometry.Offset(
                                    size.width * (.2f + .65f * drift.value),
                                    size.height * .3f,
                                ),
                                size.width * .55f,
                            )
                        )
                    }
                }
                .padding(19.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(9.dp)
                        .background(
                            if (active) Color(0xFF59FF85) else Orange,
                            androidx.compose.foundation.shape.CircleShape,
                        )
                )
                Text(
                    if (typingPaused) "Access paused"
                    else if (active) "Access active" else "Check access",
                    Modifier.weight(1f).padding(start = 7.dp),
                    fontSize = 14.sp,
                    color = Color.White,
                )
                Surface(
                    onClick = {
                        if (!isServiceEnabled) showAccessibilityDisclosure = true
                        else
                            settingsPrefs
                                .edit {
                                    putBoolean(PrefKeys.PAUSE_TYPING, !typingPaused)
                                }
                    },
                    shape = RoundedCornerShape(30.dp),
                    color = Color.White.copy(alpha = .18f),
                ) {
                    Text(
                        if (!isServiceEnabled) "Enable"
                        else if (typingPaused) "Resume" else "Pause",
                        Modifier.padding(horizontal = 15.dp, vertical = 9.dp),
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
            }
            Text(
                when {
                    typingPaused -> "Shortcuts paused"
                    !active -> "Reconnect Mystx"
                    mystxAiUsage.usingMystxAi && isProUser -> "Mystx AI is ready"
                    keyCount == 0 -> "Choose a provider"
                    else -> "Mystx is ready"
                },
                fontSize = 25.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Text(
                if (active) "Shortcuts and Lens are on"
                else if (typingPaused) "Manual text selection is still available"
                else "Check the Accessibility service",
                color = Color.White.copy(alpha = .9f),
                fontSize = 14.sp,
            )
            Spacer(Modifier.height(14.dp))
            if (quota) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(5.dp),
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = .22f),
                )
                Row {
                    Text(
                        "$used of ${mystxAiUsage.dailyLimit} today",
                        Modifier.weight(1f),
                        color = Color.White,
                        fontSize = 13.sp,
                    )
                    Text("${mystxAiUsage.remaining} left", color = Color.White, fontSize = 13.sp)
                }
            } else
                Text(
                    if (passRemaining != null) "Pass active · $passRemaining"
                    else "$monthlyRequests requests this month",
                    color = Color.White,
                    fontSize = 13.sp,
                )
        }

        if (!isProUser && !accessStatus.requiresProVerification) {
            Spacer(Modifier.height(12.dp))
            Group {
                Option(
                    Icons.Default.CardGiftcard,
                    Blue,
                    if (passRemaining == null) "Watch ad for 6 free hours"
                    else "Watch ad to renew pass",
                    "Use AI commands with your own key",
                    last = true,
                ) {
                    AccessGateManager.launchUnlockPrompt(context)
                }
            }
        }
        if (!isServiceEnabled && Build.VERSION.SDK_INT >= 31)
            RestrictedSettingsHelp { showAccessibilityDisclosure = true }
        SectionLabel("System layer")
        Group {
            Option(
                Icons.Default.Key,
                Blue,
                "AI provider",
                if (mystxAiUsage.usingMystxAi && isProUser) "Mystx AI"
                else "$keyCount keys configured",
                onClick = onKeys,
            )
            Option(
                Icons.Default.DocumentScanner,
                Violet,
                "Screen text",
                "OCR handle and Quick Settings",
            ) {
                panel = "Screen text"
            }
            Option(
                Icons.Default.AutoAwesome,
                Rose,
                "Mystx Omni",
                "Type // to open the palette",
                last = true,
            ) {
                panel = "Mystx Omni"
            }
        }
        SectionLabel("Protection")
        Group {
            Option(
                Icons.Default.Shield,
                Orange,
                "Keep Mystx running",
                if (batteryUnrestricted) "Battery unrestricted" else "Check battery settings",
            ) {
                panel = "Keep Mystx running"
            }
            Option(
                Icons.Default.Lock,
                Violet,
                "App access",
                "Password fields are blocked",
                last = true,
            ) {
                panel = "App access"
            }
        }
        // HyperOS / MIUI / POCO Anti-Malfunction Protection + Battery Keep-Alive
        val isZombieMalfunction =
            isServiceEnabled && !typingPaused && !AssistantService.isConnectedLive
        if (isZombieMalfunction) {
            Spacer(Modifier.height(12.dp))
            MystCard {
                Text(
                    text = "Accessibility Malfunctioning (HyperOS / MIUI)",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text =
                        "System killed Mystx in the background. Tap Fix Now → turn Use Mystx Assistant OFF, wait 2 seconds, then turn it ON again.",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MystGradientButton(
                        text = "Fix Now (Toggle OFF → ON)",
                        onClick = {
                            clearCrashMarker(context)
                            try {
                                context.startActivity(
                                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                )
                            } catch (_: Throwable) {}
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        if (!batteryUnrestricted || isXiaomiOrPoco()) {
            Spacer(Modifier.height(12.dp))
            MystCard {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text =
                            if (isXiaomiOrPoco()) "Keep shortcuts on · Xiaomi / POCO"
                            else "Prevent Background Stop",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text =
                            if (isXiaomiOrPoco()) {
                                if (batteryUnrestricted)
                                    "Battery access is ready. Enable Autostart and lock Mystx in Recents to keep shortcuts available."
                                else
                                    "Enable Autostart, set Battery to No restrictions, and lock Mystx in Recents."
                            } else {
                                "Disable battery restriction so Mystx stays active in the background."
                            },
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (isXiaomiOrPoco()) {
                            MystTonalButton(
                                text = "Autostart",
                                onClick = { openXiaomiAutostartSettings(context) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (!batteryUnrestricted || isXiaomiOrPoco()) {
                            MystTonalButton(
                                text = if (batteryUnrestricted) "Battery ✓" else "No Restrictions",
                                onClick = { openBatteryUnrestrictedSettings(context) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        // Killed service warning banner (only when needed)
        if (showKilledBanner) {
            Spacer(Modifier.height(12.dp))
            MystCard {
                Text(
                    text = stringResource(R.string.dashboard_service_killed_title),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.dashboard_service_killed_message),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MystGradientButton(
                        text = stringResource(R.string.service_enable),
                        onClick = {
                            clearCrashMarker(context)
                            showKilledBanner = false
                            showAccessibilityDisclosure = true
                        },
                        modifier = Modifier.weight(1f),
                    )
                    MystTonalButton(
                        text = stringResource(R.string.dashboard_service_killed_dismiss),
                        onClick = {
                            clearCrashMarker(context)
                            showKilledBanner = false
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        SectionLabel("AI access")
        Group {
            if (accessStatus.requiresProVerification) {
                Text(
                    verificationMessage ?: "Check device time and verify Pro online.",
                    Modifier.padding(16.dp),
                )
                Spacer(modifier = Modifier.height(12.dp))
                MystTonalButton(
                    text = if (verifyingPro) "Verifying…" else "Verify Pro",
                    enabled = !verifyingPro,
                    onClick = {
                        if (!verifyingPro) {
                            verifyingPro = true
                            verificationMessage = null
                            coroutineScope.launch {
                                try {
                                    val refreshed =
                                        withContext(Dispatchers.IO) {
                                            MystxCloudClient.syncProfile(context)
                                            AccessGateManager.snapshot(context).statusNow()
                                        }
                                    accessStatus = refreshed
                                    mystxAiUsage = MystxCloudClient.getDailyUsage(context)
                                    if (refreshed.requiresProVerification) {
                                        verificationMessage =
                                            "Could not verify Pro. Check automatic date and time and your connection, then try again."
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    verificationMessage =
                                        "Could not verify Pro right now. Please try again."
                                } finally {
                                    verifyingPro = false
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (!isProUser) {
                Option(
                    Icons.Default.Stars,
                    Violet,
                    if (mystxAiUsage.isExpired) "Renew Pro" else "Mystx Pro",
                    "₹${liveAppCfg.proMonthlyInr}/month",
                    last = true,
                    onClick = onOpenPro,
                )
            } else {
                Option(
                    Icons.Default.SwapHoriz,
                    Blue,
                    if (mystxAiUsage.usingMystxAi) "Use my own key" else "Use Mystx AI",
                    last = true,
                ) {
                    MystxCloudClient.setPreferMystxAi(context, !mystxAiUsage.usingMystxAi)
                    mystxAiUsage = MystxCloudClient.getDailyUsage(context)
                }
            }
        }
        latestAnnouncement?.let { ann ->
            Spacer(Modifier.height(12.dp))
            MystCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        ann.title,
                        modifier = Modifier.weight(1f).padding(end = 10.dp),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    MystPill(text = if (ann.kind.endsWith("update")) "Update" else "News")
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    ann.body,
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SectionLabel("Explore")
        Group {
            Option(
                Icons.Default.Folder,
                Violet,
                "Vault",
                "Saved items and tools",
                onClick = onOpenVault,
            )
            Option(
                Icons.Default.People,
                Mint,
                "Community",
                "Command packs, chat and referrals",
                onClick = onOpenCommunity,
            )
            Option(Icons.Default.PictureAsPdf, Rose, "PDF reader", "Open a PDF and select text") {
                runCatching { pdfPickerLauncher.launch(arrayOf("application/pdf")) }
            }
            Option(Icons.Default.Star, Orange, "Rate Mystx", last = true) {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, "https://mystx.in/contact.html".toUri())
                    )
                }
            }
        }
        SectionLabel("Activity")
        // Compact 2-column metrics
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MystStatTile(
                value = "$monthlyRequests",
                label = stringResource(R.string.dashboard_monthly_requests),
                modifier = Modifier.weight(1f),
            )
            MystStatTile(
                value = favoriteCommand ?: noData,
                label = stringResource(R.string.dashboard_favorite_command),
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(12.dp))
        // Sleek compact 7-day activity chart with subtle day tracks
        MystCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.dashboard_last_7_days),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "${dailyCounts.sumOf { it.second }} runs",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.height(12.dp))

            val maxCount = dailyCounts.maxOfOrNull { it.second } ?: 0
            val dayNameFmt = remember { SimpleDateFormat("EEE", Locale.getDefault()) }
            val dateParseFmt = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US) }

            Row(
                modifier = Modifier.fillMaxWidth().height(88.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                dailyCounts.forEach { (dateStr, count) ->
                    val dayLabel =
                        try {
                            val date = dateParseFmt.parse(dateStr)
                            date?.let { dayNameFmt.format(it).take(3) } ?: "?"
                        } catch (_: Exception) {
                            "?"
                        }

                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = if (count > 0) "$count" else "",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Box(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            if (count > 0 && maxCount > 0) {
                                Box(
                                    modifier =
                                        Modifier.fillMaxWidth()
                                            .fillMaxHeight(
                                                (count.toFloat() / maxCount).coerceAtLeast(0.12f)
                                            )
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(MaterialTheme.colorScheme.primary)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = dayLabel,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }

    updateInfo?.let { info ->
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { updateInfo = null },
            properties =
                androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
        ) {
            UpdateLayout(info.version, info.body, required = false) {
                Spacer(Modifier.height(28.dp))
                MystGradientButton(
                    "View update on GitHub",
                    {
                        try {
                            uriHandler.openUri(info.url)
                        } catch (_: Exception) {
                            android.widget.Toast.makeText(
                                    context,
                                    "Could not open GitHub.",
                                    android.widget.Toast.LENGTH_SHORT,
                                )
                                .show()
                        }
                        updateInfo = null
                    },
                    Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { updateInfo = null }) {
                    Text("Later", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    if (showAccessibilityDisclosure) {
        MystDialog(
            title = stringResource(R.string.accessibility_disclosure_title),
            message = stringResource(R.string.accessibility_disclosure_text),
            confirmLabel = stringResource(R.string.accessibility_disclosure_agree),
            dismissLabel = stringResource(R.string.commands_cancel),
            onConfirm = {
                showAccessibilityDisclosure = false
                openAccessibilitySettings(context)
            },
            onDismissRequest = { showAccessibilityDisclosure = false },
        )
    }
}
