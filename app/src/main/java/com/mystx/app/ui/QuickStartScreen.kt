package com.mystx.app.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.Manifest
import android.content.pm.PackageManager
import android.os.PowerManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.mystx.app.R
import com.mystx.app.api.ApiClientUtils
import com.mystx.app.api.GeminiClient
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.api.OpenAICompatibleClient
import com.mystx.app.manager.KeyManager
import com.mystx.app.model.PrefKeys
import com.mystx.app.model.ProviderType
import com.mystx.app.provider.BaiConfig
import com.mystx.app.provider.OpenCodeConfig
import com.mystx.app.provider.SarvamConfig
import com.mystx.app.ui.components.MystAuroraBackdrop
import com.mystx.app.ui.components.MystCard
import com.mystx.app.ui.components.MystDivider
import com.mystx.app.ui.components.MystGradientButton
import com.mystx.app.ui.components.MystPill
import com.mystx.app.ui.components.MystTextField
import com.mystx.app.ui.components.MystTonalButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun isMystxAccessibilityShortcutEnabled(context: Context): Boolean {
    return try {
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (prefs.getBoolean("a11y_button_available", false)) return true
        val cr = context.contentResolver
        val pkg = context.packageName
        val keys = listOf(
            "accessibility_button_targets",
            "accessibility_shortcut_target_service",
            "accessibility_qs_targets",
            "accessibility_gesture_targets"
        )
        keys.any { k -> Settings.Secure.getString(cr, k).orEmpty().contains(pkg) }
    } catch (_: Exception) {
        false
    }
}

private fun isMystxAccessibilityActive(context: Context): Boolean {
    return try {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return false
        am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_GENERIC)
            .any { it.resolveInfo.serviceInfo.packageName == context.packageName }
    } catch (_: Exception) {
        false
    }
}

/**
 * 2-Step Post-Login Quick Start flow:
 * Step 1: Accessibility Permission (+ Android 13+ Restricted Settings shortcut)
 * Step 2: Add API Keys (supports multiple Gemini keys for round-robin load balancing
 *         + Groq / Custom backup keys for automatic failover)
 */
