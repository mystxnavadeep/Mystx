package com.mystx.app.service

import android.content.Context
import android.content.SharedPreferences
import com.mystx.app.R
import com.mystx.app.api.ApiClientUtils
import com.mystx.app.api.ApiError
import com.mystx.app.api.ApiException
import com.mystx.app.api.GeminiClient
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.api.OpenAICompatibleClient
import com.mystx.app.manager.AccessGateManager
import com.mystx.app.manager.KeyManager
import com.mystx.app.model.GeminiModels
import com.mystx.app.model.PrefKeys
import com.mystx.app.model.ProviderType
import com.mystx.app.provider.GeminiConfig
import com.mystx.app.provider.ProviderConfig
import com.mystx.app.provider.Providers
import com.mystx.app.provider.Transport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Locale

sealed interface CommandOutcome {
    data class Success(val text: String) : CommandOutcome
    /** The model refused in-band. Its answer, not a fault — re-running the same prompt won't help. */
    data object Refusal : CommandOutcome
    /** Nothing was sent and nothing will be until the user changes something. */
    data class Unavailable(val message: String) : CommandOutcome
    /** A request was attempted and failed. Retrying may work. */
    data class Failure(val message: String) : CommandOutcome
}

private const val DEFAULT_TEMPERATURE = 0.5f
private const val STRUCTURED_OUTPUT_RETRY_MS = 86_400_000L // re-try structured output after 24h

private data class ResolvedProvider(
    val config: ProviderConfig,
    val model: String,
    val endpoint: String
)

private val KNOWN_FAILOVER_TYPES = setOf(
    ProviderType.GEMINI,
    ProviderType.SARVAM,
    ProviderType.OPENCODE,
    ProviderType.GROQ,
    ProviderType.BAI,
    ProviderType.CUSTOM
)

/**
 * Resolves the ordered list of providers to try for a command:
 * always starts with the active provider from [prefs], and when
 * [PrefKeys.FAILOVER_ENABLED] is true, appends any other configured providers
 * listed in [PrefKeys.FAILOVER_ORDER] (skipping duplicates and unconfigured
 * endpoints).
 */
private fun resolveProviderChain(
    prefs: SharedPreferences,
    modelOverride: String? = null
): List<ResolvedProvider> {
    val customEndpoint = prefs.getString(PrefKeys.CUSTOM_ENDPOINT, "") ?: ""
    val primaryConfig = Providers.forType(prefs.getString(PrefKeys.PROVIDER_TYPE, null))
    val primaryDefaultModel = prefs.getString(primaryConfig.modelPrefKey, primaryConfig.defaultModel)
    val primaryModel = if (!modelOverride.isNullOrBlank() && !modelOverride.equals("Global", ignoreCase = true)) {
        primaryConfig.sanitizeModel(modelOverride)
    } else {
        primaryConfig.sanitizeModel(primaryDefaultModel)
    }
    val primaryEndpoint = primaryConfig.resolveEndpoint(customEndpoint)

    val chain = mutableListOf<ResolvedProvider>()
    val seenTypes = mutableSetOf<String>()
    if (primaryConfig.isConfigured(primaryModel, primaryEndpoint)) {
        chain.add(ResolvedProvider(primaryConfig, primaryModel, primaryEndpoint))
        seenTypes.add(primaryConfig.type)
    }

    if (prefs.getBoolean(PrefKeys.FAILOVER_ENABLED, false)) {
        val rawOrder = prefs.getString(PrefKeys.FAILOVER_ORDER, PrefKeys.DEFAULT_FAILOVER_ORDER)
            ?: PrefKeys.DEFAULT_FAILOVER_ORDER
        for (entry in rawOrder.split(",")) {
            val type = entry.trim().lowercase(Locale.ROOT)
            if (type !in KNOWN_FAILOVER_TYPES || type in seenTypes) continue
            val fallbackConfig = Providers.forType(type)
            val fallbackModel = fallbackConfig.sanitizeModel(
                prefs.getString(fallbackConfig.modelPrefKey, fallbackConfig.defaultModel)
            )
            val fallbackEndpoint = fallbackConfig.resolveEndpoint(customEndpoint)
            if (!fallbackConfig.isConfigured(fallbackModel, fallbackEndpoint)) continue
            chain.add(ResolvedProvider(fallbackConfig, fallbackModel, fallbackEndpoint))
            seenTypes.add(fallbackConfig.type)
        }
    }

    return chain
}

