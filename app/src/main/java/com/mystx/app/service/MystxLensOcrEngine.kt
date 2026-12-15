package com.mystx.app.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.view.Display
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.mystx.app.model.PrefKeys
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min

data class ScannedQrItem(
    val rawValue: String,
    val displayLabel: String,
    val isUrl: Boolean
)

data class OcrExtractionResult(
    val blocks: List<ScreenTextBlock>,
    val rawText: String,
    val usedDarkModeBoost: Boolean,
    val usedDevanagari: Boolean
)

/**
 * Super Lens OCR 2.0 Engine for Mystx (`~`, `~~`, Mystx Edge, Quick Settings Tile).
 *
 * Upgrades over v1:
 * - Adaptive high-resolution cropping up to 2200px with intelligent upscaling for small text.
 * - Automatic dark-mode detection, luminance inversion, and contrast enhancement.
 * - Accurate bounding boxes mapped back to full-screen coordinates with exact scale factors.
 * - Preserves original line breaks, mathematical symbols, and repeated text (spatial IoU dedup only).
 * - Zero artificial raw OCR text limits.
 * - Offline Latin + Devanagari (Hindi) ML Kit recognition (~3.5MB footprint, zero Tesseract bloat).
 * - Fast JPEG crop encoding for optional Gemini Vision (diagrams, handwriting, Telugu/Tamil).
 */
object MystxLensOcrEngine {

