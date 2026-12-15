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
object MystxLensOcrEngine {

    private val screenshotExecutor = Executors.newSingleThreadExecutor()
    private val latinRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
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
        val invScale: Float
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

    private fun cropSafely(fullScreenBitmap: Bitmap, cropRect: Rect, maxEdgePx: Int = 1440): CropResult? {
        return synchronized(bitmapLock) {
            if (fullScreenBitmap.isRecycled || fullScreenBitmap.width < 16 || fullScreenBitmap.height < 16) {
                return null
            }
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
            try {
                val rawCrop = Bitmap.createBitmap(fullScreenBitmap, left, top, width, height)
                val maxDim = maxOf(width, height)
                if (maxDim > maxEdgePx) {
                    val scale = maxEdgePx.toFloat() / maxDim.toFloat()
                    val sw = (width * scale).toInt().coerceAtLeast(16)
                    val sh = (height * scale).toInt().coerceAtLeast(16)
                    val scaled = Bitmap.createScaledBitmap(rawCrop, sw, sh, true)
                    if (scaled !== rawCrop) safeRecycle(rawCrop)
                    CropResult(scaled, Rect(left, top, right, bottom), 1f / scale)
                } else {
                    CropResult(rawCrop, Rect(left, top, right, bottom), 1f)
                }
            } catch (_: Throwable) {
                null
            }
        }
    }

    /** Encodes only the explicitly selected region; never uploads the full screenshot. */
    fun encodeVisionCrop(fullScreenBitmap: Bitmap, cropRect: Rect): ByteArray? {
        val crop = cropSafely(fullScreenBitmap, cropRect, maxEdgePx = 1280) ?: return null
        return try {
            val out = java.io.ByteArrayOutputStream()
            if (!crop.bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)) null
            else out.toByteArray().takeIf { it.isNotEmpty() && it.size <= 4 * 1024 * 1024 }
        } finally {
            recycleBitmapSafely(crop.bitmap)
        }
    }

    private fun isMeaningfulOcrText(raw: String): Boolean {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return false
        if (cleaned.length == 1 && !cleaned[0].isLetterOrDigit()) return false
        return cleaned.any { it.isLetterOrDigit() }
    }

    suspend fun recognizeTextInCrop(
        fullScreenBitmap: Bitmap,
        cropRect: Rect
    ): List<ScreenTextBlock> {
        val crop = cropSafely(fullScreenBitmap, cropRect) ?: return emptyList()
        val cropped = crop.bitmap
        val clamped = crop.clampedRect
        val invScale = crop.invScale
        return suspendCancellableCoroutine { cont ->
            try {
                val image = InputImage.fromBitmap(cropped, 0)
                latinRecognizer.process(image)
                    .addOnSuccessListener { visionText ->
                        val out = ArrayList<ScreenTextBlock>()
                        val seen = HashSet<String>()
                        for (block in visionText.textBlocks) {
                            val txt = block.text.trim().replace(Regex("\\s+"), " ")
                            val box = block.boundingBox ?: continue
                            if (isMeaningfulOcrText(txt)) {
                                val mapped = Rect(
                                    (box.left * invScale).toInt() + clamped.left,
                                    (box.top * invScale).toInt() + clamped.top,
                                    (box.right * invScale).toInt() + clamped.left,
                                    (box.bottom * invScale).toInt() + clamped.top
                                )
                                val dedupKey = "${txt.lowercase()}@${mapped.top / 32}"
                                if (seen.add(dedupKey)) {
                                    out.add(ScreenTextBlock(txt, mapped))
                                }
                            }
                        }
                        out.sortWith(compareBy<ScreenTextBlock>({ it.bounds.top / 28 }, { it.bounds.left }))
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
