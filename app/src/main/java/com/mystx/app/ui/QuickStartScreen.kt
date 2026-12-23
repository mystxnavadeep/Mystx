package com.mystx.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.mystx.app.R
import com.mystx.app.api.ApiClientUtils
import com.mystx.app.api.GeminiClient
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.api.OpenAICompatibleClient
import com.mystx.app.manager.CommandManager
import com.mystx.app.manager.KeyManager
import com.mystx.app.model.PrefKeys
import com.mystx.app.model.ProviderType
import com.mystx.app.provider.BaiConfig
import com.mystx.app.provider.OpenCodeConfig
import com.mystx.app.provider.SarvamConfig
import com.mystx.app.ui.components.*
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
        val keys =
            listOf(
                "accessibility_button_targets",
                "accessibility_shortcut_target_service",
                "accessibility_qs_targets",
                "accessibility_gesture_targets",
            )
        keys.any { k -> Settings.Secure.getString(cr, k).orEmpty().contains(pkg) }
    } catch (_: Exception) {
        false
    }
}

/** Optional walkthrough shown after the required Android settings are granted. */
@Composable
fun QuickStartScreen(keyManager: KeyManager, prefs: SharedPreferences, onComplete: () -> Unit) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var step by rememberSaveable { mutableIntStateOf(0) }
    val prefix =
        prefs.getString(CommandManager.PREF_TRIGGER_PREFIX, null) ?: CommandManager.DEFAULT_PREFIX
    val scroll = rememberScrollState()
    LaunchedEffect(step) { scroll.scrollTo(0) }
    androidx.activity.compose.BackHandler(step > 0) { step-- }
    val (_, accessPaused) = rememberAccessFlags(prefs)
    var openedShortcutSettings by remember { mutableStateOf(false) }
    var shortcutEnabled by remember { mutableStateOf(isMystxAccessibilityShortcutEnabled(context)) }
    var userConfirmedShortcut by remember { mutableStateOf(false) }
    val shortcutReady = shortcutEnabled || userConfirmedShortcut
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
            shortcutEnabled = isMystxAccessibilityShortcutEnabled(context)
            keys = withContext(Dispatchers.IO) { keyManager.getKeys() }
        }
    }

    val activeProv =
        ProviderType.sanitize(prefs.getString(PrefKeys.PROVIDER_TYPE, ProviderType.GEMINI))
    val geminiCount =
        keys.count { keyManager.getProviderForKey(it, activeProv) == ProviderType.GEMINI }
    val sarvamCount =
        keys.count { keyManager.getProviderForKey(it, activeProv) == ProviderType.SARVAM }
    val otherCount = keys.size - geminiCount - sarvamCount

    Box(modifier = Modifier.fillMaxSize()) {
        MystAuroraBackdrop()
        Column(
            modifier =
                Modifier.fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(scroll)
                    .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Top bar: Quick Start title + Skip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "Quick Start",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = if (step == 0) "Try a shortcut" else "Step $step of 3 · Optional",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onComplete) { Text("Skip tour") }
            }

            if (step == 0) {
                ShortcutDemo(prefs, prefix)
                MystGradientButton(
                    text = "Set up Mystx",
                    onClick = { step = 1 },
                    modifier = Modifier.fillMaxWidth(),
                )
                MystTonalButton(
                    text = "Explore the app",
                    onClick = onComplete,
                    modifier = Modifier.fillMaxWidth(),
                )
                return@Column
            }

            Segments(listOf("Typing", "AI setup", "5 symbols"), step - 1) { step = it + 1 }

            if (step == 1) {
                MystCard {
                    Text("Typing shortcuts and Lens", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (accessPaused) "Access is paused. Resume from Home when you’re ready."
                        else
                            "Use Pause on Home to stop shortcuts and Lens. Manage individual apps from Settings."
                    )
                }

                if (!shortcutReady) {
                    MystCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text(
                                    text = "UPI shortcut (optional)",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text =
                                        "Choose your preferred shortcut in Accessibility → Mystx → Mystx shortcut: Floating button, Volume keys, or 2-finger swipe for 1-step ON/OFF after UPI payments.",
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Column(
                                horizontalAlignment = Alignment.End,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                MystTonalButton(
                                    text = "Setup",
                                    onClick = {
                                        openedShortcutSettings = true
                                        openAccessSettings(context)
                                    },
                                )
                                if (openedShortcutSettings) {
                                    MystTonalButton(
                                        text = "I Enabled It ✓",
                                        onClick = { userConfirmedShortcut = true },
                                    )
                                }
                            }
                        }
                    }
                }

                MystGradientButton(
                    text = "Continue to AI setup",
                    onClick = { step = 2 },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (step == 2) {
                // STEP 2: BUILT-IN PRO AI OR OPTIONAL FREE API KEYS
                MystCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Built-in Pro text AI",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        MystPill(
                            text =
                                "${MystxCloudClient.getCachedAppConfig(context).dailyAiLimit}/DAY"
                        )
                    }
                    Spacer(modifier = Modifier.height(5.dp))
                    Text(
                        text =
                            "Mystx Pro (₹${MystxCloudClient.getCachedAppConfig(context).proMonthlyInr}/mo or ₹${MystxCloudClient.getCachedAppConfig(context).proSixMonthInr}/6mo) includes ${MystxCloudClient.getCachedAppConfig(context).dailyAiLimit} built-in text AI requests/day without ads. Free access uses your provider and a six-hour rewarded video pass. Image analysis needs a Gemini key.",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                var showOwn by remember { mutableStateOf(false) }
                Group {
                    Option(
                        Icons.Default.Key,
                        Blue,
                        "My own key",
                        "${keys.size} keys configured",
                        last = true,
                    ) {
                        showOwn = true
                    }
                }
                if (showOwn)
                    DetailSheet(
                        "Add API key",
                        {
                            showOwn = false
                            newKey = ""
                        },
                        canDismiss = !isTesting,
                    ) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text =
                                "Your first key selects the provider. For backups, enable provider failover in Settings. Provider limits and charges may apply.",
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        // Live available provider key counts
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(
                                    ProviderType.GEMINI to "Gemini",
                                    ProviderType.SARVAM to "Sarvam",
                                    ProviderType.OPENCODE to "OpenCode",
                                )
                                .forEach { (pType, pLabel) ->
                                    val isSel = selectedProvider == pType
                                    Surface(
                                        modifier =
                                            Modifier.weight(1f)
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { selectedProvider = pType },
                                        shape = RoundedCornerShape(8.dp),
                                        color =
                                            if (isSel) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.surfaceVariant,
                                        border =
                                            BorderStroke(
                                                1.dp,
                                                if (isSel) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.outline,
                                            ),
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(vertical = 7.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = pLabel,
                                                fontSize = 11.sp,
                                                fontWeight =
                                                    if (isSel) FontWeight.SemiBold
                                                    else FontWeight.Medium,
                                                color =
                                                    if (isSel) MaterialTheme.colorScheme.onPrimary
                                                    else MaterialTheme.colorScheme.onSurfaceVariant,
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
                                    if (input.trim().startsWith("AIza"))
                                        selectedProvider = ProviderType.GEMINI
                                }
                            },
                            placeholder = { Text("Paste API key", fontSize = 13.sp) },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        MystGradientButton(
                            text = if (isTesting) "Verifying Key..." else "Verify & Add Key",
                            enabled =
                                newKey.isNotBlank() && !isTesting && keyManager.keystoreAvailable,
                            onClick = {
                                val trimmed = newKey.trim()
                                if (trimmed.isBlank()) return@MystGradientButton
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                isTesting = true
                                statusMessage = null
                                scope.launch {
                                    val existing =
                                        withContext(Dispatchers.IO) { keyManager.getKeys() }
                                    if (existing.contains(trimmed)) {
                                        withContext(Dispatchers.IO) {
                                            keyManager.clearMarks(trimmed)
                                        }
                                        isTesting = false
                                        statusIsError = false
                                        statusMessage = "Key already added — refreshed as Ready."
                                        newKey = ""
                                        return@launch
                                    }
                                    val detected = selectedProvider
                                    val customEp =
                                        (prefs.getString(PrefKeys.CUSTOM_ENDPOINT, "") ?: "").trim()
                                    val result =
                                        when (detected) {
                                            ProviderType.GEMINI -> geminiClient.validateKey(trimmed)
                                            ProviderType.SARVAM ->
                                                openAIClient.validateKey(
                                                    trimmed,
                                                    SarvamConfig.ENDPOINT,
                                                )
                                            ProviderType.OPENCODE ->
                                                openAIClient.validateKey(
                                                    trimmed,
                                                    OpenCodeConfig.ENDPOINT,
                                                )
                                            else -> {
                                                val activeProv =
                                                    ProviderType.sanitize(
                                                        prefs.getString(
                                                            PrefKeys.PROVIDER_TYPE,
                                                            null,
                                                        )
                                                    )
                                                when {
                                                    activeProv == ProviderType.BAI ->
                                                        openAIClient.validateKey(
                                                            trimmed,
                                                            BaiConfig.ENDPOINT,
                                                        )
                                                    customEp.isNotBlank() ->
                                                        openAIClient.validateKey(trimmed, customEp)
                                                    else -> geminiClient.validateKey(trimmed)
                                                }
                                            }
                                        }
                                    isTesting = false
                                    if (result.isSuccess) {
                                        val saved =
                                            withContext(Dispatchers.IO) {
                                                keyManager.addKey(trimmed, detected)
                                            }
                                        if (saved) {
                                            keys =
                                                withContext(Dispatchers.IO) { keyManager.getKeys() }
                                            if (existing.isEmpty())
                                                prefs.edit {
                                                    putString(PrefKeys.PROVIDER_TYPE, detected)
                                                }
                                            newKey = ""
                                            statusIsError = false
                                            val label =
                                                when (detected) {
                                                    ProviderType.GEMINI -> "Gemini"
                                                    ProviderType.SARVAM -> "Sarvam AI"
                                                    ProviderType.OPENCODE -> "OpenCode"
                                                    else -> "Custom"
                                                }
                                            statusMessage =
                                                "$label key added! Add another or tap Next."
                                            try {
                                                val cm =
                                                    context.getSystemService(
                                                        Context.CLIPBOARD_SERVICE
                                                    ) as? ClipboardManager
                                                cm?.setPrimaryClip(ClipData.newPlainText("", ""))
                                            } catch (_: Exception) {}
                                        } else {
                                            statusIsError = true
                                            statusMessage =
                                                context.getString(R.string.keys_keystore_error)
                                        }
                                    } else {
                                        statusIsError = true
                                        val raw = result.exceptionOrNull()?.message ?: ""
                                        statusMessage =
                                            ApiClientUtils.redactSecrets(raw).ifBlank {
                                                "Invalid API key. Check the key and try again."
                                            }
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )

                        statusMessage?.let { msg ->
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = msg,
                                fontSize = 12.sp,
                                color =
                                    if (statusIsError) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.tertiary,
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        MystDivider()
                        Spacer(modifier = Modifier.height(10.dp))

                        // Free API key quick links
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MystTonalButton(
                                text = "Get Gemini Key",
                                onClick = {
                                    try {
                                        uriHandler.openUri("https://aistudio.google.com/api-keys")
                                    } catch (_: Exception) {}
                                },
                                modifier = Modifier.weight(1f),
                            )
                            MystTonalButton(
                                text = "Get Sarvam Key",
                                onClick = {
                                    try {
                                        uriHandler.openUri("https://dashboard.sarvam.ai")
                                    } catch (_: Exception) {}
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                Spacer(modifier = Modifier.weight(1f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MystTonalButton(
                        text = "← Back",
                        onClick = { step = 1 },
                        modifier = Modifier.weight(0.4f),
                    )
                    MystGradientButton(
                        text = "Next: 5 Symbols →",
                        onClick = { step = 3 },
                        modifier = Modifier.weight(0.6f),
                    )
                }
            } else {
                // STEP 3: INTERACTIVE 5-SYMBOL CHEAT SHEET (/, @, !, =, ~)
                MystCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Master the 5 Mystx Symbols",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        MystPill(text = "TYPING")
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text =
                            "With Accessibility enabled, put AI shortcuts at the end of your message. Tap a row to copy an example.",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    val triggers =
                        listOf(
                            Triple(
                                prefix,
                                "AI Commands & Translations",
                                "Good morning ${prefix}te",
                            ),
                            Triple("@", "Vault (Email, UPI, Links)", "@email"),
                            Triple("!", "Instant App Launcher", "!whatsapp"),
                            Triple("=", "0ms Math & Currency Converter", "=2500*12"),
                            Triple("~", "Super Lens (Translate · Solve · Reply)", "~"),
                        )

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        triggers.forEachIndexed { idx, (sym, desc, sample) ->
                            Row(
                                modifier =
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            try {
                                                val cm =
                                                    context.getSystemService(
                                                        Context.CLIPBOARD_SERVICE
                                                    ) as? ClipboardManager
                                                cm?.setPrimaryClip(
                                                    ClipData.newPlainText("Mystx Sample", sample)
                                                )
                                                haptic.performHapticFeedback(
                                                    HapticFeedbackType.LongPress
                                                )
                                                statusIsError = false
                                                statusMessage =
                                                    "Copied \"$sample\" — try pasting in any app!"
                                            } catch (_: Exception) {}
                                        }
                                        .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    modifier =
                                        Modifier.size(36.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(
                                                MaterialTheme.colorScheme.primary.copy(
                                                    alpha = 0.14f
                                                )
                                            ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = sym,
                                        fontSize = 17.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = desc,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "Try: $sample",
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.primary,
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
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf("en", "te", "hi", "teng", "heng").forEach { code ->
                            val cmd = prefix + code
                            Surface(
                                modifier =
                                    Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable {
                                        try {
                                            val cm =
                                                context.getSystemService(Context.CLIPBOARD_SERVICE)
                                                    as? ClipboardManager
                                            cm?.setPrimaryClip(
                                                ClipData.newPlainText("Mystx Command", cmd)
                                            )
                                            haptic.performHapticFeedback(
                                                HapticFeedbackType.LongPress
                                            )
                                            statusIsError = false
                                            statusMessage = "Copied $cmd. Paste after your message."
                                        } catch (_: Exception) {}
                                    },
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 7.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = cmd,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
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
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MystTonalButton(
                        text = "← Back",
                        onClick = { step = 2 },
                        modifier = Modifier.weight(0.4f),
                    )
                    MystGradientButton(
                        text = "Start Using Mystx →",
                        onClick = onComplete,
                        modifier = Modifier.weight(0.6f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ProviderCountPill(name: String, count: Int, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
            Text(text = name, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = "$count ready",
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color =
                    if (count > 0) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ShortcutDemo(prefs: SharedPreferences, prefix: String) {
    var selected by rememberSaveable { mutableStateOf("") }
    var language by remember {
        mutableStateOf(prefs.getString(PrefKeys.EXPLAIN_LANGUAGE, "Tenglish"))
    }
    val examples =
        mapOf(
            "fix" to "I'm running late. Can we meet at 3?",
            "formal" to "I’m running late. Would it be possible to meet at 3?",
            "te" to "నాకు ఆలస్యమవుతోంది. మనం 3 గంటలకు కలుద్దామా?",
            "hi" to "मुझे देर हो रही है। क्या हम 3 बजे मिल सकते हैं?",
        )
    MystCard {
        Text("Write once, choose a tone", style = MaterialTheme.typography.titleMedium)
        Text("Offline example · No message is sent", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(16.dp))
        Text(
            "im running late can we meet at 3? $selected".trimEnd(),
            style = MaterialTheme.typography.bodyLarge,
        )
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            examples.keys.forEach { code ->
                val trigger = prefix + code
                FilterChip(selected == trigger, { selected = trigger }, label = { Text(trigger) })
            }
        }
        val result = examples[selected.removePrefix(prefix)]
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(
                result ?: "Tap a shortcut to preview the result.",
                modifier = Modifier.fillMaxWidth().padding(14.dp),
            )
        }
    }
    MystCard {
        Text("Quick Explain language", style = MaterialTheme.typography.titleMedium)
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf("English", "Tenglish", "Telugu", "Hindi", "Hinglish", "Tamil", "Tanglish")
                .forEach { name ->
                    FilterChip(
                        language == name,
                        {
                            language = name
                            prefs.edit { putString(PrefKeys.EXPLAIN_LANGUAGE, name) }
                        },
                        label = { Text(name) },
                    )
                }
        }
        Text(
            "After AI setup, select text in a supported app and choose Mystx or Explain. You can pause shortcuts on Home.",
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
