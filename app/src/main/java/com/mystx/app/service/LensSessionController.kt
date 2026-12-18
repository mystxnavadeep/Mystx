package com.mystx.app.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import com.mystx.app.api.GeminiClient
import com.mystx.app.api.OpenAICompatibleClient
import com.mystx.app.manager.AccessGateManager
import com.mystx.app.manager.KeyManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.coroutineContext

/** Identity and geometry of the application behind Lens, never of the Lens overlay itself. */
data class LensCaptureContext(
    val packageName: String,
    val windowId: Int,
    val width: Int,
    val height: Int,
    val rotation: Int
)

/**
 * One user-initiated capture, one frozen selection surface, and at most one action.
 * All entry points (typed triggers, Edge, Quick Settings) use this owner and gate.
 * Screenshots stay in memory and are never logged, persisted, or uploaded by extraction.
 */
class LensSessionController(
    private val service: AccessibilityService,
    private val scope: CoroutineScope,
    private val overlay: ScreenTranslateOverlay,
    private val keyManager: KeyManager,
    private val client: GeminiClient,
    private val openAIClient: OpenAICompatibleClient,
    private val currentContext: () -> LensCaptureContext?,
    private val screenFailureMessage: () -> String,
    private val collectScreenText: (LensCaptureContext) -> List<ScreenTextBlock>,
    private val prepareCapture: () -> Unit,
    private val onStateChanged: () -> Unit
) {
    enum class LaunchResult { ACCEPTED, BUSY, LOCKED, UNAVAILABLE }

    var isActive: Boolean = false
        private set
    private var sessionJob: Job? = null
    private var actionJob: Job? = null
    private var capturedContext: LensCaptureContext? = null
    private var sessionId = 0L
    private var actionId = 0L
    private var previousKeyboardMode: Int? = null
    private var closed = false

    /** Called on the main thread. Shortcuts require pixel OCR; old typed Lens retains its fallback. */
    fun open(
        initialMode: LensMode,
        initialLangOverride: String? = null,
        allowScreenTextFallback: Boolean = true
    ): LaunchResult {
        if (closed) return LaunchResult.UNAVAILABLE
        if (isActive) return LaunchResult.BUSY
        if (!AccessGateManager.hasAiAccess(service)) {
            AccessGateManager.launchUnlockPrompt(service)
            return LaunchResult.LOCKED
        }
        if (!allowScreenTextFallback && Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            message("Screen OCR requires Android 11 or later.")
            return LaunchResult.UNAVAILABLE
        }

        isActive = true
        val id = ++sessionId
        prepareCapture()
        onStateChanged()
        sessionJob = scope.launch(Dispatchers.Main.immediate) {
            var bitmap: Bitmap? = null
            try {
                hideKeyboard()
                val target = awaitStableContext()
                ensureAccess()
                // Restore v16's immediate accessibility text highlights. Pixel OCR
                // remains available for images and text that apps don't expose.
                val visibleText = collectScreenText(target)
                var fallback = visibleText
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    // The engine owns its bounded callback deadline and cancellation handoff.
                    // A second timeout scope here could discard an unclaimed bitmap result.
                    val capture = MystxLensOcrEngine.captureScreen(service)
                    when (capture) {
                        is MystxLensOcrEngine.CaptureResult.Success -> {
                            bitmap = capture.bitmap
                            fallback = mapScreenText(visibleText, target.width, target.height,
                                capture.bitmap.width, capture.bitmap.height)
                        }
                        is MystxLensOcrEngine.CaptureResult.Failure -> {
                            // Never use a text fallback when Android denied a protected capture,
                            // the display/service is unavailable, or screenshot permission is denied.
                            val recoverable = capture.error in setOf(
                                MystxLensOcrEngine.CaptureError.IMAGE_UNAVAILABLE,
                                MystxLensOcrEngine.CaptureError.RATE_LIMITED,
                                MystxLensOcrEngine.CaptureError.OUT_OF_MEMORY,
                                MystxLensOcrEngine.CaptureError.PLATFORM_FAILURE
                            )
                            if (!recoverable || fallback.isEmpty()) throw LensSessionException(capture.message)
                            message("Image capture unavailable. Using visible app text.")
                        }
                    }
                } else if (fallback.isEmpty()) {
                    throw LensSessionException("No readable screen text. Image OCR requires Android 11 or later.")
                }
                if (currentContext() != target) {
                    throw LensSessionException("The screen changed. Open Lens again on the screen you want.")
                }
                capturedContext = target
                coroutineContext.ensureActive()
                overlay.show(
                    blocks = fallback,
                    screenshot = bitmap,
                    sourceWidth = bitmap?.width ?: target.width,
                    sourceHeight = bitmap?.height ?: target.height,
                    initialLangOverride = initialLangOverride,
                    initialMode = initialMode,
                    onDismissed = { if (sessionId == id) cancel() },
                    onCancelAction = { cancelAction() }
                ) { mode, crop, selectedFallback, language, script, onResult ->
                    val requestId = ++actionId
                    val previousAction = actionJob
                    previousAction?.cancel()
                    actionJob = scope.launch(Dispatchers.Main.immediate) {
                        previousAction?.join()
                        try {
                            ensureContext(target)
                            ensureAccess()
                            val result = withTimeout(if (mode == LensMode.EXTRACT || mode == LensMode.QR_SCAN) 30_000L else 90_000L) {
                                runAction(mode, bitmap, crop, selectedFallback, language, script, target)
                            }
                            coroutineContext.ensureActive()
                            ensureContext(target)
                            if (sessionId == id && actionId == requestId && isActive) onResult(result)
                        } catch (e: TimeoutCancellationException) {
                            if (sessionId == id && actionId == requestId && isActive) {
                                onResult(LensResult.Error("This action timed out. Try a smaller area or retry."))
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (sessionId == id && actionId == requestId && isActive) {
                                onResult(LensResult.Error(e.message ?: "Lens could not read this selection."))
                            }
                        }
                    }
                }
                awaitCancellation()
            } catch (e: TimeoutCancellationException) {
                message("Screen capture timed out. Close the notification panel and try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(e.message ?: "Lens could not open on this screen.")
            } finally {
                // A recognizer may have copied its crop on another dispatcher. Wait for that
                // coroutine before releasing the source; its ML Kit task owns its own crop.
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    actionJob?.cancelAndJoin()
                    actionJob = null
                    if (sessionId == id) {
                        overlay.dismiss()
                        capturedContext = null
                        restoreKeyboard()
                        isActive = false
                        sessionJob = null
                    }
                    bitmap?.let { if (!it.isRecycled) it.recycle() }
                    bitmap = null
                    onStateChanged()
                }
            }
        }
        return LaunchResult.ACCEPTED
    }

    fun cancelAction() {
        ++actionId
        actionJob?.cancel()
    }

    fun cancel() {
        cancelAction()
        sessionJob?.cancel()
    }

    /** Hide the frozen screen immediately if the user switches apps, locks, or rotates. */
    fun onScreenChanged() {
        val target = capturedContext ?: return
        if (currentContext() != target) {
            overlay.dismiss()
            cancel()
        }
    }

    fun destroy() {
        closed = true
        overlay.dismiss()
        cancel()
    }

    private suspend fun awaitStableContext(): LensCaptureContext {
        val deadline = SystemClock.uptimeMillis() + 2_000L
        var previous: LensCaptureContext? = null
        var stableSince = 0L
        while (SystemClock.uptimeMillis() < deadline) {
            coroutineContext.ensureActive()
            val candidate = currentContext()
            val now = SystemClock.uptimeMillis()
            if (candidate != null && candidate == previous) {
                if (now - stableSince >= 120L) return candidate
            } else {
                previous = candidate
                stableSince = now
            }
            // This polls an observed window condition; it is not a blind screenshot delay.
            delay(60L)
        }
        throw LensSessionException(screenFailureMessage())
    }

    private fun ensureContext(expected: LensCaptureContext) {
        if (currentContext() != expected) {
            throw LensSessionException("The screen changed or is protected. Close Lens and select again.")
        }
    }

    private fun ensureAccess() {
        if (!AccessGateManager.hasAiAccess(service)) {
            throw LensSessionException(AccessGateManager.accessRequiredMessage(service))
        }
    }

    private suspend fun runAction(
        mode: LensMode,
        bitmap: Bitmap?,
        crop: Rect,
        fallback: List<ScreenTextBlock>,
        language: String,
        script: OcrScript,
        target: LensCaptureContext
    ): LensResult {
        // Prefer actual OCR when available; fall back to the same visible text
        // the original Lens used when the crop contains no recognized pixels.
        suspend fun readText(): Pair<List<ScreenTextBlock>, Boolean> {
            val selected = lensFallbackForAction(mode, crop, fallback)
            if (bitmap == null) return selected to true
            val recognized = try {
                MystxLensOcrEngine.recognizeTextInCrop(bitmap, crop, script)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: LensOcrException) {
                if (selected.isEmpty()) throw failure
                emptyList()
            }
            return if (recognized.isNotEmpty()) recognized to false else selected to true
        }
        if (mode == LensMode.QR_SCAN) {
            val qr = if (bitmap != null) MystxLensOcrEngine.scanQrInCrop(bitmap, crop) else emptyList()
            val blocks = try {
                readText().first
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (qr.isEmpty()) throw e else emptyList()
            }
            val links = blocks.flatMap { block ->
                URL_REGEX.findAll(block.text).map { ScannedQrItem(it.value, "Detected Link", true) }.toList()
            }
            val all = (qr + links).distinctBy { it.rawValue }
            return if (all.isEmpty()) LensResult.Error("No QR code or link found inside the selection.")
            else LensResult.QrResults(all)
        }

        val (blocks, fromScreenText) = readText()
        if (blocks.isEmpty()) return LensResult.Error("No text found. Try a clearer area or change the reading script.")
        val text = blocks.joinToString("\n") { it.text }
        if (mode == LensMode.EXTRACT) {
            return LensResult.Extraction(blocks, text, fromScreenText = fromScreenText)
        }

        // Extraction is lossless. Only cloud input is bounded, explicitly, rather than
        // silently dropping the tail of the user's selected text or entire OCR blocks.
        if (text.length > MAX_AI_INPUT_CHARS) {
            return LensResult.Error("Selection is too long for one AI request. Extract/Copy keeps all text; choose a smaller area for AI.")
        }
        ensureContext(target)
        ensureAccess()
        val prompt: String
        val input: String
        when (mode) {
            LensMode.TRANSLATE -> {
                input = blocks.mapIndexed { index, block ->
                    (index + 1).toString() + "|||" + block.text.replace("\n", " ")
                }.joinToString("\n")
                val style = when (language) {
                    "Tenglish" -> "natural conversational Tenglish (Telugu in English letters)"
                    "Hinglish" -> "natural conversational Hinglish (Hindi in English letters)"
                    "Tanglish" -> "natural conversational Tanglish (Tamil in English letters)"
                    else -> "natural " + language
                }
                prompt = "Translate every numbered item into " + style +
                    ". Return exactly one N|||translation line per item, retaining the item numbers. No commentary."
            }
            LensMode.SOLVE -> {
                input = text
                prompt = "Solve this math, MCQ, exam, or coding problem clearly. Give the final answer, followed by concise steps. If OCR is ambiguous, say what needs checking."
            }
            LensMode.SUMMARIZE -> {
                input = text
                prompt = "Summarize the following text into exactly 3 concise bullet points. No introduction."
            }
            LensMode.REPLY -> {
                input = text
                prompt = "Based on this conversation, write exactly 3 short reply options in " + language +
                    " (short, friendly, witty). Return only the 3 replies, one per line, without numbering."
            }
            LensMode.EXTRACT, LensMode.QR_SCAN -> error("Local modes return before AI dispatch")
        }
        // Numbering adds overhead; check the actual payload as well.
        if (input.length > MAX_AI_INPUT_CHARS) {
            return LensResult.Error("Too much text for one AI request. Use Extract/Copy or select a smaller area.")
        }
        val outcome = withContext(Dispatchers.IO) {
            runTextCommand(service.applicationContext, keyManager, client, openAIClient, prompt, input)
        }
        return when (outcome) {
            is CommandOutcome.Failure -> LensResult.Error(outcome.message)
            is CommandOutcome.Unavailable -> LensResult.Error(outcome.message)
            CommandOutcome.Refusal -> LensResult.Error("The AI provider could not complete this request.")
            is CommandOutcome.Success -> when (mode) {
                LensMode.TRANSLATE -> {
                    val translated = HashMap<Int, String>()
                    for (line in outcome.text.lines()) {
                        val match = TRANSLATION_LINE.matchEntire(line.trim()) ?: continue
                        val index = match.groupValues[1].toIntOrNull() ?: continue
                        val value = match.groupValues[2].trim()
                        if (value.isNotBlank()) translated[index] = value
                    }
                    if (blocks.indices.any { !translated.containsKey(it + 1) }) {
                        // Never place another line's translation onto an unrelated box.
                        LensResult.TextCard("Translation · could not align every line", outcome.text)
                    } else {
                        LensResult.InPlaceTranslations(blocks.mapIndexed { index, block ->
                            block to translated.getValue(index + 1)
                        })
                    }
                }
                LensMode.SOLVE -> LensResult.TextCard("∑ Solution", outcome.text)
                LensMode.SUMMARIZE -> LensResult.TextCard("⚡ Summary", outcome.text)
                LensMode.REPLY -> {
                    val replies = outcome.text.lines()
                        .map { it.trim().replace(REPLY_PREFIX, "").trim() }
                        .filter { it.isNotBlank() }.take(3)
                    if (replies.isEmpty()) LensResult.Error("No replies were generated.")
                    else LensResult.ReplyOptions(replies)
                }
                LensMode.EXTRACT, LensMode.QR_SCAN -> error("Unexpected AI result for local action")
            }
        }
    }

    private fun hideKeyboard() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                previousKeyboardMode = service.softKeyboardController.showMode
                service.softKeyboardController.setShowMode(AccessibilityService.SHOW_MODE_HIDDEN)
            }
        }
    }

    private fun restoreKeyboard() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                service.softKeyboardController.setShowMode(previousKeyboardMode ?: AccessibilityService.SHOW_MODE_AUTO)
            }
        }
        previousKeyboardMode = null
    }

    private fun message(text: String) {
        Toast.makeText(service, text, Toast.LENGTH_LONG).show()
    }

    private class LensSessionException(message: String) : Exception(message)

    companion object {
        internal const val MAX_AI_INPUT_CHARS = 24_000
        private val URL_REGEX = Regex("""https?://[^\s]+""", RegexOption.IGNORE_CASE)
        private val TRANSLATION_LINE = Regex("""^(\d+)\|\|\|(.+)$""")
        private val REPLY_PREFIX = Regex("""^(?:[-•]\s*|\d+[.)]\s*)""")
    }
}
