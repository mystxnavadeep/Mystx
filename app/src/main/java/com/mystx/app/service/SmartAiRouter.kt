package com.mystx.app.service

import android.content.SharedPreferences
import com.mystx.app.model.PrefKeys
import com.mystx.app.model.ProviderType
import com.mystx.app.provider.ProviderConfig
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class AiTaskClass(val label: String) {
    FAST_WRITING("Fast Writing & Translation"),
    REASONING_CODING("Reasoning & Coding"),
    GENERAL("Balanced")
}

data class ProviderTelemetry(
    val emaLatencyMs: Long = 0L,
    val successCount: Int = 0,
    val failureStreak: Int = 0,
    val lastRateLimitedAt: Long = 0L
)

data class SmartRoutingDecision(
    val taskClass: AiTaskClass,
    val selectedModel: String,
    val reason: String
)

/**
 * Mystx V4.0 Smart AI Router.
 *
 * - Automatically classifies incoming prompts & text into Fast Writing/Translation vs
 *   Reasoning/Coding vs Balanced tasks.
 * - Tracks live EMA latency, recent failure streaks, and rate-limit cooldowns per provider.
 * - Scores configured providers/models using task class, actual latency, availability,
 *   capabilities, and relative cost tier.
 * - Strictly preserves explicit model overrides, API key rotation, and provider failover.
 * - Controlled via [PrefKeys.SMART_ROUTER_ENABLED] (default true).
 */
object SmartAiRouter {

    private val telemetry = ConcurrentHashMap<String, ProviderTelemetry>()

    private val REASONING_KEYWORDS = listOf(
        "solve", "equation", "proof", "derive", "algorithm", "code", "debug", "refactor",
        "kotlin", "python", "java", "javascript", "typescript", "sql", "regex", "compile",
        "stacktrace", "exception", "architecture", "analyze", "compare", "step-by-step",
        "step by step", "calculate", "integral", "matrix", "complexity", "mcq", "exam",
        "logic", "optimize", "bug", "error", "function", "class ", "def ", "SELECT "
    )

    private val FAST_KEYWORDS = listOf(
        "translate", "grammar", "fix spelling", "rewrite", "rephrase", "polish",
        "shorter", "concise", "tone", "polite", "casual", "reply", "tenglish", "hinglish",
        "tanglish", "hindi", "telugu", "tamil", "summarize", "summary", "bullet", "caption",
        "emoji", "formal", "informal"
    )

    fun isEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(PrefKeys.SMART_ROUTER_ENABLED, true)

    fun classifyTask(prompt: String, inputText: String): AiTaskClass {
        val combined = "${prompt.lowercase(Locale.ROOT)} ${inputText.take(600).lowercase(Locale.ROOT)}"
        var reasoningScore = 0
        var fastScore = 0

        for (kw in REASONING_KEYWORDS) {
            if (combined.contains(kw)) reasoningScore += 2
        }
        for (kw in FAST_KEYWORDS) {
            if (combined.contains(kw)) fastScore += 2
        }

        // Code fences or dense math symbols strongly indicate reasoning/coding
        if (inputText.contains("```") || inputText.contains("fun ") || inputText.contains("class ") ||
            inputText.any { it in setOf('∑', '∫', '√', '≤', '≥', '≠', 'π', 'θ') }
        ) {
            reasoningScore += 3
        }
        // Long inputs (> 900 chars) lean toward stronger reasoning/context models
        if (inputText.length > 900) reasoningScore += 1
        // Very short inputs without reasoning cues lean fast
        if (inputText.length < 220 && reasoningScore == 0) fastScore += 1

        return when {
            reasoningScore > fastScore && reasoningScore >= 2 -> AiTaskClass.REASONING_CODING
            fastScore >= reasoningScore && fastScore >= 2 -> AiTaskClass.FAST_WRITING
            else -> AiTaskClass.GENERAL
        }
    }

