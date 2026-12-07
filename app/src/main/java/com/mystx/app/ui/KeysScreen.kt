package com.mystx.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.mystx.app.ui.components.MystCard
import com.mystx.app.ui.components.MystDialog
import com.mystx.app.ui.components.MystEmptyState
import com.mystx.app.ui.components.MystGradientButton
import com.mystx.app.ui.components.MystItemCard
import com.mystx.app.ui.components.MystTextField
import com.mystx.app.ui.components.MystTonalButton
import com.mystx.app.ui.components.ScreenTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun getProviderHint(key: String): String {
    return when {
        key.startsWith("AIza") -> "Gemini"
        key.startsWith("sk-or-") -> "Custom · openrouter.ai"
        else -> "API Key"
    }
}

private fun providerDisplayLabel(providerType: String): String = when (providerType) {
    ProviderType.GEMINI -> "Gemini"
    ProviderType.SARVAM -> "Sarvam AI"
    ProviderType.OPENCODE -> "OpenCode"
    ProviderType.BAI -> "B.ai"
    else -> "Custom"
}

@Composable
fun KeysScreen(keyManager: KeyManager, prefs: SharedPreferences) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val uriHandler = LocalUriHandler.current
    val activeProvider = remember {
        val raw = ProviderType.sanitize(prefs.getString(PrefKeys.PROVIDER_TYPE, ProviderType.GEMINI))
        if (raw == ProviderType.GROQ) ProviderType.SARVAM else raw
    }
    var selectedProvider by remember { mutableStateOf(activeProvider) }
    var customEndpointInput by remember {
        mutableStateOf((prefs.getString(PrefKeys.CUSTOM_ENDPOINT, "") ?: "").trim())
    }
    var keys by remember { mutableStateOf<List<String>>(emptyList()) }
    var keyToDelete by remember { mutableStateOf<String?>(null) }
    var newKey by remember { mutableStateOf("") }
    var isTesting by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testSuccess by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val geminiClient = remember { GeminiClient() }
    val openAIClient = remember { OpenAICompatibleClient() }

    var aiUsage by remember { mutableStateOf(MystxCloudClient.getDailyUsage(context)) }
    var preferMystxAi by remember { mutableStateOf(MystxCloudClient.getPreferMystxAi(context)) }

    LaunchedEffect(Unit) {
        keys = withContext(Dispatchers.IO) { keyManager.getKeys() }
        withContext(Dispatchers.IO) { MystxCloudClient.syncProfile(context) }
        aiUsage = MystxCloudClient.getDailyUsage(context)
        preferMystxAi = MystxCloudClient.getPreferMystxAi(context)
    }

    val alreadyAddedMsg = stringResource(R.string.keys_already_added)
    val validationFailedMsg = stringResource(R.string.keys_validation_failed)
    val keystoreErrorMsg = stringResource(R.string.keys_keystore_error)
    val customEndpointRequiredMsg = stringResource(R.string.keys_custom_endpoint_required)
    val signinRequiredMsg = stringResource(R.string.error_provider_auth_required)
    val endpointNeedsV1Msg = stringResource(R.string.keys_endpoint_needs_v1)

    val geminiKeys = keys.filter { keyManager.getProviderForKey(it, activeProvider) == ProviderType.GEMINI }
    val geminiReady = geminiKeys.count { keyManager.getKeyHealth(it).isReady }
    val sarvamKeys = keys.filter { keyManager.getProviderForKey(it, activeProvider) == ProviderType.SARVAM }
    val sarvamReady = sarvamKeys.count { keyManager.getKeyHealth(it).isReady }
    val opencodeKeys = keys.filter { keyManager.getProviderForKey(it, activeProvider) == ProviderType.OPENCODE }
    val opencodeReady = opencodeKeys.count { keyManager.getKeyHealth(it).isReady }
    val customKeys = keys.filter { keyManager.getProviderForKey(it, activeProvider) == ProviderType.CUSTOM }
    val customReady = customKeys.count { keyManager.getKeyHealth(it).isReady }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .graphicsLayer { }
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ScreenTitle(stringResource(R.string.keys_title))

        // Mystx AI vs BYOK Mode Selector + 500/day Usage Meter
        MystCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            aiUsage.isProActive -> "Mystx AI · Pro Engine"
                            aiUsage.isExpired -> "Mystx Pro Expired"
                            else -> "AI Engine · BYOK (Free)"
                        },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = when {
                            aiUsage.isProActive && aiUsage.paidUntilLabel.isNotBlank() ->
                                "Active till ${aiUsage.paidUntilLabel} · Switch anytime"
                            aiUsage.isProActive -> "500 Built-in AI requests/day · Switch anytime"
                            aiUsage.isExpired -> "Switched to BYOK automatically · Renew to restore Mystx AI"
                            else -> "Free plan uses your own API keys · Pro unlocks 500 Mystx AI/day"
                        },
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = when {
                        aiUsage.isProActive -> MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        aiUsage.isExpired -> MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                ) {
                    Text(
                        text = when {
                            aiUsage.isProActive -> if (preferMystxAi) "MYSTX AI" else "BYOK"
                            aiUsage.isExpired -> "EXPIRED"
                            else -> "BYOK"
                        },
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            aiUsage.isProActive -> MaterialTheme.colorScheme.primary
                            aiUsage.isExpired -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            if (aiUsage.isProActive) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(true to "Mystx AI (500/day)", false to "BYOK (My Keys)").forEach { (useCloud, label) ->
                        val selected = preferMystxAi == useCloud
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    preferMystxAi = useCloud
                                    MystxCloudClient.setPreferMystxAi(context, useCloud)
                                    aiUsage = MystxCloudClient.getDailyUsage(context)
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                            )
                        ) {
                            Box(
                                modifier = Modifier.padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }

            if (aiUsage.isProActive || aiUsage.usedToday > 0) {
                Spacer(modifier = Modifier.height(10.dp))
                val progress = (aiUsage.usedToday.toFloat() / aiUsage.dailyLimit.toFloat()).coerceIn(0f, 1f)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Mystx AI Used Today: ${aiUsage.usedToday} / ${aiUsage.dailyLimit}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${aiUsage.remaining} left",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }
        }

        if (!keyManager.keystoreAvailable) {
            MystCard {
                Text(
                    text = keystoreErrorMsg,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 13.sp
                )
            }
        }

        // Provider Availability Summary (horizontal scrollable strip)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ProviderAvailabilityCard("Gemini", geminiReady, geminiKeys.size, activeProvider == ProviderType.GEMINI)
            ProviderAvailabilityCard("Sarvam AI", sarvamReady, sarvamKeys.size, activeProvider == ProviderType.SARVAM)
            ProviderAvailabilityCard("OpenCode", opencodeReady, opencodeKeys.size, activeProvider == ProviderType.OPENCODE)
            if (customKeys.isNotEmpty() || activeProvider == ProviderType.CUSTOM) {
                ProviderAvailabilityCard("Custom", customReady, customKeys.size, activeProvider == ProviderType.CUSTOM)
            }
        }

        MystCard {
            Text(
                text = "🔑 1. Select Provider (Add Key)",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val options = listOf(
                    ProviderType.GEMINI to "Gemini",
                    ProviderType.SARVAM to "Sarvam",
                    ProviderType.OPENCODE to "OpenCode",
                    ProviderType.CUSTOM to "Custom"
                )
                options.forEach { (type, label) ->
                    val selected = selectedProvider == type
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                selectedProvider = type
                            },
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(
                            1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                        )
                    ) {
                        Box(
                            modifier = Modifier.padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            if (selectedProvider == ProviderType.CUSTOM) {
                Spacer(modifier = Modifier.height(8.dp))
                MystTextField(
                    value = customEndpointInput,
                    onValueChange = {
                        customEndpointInput = it
                        prefs.edit().putString(PrefKeys.CUSTOM_ENDPOINT, it.trim()).apply()
                    },
                    placeholder = { Text("Custom Base URL (e.g. https://openrouter.ai/api/v1)", fontSize = 12.sp) },
                    singleLine = true
                )
                val hostLabel = KeyManager.extractHostLabel(customEndpointInput)
                if (hostLabel != null) {
                    Text(
                        text = "Key will be isolated for: $hostLabel",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            MystTextField(
                value = newKey,
                onValueChange = { input ->
                    if (input.length <= 256) {
                        newKey = input
                        if (input.trim().startsWith("AIza")) {
                            selectedProvider = ProviderType.GEMINI
                        }
                    }
                },
                placeholder = { Text("Paste ${providerDisplayLabel(selectedProvider)} API key", fontSize = 13.sp) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation()
            )
            Spacer(modifier = Modifier.height(10.dp))
            MystGradientButton(
                text = if (isTesting) stringResource(R.string.keys_testing) else "Add ${providerDisplayLabel(selectedProvider)} Key",
                onClick = {
                    if (newKey.isNotBlank()) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        isTesting = true
                        testResult = null
                        scope.launch {
                            val trimmedKey = newKey.trim()
                            val targetProvider = selectedProvider
                            val ep = customEndpointInput.trim()
                            if (withContext(Dispatchers.IO) { keyManager.getKeys() }.contains(trimmedKey)) {
                                isTesting = false
                                withContext(Dispatchers.IO) {
                                    keyManager.addKey(trimmedKey, targetProvider, ep)
                                    keyManager.clearMarks(trimmedKey)
                                }
                                keys = withContext(Dispatchers.IO) { keyManager.getKeys() }
                                testResult = alreadyAddedMsg
                                testSuccess = false
                                return@launch
                            }
                            val result = when (targetProvider) {
                                ProviderType.GEMINI -> geminiClient.validateKey(trimmedKey)
                                ProviderType.SARVAM -> openAIClient.validateKey(trimmedKey, SarvamConfig.ENDPOINT)
                                ProviderType.OPENCODE -> openAIClient.validateKey(trimmedKey, OpenCodeConfig.ENDPOINT)
                                ProviderType.BAI -> openAIClient.validateKey(trimmedKey, BaiConfig.ENDPOINT)
                                ProviderType.CUSTOM -> {
                                    if (ep.isBlank()) {
                                        isTesting = false
                                        testResult = customEndpointRequiredMsg
                                        testSuccess = false
                                        return@launch
                                    }
                                    openAIClient.validateKey(trimmedKey, ep)
                                }
                                else -> geminiClient.validateKey(trimmedKey)
                            }
                            isTesting = false
                            if (result.isSuccess) {
                                if (!withContext(Dispatchers.IO) { keyManager.addKey(trimmedKey, targetProvider, ep) }) {
                                    testResult = keystoreErrorMsg
                                    testSuccess = false
                                    return@launch
                                }
                                keys = withContext(Dispatchers.IO) { keyManager.getKeys() }
                                newKey = ""
                                val host = if (targetProvider == ProviderType.CUSTOM) KeyManager.extractHostLabel(ep) else null
                                testResult = if (host != null) "Custom ($host) key added!" else "${providerDisplayLabel(targetProvider)} key added!"
                                testSuccess = true
                                try {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    clipboard?.setPrimaryClip(ClipData.newPlainText("", ""))
                                } catch (_: Exception) {
                                }
                            } else {
                                val raw = result.exceptionOrNull()?.message ?: ""
                                testResult = when {
                                    raw.contains(ApiClientUtils.SIGNIN_REQUIRED_MARKER) -> signinRequiredMsg
                                    raw.contains(ApiClientUtils.NEEDS_V1_MARKER) -> endpointNeedsV1Msg
                                    else -> ApiClientUtils.redactSecrets(raw).ifEmpty { validationFailedMsg }
                                }
                                testSuccess = false
                            }
                        }
                    }
                },
                enabled = newKey.isNotBlank() && !isTesting && keyManager.keystoreAvailable,
                modifier = Modifier.fillMaxWidth()
            )
            testResult?.let { msg ->
                Text(
                    text = msg,
                    color = if (testSuccess) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "🔗 Get Free API Key (Opens Official Website)",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MystTonalButton(
                    text = "🔗 Gemini ↗",
                    onClick = { try { uriHandler.openUri("https://aistudio.google.com/api-keys") } catch (_: Exception) {} },
                    modifier = Modifier.weight(1f)
                )
                MystTonalButton(
                    text = "🔗 Sarvam ↗",
                    onClick = { try { uriHandler.openUri("https://dashboard.sarvam.ai") } catch (_: Exception) {} },
                    modifier = Modifier.weight(1f)
                )
                MystTonalButton(
                    text = "🔗 OpenCode ↗",
                    onClick = { try { uriHandler.openUri("https://opencode.ai/zen") } catch (_: Exception) {} },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Expandable Roman-Script Multi-Language Guide (visible even with 0 keys)
        var showKeyGuide by remember { mutableStateOf(false) }
        var guideLang by remember { mutableStateOf("Tenglish") }
        MystCard {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showKeyGuide = !showKeyGuide },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "📖 How to Get Free API Keys & Base URLs",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Guide in Tenglish, Hinglish, English, Tanglish, Kanglish & Manglish",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = if (showKeyGuide) "Hide ▲" else "Open ▼",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (showKeyGuide) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("Tenglish", "Hinglish", "English", "Tanglish", "Kanglish", "Manglish").forEach { lang ->
                        val active = guideLang == lang
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { guideLang = lang },
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Text(
                                text = lang,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                val guideText = when (guideLang) {
                    "Tenglish" -> "1. Gemini Free Key: Paina '🔗 Gemini ↗' nokku -> Google tho login avvu -> 'Create API Key' nokki copy chey -> ikkada '🔑 Gemini' select chesi paste chey.\n2. Sarvam AI Free Key: '🔗 Sarvam ↗' nokku -> Sign up avvu -> API Keys lo key copy chesi '🔑 Sarvam' lo paste chey.\n3. Custom Base URL (OpenRouter / Groq / 9Router): '🔑 Custom' select chey -> Base URL box lo 'https://openrouter.ai/api/v1' or 'https://api.groq.com/openai/v1' petti key paste chey!"
                    "Hinglish" -> "1. Gemini Free Key: Upar '🔗 Gemini ↗' dabao -> Google se login karo -> 'Create API Key' click karke copy karo -> yahan '🔑 Gemini' select karke paste karo.\n2. Sarvam AI Free Key: '🔗 Sarvam ↗' dabao -> Sign up karo -> API Keys se key copy karke '🔑 Sarvam' me paste karo.\n3. Custom Base URL (OpenRouter / Groq / 9Router): '🔑 Custom' select karo -> Base URL me 'https://openrouter.ai/api/v1' ya 'https://api.groq.com/openai/v1' dalkar key paste karo!"
                    "Tanglish" -> "1. Gemini Free Key: Mela '🔗 Gemini ↗' press pannunga -> Google login pannunga -> 'Create API Key' copy pannunga -> inga '🔑 Gemini' select panni paste pannunga.\n2. Sarvam AI Free Key: '🔗 Sarvam ↗' open panni sign up aagunga -> API key copy panni '🔑 Sarvam' la paste pannunga.\n3. Custom Base URL: '🔑 Custom' select panni 'https://openrouter.ai/api/v1' illana 'https://api.groq.com/openai/v1' potu key paste pannunga!"
                    "Kanglish" -> "1. Gemini Free Key: Mele '🔗 Gemini ↗' click madi -> Google login aagi -> 'Create API Key' copy madi -> illi '🔑 Gemini' select madi paste madi.\n2. Sarvam AI Free Key: '🔗 Sarvam ↗' open madi sign up aagi -> key copy madi '🔑 Sarvam' alli paste madi.\n3. Custom Base URL: '🔑 Custom' select madi 'https://openrouter.ai/api/v1' athava 'https://api.groq.com/openai/v1' haki key paste madi!"
                    "Manglish" -> "1. Gemini Free Key: Mukalilulla '🔗 Gemini ↗' tap cheyyu -> Google login cheyyu -> 'Create API Key' copy cheythu ivide '🔑 Gemini' select cheythu paste cheyyu.\n2. Sarvam AI Free Key: '🔗 Sarvam ↗' open cheythu sign up aavu -> API key copy cheythu '🔑 Sarvam' il paste cheyyu.\n3. Custom Base URL: '🔑 Custom' select cheythu 'https://openrouter.ai/api/v1' allengil 'https://api.groq.com/openai/v1' Base URL ittu key paste cheyyu!"
                    else -> "1. Free Gemini Key: Tap '🔗 Gemini ↗' above -> sign in with Google -> tap 'Create API Key' -> select '🔑 Gemini' and paste.\n2. Free Sarvam AI Key: Tap '🔗 Sarvam ↗' -> sign up -> copy your API key -> select '🔑 Sarvam' and paste.\n3. Custom Base URL (OpenRouter / Groq / 9Router): Select '🔑 Custom' -> enter Base URL (e.g. https://openrouter.ai/api/v1 or https://api.groq.com/openai/v1) and paste your key."
                }
                Text(
                    text = guideText,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (keys.isNotEmpty()) {
            MystCard {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .clip(RoundedCornerShape(8.dp)),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 4.dp)
                ) {
                    itemsIndexed(keys, key = { index, k -> "$index-${k.hashCode()}" }) { _, key ->
                        val displayLabel = keyManager.getKeyDisplayLabel(key, activeProvider)
                        val health = keyManager.getKeyHealth(key)
                        val badgeText = when {
                            health.isReady -> "Ready"
                            health.isInvalid -> "Invalid"
                            else -> "Wait ${health.cooldownSeconds}s"
                        }
                        val badgeColor = when {
                            health.isReady -> MaterialTheme.colorScheme.tertiary
                            health.isInvalid -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.primary
                        }
                        MystItemCard {
                            Column(modifier = Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "••••" + key.takeLast(4),
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 14.sp,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = badgeText,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = badgeColor,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(badgeColor.copy(alpha = 0.14f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                Text(
                                    text = displayLabel,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Text(
                                text = stringResource(R.string.delete_confirm_button),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.clickable(
                                    interactionSource = null,
                                    indication = null
                                ) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    keyToDelete = key
                                }
                            )
                        }
                    }
                }
            }
        } else {
            MystCard {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    MystEmptyState(
                        icon = Icons.Default.Lock,
                        message = stringResource(R.string.keys_empty)
                    )
                }
            }
        }
    }

    keyToDelete?.let { keyValue ->
        MystDialog(
            title = stringResource(R.string.delete_confirm_key_title),
            message = stringResource(R.string.delete_confirm_message),
            confirmLabel = stringResource(R.string.delete_confirm_button),
            dismissLabel = stringResource(R.string.commands_cancel),
            onConfirm = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                keyToDelete = null
                scope.launch {
                    val removed = withContext(Dispatchers.IO) { keyManager.removeKey(keyValue) }
                    if (removed) {
                        keys = withContext(Dispatchers.IO) { keyManager.getKeys() }
                    } else {
                        testResult = keystoreErrorMsg
                        testSuccess = false
                    }
                }
            },
            onDismissRequest = { keyToDelete = null }
        )
    }
}

@Composable
private fun ProviderAvailabilityCard(
    label: String,
    ready: Int,
    total: Int,
    isActive: Boolean = false
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
            else MaterialTheme.colorScheme.outline
        )
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                text = if (isActive) "$label · Active" else label,
                fontSize = 11.sp,
                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Text(
                text = "$ready/$total ready",
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = if (ready > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}