package com.mystx.app.ui

import com.mystx.app.manager.AccessGateManager
import android.content.Context
import com.mystx.app.MystxApp
import com.mystx.app.R
import com.mystx.app.api.AiPrompts
import com.mystx.app.api.ApiClientUtils
import com.mystx.app.api.GeminiClient
import com.mystx.app.api.OpenAICompatibleClient
import com.mystx.app.model.HistoryManager
import com.mystx.app.model.PrefKeys
import com.mystx.app.service.CommandOutcome
import com.mystx.app.service.ErrorMessages
import com.mystx.app.service.runTextCommandStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Both Explain surfaces use the same language, caching and follow-up policy. */
internal suspend fun explainText(
    context: Context,
    input: String,
    followUp: Boolean = false,
    bypassCache: Boolean = false,
    onProgress: (String) -> Unit
): CommandOutcome = withContext(Dispatchers.IO) {
    if (!AccessGateManager.hasAiAccess(context)) {
        AccessGateManager.launchUnlockPrompt(context)
        return@withContext CommandOutcome.Unavailable(AccessGateManager.accessRequiredMessage(context))
    }
    val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    val lang = prefs.getString(PrefKeys.EXPLAIN_LANGUAGE, "Tenglish") ?: "Tenglish"
    val task = if (followUp) AiPrompts.followUp(lang) else AiPrompts.explain(lang)
    val key = if (followUp) null else HistoryManager.cacheKey(context, task)
    if (!bypassCache && key != null) {
        val cached = HistoryManager.findCachedResponse(context, input, "QuickExplain", true, key)
        if (!cached.isNullOrBlank()) return@withContext CommandOutcome.Success(cached)
    }

    val buffer = StringBuilder()
    val outcome = try {
        withTimeout(90_000L) {
            val keyManager = (context.applicationContext as MystxApp).keyManager
            runTextCommandStream(context, prefs, keyManager, GeminiClient(), OpenAICompatibleClient(), task, input) { chunk ->
                val snapshot = synchronized(buffer) { buffer.append(chunk).toString() }
                // Tie these updates to the request so that a retry cancels the old stream.
                launch(Dispatchers.Main) { onProgress(snapshot) }
            }
        }
    } catch (_: TimeoutCancellationException) {
        CommandOutcome.Failure(context.getString(R.string.toast_request_timed_out))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val safe = ApiClientUtils.redactSecrets(e.message.orEmpty())
        CommandOutcome.Failure(context.getString(ErrorMessages.map(safe)))
    }
    if (key != null && outcome is CommandOutcome.Success && outcome.text.isNotBlank()) {
        HistoryManager.addEntry(context, input, "QuickExplain", outcome.text, true, key)
    }
    outcome
}

/** Keep service messages available for display without treating them as model answers. */
internal fun CommandOutcome.explanationText(context: Context): String = when (this) {
    is CommandOutcome.Success -> text
    is CommandOutcome.Failure -> ApiClientUtils.redactSecrets(message)
    is CommandOutcome.Refusal -> context.getString(R.string.error_safety_blocked)
    is CommandOutcome.Unavailable -> ApiClientUtils.redactSecrets(message)
}
