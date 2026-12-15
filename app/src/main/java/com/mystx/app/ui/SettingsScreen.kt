package com.mystx.app.ui

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mystx.app.BuildConfig
import com.mystx.app.R
import com.mystx.app.api.ApiClientUtils
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.manager.AuthManager
import com.mystx.app.manager.CommandManager
import com.mystx.app.manager.CommandStudioStore
import com.mystx.app.manager.KeyManager
import com.mystx.app.model.BaiModels
import com.mystx.app.model.GeminiModels
import com.mystx.app.model.GroqModels
import com.mystx.app.model.OpenCodeModels
import com.mystx.app.model.SarvamModels
import com.mystx.app.model.PrefKeys
import com.mystx.app.service.AssistantService
import com.mystx.app.model.ProviderType
import com.mystx.app.provider.BaiConfig
import com.mystx.app.provider.EndpointValidator
import com.mystx.app.provider.GeminiConfig
import com.mystx.app.provider.GroqConfig
import com.mystx.app.provider.OpenCodeConfig
import com.mystx.app.provider.SarvamConfig
import com.mystx.app.service.discovery.ModelDiscoveryService
import com.mystx.app.ui.components.MystCard
import com.mystx.app.ui.components.MystDialog
import com.mystx.app.ui.components.MystDivider
import com.mystx.app.ui.components.MystDropdownMenuItem
import com.mystx.app.ui.components.MystExposedDropdownMenu
import com.mystx.app.ui.components.MystGradientButton
import com.mystx.app.ui.components.MystTextField
import com.mystx.app.ui.components.MystTonalButton
import com.mystx.app.ui.components.ScreenTitle
import com.mystx.app.ui.theme.MystUiStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    commandManager: CommandManager,
    commandStudioStore: CommandStudioStore,
    prefs: SharedPreferences,
    keyManager: KeyManager,
    onNavigateToCommandStudio: () -> Unit = {},
    onOpenPro: () -> Unit = {},
    onOpenGuide: () -> Unit = {},
    onOpenAuth: () -> Unit = {}
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val uriHandler = LocalUriHandler.current

    val scope = rememberCoroutineScope()
    var saveEndpointJob by remember { mutableStateOf<Job?>(null) }
    var saveModelJob by remember { mutableStateOf<Job?>(null) }

    var providerType by remember { mutableStateOf(prefs.getString(PrefKeys.PROVIDER_TYPE, ProviderType.GEMINI) ?: ProviderType.GEMINI) }
    var providerExpanded by remember { mutableStateOf(false) }

    var selectedModel by remember { mutableStateOf(GeminiConfig.sanitizeModel(prefs.getString(PrefKeys.GEMINI_MODEL, GeminiModels.DEFAULT))) }
    var sarvamModel by remember { mutableStateOf(SarvamConfig.sanitizeModel(prefs.getString(PrefKeys.SARVAM_MODEL, SarvamModels.DEFAULT))) }
    var opencodeModel by remember { mutableStateOf(OpenCodeConfig.sanitizeModel(prefs.getString(PrefKeys.OPENCODE_MODEL, OpenCodeModels.DEFAULT))) }
    var groqModel by remember { mutableStateOf(GroqConfig.sanitizeModel(prefs.getString(PrefKeys.GROQ_MODEL, GroqModels.DEFAULT))) }
    var baiModel by remember { mutableStateOf(BaiConfig.sanitizeModel(prefs.getString(PrefKeys.BAI_MODEL, BaiModels.DEFAULT))) }

    var customEndpoint by rememberSaveable { mutableStateOf(prefs.getString(PrefKeys.CUSTOM_ENDPOINT, "") ?: "") }
    var customModel by rememberSaveable { mutableStateOf(prefs.getString(PrefKeys.CUSTOM_MODEL, "") ?: "") }
    var endpointError by remember { mutableStateOf<String?>(null) }

    var modelExpanded by remember { mutableStateOf(false) }
    var isFetchingModels by remember { mutableStateOf(false) }
    var fetchMessage by remember { mutableStateOf<String?>(null) }
    var fetchSuccess by remember { mutableStateOf(false) }

    var currentModels by remember {
        mutableStateOf(ModelDiscoveryService.getCachedModels(providerType, prefs, customEndpoint))
    }

    // Keep models in sync when provider or custom endpoint changes
    LaunchedEffect(providerType, customEndpoint) {
        currentModels = ModelDiscoveryService.getCachedModels(providerType, prefs, customEndpoint)
        modelExpanded = false
        fetchMessage = null
    }

    // Close any open dropdown before navigating back
    val isAnyDropdownExpanded = providerExpanded || modelExpanded
    BackHandler(enabled = isAnyDropdownExpanded) {
        providerExpanded = false
        modelExpanded = false
    }
    var apiKeys by remember { mutableStateOf<List<String>>(emptyList()) }

    var triggerPrefix by remember { mutableStateOf(commandManager.getTriggerPrefix()) }
    var prefixError by remember { mutableStateOf<String?>(null) }
    var explainLanguage by remember { mutableStateOf(prefs.getString(PrefKeys.EXPLAIN_LANGUAGE, "Tenglish") ?: "Tenglish") }
    var saveLangJob by remember { mutableStateOf<Job?>(null) }
    var temperature by remember { mutableStateOf(prefs.getFloat(PrefKeys.TEMPERATURE, 0.5f)) }
    var failoverEnabled by remember { mutableStateOf(prefs.getBoolean(PrefKeys.FAILOVER_ENABLED, false)) }
    var failoverOrder by remember {
        mutableStateOf(
            prefs.getString(PrefKeys.FAILOVER_ORDER, PrefKeys.DEFAULT_FAILOVER_ORDER)
                ?: PrefKeys.DEFAULT_FAILOVER_ORDER
        )
    }

    val prefixErrorLength = stringResource(R.string.settings_prefix_error_length)
    val prefixErrorWhitespace = stringResource(R.string.settings_prefix_error_whitespace)
    val prefixErrorAlphanumeric = stringResource(R.string.settings_prefix_error_alphanumeric)
    val endpointErrorScheme = stringResource(R.string.settings_endpoint_error_scheme)
    val endpointErrorSpaces = stringResource(R.string.settings_endpoint_error_spaces)
    val fetchModelsMsg = stringResource(R.string.settings_fetch_models)
    val fetchingModelsMsg = stringResource(R.string.settings_fetch_models_loading)
    val modelsLoadedMsg = stringResource(R.string.settings_fetch_models_success)
    val modelsEmptyMsg = stringResource(R.string.settings_fetch_models_empty)
    val modelsFailedMsg = stringResource(R.string.settings_fetch_models_failed)
    val signinRequiredMsg = stringResource(R.string.error_provider_auth_required)
    val noApiKeyMsg = stringResource(R.string.settings_fetch_models_no_key)

    // Registered keys are decrypted through the Keystore — load off the main thread, as
    // KeysScreen does. The first key is sent as Bearer when fetching models; keyless local
    // servers get no header at all.
    LaunchedEffect(Unit) {
        apiKeys = withContext(Dispatchers.IO) { keyManager.getKeys() }
    }

    var backupMessage by remember { mutableStateOf<String?>(null) }
    var backupSuccess by remember { mutableStateOf(false) }
    var showImportConfirm by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            saveEndpointJob?.cancel()
            saveModelJob?.cancel()
            saveLangJob?.cancel()
            val editor = prefs.edit()
            var needsWrite = false
            if (customEndpoint != (prefs.getString(PrefKeys.CUSTOM_ENDPOINT, "") ?: "")) {
                val isValid = customEndpoint.isBlank() ||
                    EndpointValidator.validate(customEndpoint) == EndpointValidator.Error.NONE
                if (isValid) {
                    editor.putString(PrefKeys.CUSTOM_ENDPOINT, customEndpoint)
                        .remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT)
                    needsWrite = true
                }
            }
            if (customModel != (prefs.getString(PrefKeys.CUSTOM_MODEL, "") ?: "")) {
                editor.putString(PrefKeys.CUSTOM_MODEL, customModel)
                    .remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT)
                needsWrite = true
            }
            val normalizedLang = explainLanguage.ifBlank { "Tenglish" }
            if (normalizedLang != (prefs.getString(PrefKeys.EXPLAIN_LANGUAGE, "Tenglish") ?: "Tenglish")) {
                editor.putString(PrefKeys.EXPLAIN_LANGUAGE, normalizedLang)
                needsWrite = true
            }
            if (needsWrite) editor.apply()
        }
    }
    val exportSuccessMsg = stringResource(R.string.backup_export_success)
    val exportErrorMsg = stringResource(R.string.backup_export_error)
    val importSuccessMsg = stringResource(R.string.backup_import_success)
    val importErrorMsg = stringResource(R.string.backup_import_error)

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let {
            scope.launch {
                try {
                    val written = withContext(Dispatchers.IO) {
                        val os = context.contentResolver.openOutputStream(it) ?: return@withContext false
                        os.use { stream ->
                            stream.write(commandStudioStore.exportBackupJson().toByteArray(Charsets.UTF_8))
                        }
                        true
                    }
                    if (written) {
                        backupMessage = exportSuccessMsg
                        backupSuccess = true
                    } else {
                        backupMessage = exportErrorMsg
                        backupSuccess = false
                    }
                } catch (_: Exception) {
                    backupMessage = exportErrorMsg
                    backupSuccess = false
                }
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            scope.launch {
                try {
                    val imported = withContext(Dispatchers.IO) {
                        val json = context.contentResolver.openInputStream(it)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                            val maxChars = 1_000_000
                            val sb = StringBuilder()
                            val buf = CharArray(8192)
                            var total = 0
                            while (true) {
                                val read = reader.read(buf)
                                if (read == -1) break
                                total += read
                                if (total > maxChars + 1) return@use null
                                sb.append(buf, 0, read)
                            }
                            val text = sb.toString().removePrefix("\uFEFF")
                            if (text.length > maxChars) null else text
                        } ?: return@withContext false
                        commandStudioStore.importBackupJson(json) > 0
                    }
                    if (imported) {
                        backupMessage = importSuccessMsg
                        backupSuccess = true
                    } else {
                        backupMessage = importErrorMsg
                        backupSuccess = false
                    }
                } catch (_: Exception) {
                    backupMessage = importErrorMsg
                    backupSuccess = false
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(top = 16.dp).padding(bottom = 28.dp)
    ) {
        ScreenTitle(stringResource(R.string.settings_title))

        // Account & Pro Status Card
        var userAccount by remember { mutableStateOf(AuthManager.currentUser(context)) }
        LaunchedEffect(userAccount?.uid) {
            if (userAccount != null) {
                AuthManager.fetchUserProfile(context).onSuccess { refreshed ->
                    userAccount = refreshed
                }
            }
        }
        MystCard {
            val acc = userAccount
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(
                        text = acc?.displayName?.ifBlank { "Mystx User" } ?: "Guest Mode",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (acc != null) {
                            val planLabel = if (acc.isProActive) "PRO (${acc.plan.uppercase()})" else "FREE PLAN"
                            "${acc.email} · $planLabel"
                        } else {
                            "Sign in to sync your account & Pro status"
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (acc != null) {
                    MystTonalButton(
                        text = "Sign Out",
                        onClick = {
                            AuthManager.signOut(context)
                            userAccount = null
                        }
                    )
                } else {
                    MystGradientButton(
                        text = "Sign In",
                        onClick = onOpenAuth
                    )
                }
            }
            if (acc == null || !acc.isProActive) {
                Spacer(modifier = Modifier.height(10.dp))
                MystGradientButton(
                    text = "Upgrade to Mystx Pro · ₹${MystxCloudClient.getCachedAppConfig(context).proMonthlyInr}/mo or ₹${MystxCloudClient.getCachedAppConfig(context).proSixMonthInr}/6mo (${MystxCloudClient.getCachedAppConfig(context).dailyAiLimit} AI/day)",
                    onClick = onOpenPro,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Command Studio Entry Card
        MystCard(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onNavigateToCommandStudio()
                }
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.command_studio_title),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.command_studio_desc),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.List,
                        contentDescription = stringResource(R.string.command_studio_title),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Card 1: Provider + Model
        MystCard {
            Text(
                text = stringResource(R.string.settings_provider_title),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            ExposedDropdownMenuBox(
                expanded = providerExpanded,
                onExpandedChange = {
                    providerExpanded = !providerExpanded
                    if (providerExpanded) {
                        modelExpanded = false
                    }
                }
            ) {
                MystTextField(
                    value = when (providerType) {
                        ProviderType.GEMINI -> stringResource(R.string.settings_provider_gemini)
                        ProviderType.SARVAM, ProviderType.GROQ -> stringResource(R.string.settings_provider_sarvam)
                        ProviderType.OPENCODE -> stringResource(R.string.settings_provider_opencode)
                        ProviderType.BAI -> stringResource(R.string.settings_provider_bai)
                        else -> stringResource(R.string.settings_provider_custom)
                    },
                    onValueChange = {},
                    readOnly = true,
                    modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                )
                MystExposedDropdownMenu(
                    expanded = providerExpanded,
                    onDismissRequest = { providerExpanded = false }
                ) {
                    MystDropdownMenuItem(
                        text = stringResource(R.string.settings_provider_gemini),
                        isSelected = providerType == ProviderType.GEMINI,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            providerType = ProviderType.GEMINI
                            prefs.edit().putString(PrefKeys.PROVIDER_TYPE, ProviderType.GEMINI).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                            providerExpanded = false
                        }
                    )
                    MystDropdownMenuItem(
                        text = stringResource(R.string.settings_provider_sarvam),
                        isSelected = providerType == ProviderType.SARVAM || providerType == ProviderType.GROQ,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            providerType = ProviderType.SARVAM
                            prefs.edit().putString(PrefKeys.PROVIDER_TYPE, ProviderType.SARVAM).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                            providerExpanded = false
                        }
                    )
                    MystDropdownMenuItem(
                        text = stringResource(R.string.settings_provider_opencode),
                        isSelected = providerType == ProviderType.OPENCODE,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            providerType = ProviderType.OPENCODE
                            prefs.edit().putString(PrefKeys.PROVIDER_TYPE, ProviderType.OPENCODE).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                            providerExpanded = false
                        }
                    )
                    MystDropdownMenuItem(
                        text = stringResource(R.string.settings_provider_bai),
                        isSelected = providerType == ProviderType.BAI,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            providerType = ProviderType.BAI
                            prefs.edit().putString(PrefKeys.PROVIDER_TYPE, ProviderType.BAI).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                            providerExpanded = false
                        }
                    )
                    MystDropdownMenuItem(
                        text = stringResource(R.string.settings_provider_custom),
                        isSelected = providerType == ProviderType.CUSTOM,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            providerType = ProviderType.CUSTOM
                            prefs.edit().putString(PrefKeys.PROVIDER_TYPE, ProviderType.CUSTOM).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                            providerExpanded = false
                        }
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            if (providerType == ProviderType.CUSTOM) {
                Text(
                    text = stringResource(R.string.settings_endpoint_title),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                MystTextField(
                    value = customEndpoint,
                    onValueChange = {
                        customEndpoint = it
                        fetchMessage = null
                        endpointError = when {
                            it.isBlank() -> null
                            it.contains(" ") -> endpointErrorSpaces
                            EndpointValidator.validate(it) == EndpointValidator.Error.NONE -> null
                            else -> endpointErrorScheme
                        }
                        if (endpointError == null) {
                            saveEndpointJob?.cancel()
                            saveEndpointJob = scope.launch {
                                delay(500)
                                prefs.edit().putString(PrefKeys.CUSTOM_ENDPOINT, it).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                            }
                        }
                    },
                    placeholder = { Text(stringResource(R.string.settings_endpoint_placeholder)) },
                    isError = endpointError != null
                )
                endpointError?.let { msg ->
                    Text(
                        text = msg,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            Text(
                text = stringResource(R.string.settings_model_title),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))

            if (providerType == ProviderType.CUSTOM) {
                if (currentModels.isNotEmpty()) {
                    ExposedDropdownMenuBox(
                        expanded = modelExpanded,
                        onExpandedChange = {
                            modelExpanded = !modelExpanded
                            if (modelExpanded) {
                                providerExpanded = false
                            }
                        }
                    ) {
                        MystTextField(
                            value = customModel,
                            onValueChange = {
                                customModel = it
                                saveModelJob?.cancel()
                                saveModelJob = scope.launch {
                                    delay(500)
                                    prefs.edit().putString(PrefKeys.CUSTOM_MODEL, it).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                                }
                            },
                            placeholder = { Text(stringResource(R.string.settings_model_placeholder)) },
                            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable)
                        )
                        MystExposedDropdownMenu(
                            expanded = modelExpanded,
                            onDismissRequest = { modelExpanded = false }
                        ) {
                            currentModels.forEach { item ->
                                MystDropdownMenuItem(
                                    text = item.displayName,
                                    isSelected = customModel == item.id,
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        customModel = item.id
                                        saveModelJob?.cancel()
                                        prefs.edit().putString(PrefKeys.CUSTOM_MODEL, item.id).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                                        modelExpanded = false
                                    }
                                )
                            }
                        }
                    }
                } else {
                    MystTextField(
                        value = customModel,
                        onValueChange = {
                            customModel = it
                            saveModelJob?.cancel()
                            saveModelJob = scope.launch {
                                delay(500)
                                prefs.edit().putString(PrefKeys.CUSTOM_MODEL, it).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                            }
                        },
                        placeholder = { Text(stringResource(R.string.settings_model_placeholder)) }
                    )
                }
            } else {
                val currentDisplayValue = when (providerType) {
                    ProviderType.GEMINI -> ModelDiscoveryService.getModelLabel(selectedModel, ProviderType.GEMINI, prefs)
                    ProviderType.SARVAM -> ModelDiscoveryService.getModelLabel(sarvamModel, ProviderType.SARVAM, prefs)
                    ProviderType.OPENCODE -> ModelDiscoveryService.getModelLabel(opencodeModel, ProviderType.OPENCODE, prefs)
                    ProviderType.GROQ -> ModelDiscoveryService.getModelLabel(groqModel, ProviderType.GROQ, prefs)
                    ProviderType.BAI -> ModelDiscoveryService.getModelLabel(baiModel, ProviderType.BAI, prefs)
                    else -> ""
                }
                ExposedDropdownMenuBox(
                    expanded = modelExpanded,
                    onExpandedChange = {
                        modelExpanded = !modelExpanded
                        if (modelExpanded) {
                            providerExpanded = false
                        }
                    }
                ) {
                    MystTextField(
                        value = currentDisplayValue,
                        onValueChange = {},
                        readOnly = true,
                        modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    )
                    MystExposedDropdownMenu(
                        expanded = modelExpanded,
                        onDismissRequest = { modelExpanded = false }
                    ) {
                        currentModels.forEach { item ->
                            val isSelected = when (providerType) {
                                ProviderType.GEMINI -> selectedModel == item.id
                                ProviderType.SARVAM -> sarvamModel == item.id
                                ProviderType.OPENCODE -> opencodeModel == item.id
                                ProviderType.GROQ -> groqModel == item.id
                                ProviderType.BAI -> baiModel == item.id
                                else -> false
                            }
                            MystDropdownMenuItem(
                                text = item.displayName,
                                isSelected = isSelected,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    when (providerType) {
                                        ProviderType.GEMINI -> {
                                            selectedModel = item.id
                                            prefs.edit().putString(PrefKeys.GEMINI_MODEL, item.id).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                                        }
                                        ProviderType.SARVAM -> {
                                            sarvamModel = item.id
                                            prefs.edit().putString(PrefKeys.SARVAM_MODEL, item.id).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                                        }
                                        ProviderType.OPENCODE -> {
                                            opencodeModel = item.id
                                            prefs.edit().putString(PrefKeys.OPENCODE_MODEL, item.id).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                                        }
                                        ProviderType.GROQ -> {
                                            groqModel = item.id
                                            prefs.edit().putString(PrefKeys.GROQ_MODEL, item.id).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                                        }
                                        ProviderType.BAI -> {
                                            baiModel = item.id
                                            prefs.edit().putString(PrefKeys.BAI_MODEL, item.id).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                                        }
                                    }
                                    modelExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                MystGradientButton(
                    text = if (isFetchingModels) fetchingModelsMsg else fetchModelsMsg,
                    onClick = {
                        isFetchingModels = true
                        fetchMessage = null
                        scope.launch {
                            val activeKey = withContext(Dispatchers.IO) {
                                keyManager.getKeysForProvider(providerType, providerType, customEndpoint).firstOrNull()
                            }
                            if (providerType != ProviderType.CUSTOM && activeKey.isNullOrBlank()) {
                                isFetchingModels = false
                                fetchMessage = noApiKeyMsg
                                fetchSuccess = false
                                return@launch
                            }
                            val result = ModelDiscoveryService.discoverAndCache(
                                providerType = providerType,
                                apiKey = activeKey,
                                endpoint = customEndpoint,
                                prefs = prefs
                            )
                            isFetchingModels = false
                            result.onSuccess { models ->
                                if (models.isEmpty()) {
                                    fetchMessage = modelsEmptyMsg
                                    fetchSuccess = false
                                } else {
                                    currentModels = models
                                    modelExpanded = false
                                    fetchMessage = String.format(modelsLoadedMsg, models.size)
                                    fetchSuccess = true

                                    when (providerType) {
                                        ProviderType.GEMINI -> {
                                            if (selectedModel.isBlank() || models.none { it.id == selectedModel }) {
                                                val newModel = models.firstOrNull { it.id == GeminiModels.DEFAULT }?.id ?: models.first().id
                                                selectedModel = newModel
                                                prefs.edit().putString(PrefKeys.GEMINI_MODEL, newModel).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                                            }
                                        }
                                        ProviderType.SARVAM -> {
                                            if (sarvamModel.isBlank() || models.none { it.id == sarvamModel }) {
                                                val newModel = models.firstOrNull { it.id == SarvamModels.DEFAULT }?.id ?: models.first().id
                                                sarvamModel = newModel
                                                prefs.edit().putString(PrefKeys.SARVAM_MODEL, newModel).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                                            }
                                        }
                                        ProviderType.OPENCODE -> {
                                            if (opencodeModel.isBlank() || models.none { it.id == opencodeModel }) {
                                                val newModel = models.firstOrNull { it.id == OpenCodeModels.DEFAULT }?.id ?: models.first().id
                                                opencodeModel = newModel
                                                prefs.edit().putString(PrefKeys.OPENCODE_MODEL, newModel).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                                            }
                                        }
                                        ProviderType.GROQ -> {
                                            if (groqModel.isBlank() || models.none { it.id == groqModel }) {
                                                val newModel = models.firstOrNull { it.id == GroqModels.DEFAULT }?.id ?: models.first().id
                                                groqModel = newModel
                                                prefs.edit().putString(PrefKeys.GROQ_MODEL, newModel).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                                            }
                                        }
                                        ProviderType.BAI -> {
                                            if (baiModel.isBlank() || models.none { it.id == baiModel }) {
                                                val newModel = models.firstOrNull { it.id == BaiModels.DEFAULT }?.id ?: models.first().id
                                                baiModel = newModel
                                                prefs.edit().putString(PrefKeys.BAI_MODEL, newModel).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                                            }
                                        }
                                        ProviderType.CUSTOM -> {
                                            if (customModel.isBlank() && models.isNotEmpty()) {
                                                customModel = models.first().id
                                                prefs.edit().putString(PrefKeys.CUSTOM_MODEL, customModel).remove(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT).apply()
                                            }
                                        }
                                    }
                                }
                            }.onFailure { e ->
                                val raw = e.message ?: ""
                                val redacted = ApiClientUtils.redactSecrets(raw)
                                fetchMessage = if (raw.contains(ApiClientUtils.SIGNIN_REQUIRED_MARKER)) {
                                    signinRequiredMsg
                                } else if (redacted.isNotBlank()) {
                                    redacted
                                } else {
                                    modelsFailedMsg
                                }
                                fetchSuccess = false
                            }
                        }
                    },
                    enabled = !isFetchingModels && (providerType != ProviderType.CUSTOM || (customEndpoint.isNotBlank() && endpointError == null))
                )
            }
            fetchMessage?.let { msg ->
                Text(
                    text = msg,
                    color = if (fetchSuccess) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.settings_temperature_title),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = String.format("%.1f", temperature),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Slider(
                value = temperature,
                onValueChange = {
                    val newVal = Math.round(it * 10) / 10f
                    if (newVal != temperature) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        temperature = newVal
                    }
                },
                onValueChangeFinished = {
                    prefs.edit().putFloat(PrefKeys.TEMPERATURE, temperature).apply()
                },
                valueRange = 0f..2f,
                steps = 19,
                modifier = Modifier.fillMaxWidth().height(26.dp),
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                    inactiveTrackColor = MaterialTheme.colorScheme.outline
                )
            )
            Spacer(modifier = Modifier.height(14.dp))
            MystDivider()
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Auto Provider Failover",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Automatically fall back to another provider if all keys hit rate limits",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = failoverEnabled,
                    onCheckedChange = { enabled ->
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        failoverEnabled = enabled
                        prefs.edit().putBoolean(PrefKeys.FAILOVER_ENABLED, enabled).apply()
                    }
                )
            }
            if (failoverEnabled) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Failover Order",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                val failoverOptions = listOf(
                    "gemini,sarvam,opencode,custom" to "Gemini → Sarvam → OpenCode → Custom",
                    "sarvam,gemini,opencode,custom" to "Sarvam → Gemini → OpenCode → Custom",
                    "opencode,gemini,sarvam,custom" to "OpenCode → Gemini → Sarvam → Custom",
                    "custom,gemini,sarvam,opencode" to "Custom → Gemini → Sarvam → OpenCode"
                )
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    failoverOptions.forEach { (orderValue, orderLabel) ->
                        FilterChip(
                            selected = failoverOrder == orderValue,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                failoverOrder = orderValue
                                prefs.edit().putString(PrefKeys.FAILOVER_ORDER, orderValue).apply()
                            },
                            label = {
                                Text(
                                    text = orderLabel,
                                    fontSize = 13.sp
                                )
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Card: Explain Language
        MystCard {
            Text(
                text = stringResource(R.string.settings_explain_language_title),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_explain_language_desc),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
            MystTextField(
                value = explainLanguage,
                onValueChange = {
                    explainLanguage = it
                    saveLangJob?.cancel()
                    saveLangJob = scope.launch {
                        delay(500)
                        prefs.edit().putString(PrefKeys.EXPLAIN_LANGUAGE, it.ifBlank { "Tenglish" }).apply()
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "e.g., Tenglish, English, Hindi, Henglish, Taimenglish...",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Card 2: Trigger Prefix
        MystCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.settings_trigger_prefix_desc, triggerPrefix),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(end = 16.dp)
                )
                MystTextField(
                    value = triggerPrefix,
                    onValueChange = { input ->
                        val filtered = input.take(1)
                        triggerPrefix = filtered
                        prefixError = when {
                            filtered.length != 1 -> prefixErrorLength
                            filtered[0].isWhitespace() -> prefixErrorWhitespace
                            filtered[0].isLetterOrDigit() -> prefixErrorAlphanumeric
                            else -> {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                commandManager.setTriggerPrefix(filtered)
                                null
                            }
                        }
                    },
                    isError = prefixError != null,
                    modifier = Modifier.width(64.dp)
                )
            }
            prefixError?.let { msg ->
                Text(
                    text = msg,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }

        // Card 3: Backup
        MystCard {
            Text(
                text = stringResource(R.string.backup_desc),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                MystGradientButton(
                    text = stringResource(R.string.backup_export),
                    onClick = {
                        backupMessage = null
                        exportLauncher.launch("mystx-commands.json")
                    },
                    modifier = Modifier.weight(1f)
                )
                MystTonalButton(
                    text = stringResource(R.string.backup_import),
                    onClick = {
                        backupMessage = null
                        showImportConfirm = true
                    },
                    modifier = Modifier.weight(1f)
                )
            }
            backupMessage?.let { msg ->
                Text(
                    text = msg,
                    color = if (backupSuccess) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Mystx V4.0: Smart AI Router, Mystx Edge OCR Handle, Super Lens OCR 2.0 & Omni
        var smartRouterOn by remember { mutableStateOf(prefs.getBoolean(PrefKeys.SMART_ROUTER_ENABLED, true)) }
        var edgeOn by remember { mutableStateOf(prefs.getBoolean(PrefKeys.EDGE_HANDLE_ENABLED, false)) }
        var edgeSide by remember { mutableStateOf(prefs.getString(PrefKeys.EDGE_HANDLE_SIDE, "right") ?: "right") }
        var edgeSize by remember { mutableIntStateOf(prefs.getInt(PrefKeys.EDGE_HANDLE_SIZE, 1)) }
        var edgeAlpha by remember { mutableFloatStateOf(prefs.getFloat(PrefKeys.EDGE_HANDLE_ALPHA, 0.58f)) }
        var hindiOcrOn by remember { mutableStateOf(prefs.getBoolean(PrefKeys.LENS_OCR_DEVANAGARI_ENABLED, true)) }
        var darkBoostOn by remember { mutableStateOf(prefs.getBoolean(PrefKeys.LENS_DARK_MODE_BOOST, true)) }
        var visionDefaultOn by remember { mutableStateOf(prefs.getBoolean(PrefKeys.LENS_VISION_AI_ENABLED, false)) }
        var omniDoubleSlashOn by remember { mutableStateOf(prefs.getBoolean(PrefKeys.OMNI_DOUBLE_SLASH_ENABLED, true)) }

        MystCard {
            Text(
                text = "Smart Router, Omni & Super Lens OCR 2.0",
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("Smart AI Router", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text("Auto-routes fast writing vs reasoning & coding models", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = smartRouterOn,
                    onCheckedChange = {
                        smartRouterOn = it
                        prefs.edit().putBoolean(PrefKeys.SMART_ROUTER_ENABLED, it).apply()
                    }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            MystDivider()
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("Mystx Omni (// Palette)", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text("Type // or /omni anywhere for floating command palette", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = omniDoubleSlashOn,
                    onCheckedChange = {
                        omniDoubleSlashOn = it
                        prefs.edit().putBoolean(PrefKeys.OMNI_DOUBLE_SLASH_ENABLED, it).apply()
                    }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            MystDivider()
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("Mystx Edge (Floating OCR Handle)", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text("Tap edge tab for instant keyboard-free OCR (auto-hides on sensitive apps)", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = edgeOn,
                    onCheckedChange = {
                        edgeOn = it
                        prefs.edit().putBoolean(PrefKeys.EDGE_HANDLE_ENABLED, it).apply()
                        AssistantService.requestEdgeRefresh()
                    }
                )
            }

            if (edgeOn) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("left" to "Left Edge", "right" to "Right Edge").forEach { (key, label) ->
                        val sel = edgeSide == key
                        FilterChip(
                            selected = sel,
                            onClick = {
                                edgeSide = key
                                prefs.edit().putString(PrefKeys.EDGE_HANDLE_SIDE, key).apply()
                                AssistantService.requestEdgeRefresh()
                            },
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(0 to "Compact", 1 to "Medium", 2 to "Tall").forEach { (tier, label) ->
                        FilterChip(
                            selected = edgeSize == tier,
                            onClick = {
                                edgeSize = tier
                                prefs.edit().putInt(PrefKeys.EDGE_HANDLE_SIZE, tier).apply()
                                AssistantService.requestEdgeRefresh()
                            },
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
                }
                Text(
                    text = "Edge Opacity: ${(edgeAlpha * 100).toInt()}%",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = edgeAlpha,
                    onValueChange = {
                        edgeAlpha = it
                        prefs.edit().putFloat(PrefKeys.EDGE_HANDLE_ALPHA, it).apply()
                        AssistantService.requestEdgeRefresh()
                    },
                    valueRange = 0.15f..0.90f
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            MystDivider()
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("Offline Hindi / Devanagari OCR", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text("Local ML Kit Devanagari + Latin up to 2200px", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = hindiOcrOn,
                    onCheckedChange = {
                        hindiOcrOn = it
                        prefs.edit().putBoolean(PrefKeys.LENS_OCR_DEVANAGARI_ENABLED, it).apply()
                    }
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("Dark-Mode Contrast Boost", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text("Auto-inverts & sharpens dark screens during OCR", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = darkBoostOn,
                    onCheckedChange = {
                        darkBoostOn = it
                        prefs.edit().putBoolean(PrefKeys.LENS_DARK_MODE_BOOST, it).apply()
                    }
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("Gemini Vision OCR by Default", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text("Best for diagrams, handwriting, Telugu & Tamil scripts", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = visionDefaultOn,
                    onCheckedChange = {
                        visionDefaultOn = it
                        prefs.edit().putBoolean(PrefKeys.LENS_VISION_AI_ENABLED, it).apply()
                    }
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // About — Version, App Guide, Instagram (no GitHub repo link)
        MystCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.app_name) + " v" + BuildConfig.VERSION_NAME,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                MystTonalButton(
                    text = "App Guide",
                    onClick = onOpenGuide
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            MystDivider()
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.settings_made_by),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable(interactionSource = null, indication = null) {
                    try {
                        uriHandler.openUri("https://www.instagram.com/mystx.navadeep?igsi=MWdyNzN4NWFmaTAyaA==")
                    } catch (_: Exception) {
                    }
                }
            )
        }
    }

    if (showImportConfirm) {
        MystDialog(
            title = stringResource(R.string.backup_import),
            message = stringResource(R.string.backup_import_confirm),
            confirmLabel = stringResource(R.string.backup_import),
            dismissLabel = stringResource(R.string.backup_import_cancel),
            onConfirm = {
                showImportConfirm = false
                importLauncher.launch(arrayOf("application/json"))
            },
            onDismissRequest = { showImportConfirm = false }
        )
    }
}
