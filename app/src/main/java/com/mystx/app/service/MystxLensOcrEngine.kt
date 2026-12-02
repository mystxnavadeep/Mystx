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

    private fun cropSafely(fullScreenBitmap: Bitmap, cropRect: Rect): Pair<Bitmap, Rect>? {
        return synchronized(bitmapLock) {
            if (fullScreenBitmap.isRecycled) return null
            val left = cropRect.left.coerceIn(0, (fullScreenBitmap.width - 1).coerceAtLeast(0))
            val top = cropRect.top.coerceIn(0, (fullScreenBitmap.height - 1).coerceAtLeast(0))
            val right = cropRect.right.coerceIn(left + 1, fullScreenBitmap.width)
            val bottom = cropRect.bottom.coerceIn(top + 1, fullScreenBitmap.height)
            val width = right - left
            val height = bottom - top
            if (width < 16 || height < 16) return null
            try {
                Bitmap.createBitmap(fullScreenBitmap, left, top, width, height) to Rect(left, top, right, bottom)
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun recycleBitmapSafely(bitmap: Bitmap?) {
        if (bitmap == null) return
        synchronized(bitmapLock) {
            try {
                if (!bitmap.isRecycled) bitmap.recycle()
            } catch (_: Throwable) {
            }
        }
    }

    suspend fun recognizeTextInCrop(
        fullScreenBitmap: Bitmap,
        cropRect: Rect
    ): List<ScreenTextBlock> {
        val (cropped, clamped) = cropSafely(fullScreenBitmap, cropRect) ?: return emptyList()
        return suspendCancellableCoroutine { cont ->
            try {
                val image = InputImage.fromBitmap(cropped, 0)
                latinRecognizer.process(image)
                    .addOnSuccessListener { visionText ->
                        val out = ArrayList<ScreenTextBlock>()
                        for (block in visionText.textBlocks) {
                            val txt = block.text.trim()
                            val box = block.boundingBox ?: continue
                            if (txt.isNotEmpty()) {
                                out.add(
                                    ScreenTextBlock(
                                        txt,
                                        Rect(
                                            box.left + clamped.left,
                                            box.top + clamped.top,
                                            box.right + clamped.left,
                                            box.bottom + clamped.top
                                        )
                                    )
                                )
                            }
                        }
                        cropped.recycle()
                        if (cont.isActive) cont.resume(out)
                    }
                    .addOnFailureListener {
                        cropped.recycle()
                        if (cont.isActive) cont.resume(emptyList())
                    }
            } catch (_: Throwable) {
                cropped.recycle()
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
        val (cropped, _) = cropSafely(fullScreenBitmap, cropRect) ?: return emptyList()
        return suspendCancellableCoroutine { cont ->
            try {
                val image = InputImage.fromBitmap(cropped, 0)
                barcodeScanner.process(image)
                    .addOnSuccessListener { barcodes ->
                        val out = ArrayList<ScannedQrItem>()
                        for (bc in barcodes) {
                            val raw = bc.rawValue?.trim().orEmpty()
                            if (raw.isNotBlank()) {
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
                        cropped.recycle()
                        if (cont.isActive) cont.resume(out)
                    }
                    .addOnFailureListener {
                        cropped.recycle()
                        if (cont.isActive) cont.resume(emptyList())
                    }
            } catch (_: Throwable) {
                cropped.recycle()
                if (cont.isActive) cont.resume(emptyList())
            }
        }
    }
}