    private const val MAX_EDGE_PX = 2200
    private const val SMALL_CROP_THRESHOLD_PX = 540
    private const val MAX_UPSCALE_FACTOR = 2.0f
    private const val DARK_MODE_LUMA_THRESHOLD = 98f

    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    private val latinRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private val devanagariRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
    }

    private val barcodeScanner by lazy {
        BarcodeScanning.getClient()
    }

    private val MATH_AND_SYMBOL_CHARS = setOf(
        '+', '-', '=', '*', '/', '^', '%', '<', '>', '(', ')', '[', ']', '{', '}',
        '∑', '∫', '√', '±', '×', '÷', '≤', '≥', '≠', '≈', '∞', 'π', 'θ', 'α', 'β',
        'γ', 'Δ', 'λ', 'μ', 'Ω', '°', '₹', '$', '€', '£', '¥', '#', '@', '&'
    )

    /** Pre-warms ML Kit recognizer clients on a background thread to eliminate first-scan latency. */
    fun warmUp(includeDevanagari: Boolean = true) {
        screenshotExecutor.execute {
            runCatching {
                latinRecognizer
                if (includeDevanagari) devanagariRecognizer
                barcodeScanner
            }
        }
    }

    suspend fun captureScreenBitmap(service: AccessibilityService): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
            try {
                service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    screenshotExecutor,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                            try {
                                val hwBitmap = Bitmap.wrapHardwareBuffer(
                                    screenshot.hardwareBuffer,
                                    screenshot.colorSpace
                                )
                                screenshot.hardwareBuffer.close()
                                val softCopy = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                                hwBitmap?.recycle()
                                if (cont.isActive) cont.resume(softCopy)
                            } catch (_: Throwable) {
                                if (cont.isActive) cont.resume(null)
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                )
            } catch (_: Throwable) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private data class AdaptiveCrop(
        val bitmap: Bitmap,
        val clampedRect: Rect,
        val invScaleX: Float,
        val invScaleY: Float
    )

    private fun safeRecycle(bmp: Bitmap?) {
        try {
            if (bmp != null && !bmp.isRecycled) bmp.recycle()
        } catch (_: Throwable) {
        }
    }

    /**
     * Crops [cropRect] from [fullScreenBitmap] with adaptive resolution up to [maxEdgePx] (2200px).
     * Automatically upscales small crops (e.g. footnotes, formulas, chat timestamps) up to 2.0x
     * so ML Kit reads tiny glyphs cleanly while preserving exact inverse coordinate mapping.
     */
    private fun cropAdaptive(
        fullScreenBitmap: Bitmap,
        cropRect: Rect,
        maxEdgePx: Int = MAX_EDGE_PX,
        allowUpscale: Boolean = true
    ): AdaptiveCrop? {
        if (fullScreenBitmap.isRecycled || fullScreenBitmap.width < 16 || fullScreenBitmap.height < 16) return null
        val maxL = (fullScreenBitmap.width - 1).coerceAtLeast(0)
        val maxT = (fullScreenBitmap.height - 1).coerceAtLeast(0)
        val left = cropRect.left.coerceIn(0, maxL)
        val top = cropRect.top.coerceIn(0, maxT)
        val minR = (left + 1).coerceAtMost(fullScreenBitmap.width)
        val minB = (top + 1).coerceAtMost(fullScreenBitmap.height)
        val right = cropRect.right.coerceIn(minR, fullScreenBitmap.width)
        val bottom = cropRect.bottom.coerceIn(minB, fullScreenBitmap.height)
        val width = right - left
        val height = bottom - top
        if (width < 16 || height < 16) return null

        return try {
            val rawCrop = Bitmap.createBitmap(fullScreenBitmap, left, top, width, height)
            val maxDim = max(width, height)
            val minDim = min(width, height)

            val scale = when {
                maxDim > maxEdgePx -> maxEdgePx.toFloat() / maxDim.toFloat()
                allowUpscale && minDim < SMALL_CROP_THRESHOLD_PX -> {
                    val desired = (SMALL_CROP_THRESHOLD_PX.toFloat() / minDim.toFloat())
                        .coerceIn(1.25f, MAX_UPSCALE_FACTOR)
                    val cappedByMax = maxEdgePx.toFloat() / maxDim.toFloat()
                    min(desired, cappedByMax).coerceAtLeast(1f)
                }
                else -> 1f
            }

            if (scale != 1f) {
                val sw = (width * scale).toInt().coerceIn(16, maxEdgePx)
                val sh = (height * scale).toInt().coerceIn(16, maxEdgePx)
                val scaled = Bitmap.createScaledBitmap(rawCrop, sw, sh, true)
                if (scaled !== rawCrop) safeRecycle(rawCrop)
                AdaptiveCrop(
                    bitmap = scaled,
                    clampedRect = Rect(left, top, right, bottom),
                    invScaleX = width.toFloat() / sw.toFloat(),
                    invScaleY = height.toFloat() / sh.toFloat()
                )
            } else {
                AdaptiveCrop(rawCrop, Rect(left, top, right, bottom), 1f, 1f)
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** Estimates mean perceptual luminance (0..255) by sampling a fast 16x16 grid. */
    private fun estimateMeanLuminance(bitmap: Bitmap): Float {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return 128f
        val stepX = (w / 16).coerceAtLeast(1)
        val stepY = (h / 16).coerceAtLeast(1)
        var sum = 0.0
        var count = 0
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val px = bitmap.getPixel(x, y)
                val luma = 0.299 * Color.red(px) + 0.587 * Color.green(px) + 0.114 * Color.blue(px)
                sum += luma
                count++
                x += stepX
            }
            y += stepY
        }
        return if (count > 0) (sum / count).toFloat() else 128f
    }

    /**
     * Produces a contrast-enhanced (and optionally inverted for dark-mode screens) bitmap copy
     * to significantly improve OCR accuracy on dark themes, low-contrast captions, and math formulas.
     */
    private fun buildEnhancedBitmap(source: Bitmap, invertForDarkMode: Boolean): Bitmap? {
        return try {
            val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val contrast = if (invertForDarkMode) 1.38f else 1.24f
            val translate = (-0.5f * contrast + 0.5f) * 255f
            val matrix = if (invertForDarkMode) {
                // Invert RGB then boost contrast for crisp dark-on-light text
                ColorMatrix(
                    floatArrayOf(
                        -contrast, 0f, 0f, 0f, 255f * contrast + translate,
                        0f, -contrast, 0f, 0f, 255f * contrast + translate,
                        0f, 0f, -contrast, 0f, 255f * contrast + translate,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            } else {
                ColorMatrix(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, translate,
                        0f, contrast, 0f, 0f, translate,
                        0f, 0f, contrast, 0f, translate,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(matrix)
            }
            canvas.drawBitmap(source, 0f, 0f, paint)
            out
        } catch (_: Throwable) {
            null
        }
    }

    private fun isMeaningfulOcrText(raw: String): Boolean {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return false
        if (cleaned.length == 1) {
            val ch = cleaned[0]
            return ch.isLetterOrDigit() || ch in MATH_AND_SYMBOL_CHARS
        }
        return cleaned.any { it.isLetterOrDigit() || it in MATH_AND_SYMBOL_CHARS }
    }

    private fun containsDevanagari(text: String): Boolean {
        return text.any { ch -> ch in '\u0900'..'\u097F' }
    }

    private fun computeIoU(a: Rect, b: Rect): Float {
        val interL = max(a.left, b.left)
        val interT = max(a.top, b.top)
        val interR = min(a.right, b.right)
        val interB = min(a.bottom, b.bottom)
        if (interR <= interL || interB <= interT) return 0f
        val interArea = (interR - interL).toFloat() * (interB - interT).toFloat()
        val areaA = (a.width().coerceAtLeast(1)).toFloat() * (a.height().coerceAtLeast(1)).toFloat()
        val areaB = (b.width().coerceAtLeast(1)).toFloat() * (b.height().coerceAtLeast(1)).toFloat()
        val union = areaA + areaB - interArea
        return if (union > 0f) interArea / union else 0f
    }

    private suspend fun runRecognizer(recognizer: TextRecognizer, bitmap: Bitmap): Text? {
        return suspendCancellableCoroutine { cont ->
            try {
                val image = InputImage.fromBitmap(bitmap, 0)
                recognizer.process(image)
                    .addOnSuccessListener { visionText ->
                        if (cont.isActive) cont.resume(visionText)
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(null)
                    }
            } catch (_: Throwable) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private fun extractBlocksPreservingLines(
        visionText: Text?,
        crop: AdaptiveCrop
    ): List<ScreenTextBlock> {
        if (visionText == null) return emptyList()
        val out = ArrayList<ScreenTextBlock>()
        for (block in visionText.textBlocks) {
            val lineTexts = block.lines
                .map { line -> line.text.trimEnd() }
                .filter { it.isNotBlank() }
            val preservedText = if (lineTexts.isNotEmpty()) {
                lineTexts.joinToString("\n")
            } else {
                block.text.trim()
            }
            val box = block.boundingBox ?: continue
            if (isMeaningfulOcrText(preservedText)) {
                val mapped = Rect(
                    (box.left * crop.invScaleX).toInt() + crop.clampedRect.left,
                    (box.top * crop.invScaleY).toInt() + crop.clampedRect.top,
                    (box.right * crop.invScaleX).toInt() + crop.clampedRect.left,
                    (box.bottom * crop.invScaleY).toInt() + crop.clampedRect.top
                )
                out.add(ScreenTextBlock(preservedText, mapped))
            }
        }
        return out
    }

    /**
     * Merges OCR candidate blocks from multiple passes (e.g. raw + dark-mode enhanced + Devanagari)
     * without ever collapsing distinct repeated text lines at different screen coordinates.
     */
    private fun mergeSpatialBlocks(
        primary: List<ScreenTextBlock>,
        secondary: List<ScreenTextBlock>,
        preferSecondaryIfDevanagari: Boolean = false
    ): List<ScreenTextBlock> {
        val merged = ArrayList<ScreenTextBlock>(primary)
        for (cand in secondary) {
            val overlappingIdx = merged.indexOfFirst { existing ->
                computeIoU(existing.bounds, cand.bounds) > 0.45f
            }
            if (overlappingIdx < 0) {
                merged.add(cand)
            } else {
                val existing = merged[overlappingIdx]
                val shouldReplace = when {
                    preferSecondaryIfDevanagari && containsDevanagari(cand.text) && !containsDevanagari(existing.text) -> true
                    cand.text.length > existing.text.length + 3 && !containsDevanagari(existing.text) -> true
                    else -> false
                }
                if (shouldReplace) {
                    merged[overlappingIdx] = cand
                }
            }
        }
        merged.sortWith(compareBy<ScreenTextBlock>({ it.bounds.top / 24 }, { it.bounds.left }))
        return merged
    }

    /**
     * Full Super Lens OCR 2.0 pipeline:
     * - Adaptive high-res crop (up to 2200px, auto-upscales small text).
     * - Dark-mode / contrast boost when screen crop is dark.
     * - Optional offline Hindi/Devanagari pass merged cleanly with Latin.
     * - Preserves line breaks, math symbols, and repeated text with zero arbitrary length caps.
     */
    suspend fun recognizeTextDetailed(
        fullScreenBitmap: Bitmap,
        cropRect: Rect,
        context: Context? = null
    ): OcrExtractionResult {
        val prefs = context?.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val devanagariEnabled = prefs?.getBoolean(PrefKeys.LENS_OCR_DEVANAGARI_ENABLED, true) ?: true
        val darkModeBoostEnabled = prefs?.getBoolean(PrefKeys.LENS_DARK_MODE_BOOST, true) ?: true

        val crop = cropAdaptive(fullScreenBitmap, cropRect)
            ?: return OcrExtractionResult(emptyList(), "", usedDarkModeBoost = false, usedDevanagari = false)

        val cropped = crop.bitmap
        var enhancedBmp: Bitmap? = null
        try {
            val meanLuma = estimateMeanLuminance(cropped)
            val isDark = darkModeBoostEnabled && meanLuma < DARK_MODE_LUMA_THRESHOLD

            val rawLatin = extractBlocksPreservingLines(runRecognizer(latinRecognizer, cropped), crop)

            var bestBlocks = rawLatin
            var usedBoost = false
            if (isDark || rawLatin.isEmpty()) {
                enhancedBmp = buildEnhancedBitmap(cropped, invertForDarkMode = isDark)
                if (enhancedBmp != null) {
                    val boostedLatin = extractBlocksPreservingLines(runRecognizer(latinRecognizer, enhancedBmp), crop)
                    if (boostedLatin.isNotEmpty()) {
                        bestBlocks = mergeSpatialBlocks(bestBlocks, boostedLatin)
                        usedBoost = true
                    }
                }
            }

            var usedDevanagari = false
            if (devanagariEnabled) {
                val targetBmp = enhancedBmp ?: cropped
                val devaBlocks = extractBlocksPreservingLines(runRecognizer(devanagariRecognizer, targetBmp), crop)
                val onlyDeva = devaBlocks.filter { containsDevanagari(it.text) }
                if (onlyDeva.isNotEmpty()) {
                    bestBlocks = mergeSpatialBlocks(bestBlocks, onlyDeva, preferSecondaryIfDevanagari = true)
                    usedDevanagari = true
                }
            }

            bestBlocks = bestBlocks.sortedWith(compareBy<ScreenTextBlock>({ it.bounds.top / 24 }, { it.bounds.left }))
            val rawText = bestBlocks.joinToString("\n\n") { it.text }
            return OcrExtractionResult(
                blocks = bestBlocks,
                rawText = rawText,
                usedDarkModeBoost = usedBoost,
                usedDevanagari = usedDevanagari
            )
        } finally {
            safeRecycle(enhancedBmp)
            safeRecycle(cropped)
        }
    }

    /** Backward-compatible entry point returning [List<ScreenTextBlock>]. */
    suspend fun recognizeTextInCrop(
        fullScreenBitmap: Bitmap,
        cropRect: Rect,
        context: Context? = null
    ): List<ScreenTextBlock> {
        return recognizeTextDetailed(fullScreenBitmap, cropRect, context).blocks
    }

    /**
     * Encodes the selected [cropRect] to compressed JPEG bytes for optional Gemini Vision
     * (diagrams, handwriting, Telugu/Tamil/regional scripts, complex multi-column layouts).
     */
    fun encodeCropToJpegBytes(
        fullScreenBitmap: Bitmap,
        cropRect: Rect,
        maxEdgePx: Int = 1600,
        quality: Int = 84
    ): ByteArray? {
        val crop = cropAdaptive(fullScreenBitmap, cropRect, maxEdgePx = maxEdgePx, allowUpscale = false)
            ?: return null
        return try {
            val out = ByteArrayOutputStream()
            crop.bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            out.toByteArray()
        } catch (_: Throwable) {
            null
        } finally {
            safeRecycle(crop.bitmap)
        }
    }

    /**
     * Scans QR codes & barcodes inside [cropRect] using Google ML Kit Barcode Scanning.
     */
    suspend fun scanQrInCrop(
        fullScreenBitmap: Bitmap,
        cropRect: Rect
    ): List<ScannedQrItem> {
        val cropped = cropAdaptive(fullScreenBitmap, cropRect, maxEdgePx = 1600, allowUpscale = true)?.bitmap
            ?: return emptyList()
        return suspendCancellableCoroutine { cont ->
            try {
                val image = InputImage.fromBitmap(cropped, 0)
                barcodeScanner.process(image)
                    .addOnSuccessListener { barcodes ->
                        val out = ArrayList<ScannedQrItem>()
                        val seen = HashSet<String>()
                        for (bc in barcodes) {
                            val raw = bc.rawValue?.trim().orEmpty()
                            if (raw.isNotBlank() && seen.add(raw)) {
                                val isUrl = raw.startsWith("http://", true) ||
                                    raw.startsWith("https://", true) ||
                                    raw.startsWith("upi://", true)
                                val label = when {
                                    raw.startsWith("upi://", true) -> "UPI Payment QR"
                                    raw.startsWith("WIFI:", true) -> "Wi-Fi QR Code"
                                    isUrl -> "Web Link QR"
                                    else -> "QR / Barcode"
                                }
                                out.add(ScannedQrItem(raw, label, isUrl))
                            }
                        }
                        safeRecycle(cropped)
                        if (cont.isActive) cont.resume(out)
                    }
                    .addOnFailureListener {
                        safeRecycle(cropped)
                        if (cont.isActive) cont.resume(emptyList())
                    }
            } catch (_: Throwable) {
                safeRecycle(cropped)
                if (cont.isActive) cont.resume(emptyList())
            }
        }
    }
}