/** Candidates, not a request log. Smart routing can reorder this list. Never display a key,
 * username, URL path, fragment or query from a custom base URL. */
internal fun textDestinations(prefs: SharedPreferences, cloud: Boolean): List<String> {
    val result = mutableListOf<String>()
    if (cloud) {
        result.add("Mystx AI (api.mystx.in)")
        if (!prefs.getBoolean(PrefKeys.FAILOVER_ENABLED, false)) return result
    }
    resolveProviderChain(prefs).forEach { resolved ->
        val type = resolved.config.type
        val host = runCatching { java.net.URI(resolved.endpoint.trim()).host }.getOrNull()
        val name = when (type) {
            ProviderType.GEMINI -> "Google Gemini"
            ProviderType.SARVAM -> "Sarvam"
            ProviderType.OPENCODE -> "OpenCode"
            ProviderType.GROQ -> "Groq"
            ProviderType.BAI -> "B.ai"
            else -> "Custom provider"
        }
        val domain = if (type == ProviderType.GEMINI) "generativelanguage.googleapis.com" else host
        val warning = if (resolved.endpoint.trim().startsWith("http://", true)) " · unencrypted HTTP" else ""
        result.add(name + (domain?.let { " ($it)" } ?: "") + warning)
    }
    return result.distinct()
}

private fun buildFailureOutcome(
    context: Context,
    keyManager: KeyManager,
    lastErrorMsg: String?,
    lastErrorWasRateLimit: Boolean,
    lastErrorWasPermission: Boolean,
    lastFailedKey: String?
): CommandOutcome.Failure {
    val waitMs = keyManager.getShortestWaitTimeMs()
    val failedKey = lastFailedKey
    val raw = lastErrorMsg
    return CommandOutcome.Failure(
        when {
            // Prefer the message carrying the actual wait time, but only when the last error
            // really was a rate limit — otherwise an unrelated failure would be masked by some
            // other key that merely happens to be cooling down.
            waitMs != null && (raw == null || lastErrorWasRateLimit) ->
                context.getString(R.string.toast_key_rate_limited, ((waitMs + 999) / 1000).coerceAtLeast(1))
            // Must precede the generic branch: raw is never null once a request was attempted. A
            // 403 is usually the selected model not being available to the project rather than
            // bad keys, so don't send the user off to check keys that are fine.
            lastErrorWasPermission -> context.getString(R.string.error_no_model_access)
            raw != null -> {
                val mapped = ErrorMessages.map(raw)
                if (mapped == R.string.error_invalid_key && failedKey != null && keyManager.getKeys().size > 1) {
                    context.getString(R.string.error_invalid_key_with_hint, "••••" + failedKey.takeLast(4))
                } else {
                    context.getString(mapped)
                }
            }
            keyManager.getKeys().isEmpty() -> context.getString(R.string.toast_no_keys)
            else -> context.getString(R.string.toast_all_keys_invalid)
        }
    )
}

private fun rankedProviders(
    prefs: SharedPreferences, prompt: String, text: String, modelOverride: String?
): List<ResolvedProvider> {
    val taskClass = SmartAiRouter.classifyTask(prompt, text)
    val rawChain = resolveProviderChain(prefs, modelOverride)
    return SmartAiRouter.rankChain(
        prefs = prefs,
        chain = rawChain.map { resolved ->
            val decision = SmartAiRouter.selectModelForProvider(
                prefs = prefs,
                provider = resolved.config,
                configuredModel = resolved.model,
                explicitModelOverride = modelOverride,
                taskClass = taskClass
            )
            resolved.copy(model = decision.selectedModel)
        },
        taskClass = taskClass,
        providerTypeOf = { it.config.type },
        modelOf = { it.model }
    )
}