@Composable
fun QuickStartScreen(
    keyManager: KeyManager,
    prefs: SharedPreferences,
    onComplete: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var step by remember { mutableIntStateOf(1) }
    var serviceEnabled by remember { mutableStateOf(isMystxAccessibilityActive(context)) }
    var notificationsGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        )
    }
    var notificationDenied by remember { mutableStateOf(false) }
    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationDenied = !granted
        notificationsGranted = granted || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
    }
    var shortcutEnabled by remember { mutableStateOf(isMystxAccessibilityShortcutEnabled(context)) }
    var openedShortcutSettings by remember { mutableStateOf(false) }
    var userConfirmedShortcut by remember { mutableStateOf(false) }
    val shortcutReady = shortcutEnabled || userConfirmedShortcut
    var batteryOk by remember {
        mutableStateOf(
            try {
                (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                    ?.isIgnoringBatteryOptimizations(context.packageName) ?: true
            } catch (_: Exception) { true }
        )
    }
    var keys by remember { mutableStateOf<List<String>>(emptyList()) }
    var selectedProvider by remember {
        mutableStateOf(
            ProviderType.sanitize(prefs.getString(PrefKeys.PROVIDER_TYPE, ProviderType.GEMINI))
                .let { if (it == ProviderType.GROQ) ProviderType.SARVAM else it }
        )
    }
    var newKey by remember { mutableStateOf("") }
    var isTesting by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }

    val geminiClient = remember { GeminiClient() }
    val openAIClient = remember { OpenAICompatibleClient() }

    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            serviceEnabled = withContext(Dispatchers.IO) { isMystxAccessibilityActive(context) }
            shortcutEnabled = isMystxAccessibilityShortcutEnabled(context)
            notificationsGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            batteryOk = try {
                (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                    ?.isIgnoringBatteryOptimizations(context.packageName) ?: true
            } catch (_: Exception) { true }
            keys = withContext(Dispatchers.IO) { keyManager.getKeys() }
        }
    }

    val activeProv = ProviderType.sanitize(prefs.getString(PrefKeys.PROVIDER_TYPE, ProviderType.GEMINI))
    val geminiCount = keys.count { keyManager.getProviderForKey(it, activeProv) == ProviderType.GEMINI }
    val sarvamCount = keys.count { keyManager.getProviderForKey(it, activeProv) == ProviderType.SARVAM }
    val otherCount = keys.size - geminiCount - sarvamCount

    Box(modifier = Modifier.fillMaxSize()) {
        MystAuroraBackdrop()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Top bar: Quick Start title + Skip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Quick Start",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Step $step of 3 · Ready in 30 seconds",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (serviceEnabled && step >= 2) {
                    TextButton(onClick = onComplete) {
                        Text(
                            text = "Skip",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Step Progress Pills
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StepIndicatorChip(
                    number = "1",
                    label = "Permission",
                    active = step == 1,
                    done = serviceEnabled,
                    onClick = { step = 1 },
                    modifier = Modifier.weight(1f)
                )
                StepIndicatorChip(
                    number = "2",
                    label = "AI Setup",
                    active = step == 2,
                    done = keys.isNotEmpty() || step == 3,
                    onClick = { if (serviceEnabled) step = 2 },
                    modifier = Modifier.weight(1f)
                )
                StepIndicatorChip(
                    number = "3",
                    label = "5 Symbols",
                    active = step == 3,
                    done = false,
                    onClick = { if (serviceEnabled) step = 3 },
                    modifier = Modifier.weight(1f)
                )
            }

            if (step == 1) {
                // STEP 1: PERMISSION PAGE
                MystCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Enable Accessibility",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        MystPill(text = if (serviceEnabled) "ACTIVE" else "REQUIRED")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            context.getString(com.mystx.app.R.string.accessibility_disclosure_text)
                        } else {
                            "Mystx reads and replaces typed commands and reads visible app text for Lens and replies. Lens cannot capture images on this Android version. AI actions send the selected text to your chosen AI provider."
                        },
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(14.dp))

                    MystGradientButton(
                        text = if (serviceEnabled) "Accessibility Enabled ✓" else "Open Accessibility Settings",
                        onClick = {
                            try {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            } catch (_: ActivityNotFoundException) {
                            } catch (_: Exception) {
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (!serviceEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Spacer(modifier = Modifier.height(12.dp))
                        MystDivider()
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Android 13+ Restricted Settings?",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = "Tap App Info → tap ⋮ menu (top-right) → Allow restricted settings, then enable Mystx in Accessibility.",
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        MystTonalButton(
                            text = "Open App Info",
                            onClick = {
                                try {
                                    val intent = Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", context.packageName, null)
                                    )
                                    context.startActivity(intent)
                                } catch (_: Exception) {
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                if (!batteryOk) {
                    MystCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text(
                                    text = "Disable Battery Restrictions",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "Recommended on Poco / Xiaomi HyperOS so the system doesn't kill Mystx.",
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            MystTonalButton(
                                text = "Setup",
                                onClick = {
                                    try {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                                Uri.parse("package:${context.packageName}")
                                            )
                                        )
                                    } catch (_: Exception) {
                                        try {
                                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                        } catch (_: Exception) {}
                                    }
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                if (!shortcutReady) {
                    MystCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text(
                                    text = "UPI Quick Shortcut (Optional)",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "Choose your preferred shortcut in Accessibility → Mystx → Mystx shortcut: Floating button, Volume keys, or 2-finger swipe for 1-step ON/OFF after UPI payments.",
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                MystTonalButton(
                                    text = "Setup",
                                    onClick = {
                                        openedShortcutSettings = true
                                        try {
                                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                        } catch (_: Exception) {}
                                    }
                                )
                                if (openedShortcutSettings && serviceEnabled) {
                                    MystTonalButton(
                                        text = "I Enabled It ✓",
                                        onClick = { userConfirmedShortcut = true }
                                    )
                                }
                            }
                        }
                    }
                }

                if (!notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    MystCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text(
                                    text = "Notifications (Optional)",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "Needed for Accessibility ON/OFF status and 1-tap UPI payment re-enable alerts.",
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            MystTonalButton(
                                text = if (notificationDenied) "Settings" else "Allow",
                                onClick = {
                                    try {
                                        if (notificationDenied) {
                                            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                                        } else {
                                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                    } catch (_: Exception) { notificationDenied = true }
                                }
                            )
                        }
                    }
                }

                MystGradientButton(
                    text = if (serviceEnabled) "Next: AI Setup →" else "Enable Accessibility to Continue",
                    onClick = {
                        if (serviceEnabled) {
                            step = 2
                        } else {
                            try {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            } catch (_: Exception) {
                                android.widget.Toast.makeText(context, "Open Accessibility in Android Settings to enable Mystx.", android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            } else if (step == 2) {
                // STEP 2: BUILT-IN PRO AI OR OPTIONAL FREE API KEYS
                MystCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Built-in Pro AI (Zero Keys Needed)",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        MystPill(text = "500/DAY")
                    }
                    Spacer(modifier = Modifier.height(5.dp))
                    Text(
                        text = "Mystx Pro (₹${MystxCloudClient.getCachedAppConfig(context).proMonthlyInr}/mo or ₹${MystxCloudClient.getCachedAppConfig(context).proSixMonthInr}/6mo) includes ${MystxCloudClient.getCachedAppConfig(context).dailyAiLimit} Built-in AI requests/day with auto-failover and zero ads. Using the free plan? Add your own free Gemini or Sarvam key below.",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                MystCard {
                    Text(
                        text = "Add Your API Keys",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Add multiple Gemini keys to split requests automatically, plus a Sarvam AI or OpenCode key as instant backup if Gemini hits rate limits.",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    // Live available provider key counts
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ProviderCountPill("Gemini", geminiCount, Modifier.weight(1f))
                        ProviderCountPill("Sarvam AI", sarvamCount, Modifier.weight(1f))
                        if (otherCount > 0) {
                            ProviderCountPill("Custom", otherCount, Modifier.weight(1f))
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            ProviderType.GEMINI to "Gemini",
                            ProviderType.SARVAM to "Sarvam",
                            ProviderType.OPENCODE to "OpenCode"
                        ).forEach { (pType, pLabel) ->
                            val isSel = selectedProvider == pType
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { selectedProvider = pType },
                                shape = RoundedCornerShape(8.dp),
                                color = if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(
                                    1.dp,
                                    if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                )
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = pLabel,
                                        fontSize = 11.sp,
                                        fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (isSel) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    MystTextField(
                        value = newKey,
                        onValueChange = { input ->
                            if (input.length <= 256) {
                                newKey = input
                                if (input.trim().startsWith("AIza")) selectedProvider = ProviderType.GEMINI
                            }
                        },
                        placeholder = { Text("Paste API key", fontSize = 13.sp) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation()
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    MystGradientButton(
                        text = if (isTesting) "Verifying Key..." else "Verify & Add Key",
                        enabled = newKey.isNotBlank() && !isTesting && keyManager.keystoreAvailable,
                        onClick = {
                            val trimmed = newKey.trim()
                            if (trimmed.isBlank()) return@MystGradientButton
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            isTesting = true
                            statusMessage = null
                            scope.launch {
                                val existing = withContext(Dispatchers.IO) { keyManager.getKeys() }
                                if (existing.contains(trimmed)) {
                                    withContext(Dispatchers.IO) { keyManager.clearMarks(trimmed) }
                                    isTesting = false
                                    statusIsError = false
                                    statusMessage = "Key already added — refreshed as Ready."
                                    newKey = ""
                                    return@launch
                                }
                                val detected = selectedProvider
                                val customEp = (prefs.getString(PrefKeys.CUSTOM_ENDPOINT, "") ?: "").trim()
                                val result = when (detected) {
                                    ProviderType.GEMINI -> geminiClient.validateKey(trimmed)
                                    ProviderType.SARVAM -> openAIClient.validateKey(trimmed, SarvamConfig.ENDPOINT)
                                    ProviderType.OPENCODE -> openAIClient.validateKey(trimmed, OpenCodeConfig.ENDPOINT)
                                    else -> {
                                        val activeProv = ProviderType.sanitize(prefs.getString(PrefKeys.PROVIDER_TYPE, null))
                                        when {
                                            activeProv == ProviderType.BAI -> openAIClient.validateKey(trimmed, BaiConfig.ENDPOINT)
                                            customEp.isNotBlank() -> openAIClient.validateKey(trimmed, customEp)
                                            else -> geminiClient.validateKey(trimmed)
                                        }
                                    }
                                }
                                isTesting = false
                                if (result.isSuccess) {
                                    val saved = withContext(Dispatchers.IO) { keyManager.addKey(trimmed, detected) }
                                    if (saved) {
                                        keys = withContext(Dispatchers.IO) { keyManager.getKeys() }
                                        // Enable automatic failover when user adds backup keys
                                        prefs.edit().putBoolean(PrefKeys.FAILOVER_ENABLED, true).apply()
                                        newKey = ""
                                        statusIsError = false
                                        val label = when (detected) {
                                            ProviderType.GEMINI -> "Gemini"
                                            ProviderType.SARVAM -> "Sarvam AI"
                                            ProviderType.OPENCODE -> "OpenCode"
                                            else -> "Custom"
                                        }
                                        statusMessage = "$label key added! Add another key for rotation/failover or tap Finish."
                                        try {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            cm?.setPrimaryClip(ClipData.newPlainText("", ""))
                                        } catch (_: Exception) {}
                                    } else {
                                        statusIsError = true
                                        statusMessage = context.getString(R.string.keys_keystore_error)
                                    }
                                } else {
                                    statusIsError = true
                                    val raw = result.exceptionOrNull()?.message ?: ""
                                    statusMessage = ApiClientUtils.redactSecrets(raw).ifBlank {
                                        "Invalid API key. Check the key and try again."
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    statusMessage?.let { msg ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = msg,
                            fontSize = 12.sp,
                            color = if (statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    MystDivider()
                    Spacer(modifier = Modifier.height(10.dp))

                    // Free API key quick links
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MystTonalButton(
                            text = "Get Gemini Key",
                            onClick = {
                                try { uriHandler.openUri("https://aistudio.google.com/api-keys") } catch (_: Exception) {}
                            },
                            modifier = Modifier.weight(1f)
                        )
                        MystTonalButton(
                            text = "Get Sarvam Key",
                            onClick = {
                                try { uriHandler.openUri("https://dashboard.sarvam.ai") } catch (_: Exception) {}
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MystTonalButton(
                        text = "← Back",
                        onClick = { step = 1 },
                        modifier = Modifier.weight(0.4f)
                    )
                    MystGradientButton(
                        text = "Next: 5 Symbols →",
                        onClick = { step = 3 },
                        modifier = Modifier.weight(0.6f)
                    )
                }
            } else {
                // STEP 3: INTERACTIVE 5-SYMBOL CHEAT SHEET (/, @, !, =, ~)
                MystCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Master the 5 Mystx Symbols",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        MystPill(text = "WORKS ANYWHERE")
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Type any of these 5 triggers inside WhatsApp, Instagram, Gmail, or Notes. Tap any row to copy a ready-to-try example.",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    val triggers = listOf(
                        Triple("/", "AI Commands & Translations", "/te Good morning bro"),
                        Triple("@", "Encrypted Vault (Email, UPI, Links)", "@email"),
                        Triple("!", "Instant App Launcher", "!whatsapp"),
                        Triple("=", "0ms Math & Currency Converter", "=2500*12"),
                        Triple("~", "Super Lens (Translate · Solve · QR)", "~")
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        triggers.forEachIndexed { idx, (sym, desc, sample) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        try {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            cm?.setPrimaryClip(ClipData.newPlainText("Mystx Sample", sample))
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            statusIsError = false
                                            statusMessage = "Copied \"$sample\" — try pasting in any app!"
                                        } catch (_: Exception) {}
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = sym,
                                        fontSize = 17.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = desc,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "Try: $sample",
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            if (idx < triggers.lastIndex) MystDivider()
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    MystDivider()
                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = "Inbuilt 1-Word Translations",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("/en", "/te", "/hi", "/teng", "/heng").forEach { cmd ->
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        try {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            cm?.setPrimaryClip(ClipData.newPlainText("Mystx Command", "$cmd "))
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            statusIsError = false
                                            statusMessage = "Copied \"$cmd \" — type text after it in any app!"
                                        } catch (_: Exception) {}
                                    },
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = cmd,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }

                    statusMessage?.let { msg ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = msg,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MystTonalButton(
                        text = "← Back",
                        onClick = { step = 2 },
                        modifier = Modifier.weight(0.4f)
                    )
                    MystGradientButton(
                        text = "Start Using Mystx →",
                        onClick = onComplete,
                        modifier = Modifier.weight(0.6f)
                    )
                }
            }
        }
    }
}

@Composable
private fun StepIndicatorChip(
    number: String,
    label: String,
    active: Boolean,
    done: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(10.dp)
    Surface(
        modifier = modifier
            .clip(shape)
            .clickable(onClick = onClick),
        shape = shape,
        color = if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            done -> MaterialTheme.colorScheme.tertiary
                            active -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.surfaceVariant
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (done) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(13.dp)
                    )
                } else {
                    Text(
                        text = number,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun ProviderCountPill(
    name: String,
    count: Int,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
            Text(
                text = name,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "$count ready",
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = if (count > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
