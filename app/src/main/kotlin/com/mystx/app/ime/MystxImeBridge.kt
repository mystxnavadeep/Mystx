package com.mystx.app.ime

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.widget.Toast
import com.mystx.app.MystxApp
import com.mystx.app.R
import com.mystx.app.api.GeminiClient
import com.mystx.app.api.OpenAICompatibleClient
import com.mystx.app.manager.CommandManager
import com.mystx.app.manager.CommandStudioStore
import com.mystx.app.model.CommandType
import com.mystx.app.model.HistoryManager
import com.mystx.app.model.PromptPlaceholders
import com.mystx.app.model.RichCommand
import com.mystx.app.service.CommandOutcome
import com.mystx.app.service.runTextCommand
import dev.patrickgold.florisboard.FlorisImeService
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.SuggestionProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class MystxCommandCandidate(
    val command: RichCommand,
    val slashTrigger: String,
    override val confidence: Double = 1.0,
) : SuggestionCandidate {
    override val text: CharSequence = "⚡ $slashTrigger"
    override val secondaryText: CharSequence? = null
    override val isEligibleForAutoCommit: Boolean = false
    override val isEligibleForUserRemoval: Boolean = false
    override val icon = null
    override val sourceProvider: SuggestionProvider? = null
}

data class TokenContext(
    val activeToken: String,
    val previousWord: String?,
    val rawTrailingToken: String,
)

object MystxImeBridge {
    private fun isWordChar(c: Char): Boolean =
        c.isLetterOrDigit() || c == '\'' || c == '-'

    private fun extractPreviousWord(text: String, endIndex: Int): String? {
        var end = endIndex.coerceIn(0, text.length)
        while (end > 0 && !text[end - 1].isLetterOrDigit()) {
            end--
        }
        if (end <= 0) return null
        var start = end
        while (start > 0 && isWordChar(text[start - 1])) {
            start--
        }
        val w = text.substring(start, end).trim('\'', '-')
        return w.takeIf { it.any { ch -> ch.isLetter() } }
    }

    fun extractTokenContext(textBefore: String): TokenContext {
        if (textBefore.isEmpty() || textBefore.last().isWhitespace()) {
            return TokenContext(
                activeToken = "",
                previousWord = extractPreviousWord(textBefore, textBefore.length),
                rawTrailingToken = "",
            )
        }

        var rawStart = textBefore.length
        while (rawStart > 0 && !textBefore[rawStart - 1].isWhitespace()) {
            rawStart--
        }
        val rawTrailing = textBefore.substring(rawStart)
        if (rawTrailing.startsWith("/")) {
            return TokenContext(
                activeToken = rawTrailing,
                previousWord = extractPreviousWord(textBefore, rawStart),
                rawTrailingToken = rawTrailing,
            )
        }

        var wordStart = textBefore.length
        while (wordStart > 0 && isWordChar(textBefore[wordStart - 1])) {
            wordStart--
        }
        val activeWord = textBefore.substring(wordStart)
        if (activeWord.isNotEmpty() && activeWord.any { it.isLetterOrDigit() }) {
            return TokenContext(
                activeToken = activeWord,
                previousWord = extractPreviousWord(textBefore, wordStart),
                rawTrailingToken = rawTrailing,
            )
        }

        return TokenContext(
            activeToken = "",
            previousWord = extractPreviousWord(textBefore, textBefore.length),
            rawTrailingToken = rawTrailing,
        )
    }
}

class MystxCommandController(private val appContext: Context) {
    private val commandManager = CommandManager(appContext)
    private val studioStore = CommandStudioStore(appContext, commandManager)
    private val geminiClient = GeminiClient()
    private val openAIClient = OpenAICompatibleClient()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val inFlight = AtomicBoolean(false)

    companion object {
        private const val REQUEST_TIMEOUT_MS = 35_000L
        private val SYSTEM_COMMAND_KEYS = setOf("undo", "copy", "cut", "paste", "replace")
    }

    private fun isRunnableCommand(cmd: RichCommand): Boolean {
        if (!cmd.enabled) return false
        if (cmd.isBuiltIn && RichCommand.keyFor(cmd.trigger) in SYSTEM_COMMAND_KEYS) return false
        return true
    }

