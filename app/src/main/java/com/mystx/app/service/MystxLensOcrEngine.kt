package com.mystx.app.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.view.Display
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * Pixel-accurate on-device Google ML Kit OCR engine for Mystx Lens Translate (`~`).
 * - On Android 11+ (API 30+): captures the live screen directly via `AccessibilityService.takeScreenshot()`
 *   (zero MediaProjection prompt, zero extra permissions), crops strictly to the user's 4-corner
 *   selection box, and runs ML Kit Text Recognition v2 ONLY on the cropped pixels.
 *   Works on chat bubbles, Instagram images/memes, YouTube, PDFs, and games — and off-screen
 *   captions can NEVER leak in!
 * - On Android 10 (API 29): returns null so callers fall back cleanly to Accessibility text bounds.
 */
object MystxLensOcrEngine {

    private val screenshotExecutor = Executors.newSingleThreadExecutor()
    private val latinRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private val bitmapLock = Any()

    /**
     * Captures the current screen bitmap silently via AccessibilityService (API 30+).
     * Call BEFORE attaching the Lens overlay so the screenshot contains only the clean app content.
     */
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

    /**
     * Crops [fullScreenBitmap] strictly to [cropRect] and runs Google ML Kit OCR v2
     * to return pixel-accurate [ScreenTextBlock]s mapped back to screen coordinates.
     */
    suspend fun recognizeTextInCrop(
        fullScreenBitmap: Bitmap,
        cropRect: Rect
    ): List<ScreenTextBlock> {
        val croppedInfo = synchronized(bitmapLock) {
            if (fullScreenBitmap.isRecycled) return emptyList()
            val left = cropRect.left.coerceIn(0, (fullScreenBitmap.width - 1).coerceAtLeast(0))
            val top = cropRect.top.coerceIn(0, (fullScreenBitmap.height - 1).coerceAtLeast(0))
            val right = cropRect.right.coerceIn(left + 1, fullScreenBitmap.width)
            val bottom = cropRect.bottom.coerceIn(top + 1, fullScreenBitmap.height)
            val width = right - left
            val height = bottom - top
            if (width < 16 || height < 16) return emptyList()
            val bmp = try {
                Bitmap.createBitmap(fullScreenBitmap, left, top, width, height)
            } catch (_: Throwable) {
                return emptyList()
            }
            Triple(bmp, left, top)
        }
        val cropped = croppedInfo.first
        val left = croppedInfo.second
        val top = croppedInfo.third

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
                                val screenBox = Rect(
                                    box.left + left,
                                    box.top + top,
                                    box.right + left,
                                    box.bottom + top
                                )
                                out.add(ScreenTextBlock(txt, screenBox))
                            }
                        }
                        try { cropped.recycle() } catch (_: Throwable) {}
                        if (cont.isActive) cont.resume(out)
                    }
                    .addOnFailureListener {
                        try { cropped.recycle() } catch (_: Throwable) {}
                        if (cont.isActive) cont.resume(emptyList())
                    }
            } catch (_: Throwable) {
                try { cropped.recycle() } catch (_: Throwable) {}
                if (cont.isActive) cont.resume(emptyList())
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
}