/** A null result allows a user-enabled fallback to configured keys. Cloud returns one complete answer. */
private suspend fun cloudOutcome(
    context: Context, prefs: SharedPreferences, keyManager: KeyManager, prompt: String, text: String
): CommandOutcome? {
    val result = MystxCloudClient.runCloudAi(context, prompt, text)
    val output = result.getOrNull()
    if (output != null) {
        return if (ApiClientUtils.isModelRefusal(output)) CommandOutcome.Refusal else CommandOutcome.Success(output)
    }
    if (prefs.getBoolean(PrefKeys.FAILOVER_ENABLED, false) && keyManager.keystoreAvailable &&
        keyManager.getKeys().isNotEmpty()) return null
    val message = result.exceptionOrNull()?.message.orEmpty().ifBlank { "Mystx Cloud AI failed. Please try again." }
    return CommandOutcome.Failure(ApiClientUtils.redactSecrets(message))
}

/**
 * Everything a trigger command does between "user asked" and "text came back": provider
 * resolution, key rotation, rate-limit benching, cross-provider failover and error mapping.
 * Both entry points call this — the accessibility service for a typed `?trigger`, the
 * text-selection sheet for a tapped one — so a fix to the request policy lands in both at once.
 *
 * Knows nothing about how the result is delivered: no nodes, no toasts, no UI state. Suspends
 * on the caller's dispatcher and reads disk (prefs, Keystore), so call it off the main thread.
 *
 * @param onFirstAttempt run just before the first request actually goes out — after it is known
 *   that a usable key exists. The service can show a progress notification here.
 */
