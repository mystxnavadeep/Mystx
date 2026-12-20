package com.mystx.app.ui.processtext

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mystx.app.R
import com.mystx.app.MystxApp
import com.mystx.app.api.AiPrompts
import com.mystx.app.api.GeminiClient
import com.mystx.app.api.OpenAICompatibleClient
import com.mystx.app.manager.AccessGateManager
import com.mystx.app.manager.CommandManager
import com.mystx.app.manager.CommandStudioStore
import com.mystx.app.manager.KeyManager
import com.mystx.app.manager.StatsManager
import com.mystx.app.model.HistoryManager
import com.mystx.app.model.CommandType
import com.mystx.app.model.PrefKeys
import com.mystx.app.model.WritingPreferences
import com.mystx.app.model.RichCommand
import com.mystx.app.service.CommandOutcome
import com.mystx.app.service.runTextCommandStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

sealed interface UiState {
    /**
     * Commands are still being read off disk. The sheet is not shown at all in this state: it
     * used to open at the height of an empty list and then jump taller the moment the commands
     * arrived, which read as a stutter in the middle of the open animation.
     */
    data object Initializing : UiState
    data class CommandList(val commands: List<RichCommand>) : UiState
    data class Loading(val command: RichCommand, val streamingText: String = "") : UiState
    data class Preview(val result: String, val canInsert: Boolean) : UiState
    /** [retry] is null for failures that re-running cannot fix (e.g. nothing configured). */
    data class Error(val message: String, val retry: RichCommand? = null) : UiState
}

/**
 * Turns a tapped command into UI state. The request itself is [runTextCommand] — the same
 * function the accessibility service runs for a typed `?trigger`.
 */