    fun slashTriggerFor(cmd: RichCommand): String {
        val raw = cmd.trigger.trim()
        val body = raw.dropWhile { !it.isLetterOrDigit() }
        return if (body.isNotEmpty()) "/$body" else raw
    }

    fun matchSlashCommands(rawPrefix: String, limit: Int = 6): List<MystxCommandCandidate> {
        val query = rawPrefix.trim().lowercase(Locale.ROOT)
        if (!query.startsWith("/")) return emptyList()
        val bodyQuery = query.removePrefix("/")

        val commands = try {
            studioStore.getRichCommands().filter(::isRunnableCommand)
        } catch (_: Exception) {
            emptyList()
        }

        val candidates = commands.map { it to slashTriggerFor(it) }
        val sorted = if (bodyQuery.isEmpty()) {
            candidates
        } else {
            val prefixMatches = candidates.filter { (_, slash) ->
                slash.lowercase(Locale.ROOT).startsWith(query)
            }
            val containsMatches = candidates.filter { (cmd, slash) ->
                !slash.lowercase(Locale.ROOT).startsWith(query) && (
                    slash.lowercase(Locale.ROOT).contains(bodyQuery) ||
                        cmd.name.lowercase(Locale.ROOT).contains(bodyQuery)
                    )
            }
            prefixMatches + containsMatches
        }

        return sorted.take(limit).map { (cmd, slash) ->
            MystxCommandCandidate(command = cmd, slashTrigger = slash)
        }
    }

    fun findExactSlashCommand(rawToken: String): RichCommand? {
        val norm = rawToken.trim().lowercase(Locale.ROOT)
        if (!norm.startsWith("/") || norm.length <= 1) return null
        return try {
            studioStore.getRichCommands()
                .firstOrNull { cmd ->
                    isRunnableCommand(cmd) &&
                        (slashTriggerFor(cmd).equals(norm, ignoreCase = true) ||
                            cmd.trigger.equals(norm, ignoreCase = true))
                }
        } catch (_: Exception) {
            null
        }
    }