    /**
     * Suggests the best model for [provider] given [taskClass] ONLY when Smart Router is enabled
     * and the user/command did NOT supply an explicit [modelOverride].
     */
    fun selectModelForProvider(
        prefs: SharedPreferences,
        provider: ProviderConfig,
        configuredModel: String,
        explicitModelOverride: String?,
        taskClass: AiTaskClass
    ): SmartRoutingDecision {
        // Always preserve explicit per-command model overrides verbatim
        if (!explicitModelOverride.isNullOrBlank() && !explicitModelOverride.equals("Global", ignoreCase = true)) {
            return SmartRoutingDecision(taskClass, configuredModel, "Explicit override")
        }
        if (!isEnabled(prefs)) {
            return SmartRoutingDecision(taskClass, configuredModel, "Router disabled")
        }

        val lower = configuredModel.lowercase(Locale.ROOT)
        val routed = when (provider.type) {
            ProviderType.GEMINI -> when (taskClass) {
                AiTaskClass.FAST_WRITING -> {
                    // Prefer fast low-cost Flash / Flash-Lite for simple writing & translation
                    if (lower.contains("pro")) "gemini-2.5-flash" else configuredModel
                }
                AiTaskClass.REASONING_CODING -> {
                    // Upgrade flash-lite to capable 2.5-flash for reasoning/coding if on lite
                    if (lower.contains("lite")) "gemini-2.5-flash" else configuredModel
                }
                AiTaskClass.GENERAL -> configuredModel
            }
            ProviderType.GROQ -> when (taskClass) {
                AiTaskClass.FAST_WRITING -> {
                    if (lower.contains("70b")) "llama-3.1-8b-instant" else configuredModel
                }
                AiTaskClass.REASONING_CODING -> {
                    if (lower.contains("8b")) "llama-3.3-70b-versatile" else configuredModel
                }
                AiTaskClass.GENERAL -> configuredModel
            }
            else -> configuredModel
        }

        val sanitized = provider.sanitizeModel(routed)
        val reason = if (sanitized != configuredModel) {
            "Routed ${taskClass.label} → $sanitized"
        } else {
            "Optimal for ${taskClass.label}"
        }
        return SmartRoutingDecision(taskClass, sanitized, reason)
    }

    /**
     * Ranks candidate providers in the failover chain using live health, rate-limit cooldown,
     * EMA latency, and task-class affinity — while keeping the user's primary provider first
     * unless it is actively failing or rate-limited.
     */
    fun <T> rankChain(
        prefs: SharedPreferences,
        chain: List<T>,
        taskClass: AiTaskClass,
        providerTypeOf: (T) -> String,
        modelOf: (T) -> String
    ): List<T> {
        if (!isEnabled(prefs) || chain.size <= 1) return chain
        val now = System.currentTimeMillis()

        return chain.withIndex().sortedBy { (idx, item) ->
            val type = providerTypeOf(item)
            val model = modelOf(item)
            val stat = telemetry["$type:$model"] ?: ProviderTelemetry()

            var penalty = idx * 120.0 // preserve user's configured priority order by default

            // Penalize recently rate-limited providers heavily (60s window)
            if (stat.lastRateLimitedAt > 0L && now - stat.lastRateLimitedAt < 60_000L) {
                penalty += 2_000.0
            }
            // Penalize consecutive failure streaks
            penalty += stat.failureStreak * 650.0
            // Factor actual observed latency (0..800 points)
            if (stat.emaLatencyMs > 0L) {
                penalty += (stat.emaLatencyMs.coerceAtMost(8000L) / 10.0)
            }
            // Slight affinity bonus for ultra-fast providers on simple writing/translation
            if (taskClass == AiTaskClass.FAST_WRITING && (type == ProviderType.GROQ || model.contains("flash", true))) {
                penalty -= 45.0
            }
            penalty
        }.map { it.value }
    }

    fun recordSuccess(providerType: String, model: String, latencyMs: Long) {
        val key = "$providerType:$model"
        val prev = telemetry[key] ?: ProviderTelemetry()
        val newEma = if (prev.emaLatencyMs <= 0L) {
            latencyMs
        } else {
            ((prev.emaLatencyMs * 7L) + (latencyMs * 3L)) / 10L
        }
        telemetry[key] = prev.copy(
            emaLatencyMs = newEma,
            successCount = prev.successCount + 1,
            failureStreak = 0
        )
    }

    fun recordFailure(providerType: String, model: String, wasRateLimit: Boolean) {
        val key = "$providerType:$model"
        val prev = telemetry[key] ?: ProviderTelemetry()
        telemetry[key] = prev.copy(
            failureStreak = (prev.failureStreak + 1).coerceAtMost(10),
            lastRateLimitedAt = if (wasRateLimit) System.currentTimeMillis() else prev.lastRateLimitedAt
        )
    }

    fun getTelemetrySnapshot(): Map<String, ProviderTelemetry> = HashMap(telemetry)
}
