package com.mystx.app.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.view.Display
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.TextRecognizer
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import kotlin.math.floor
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executors
import kotlin.coroutines.resume

data class ScannedQrItem(
    val rawValue: String,
    val displayLabel: String,
    val isUrl: Boolean
)

/**
 * Pixel-accurate on-device Google ML Kit OCR v2 + QR/Barcode Scanner for Mystx Super Lens (`~`).
 * - Captures screen silently via `AccessibilityService.takeScreenshot()` (API 30+, zero extra permissions).
 * - Crops strictly to the user's 4-corner selection box so off-screen text can NEVER leak in.
 * - Filters single-char UI punctuation noise and sorts blocks cleanly top-to-bottom, left-to-right.
 * - Supports both OCR text recognition (images, memes, Reels, chats, PDFs) and QR/Barcode scanning.
 */
enum class LensOcrScript(val label: String) {
    LATIN("Latin"), DEVANAGARI("Hindi / Devanagari")
}

object MystxLensOcrEngine {

    private val screenshotExecutor = Executors.newSingleThreadExecutor()
    private val latinRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    private val devanagariRecognizer by lazy {
        TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
    }

    private val barcodeScanner by lazy {
        BarcodeScanning.getClient()
    }
    private val bitmapLock = Any()

    /** Pre-warms ML Kit recognizer clients on a background thread to eliminate first-scan latency. */
    fun warmUp() {
        screenshotExecutor.execute {
            runCatching {
                latinRecognizer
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
                            var hwBitmap: Bitmap? = null
                            try {
                                hwBitmap = Bitmap.wrapHardwareBuffer(
                                    screenshot.hardwareBuffer,
                                    screenshot.colorSpace
                                )
                                val softCopy = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                                if (cont.isActive) cont.resume(softCopy) else softCopy?.recycle()
                            } catch (_: Throwable) {
                                if (cont.isActive) cont.resume(null)
                            } finally {
                                try { hwBitmap?.recycle() } catch (_: Throwable) {}
                                try { screenshot.hardwareBuffer.close() } catch (_: Throwable) {}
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

    private data class CropResult(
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

    fun recycleBitmapSafely(bitmap: Bitmap?) {
        if (bitmap == null) return
        synchronized(bitmapLock) {
            safeRecycle(bitmap)
        }
    }

    /** A crop always owns its pixels, even if it spans the entire screenshot. */
    private fun cropSafely(fullScreenBitmap: Bitmap, cropRect: Rect, maxEdgePx: Int = 2200,
                           upscale: Boolean = false): CropResult? {
        return synchronized(bitmapLock) {
            if (fullScreenBitmap.isRecycled) return@synchronized null
            val region = Rect(cropRect)
            if (!region.intersect(0, 0, fullScreenBitmap.width, fullScreenBitmap.height) ||
                region.width() < 16 || region.height() < 16) return@synchronized null
            var owned: Bitmap? = null
            try {
                val raw = Bitmap.createBitmap(fullScreenBitmap, region.left, region.top, region.width(), region.height())
                val independent = if (raw === fullScreenBitmap) raw.copy(Bitmap.Config.ARGB_8888, false) else raw
                if (independent == null) return@synchronized null
                owned = independent
                val (width, height) = scaledSize(region.width(), region.height(), maxEdgePx, upscale)
                val scaled = if (width != independent.width || height != independent.height) {
                    Bitmap.createScaledBitmap(independent, width, height, true)
                } else independent
                if (scaled !== independent) safeRecycle(independent)
                owned = scaled
                CropResult(scaled, region, region.width().toFloat() / scaled.width,
                    region.height().toFloat() / scaled.height)
            } catch (_: Throwable) {
                safeRecycle(owned)
                null
            }
        }
    }

    internal fun scaledSize(width: Int, height: Int, maxEdge: Int = 2200, upscale: Boolean = true): Pair<Int, Int> {
        val longest = maxOf(width, height)
        val limit = maxEdge.toFloat() / longest
        val scale = if (limit < 1f) limit else if (upscale && minOf(width, height) < 600) minOf(2f, limit) else 1f
        return (width * scale).roundToInt().coerceAtLeast(1) to
            (height * scale).roundToInt().coerceAtLeast(1)
    }

    internal fun mapBounds(box: Rect, region: Rect, scaleX: Float, scaleY: Float): Rect? {
        val mapped = Rect(
            region.left + floor(box.left * scaleX).toInt(),
            region.top + floor(box.top * scaleY).toInt(),
            region.left + ceil(box.right * scaleX).toInt(),
            region.top + ceil(box.bottom * scaleY).toInt()
        )
        return if (mapped.intersect(region) && !mapped.isEmpty) mapped else null
    }

    /** Preserve equations and line breaks. Ignore blank OCR blocks, not individual symbols. */
    internal fun cleanText(raw: String): String = raw.lines().joinToString("\n") { it.trimEnd() }.trim()

    suspend fun recognizeTextInCrop(
        fullScreenBitmap: Bitmap,
        cropRect: Rect,
        script: LensOcrScript = LensOcrScript.LATIN
    ): List<ScreenTextBlock> {
        val recognizer = when (script) {
            LensOcrScript.LATIN -> latinRecognizer
            LensOcrScript.DEVANAGARI -> devanagariRecognizer
        }
        val crop = cropSafely(fullScreenBitmap, cropRect, upscale = true) ?: return emptyList()
        val primary = recognizeOwned(crop, recognizer)
        if (primary.isNotEmpty()) return primary

        // Retry empty scans once with inverted grayscale (useful on some dark UI/low-contrast crops).
        // Recrop from the original; the first ML Kit task owns and recycles its own bitmap.
        val retry = cropSafely(fullScreenBitmap, cropRect, upscale = true) ?: return emptyList()
        val enhanced = try {
            val dest = Bitmap.createBitmap(retry.bitmap.width, retry.bitmap.height, Bitmap.Config.ARGB_8888)
            try {
                val matrix = ColorMatrix(floatArrayOf(
                    -0.36f, -0.71f, -0.13f, 0f, 280f,
                    -0.36f, -0.71f, -0.13f, 0f, 280f,
                    -0.36f, -0.71f, -0.13f, 0f, 280f,
                    0f, 0f, 0f, 1f, 0f
                ))
                Canvas(dest).drawBitmap(retry.bitmap, 0f, 0f, Paint().apply {
                    colorFilter = ColorMatrixColorFilter(matrix)
                })
                dest
            } catch (_: Throwable) {
                safeRecycle(dest)
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            safeRecycle(retry.bitmap)
        } ?: return emptyList()
        return recognizeOwned(retry.copy(bitmap = enhanced), recognizer)
    }

    private suspend fun recognizeOwned(crop: CropResult, recognizer: TextRecognizer): List<ScreenTextBlock> =
        suspendCancellableCoroutine { cont ->
            val bitmap = crop.bitmap
            try {
                recognizer.process(InputImage.fromBitmap(bitmap, 0))
                    .addOnSuccessListener { visionText ->
                        val out = ArrayList<ScreenTextBlock>()
                        try {
                            for (block in visionText.textBlocks) {
                                val txt = cleanText(block.text)
                                val box = block.boundingBox ?: continue
                                if (txt.isBlank()) continue
                                val mapped = mapBounds(box, crop.clampedRect, crop.invScaleX, crop.invScaleY) ?: continue
                                // Deduplicate only exact spatial duplicates, never repeated labels in other positions.
                                if (out.none { it.text == txt && it.bounds == mapped }) {
                                    out.add(ScreenTextBlock(txt, mapped))
                                }
                            }
                            out.sortWith(compareBy<ScreenTextBlock>({ it.bounds.top }, { it.bounds.left }))
                        } finally {
                            safeRecycle(bitmap)
                            if (cont.isActive) cont.resume(out)
                        }
                    }
                    .addOnFailureListener {
                        safeRecycle(bitmap)
                        if (cont.isActive) cont.resume(emptyList())
                    }
            } catch (_: Throwable) {
                safeRecycle(bitmap)
                if (cont.isActive) cont.resume(emptyList())
            }
        }

    /**
     * Scans QR codes & barcodes inside [cropRect] using Google ML Kit Barcode Scanning.
     */
    suspend fun scanQrInCrop(
        fullScreenBitmap: Bitmap,
        cropRect: Rect
    ): List<ScannedQrItem> {
        val cropped = cropSafely(fullScreenBitmap, cropRect)?.bitmap ?: return emptyList()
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