class ProcessTextViewModel(
    app: Application,
    private val selection: Selection,
    private val callingPackage: String? = null
) : AndroidViewModel(app) {

    private companion object {
        const val REQUEST_TIMEOUT_MS = 90_000L
        const val TAG = "ProcessTextViewModel"
        val QUICK_ACTIONS = listOf("fix", "ask", "improve", "formal", "shorten", "reply", "en", "te", "hi", "teng", "heng")
            .withIndex().associate { it.value to it.index }
    }

    // All lazy: each constructor touches SharedPreferences (and, for KeyManager, the
    // Keystore), and this class is built on the main thread. First touch of each happens
    // inside a Dispatchers.IO block.
    // KeyManager is the process-wide one: benched keys have to be shared with the accessibility
    // service, or this flow re-tries keys that one already knows are rate-limited or invalid.
    private val keyManager by lazy { (app as MystxApp).keyManager }
    private val commandManager by lazy { CommandManager(app) }
    private val commandStudioStore by lazy { CommandStudioStore(app, commandManager) }
    private val statsManager by lazy { (app as? com.mystx.app.MystxApp)?.statsManager ?: StatsManager(app) }
    private val geminiClient by lazy { GeminiClient() }
    private val openAIClient by lazy { OpenAICompatibleClient() }

    private val _uiState = MutableStateFlow<UiState>(UiState.Initializing)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    /** Loaded once; the picker returns to this list rather than re-reading it from disk. */
    private var commands: List<RichCommand> = emptyList()

    /**
     * Gated synchronously in [run] before any suspension point — two rapid taps must not both
     * get past it, which a read-then-update on a StateFlow would allow.
     */
    private val inFlight = AtomicBoolean(false)

    init {
        viewModelScope.launch {
            // SharedPreferences is disk-backed, and viewModelScope runs on
            // Dispatchers.Main.immediate — never touch it on the main thread.
            commands = try {
                withContext(Dispatchers.IO) {
                    // Built-ins are the clipboard/undo commands, which need the live field the
                    // accessibility service has and this flow does not. Filtered on isBuiltIn, not
                    // on trigger text: the prefix is user-configurable, so matching "?copy" would
                    // silently stop filtering the moment someone changed it.
                    // Reply to just the selected message. Explicit screen templates need Accessibility.
                    commandStudioStore.getRichCommands()
                        .filter { it.enabled }
                        .filterNot { it.isBuiltIn && (it.trigger.endsWith("undo") || it.trigger.endsWith("copy") || it.trigger.endsWith("cut") || it.trigger.endsWith("paste") || it.trigger.endsWith("replace")) }
                        .filterNot { it.type == CommandType.AI && it.promptTemplate.contains("{screen_text}") }
                        .sortedBy { QUICK_ACTIONS[it.metaKey] ?: Int.MAX_VALUE }
                }
            } catch (e: Exception) {
                // This activity shares the process with the accessibility service — an
                // uncaught exception here would kill the service too (#125). Degrade to an
                // empty list instead.
                Log.w(TAG, "loading commands failed", e)
                emptyList()
            }
            _uiState.value = UiState.CommandList(commands)
        }
    }

    fun run(command: RichCommand) {
        if (!inFlight.compareAndSet(false, true)) return

        viewModelScope.launch {
            try {
                // A snippet needs no request at all — resolve it without touching the network.
                if (command.type == CommandType.TEXT_REPLACER) {
                    _uiState.value = UiState.Preview(command.promptTemplate, canInsert = !selection.readOnly)
                    try {
                        withContext(Dispatchers.IO) { statsManager.recordUsage(command.trigger) }
                    } catch (e: Exception) {
                        Log.w(TAG, "recording usage failed", e)
                    }
                    return@launch
                }

                // A new AI action requires access even when its answer is already cached.
                // Reading saved history and the local snippet branch above stay available.
                val appContext = getApplication<Application>()
                val hasAccess = withContext(Dispatchers.IO) {
                    AccessGateManager.hasAiAccess(appContext)
                }
                if (!hasAccess) {
                    AccessGateManager.launchUnlockPrompt(appContext)
                    _uiState.value = UiState.Error(AccessGateManager.accessRequiredMessage(appContext))
                    return@launch
                }

                _uiState.value = UiState.Loading(command)

                val prefs = appContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
                val finalPrompt = AiPrompts.command(
                    command.promptTemplate, command.trigger, callingPackage,
                    style = WritingPreferences.style(prefs, callingPackage)
                )
                val cacheKey = withContext(Dispatchers.IO) {
                    HistoryManager.cacheKey(appContext, finalPrompt, command.modelOverride, command.temperature)
                }
                val cached = withContext(Dispatchers.IO) {
                    HistoryManager.findCachedResponse(appContext, selection.text, command.trigger, true, cacheKey)
                }
                if (cached != null) {
                    try {
                        withContext(Dispatchers.IO) { statsManager.recordUsage(command.trigger) }
                    } catch (e: Exception) {
                        Log.w(TAG, "recording usage failed", e)
                    }
                    _uiState.value = UiState.Preview(cached, canInsert = !selection.readOnly)
                    return@launch
                }

                // On IO: KeyManager is Keystore-backed and prefs are disk-backed, both read on
                // whatever dispatcher calls them (the HTTP clients switch to IO themselves).
                val streamedBuffer = StringBuilder()
                val outcome = withTimeout(REQUEST_TIMEOUT_MS) {
                    withContext(Dispatchers.IO) {
                        val effectiveTemp = command.temperature
                            ?: prefs.getFloat(PrefKeys.TEMPERATURE, 0.5f)
                        runTextCommandStream(
                            context = appContext,
                            prefs = prefs,
                            keyManager = keyManager,
                            geminiClient = geminiClient,
                            openAIClient = openAIClient,
                            prompt = finalPrompt,
                            text = selection.text,
                            temperature = effectiveTemp,
                            modelOverride = command.modelOverride,
                            forReplacement = true,
                            onChunk = { chunk ->
                                if (chunk.isNotEmpty()) {
                                    val partialText = synchronized(streamedBuffer) {
                                        streamedBuffer.append(chunk)
                                        streamedBuffer.toString()
                                    }
                                    viewModelScope.launch(Dispatchers.Main.immediate) {
                                        if (_uiState.value is UiState.Loading) {
                                            _uiState.value = UiState.Loading(command, partialText)
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
                _uiState.value = when (outcome) {
                    is CommandOutcome.Success -> {
                        try { withContext(Dispatchers.IO) { statsManager.recordUsage(command.trigger) } }
                        catch (e: Exception) { Log.w(TAG, "recording usage failed", e) }
                        try { withContext(Dispatchers.IO) { HistoryManager.addEntry(getApplication(), selection.text, command.trigger, outcome.text, true, cacheKey) } }
                        catch (e: Exception) { Log.w(TAG, "saving history failed", e) }
                        UiState.Preview(outcome.text, canInsert = !selection.readOnly)
                    }
                    is CommandOutcome.Refusal ->
                        UiState.Error(string(R.string.error_safety_blocked))
                    is CommandOutcome.Unavailable -> UiState.Error(outcome.message)
                    is CommandOutcome.Failure -> UiState.Error(outcome.message, retry = command)
                }
            } catch (_: TimeoutCancellationException) {
                _uiState.value = UiState.Error(string(R.string.toast_request_timed_out), retry = command)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Same-process safety net — never let an unexpected failure take the service
                // down with this activity (#125).
                Log.w(TAG, "running command failed unexpectedly", e)
                _uiState.value = UiState.Error(string(R.string.error_bad_request), retry = command)
            } finally {
                inFlight.set(false)
            }
        }
    }

    /** Returns to the picker, e.g. to apply a different command to the same selection. */
    fun backToCommands() {
        if (inFlight.get()) return
        _uiState.value = UiState.CommandList(commands)
    }

    private fun string(resId: Int) = getApplication<Application>().getString(resId)
}