suspend fun runTextCommand(
    context: Context,
    keyManager: KeyManager,
    geminiClient: GeminiClient,
    openAIClient: OpenAICompatibleClient,
    prompt: String,
    text: String,
    modelOverride: String? = null,
    temperatureOverride: Float? = null,
    onFirstAttempt: () -> Unit = {}
): CommandOutcome {
    val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    val useCloud = MystxCloudClient.hasActivePaidCloudAi(context)
    if (useCloud) {
        onFirstAttempt()
        cloudOutcome(context, prefs, keyManager, prompt, text)?.let { return it }
    }

    if (!AccessGateManager.hasAiAccess(context)) {
        AccessGateManager.launchUnlockPrompt(context)
        return CommandOutcome.Unavailable("Watch a short video to unlock 6 hours of AI (or Go Pro).")
    }
    if (!keyManager.keystoreAvailable) {
        return CommandOutcome.Unavailable(context.getString(R.string.keys_keystore_error))
    }

    val providerChain = rankedProviders(prefs, prompt, text, modelOverride)
    if (providerChain.isEmpty()) {
        return CommandOutcome.Unavailable(context.getString(R.string.toast_custom_not_configured))
    }

    val defaultTemp = prefs.getFloat(PrefKeys.TEMPERATURE, DEFAULT_TEMPERATURE)
    val temperature = (temperatureOverride ?: defaultTemp).toDouble()
    val useStructuredOutput = System.currentTimeMillis() -
        prefs.getLong(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT, 0L) > STRUCTURED_OUTPUT_RETRY_MS

    var lastErrorMsg: String? = null
    var lastErrorWasRateLimit = false
    var lastErrorWasPermission = false
    var lastFailedKey: String? = null
    var started = useCloud
    val hasFailover = providerChain.size > 1

    for (resolved in providerChain) {
        val provider = resolved.config
        val model = resolved.model
        val endpoint = resolved.endpoint

        val tried = mutableSetOf<String>()
        var shouldFailover = true

        // One attempt per configured key; getNextKey skips the ones already tried, plus any that are
        // benched for rate limiting or known-invalid. Keyless local Custom endpoints run once with "".
        val activeProviderType = ProviderType.sanitize(prefs.getString(PrefKeys.PROVIDER_TYPE, ProviderType.GEMINI))
        val configuredKeys = keyManager.getKeysForProvider(provider.type, activeProviderType, endpoint)
        val keylessCustom = provider.type == ProviderType.CUSTOM && configuredKeys.isEmpty()
        if (configuredKeys.isEmpty() && !keylessCustom) {
            continue
        }
        val maxAttempts = configuredKeys.size.coerceAtLeast(1)
        while (tried.size < maxAttempts) {
            currentCoroutineContext().ensureActive()
            val key = if (keylessCustom) {
                if (tried.isNotEmpty()) break
                ""
            } else {
                keyManager.getNextKeyForProvider(provider.type, tried, activeProviderType, endpoint) ?: break
            }
            tried.add(key)
            if (!started) {
                started = true
                onFirstAttempt()
            }

            val attemptStartMs = android.os.SystemClock.elapsedRealtime()
            val result = try {
                when (provider.transport) {
                    Transport.OPENAI_COMPAT -> openAIClient.generate(
                        prompt, text, key, model, temperature, endpoint,
                        useJsonObjectMode = provider.useJsonObjectMode(useStructuredOutput),
                        extraParams = provider.reasoningParams(model)
                    )
                    Transport.GEMINI_NATIVE -> geminiClient.generate(
                        prompt, text, key, model, temperature, useStructuredOutput,
                        thinkingLevel = provider.thinkingLevel(model)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            }

            result.onSuccess { generated ->
                SmartAiRouter.recordSuccess(
                    provider.type,
                    model,
                    (android.os.SystemClock.elapsedRealtime() - attemptStartMs).coerceAtLeast(1L)
                )
                if (ApiClientUtils.isModelRefusal(generated.text)) return CommandOutcome.Refusal
                if (generated.structuredOutputFailed) {
                    prefs.edit()
                        .putLong(PrefKeys.STRUCTURED_OUTPUT_DISABLED_AT, System.currentTimeMillis())
                        .apply()
                }
                // Do not replace a draft or feed a flow step with a cut-off result.
                if (generated.truncated) return CommandOutcome.Failure(context.getString(R.string.ai_incomplete))
                MystxCloudClient.pingByokUsageAsync(context, provider.type)
                return CommandOutcome.Success(generated.text)
            }

            val error = result.exceptionOrNull()
            val msg = error?.message ?: ""
            lastErrorMsg = msg
            val parsedApiError = (error as? ApiException)?.apiError
            SmartAiRouter.recordFailure(provider.type, model, parsedApiError is ApiError.RateLimit)
            when (val apiError = parsedApiError) {
                is ApiError.RateLimit -> {
                    lastErrorWasRateLimit = true
                    lastErrorWasPermission = false
                    if (key.isNotEmpty()) {
                        keyManager.reportRateLimit(key, apiError.retryAfterSeconds?.toLong() ?: 60)
                    }
                }
                is ApiError.RequestTooLarge -> {
                    // Per-key/org TPM budget exceeded — rotate to the next key without countdown.
                    lastErrorWasRateLimit = false
                    lastErrorWasPermission = false
                }
                is ApiError.InvalidKey -> {
                    lastErrorWasRateLimit = false
                    // Server-side sign-in failures (Ollama Cloud) are not the key's fault:
                    // don't bench it, don't record it as a failed key, and don't let an
                    // earlier iteration's permission verdict override the sign-in message.
                    if (msg.contains(ApiClientUtils.SIGNIN_REQUIRED_MARKER)) {
                        lastFailedKey = null
                        lastErrorWasPermission = false
                    } else {
                        lastFailedKey = key.ifEmpty { null }
                        // Distinguish "this key is bad" from "this key may not use this model" (both
                        // arrive as 401/403) so the final message names the right fix.
                        val m = msg.lowercase(Locale.ROOT)
                        lastErrorWasPermission = m.contains("permission") ||
                            m.contains("does not have access") || m.contains("not been used in project")
                        // Never bench the last remaining key, and don't bench keys across providers
                        // when failover is active since a key invalid for one provider may belong to another.
                        if (!hasFailover && key.isNotEmpty() && keyManager.getKeys().size > 1) {
                            keyManager.markInvalid(key)
                        }
                    }
                }
                // 5xx — try the next key (and fail over if all keys fail).
                is ApiError.ServerError -> {
                    lastErrorWasRateLimit = false
                    lastErrorWasPermission = false
                }
                else -> {
                    // Non-retryable error. Clear flags so an earlier 429 or 403 does not mask it.
                    lastErrorWasRateLimit = false
                    lastErrorWasPermission = false
                    shouldFailover = false
                    break
                }
            }
        }

        if (!shouldFailover) break
    }

    return buildFailureOutcome(
        context = context,
        keyManager = keyManager,
        lastErrorMsg = lastErrorMsg,
        lastErrorWasRateLimit = lastErrorWasRateLimit,
        lastErrorWasPermission = lastErrorWasPermission,
        lastFailedKey = lastFailedKey
    )
}

/**
 * Streaming variant of [runTextCommand] using SSE with the same key rotation
 * and cross-provider failover policy.
 */
suspend fun runTextCommandStream(
    context: Context,
    prefs: SharedPreferences,
    keyManager: KeyManager,
    geminiClient: GeminiClient,
    openAIClient: OpenAICompatibleClient,
    prompt: String,
    text: String,
    temperature: Float = prefs.getFloat(PrefKeys.TEMPERATURE, DEFAULT_TEMPERATURE),
    maxOutputTokens: Int = 2048,
    modelOverride: String? = null,
    forReplacement: Boolean = false,
    onChunk: (String) -> Unit
): CommandOutcome {
    if (MystxCloudClient.hasActivePaidCloudAi(context)) {
        cloudOutcome(context, prefs, keyManager, prompt, text)?.let { return it }
    }
    if (!AccessGateManager.hasAiAccess(context)) {
        AccessGateManager.launchUnlockPrompt(context)
        return CommandOutcome.Unavailable("Watch a short video to unlock 6 hours of AI (or Go Pro).")
    }
    if (!keyManager.keystoreAvailable) {
        return CommandOutcome.Unavailable(context.getString(R.string.keys_keystore_error))
    }

    val providerChain = rankedProviders(prefs, prompt, text, modelOverride)
    if (providerChain.isEmpty()) {
        return CommandOutcome.Unavailable(context.getString(R.string.toast_custom_not_configured))
    }

    var lastErrorMsg: String? = null
    var lastErrorWasRateLimit = false
    var lastErrorWasPermission = false
    var lastFailedKey: String? = null
    val hasFailover = providerChain.size > 1

    for (resolved in providerChain) {
        val provider = resolved.config
        val model = resolved.model
        val endpoint = resolved.endpoint

        val tried = mutableSetOf<String>()
        var shouldFailover = true

        val activeProviderType = ProviderType.sanitize(prefs.getString(PrefKeys.PROVIDER_TYPE, ProviderType.GEMINI))
        val configuredKeys = keyManager.getKeysForProvider(provider.type, activeProviderType, endpoint)
        val keylessCustom = provider.type == ProviderType.CUSTOM && configuredKeys.isEmpty()
        if (configuredKeys.isEmpty() && !keylessCustom) {
            continue
        }
        val maxAttempts = configuredKeys.size.coerceAtLeast(1)
        while (tried.size < maxAttempts) {
            currentCoroutineContext().ensureActive()
            val key = if (keylessCustom) {
                if (tried.isNotEmpty()) break
                ""
            } else {
                keyManager.getNextKeyForProvider(provider.type, tried, activeProviderType, endpoint) ?: break
            }
            tried.add(key)

            var emittedAnyChunk = false
            val trackedOnChunk: (String) -> Unit = { delta ->
                emittedAnyChunk = true
                onChunk(delta)
            }

            val result = try {
                when (provider.transport) {
                    Transport.OPENAI_COMPAT -> openAIClient.generateTextStream(
                        endpoint = endpoint,
                        apiKey = key,
                        model = model,
                        prompt = prompt,
                        text = text,
                        temperature = temperature,
                        maxOutputTokens = maxOutputTokens,
                        onChunk = trackedOnChunk
                    )
                    Transport.GEMINI_NATIVE -> geminiClient.generateTextStream(
                        apiKey = key,
                        model = model,
                        prompt = prompt,
                        text = text,
                        temperature = temperature,
                        maxOutputTokens = maxOutputTokens,
                        onChunk = trackedOnChunk
                    )
                }
            } catch (e: CancellationException) {
                throw e
            }

            result.onSuccess { generated ->
                if (ApiClientUtils.isModelRefusal(generated.text)) return CommandOutcome.Refusal
                if (generated.truncated && forReplacement) {
                    return CommandOutcome.Failure(context.getString(R.string.ai_incomplete))
                }
                val outputText = if (generated.truncated) {
                    generated.text + "\n\n" + context.getString(R.string.note_response_truncated)
                } else {
                    generated.text
                }
                return CommandOutcome.Success(outputText)
            }

            val error = result.exceptionOrNull()
            val msg = error?.message ?: ""
            lastErrorMsg = msg
            if (emittedAnyChunk) {
                // Partial tokens were already delivered to the caller; do not concatenate another attempt.
                lastErrorWasRateLimit = false
                lastErrorWasPermission = false
                shouldFailover = false
                break
            }

            when (val apiError = (error as? ApiException)?.apiError) {
                is ApiError.RateLimit -> {
                    lastErrorWasRateLimit = true
                    lastErrorWasPermission = false
                    if (key.isNotEmpty()) {
                        keyManager.reportRateLimit(key, apiError.retryAfterSeconds?.toLong() ?: 60)
                    }
                }
                is ApiError.RequestTooLarge -> {
                    lastErrorWasRateLimit = false
                    lastErrorWasPermission = false
                }
                is ApiError.InvalidKey -> {
                    lastErrorWasRateLimit = false
                    if (msg.contains(ApiClientUtils.SIGNIN_REQUIRED_MARKER)) {
                        lastFailedKey = null
                        lastErrorWasPermission = false
                    } else {
                        lastFailedKey = key.ifEmpty { null }
                        val m = msg.lowercase(Locale.ROOT)
                        lastErrorWasPermission = m.contains("permission") ||
                            m.contains("does not have access") || m.contains("not been used in project")
                        if (!hasFailover && key.isNotEmpty() && keyManager.getKeys().size > 1) {
                            keyManager.markInvalid(key)
                        }
                    }
                }
                is ApiError.ServerError -> {
                    lastErrorWasRateLimit = false
                    lastErrorWasPermission = false
                }
                else -> {
                    lastErrorWasRateLimit = false
                    lastErrorWasPermission = false
                    shouldFailover = false
                    break
                }
            }
        }

        if (!shouldFailover) break
    }

    return buildFailureOutcome(
        context = context,
        keyManager = keyManager,
        lastErrorMsg = lastErrorMsg,
        lastErrorWasRateLimit = lastErrorWasRateLimit,
        lastErrorWasPermission = lastErrorWasPermission,
        lastFailedKey = lastFailedKey
    )
}

/**
 * Runs a Gemini Vision command on raw image bytes, rotating through configured
 * Gemini API keys using the saved Gemini model (or [GeminiModels.DEFAULT]).
 */
suspend fun runImageCommand(
    context: Context,
    prefs: SharedPreferences,
    keyManager: KeyManager,
    geminiClient: GeminiClient,
    prompt: String,
    imageBytes: ByteArray,
    mimeType: String
): CommandOutcome {
    if (!AccessGateManager.hasAiAccess(context)) {
        AccessGateManager.launchUnlockPrompt(context)
        return CommandOutcome.Unavailable("Watch a short video to unlock 6 hours of AI (or Go Pro).")
    }
    if (!keyManager.keystoreAvailable) {
        return CommandOutcome.Unavailable(context.getString(R.string.keys_keystore_error))
    }

    val model = GeminiConfig.sanitizeModel(prefs.getString(PrefKeys.GEMINI_MODEL, GeminiModels.DEFAULT))
    val temperature = prefs.getFloat(PrefKeys.TEMPERATURE, DEFAULT_TEMPERATURE)

    var lastErrorMsg: String? = null
    var lastErrorWasRateLimit = false
    var lastErrorWasPermission = false
    var lastFailedKey: String? = null
    val tried = mutableSetOf<String>()

    val activeProviderType = ProviderType.sanitize(prefs.getString(PrefKeys.PROVIDER_TYPE, ProviderType.GEMINI))
    val configuredKeys = keyManager.getKeysForProvider(ProviderType.GEMINI, activeProviderType)
    val maxAttempts = configuredKeys.size.coerceAtLeast(1)
    while (tried.size < maxAttempts) {
        currentCoroutineContext().ensureActive()
        val key = keyManager.getNextKeyForProvider(ProviderType.GEMINI, tried, activeProviderType) ?: break
        tried.add(key)

        val result = try {
            geminiClient.generateFromImage(
                apiKey = key,
                model = model,
                prompt = prompt,
                imageBytes = imageBytes,
                mimeType = mimeType,
                temperature = temperature
            )
        } catch (e: CancellationException) {
            throw e
        }

        result.onSuccess { generated ->
            if (ApiClientUtils.isModelRefusal(generated.text)) return CommandOutcome.Refusal
            val outputText = if (generated.truncated) {
                generated.text + "\n\n" + context.getString(R.string.note_response_truncated)
            } else {
                generated.text
            }
            return CommandOutcome.Success(outputText)
        }

        val error = result.exceptionOrNull()
        val msg = error?.message ?: ""
        lastErrorMsg = msg
        when (val apiError = (error as? ApiException)?.apiError) {
            is ApiError.RateLimit -> {
                lastErrorWasRateLimit = true
                lastErrorWasPermission = false
                if (key.isNotEmpty()) {
                    keyManager.reportRateLimit(key, apiError.retryAfterSeconds?.toLong() ?: 60)
                }
            }
            is ApiError.RequestTooLarge -> {
                lastErrorWasRateLimit = false
                lastErrorWasPermission = false
            }
            is ApiError.InvalidKey -> {
                lastErrorWasRateLimit = false
                lastFailedKey = key.ifEmpty { null }
                val m = msg.lowercase(Locale.ROOT)
                lastErrorWasPermission = m.contains("permission") ||
                    m.contains("does not have access") || m.contains("not been used in project")
                if (key.isNotEmpty() && keyManager.getKeys().size > 1) {
                    keyManager.markInvalid(key)
                }
            }
            is ApiError.ServerError -> {
                lastErrorWasRateLimit = false
                lastErrorWasPermission = false
            }
            else -> {
                lastErrorWasRateLimit = false
                lastErrorWasPermission = false
                break
            }
        }
    }

    return buildFailureOutcome(
        context = context,
        keyManager = keyManager,
        lastErrorMsg = lastErrorMsg,
        lastErrorWasRateLimit = lastErrorWasRateLimit,
        lastErrorWasPermission = lastErrorWasPermission,
        lastFailedKey = lastFailedKey
    )
}


/**
 * Runs a multimodal Gemini Vision request (diagrams, handwriting, Telugu/Tamil/complex images)
 * using the same AccessGate check and Gemini API key rotation as [runTextCommand].
 */
suspend fun runVisionCommand(
    context: Context,
    keyManager: KeyManager,
    geminiClient: GeminiClient,
    prompt: String,
    imageBytes: ByteArray,
    mimeType: String = "image/jpeg"
): CommandOutcome {
    if (!AccessGateManager.hasAiAccess(context)) {
        AccessGateManager.launchUnlockPrompt(context)
        return CommandOutcome.Unavailable("Watch a short video to unlock 6 hours of AI (or Go Pro).")
    }
    if (!keyManager.keystoreAvailable) {
        return CommandOutcome.Unavailable(context.getString(R.string.keys_keystore_error))
    }
    val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    val activeProviderType = ProviderType.sanitize(prefs.getString(PrefKeys.PROVIDER_TYPE, ProviderType.GEMINI))
    val configuredModel = prefs.getString(PrefKeys.GEMINI_MODEL, GeminiModels.DEFAULT) ?: GeminiModels.DEFAULT
    val model = GeminiConfig.sanitizeModel(configuredModel)
    val keys = keyManager.getKeysForProvider(ProviderType.GEMINI, activeProviderType, "")
    if (keys.isEmpty()) {
        return CommandOutcome.Unavailable("Add a Gemini API key in Keys to use Gemini Vision mode (or turn off Vision for local OCR).")
    }

    val tried = mutableSetOf<String>()
    var lastError: String? = null
    while (tried.size < keys.size) {
        currentCoroutineContext().ensureActive()
        val key = keyManager.getNextKeyForProvider(ProviderType.GEMINI, tried, activeProviderType, "") ?: break
        tried.add(key)
        val startMs = android.os.SystemClock.elapsedRealtime()
        val res = geminiClient.generateFromImage(
            apiKey = key,
            model = model,
            prompt = prompt,
            imageBytes = imageBytes,
            mimeType = mimeType
        )
        res.onSuccess { apiResult ->
            SmartAiRouter.recordSuccess(ProviderType.GEMINI, model, (android.os.SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L))
            if (ApiClientUtils.isModelRefusal(apiResult.text)) return CommandOutcome.Refusal
            return CommandOutcome.Success(apiResult.text)
        }
        res.onFailure { e ->
            val apiErr = (e as? ApiException)?.apiError
            SmartAiRouter.recordFailure(ProviderType.GEMINI, model, apiErr is ApiError.RateLimit)
            lastError = e.message
        }
    }
    return CommandOutcome.Failure(lastError ?: "Gemini Vision request failed.")
}
