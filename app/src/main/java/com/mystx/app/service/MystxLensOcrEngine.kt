package com.mystx.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Select the source script explicitly; never run every bundled recognizer for one crop. */
enum class OcrScript(val preferenceValue: String, val displayName: String) {
    LATIN("latin", "Latin / English"),
    DEVANAGARI("devanagari", "Hindi / Devanagari");

    companion object {
        fun fromPreference(value: String?): OcrScript =
            entries.firstOrNull {
                it.preferenceValue.equals(value?.trim(), ignoreCase = true) ||
                    it.name.equals(value?.trim(), ignoreCase = true)
            } ?: LATIN
    }
}

enum class LensOcrFailure {
    INVALID_INPUT, MODEL_UNAVAILABLE, PROCESSING_FAILED, OUT_OF_MEMORY
}

class LensOcrException(
    val reason: LensOcrFailure,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

data class ScannedQrItem(
    val rawValue: String,
    val displayLabel: String,
    val isUrl: Boolean
)

/**
 * Local screen OCR and barcode scanning.
 *
 * Coordinates entering and leaving the engine are screenshot pixels. The caller owns the
 * screenshot and must keep it alive until this suspend call finishes. Every native task owns
 * an independent, bounded crop; cancelling the waiter never recycles an in-flight input.
 */
object MystxLensOcrEngine {
    enum class CaptureError {
        UNSUPPORTED_ANDROID,
        CAPABILITY_MISSING,
        SECURE_WINDOW,
        RATE_LIMITED,
        INVALID_DISPLAY,
        SERVICE_UNAVAILABLE,
        IMAGE_UNAVAILABLE,
        OUT_OF_MEMORY,
        PLATFORM_FAILURE
    }

    sealed interface CaptureResult {
        data class Success(
            val bitmap: Bitmap,
            val displayId: Int,
            val capturedAtUptimeMillis: Long
        ) : CaptureResult

        data class Failure(
            val error: CaptureError,
            val message: String,
            val retryable: Boolean = false
        ) : CaptureResult
    }

    private val screenshotExecutor = Executors.newSingleThreadExecutor()
    private val screenshotDeadlineHandler = Handler(Looper.getMainLooper())
    private val nativeGate = Semaphore(1)
    private val clientLock = Any()
    private var cachedScript: OcrScript? = null
    private var cachedRecognizer: TextRecognizer? = null
    private var cachedBarcodeScanner: BarcodeScanner? = null
    private var nativeBusy = false
    private var closeWhenIdle = false

    /** Compatibility hook. The selected model and barcode client now load only when needed. */
    fun warmUp() = Unit

    /**
     * Capture failures are distinct from a successful image with no recognized text.
     * The returned software bitmap belongs to the caller.
     */
    suspend fun captureScreen(service: AccessibilityService): CaptureResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return CaptureResult.Failure(
                CaptureError.UNSUPPORTED_ANDROID,
                "Screen OCR requires Android 11 or newer."
            )
        }
        val info = runCatching { service.serviceInfo }.getOrNull()
            ?: return CaptureResult.Failure(
                CaptureError.SERVICE_UNAVAILABLE,
                "Mystx accessibility is not connected. Enable it and try again.",
                retryable = true
            )
        if (info.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT == 0) {
            return CaptureResult.Failure(
                CaptureError.CAPABILITY_MISSING,
                "Screenshot capture is not enabled for Mystx. Update the app and reconnect its accessibility service."
            )
        }
        // One suspension owns delivery. A nested withTimeout scope could discard a successful
        // bitmap while returning from that scope, after its resume-cancellation hook has run.
        return suspendCancellableCoroutine { continuation ->
            val completed = AtomicBoolean(false)
            var deadline: Runnable? = null
            fun finishCapture(result: CaptureResult) {
                if (!completed.compareAndSet(false, true)) {
                    if (result is CaptureResult.Success) recycleOwned(result.bitmap)
                    return
                }
                deadline?.let(screenshotDeadlineHandler::removeCallbacks)
                completeCapture(continuation, result)
            }
            val timeout = Runnable {
                finishCapture(
                    CaptureResult.Failure(
                        CaptureError.PLATFORM_FAILURE,
                        "Screen capture timed out. Try again.",
                        retryable = true
                    )
                )
            }
            deadline = timeout
            screenshotDeadlineHandler.postDelayed(timeout, 6_000L)
            continuation.invokeOnCancellation {
                completed.compareAndSet(false, true)
                screenshotDeadlineHandler.removeCallbacks(timeout)
            }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            try {
                service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    screenshotExecutor,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                            val buffer = screenshot.hardwareBuffer
                            var hardwareBitmap: Bitmap? = null
                            var softwareBitmap: Bitmap? = null
                            val result = try {
                                // Android can finish a request after this session was dismissed.
                                if (!continuation.isActive) return
                                hardwareBitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                                softwareBitmap = hardwareBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                                val copy = softwareBitmap
                                if (copy == null) {
                                    CaptureResult.Failure(
                                        CaptureError.IMAGE_UNAVAILABLE,
                                        "Android did not provide a readable screenshot. Try again.",
                                        retryable = true
                                    )
                                } else {
                                    CaptureResult.Success(copy, Display.DEFAULT_DISPLAY, screenshot.timestamp)
                                }
                            } catch (_: OutOfMemoryError) {
                                CaptureResult.Failure(
                                    CaptureError.OUT_OF_MEMORY,
                                    "There is not enough free memory to capture this screen. Close other apps and try again.",
                                    retryable = true
                                )
                            } catch (_: Exception) {
                                CaptureResult.Failure(
                                    CaptureError.IMAGE_UNAVAILABLE,
                                    "The screenshot could not be read. Try capturing the screen again.",
                                    retryable = true
                                )
                            } finally {
                                runCatching { recycleOwned(hardwareBitmap) }
                                runCatching { buffer.close() }
                            }
                            if (result !is CaptureResult.Success) recycleOwned(softwareBitmap)
                            finishCapture(result)
                        }

                        override fun onFailure(errorCode: Int) {
                            finishCapture(captureFailure(errorCode))
                        }
                    }
                )
            } catch (_: OutOfMemoryError) {
                finishCapture(
                    CaptureResult.Failure(
                        CaptureError.OUT_OF_MEMORY,
                        "There is not enough free memory to capture this screen. Close other apps and try again.",
                        retryable = true
                    )
                )
            } catch (_: SecurityException) {
                finishCapture(
                    CaptureResult.Failure(
                        CaptureError.CAPABILITY_MISSING,
                        "Android denied screenshot access. Reconnect Mystx's accessibility service and try again."
                    )
                )
            } catch (_: Exception) {
                finishCapture(
                    CaptureResult.Failure(
                        CaptureError.PLATFORM_FAILURE,
                        "Android could not start screen capture. Try again.",
                        retryable = true
                    )
                )
            }
        }
    }

    @Deprecated("Use captureScreen to distinguish capture failure from no text.")
    suspend fun captureScreenBitmap(service: AccessibilityService): Bitmap? =
        (captureScreen(service) as? CaptureResult.Success)?.bitmap

    private fun completeCapture(
        continuation: CancellableContinuation<CaptureResult>,
        result: CaptureResult
    ) {
        if (!continuation.isActive) {
            if (result is CaptureResult.Success) recycleOwned(result.bitmap)
            return
        }
        // Covers cancellation between checking isActive and dispatching the resumed caller.
        continuation.resume(result) { _, unusedResult, _ ->
            if (unusedResult is CaptureResult.Success) recycleOwned(unusedResult.bitmap)
        }
    }

    private fun captureFailure(code: Int): CaptureResult.Failure = when (code) {
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
            CaptureResult.Failure(
                CaptureError.RATE_LIMITED,
                "Android is limiting screenshot requests. Wait a moment and try again.",
                retryable = true
            )
        AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
            CaptureResult.Failure(
                CaptureError.SERVICE_UNAVAILABLE,
                "Mystx accessibility is not connected. Enable it and try again.",
                retryable = true
            )
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY ->
            CaptureResult.Failure(
                CaptureError.INVALID_DISPLAY,
                "This display is unavailable for capture. Return to the main display and try again."
            )
        AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
            CaptureResult.Failure(
                CaptureError.SECURE_WINDOW,
                "Android blocked capture of this protected screen."
            )
        else ->
            CaptureResult.Failure(
                CaptureError.PLATFORM_FAILURE,
                "Android could not capture the screen. Try again.",
                retryable = true
            )
    }

    /**
     * Empty means the native recognizer succeeded without finding text in the selected area.
     * Invalid inputs, unavailable models and processing failures throw LensOcrException.
     */
    suspend fun recognizeTextInCrop(
        fullScreenBitmap: Bitmap,
        cropRect: Rect,
        script: OcrScript = OcrScript.LATIN,
        enableAdaptiveRetry: Boolean = true
    ): List<ScreenTextBlock> = withOcrErrors {
        val selection = Rect(cropRect)
        val first = recognizePass(fullScreenBitmap, selection, script, 1.0, null)
        if (!enableAdaptiveRetry ||
            !LensOcrRetryPolicy.needsRetry(first.quality, first.statistics.contrastRange)
        ) {
            return@withOcrErrors first.blocks
        }
        currentCoroutineContext().ensureActive()

        val glyphHeight = first.quality.medianGlyphHeight
        val requestedScale = when {
            glyphHeight != null && glyphHeight > 0f && glyphHeight < 18f ->
                (first.plan.scaleY * 20.0 / glyphHeight).coerceAtMost(2.0)
            first.quality.characters == 0 -> 2.0
            else -> first.plan.scaleY
        }
        val enhancement = if (first.statistics.darkBackground || first.statistics.lowContrast) {
            OcrEnhancement(
                invert = first.statistics.darkBackground,
                low = first.statistics.low,
                high = first.statistics.high
            )
        } else {
            null
        }
        val retryPlan = LensOcrGeometry.plan(
            fullScreenBitmap.width, fullScreenBitmap.height,
            OcrBounds(selection.left, selection.top, selection.right, selection.bottom),
            requestedScale
        )
        if (retryPlan.scaledWidth == first.plan.scaledWidth &&
            retryPlan.scaledHeight == first.plan.scaledHeight && enhancement == null
        ) {
            return@withOcrErrors first.blocks
        }

        // At most one sequential retry. Never keep two OCR input bitmaps or merge passes.
        val retry = try {
            recognizePass(fullScreenBitmap, selection, script, requestedScale, enhancement)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (first.blocks.isEmpty()) throw error
            return@withOcrErrors first.blocks
        } catch (error: OutOfMemoryError) {
            if (first.blocks.isEmpty()) throw error
            return@withOcrErrors first.blocks
        }
        if (LensOcrRetryPolicy.preferRetry(first.quality, retry.quality)) retry.blocks else first.blocks
    }

    private data class NativeResult<T>(
        val value: T,
        val plan: OcrCropPlan,
        val statistics: OcrImageStatistics
    )

    private data class OcrPass(
        val blocks: List<ScreenTextBlock>,
        val quality: OcrPassQuality,
        val plan: OcrCropPlan,
        val statistics: OcrImageStatistics
    )

    private suspend fun recognizePass(
        screenshot: Bitmap,
        selection: Rect,
        script: OcrScript,
        requestedScale: Double,
        enhancement: OcrEnhancement?
    ): OcrPass {
        val result = runNativeCrop(screenshot, selection, requestedScale, enhancement) { image ->
            recognizerLocked(script).process(image)
        }
        return withContext(Dispatchers.Default) { mapRecognizedText(result) }
    }

    private fun mapRecognizedText(result: NativeResult<Text>): OcrPass {
        val output = ArrayList<ScreenTextBlock>()
        val glyphHeights = ArrayList<Int>()
        var confidenceTotal = 0.0
        var confidenceWeight = 0
        var characterCount = 0
        var lineCount = 0

        fun append(raw: String, box: Rect?, elements: List<Text.Element> = emptyList()): Boolean {
            val text = LensOcrText.normalize(raw)
            if (text.isEmpty()) return false
            if (box == null) {
                throw LensOcrException(
                    LensOcrFailure.PROCESSING_FAILED,
                    "Text was detected without usable positions. Select a smaller area and try again."
                )
            }
            val mapped = result.plan.toSource(
                OcrBounds(box.left, box.top, box.right, box.bottom)
            ) ?: return false
            val words = elements.mapNotNull { element ->
                val wordBox = element.boundingBox ?: return@mapNotNull null
                val wordText = LensOcrText.normalize(element.text)
                if (wordText.isEmpty()) return@mapNotNull null
                val wordBounds = result.plan.toSource(
                    OcrBounds(wordBox.left, wordBox.top, wordBox.right, wordBox.bottom)
                ) ?: return@mapNotNull null
                ScreenTextWord(wordText, Rect(wordBounds.left, wordBounds.top, wordBounds.right, wordBounds.bottom))
            }
            output.add(
                ScreenTextBlock(
                    text, Rect(mapped.left, mapped.top, mapped.right, mapped.bottom),
                    words.takeIf { it.size == elements.size } ?: emptyList()
                )
            )
            characterCount += text.count { !it.isWhitespace() }
            lineCount += text.count { it == '\n' } + 1
            return true
        }

        for (block in result.value.textBlocks) {
            val lines = block.lines
            // Preserve complete block text if a line has no individual geometry.
            val useBlock = lines.isEmpty() ||
                lines.any { it.text.isNotBlank() && it.boundingBox == null }
            if (useBlock) {
                if (!append(block.text, block.boundingBox)) continue
            } else {
                for (line in lines) {
                    if (!append(line.text, line.boundingBox, line.elements)) continue
                    val characters = line.text.count { !it.isWhitespace() }
                    val confidence = line.confidence
                    if (confidence > 0f && confidence <= 1f) {
                        confidenceTotal += confidence * characters
                        confidenceWeight += characters
                    }
                    val elementHeights = line.elements.mapNotNull {
                        it.boundingBox?.height()?.takeIf { height -> height > 0 }
                    }
                    if (elementHeights.isNotEmpty()) {
                        glyphHeights.addAll(elementHeights)
                    } else {
                        line.boundingBox?.height()?.takeIf { it > 0 }?.let(glyphHeights::add)
                    }
                }
            }
        }
        if (result.value.text.isNotBlank() && result.value.textBlocks.isEmpty()) {
            throw LensOcrException(
                LensOcrFailure.PROCESSING_FAILED,
                "Text was detected without usable positions. Try selecting the area again."
            )
        }
        glyphHeights.sort()
        return OcrPass(
            blocks = output,
            quality = OcrPassQuality(
                characters = characterCount,
                lines = lineCount,
                confidence = if (confidenceWeight > 0) {
                    (confidenceTotal / confidenceWeight).toFloat()
                } else {
                    null
                },
                medianGlyphHeight = glyphHeights.takeIf { it.isNotEmpty() }
                    ?.let { it[it.size / 2].toFloat() }
            ),
            plan = result.plan,
            statistics = result.statistics
        )
    }

    /** QR/barcodes retain their own detector and do not use text enhancement or language models. */
    suspend fun scanQrInCrop(
        fullScreenBitmap: Bitmap,
        cropRect: Rect
    ): List<ScannedQrItem> = withOcrErrors {
        val result = runNativeCrop(fullScreenBitmap, Rect(cropRect), 1.0, null) { image ->
            barcodeScannerLocked().process(image)
        }
        result.value.mapNotNull { barcode ->
            val raw = barcode.rawValue?.trim().orEmpty()
            if (raw.isEmpty()) return@mapNotNull null
            val isUrl = raw.startsWith("http://", ignoreCase = true) ||
                raw.startsWith("https://", ignoreCase = true) ||
                raw.startsWith("upi://", ignoreCase = true)
            val label = when {
                raw.startsWith("upi://", ignoreCase = true) -> "UPI Payment QR"
                raw.startsWith("WIFI:", ignoreCase = true) -> "Wi-Fi QR Code"
                isUrl -> "Web Link QR"
                else -> "QR / Barcode"
            }
            ScannedQrItem(raw, label, isUrl)
        }.distinctBy { it.rawValue }
    }

    /**
     * The permit covers native completion, not the lifetime of the awaiting coroutine.
     * Preparation occurs off the UI thread and never aliases the caller's screenshot.
     */
    private suspend fun <T> runNativeCrop(
        screenshot: Bitmap,
        selection: Rect,
        requestedScale: Double,
        enhancement: OcrEnhancement?,
        startTaskLocked: (InputImage) -> Task<T>
    ): NativeResult<T> {
        nativeGate.acquire()
        var crop: PreparedOcrCrop? = null
        var taskOwnsCrop = false
        var markedBusy = false
        try {
            val prepared = withContext(Dispatchers.Default) {
                currentCoroutineContext().ensureActive()
                // Assign before dispatching back: cancellation can discard withContext's result.
                prepareOcrCrop(screenshot, selection, requestedScale, enhancement)
                    .also { crop = it }
            }
            currentCoroutineContext().ensureActive()
            val task = synchronized(clientLock) {
                nativeBusy = true
                markedBusy = true
                startTaskLocked(InputImage.fromBitmap(prepared.bitmap, 0))
            }
            taskOwnsCrop = true
            val value = awaitLensTask(task, prepared.bitmap) {
                try {
                    finishNativeTask()
                } finally {
                    nativeGate.release()
                }
            }
            return NativeResult(value, prepared.plan, prepared.statistics)
        } finally {
            if (!taskOwnsCrop) {
                recycleOwned(crop?.bitmap)
                if (markedBusy) finishNativeTask()
                nativeGate.release()
            }
        }
    }

    /** Only called while clientLock is held and the native-operation permit is owned. */
    private fun recognizerLocked(script: OcrScript): TextRecognizer {
        if (cachedScript != script || cachedRecognizer == null) {
            runCatching { cachedRecognizer?.close() }
            cachedRecognizer = null
            cachedScript = null
            cachedRecognizer = when (script) {
                OcrScript.LATIN -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                OcrScript.DEVANAGARI -> TextRecognition.getClient(
                    DevanagariTextRecognizerOptions.Builder().build()
                )
            }
            cachedScript = script
        }
        return checkNotNull(cachedRecognizer)
    }

    private fun barcodeScannerLocked(): BarcodeScanner =
        cachedBarcodeScanner ?: BarcodeScanning.getClient().also { cachedBarcodeScanner = it }

    private fun finishNativeTask() = synchronized(clientLock) {
        nativeBusy = false
        if (closeWhenIdle) closeClientsLocked()
    }

    /** Cancel session jobs first. In-flight clients close after their native task completes. */
    fun releaseResources() = synchronized(clientLock) {
        if (nativeBusy) {
            closeWhenIdle = true
        } else {
            closeClientsLocked()
        }
    }

    private fun closeClientsLocked() {
        runCatching { cachedRecognizer?.close() }
        runCatching { cachedBarcodeScanner?.close() }
        cachedRecognizer = null
        cachedScript = null
        cachedBarcodeScanner = null
        closeWhenIdle = false
    }

    private fun recycleOwned(bitmap: Bitmap?) {
        if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
    }

    private suspend fun <T> withOcrErrors(operation: suspend () -> T): T = try {
        operation()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: LensOcrException) {
        throw error
    } catch (error: OutOfMemoryError) {
        throw LensOcrException(
            LensOcrFailure.OUT_OF_MEMORY,
            "There is not enough free memory for this scan. Select a smaller area and try again.",
            error
        )
    } catch (error: MlKitException) {
        if (error.errorCode == MlKitException.UNAVAILABLE) {
            throw LensOcrException(
                LensOcrFailure.MODEL_UNAVAILABLE,
                "The selected on-device recognition model could not load. Reopen Lens and try again.",
                error
            )
        }
        throw LensOcrException(
            LensOcrFailure.PROCESSING_FAILED,
            "The selected area could not be recognized. Try capturing it again.",
            error
        )
    } catch (error: IllegalArgumentException) {
        throw LensOcrException(
            LensOcrFailure.INVALID_INPUT,
            "The selected area is outside the captured image or is no longer available. Capture it again.",
            error
        )
    } catch (error: Exception) {
        throw LensOcrException(
            LensOcrFailure.PROCESSING_FAILED,
            "Recognition could not finish. Try capturing the screen again.",
            error
        )
    }
}