    fun executeCommand(
        initialIc: InputConnection?,
        packageName: String?,
        command: RichCommand,
        tokenToStrip: String,
        onStatus: (String?) -> Unit,
        onFinished: () -> Unit,
    ) {
        val ic = FlorisImeService.currentInputConnection() ?: initialIc ?: return
        if (!inFlight.compareAndSet(false, true)) {
            showToast("Mystx is already running a command…")
            return
        }

        try {
            ic.beginBatchEdit()
            ic.finishComposingText()
            if (tokenToStrip.isNotEmpty()) {
                val before = ic.getTextBeforeCursor(tokenToStrip.length + 2, 0)?.toString().orEmpty()
                if (before.endsWith(tokenToStrip)) {
                    ic.deleteSurroundingText(tokenToStrip.length, 0)
                    if (command.type != CommandType.TEXT_REPLACER) {
                        val afterStripBefore = ic.getTextBeforeCursor(2, 0)?.toString().orEmpty()
                        if (afterStripBefore.endsWith(" ")) {
                            ic.deleteSurroundingText(1, 0)
                        }
                    }
                }
            }
            ic.endBatchEdit()

            if (command.type == CommandType.TEXT_REPLACER) {
                ic.commitText(command.promptTemplate, 1)
                scope.launch {
                    try {
                        (appContext.applicationContext as? MystxApp)?.statsManager?.recordUsage(command.trigger)
                    } catch (_: Exception) {
                    }
                }
                inFlight.set(false)
                onFinished()
                return
            }

            val selectedText = ic.getSelectedText(0)?.toString().orEmpty()
            val isSelection = selectedText.isNotBlank()
            val targetText = if (isSelection) {
                selectedText.trim()
            } else {
                readAllFieldText(ic).trim()
            }

            if (targetText.isBlank()) {
                inFlight.set(false)
                showToast("Type some text before ${slashTriggerFor(command)}")
                onFinished()
                return
            }

            val slashLabel = slashTriggerFor(command)
            onStatus("⏳ $slashLabel…")

            scope.launch {
                try {
                    val prompt = PromptPlaceholders.render(
                        command.promptTemplate,
                        PromptPlaceholders.Context(
                            text = targetText,
                            language = PromptPlaceholders.languageFromTrigger(command.trigger),
                            app = packageName,
                        ),
                    )
                    val mystxApp = appContext.applicationContext as? MystxApp
                    if (mystxApp == null) {
                        withContext(Dispatchers.Main) {
                            onStatus(null)
                            showToast(appContext.getString(R.string.error_bad_request))
                            onFinished()
                        }
                        return@launch
                    }

                    val outcome = withTimeout(REQUEST_TIMEOUT_MS) {
                        runTextCommand(
                            context = appContext,
                            keyManager = mystxApp.keyManager,
                            geminiClient = geminiClient,
                            openAIClient = openAIClient,
                            prompt = prompt,
                            text = targetText,
                            modelOverride = command.modelOverride,
                            temperatureOverride = command.temperature,
                        )
                    }

                    withContext(Dispatchers.Main) {
                        val activeIc = FlorisImeService.currentInputConnection() ?: ic
                        when (outcome) {
                            is CommandOutcome.Success -> {
                                replaceInputText(activeIc, outcome.text, isSelection)
                                launch(Dispatchers.IO) {
                                    try {
                                        mystxApp.statsManager.recordUsage(command.trigger)
                                        HistoryManager.addEntry(
                                            appContext,
                                            targetText,
                                            command.trigger,
                                            outcome.text,
                                            isSelection,
                                        )
                                    } catch (_: Exception) {
                                    }
                                }
                            }
                            is CommandOutcome.Refusal -> {
                                showToast(appContext.getString(R.string.error_safety_blocked))
                            }
                            is CommandOutcome.Unavailable -> {
                                showToast(outcome.message)
                            }
                            is CommandOutcome.Failure -> {
                                showToast(outcome.message)
                            }
                        }
                        onStatus(null)
                        onFinished()
                    }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) {
                        onStatus(null)
                        showToast(appContext.getString(R.string.toast_request_timed_out))
                        onFinished()
                    }
                } finally {
                    inFlight.set(false)
                }
            }
        } catch (_: Exception) {
            inFlight.set(false)
            onStatus(null)
            onFinished()
        }
    }

    private fun readAllFieldText(ic: InputConnection): String {
        val extracted = try {
            ic.getExtractedText(
                ExtractedTextRequest().apply {
                    token = 0
                    flags = 0
                    hintMaxChars = 20_000
                    hintMaxLines = 200
                },
                0,
            )?.text?.toString()
        } catch (_: Exception) {
            null
        }
        if (!extracted.isNullOrBlank()) return extracted
        val before = ic.getTextBeforeCursor(4_000, 0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(4_000, 0)?.toString().orEmpty()
        return before + after
    }

    private fun replaceInputText(ic: InputConnection, replacement: String, isSelection: Boolean) {
        ic.beginBatchEdit()
        ic.finishComposingText()
        if (isSelection && !ic.getSelectedText(0).isNullOrEmpty()) {
            ic.commitText(replacement, 1)
        } else {
            val extracted = try {
                ic.getExtractedText(
                    ExtractedTextRequest().apply {
                        token = 0
                        flags = 0
                        hintMaxChars = 20_000
                        hintMaxLines = 200
                    },
                    0,
                )?.text?.toString()
            } catch (_: Exception) {
                null
            }
            if (extracted != null) {
                ic.setSelection(0, extracted.length)
                ic.commitText(replacement, 1)
            } else {
                val beforeLen = ic.getTextBeforeCursor(4_000, 0)?.length ?: 0
                val afterLen = ic.getTextAfterCursor(4_000, 0)?.length ?: 0
                ic.deleteSurroundingText(beforeLen, afterLen)
                ic.commitText(replacement, 1)
            }
        }
        ic.endBatchEdit()
    }

    private fun showToast(message: String) {
        mainHandler.post {
            try {
                Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
            }
        }
    }
}
