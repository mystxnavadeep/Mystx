package com.mystx.app.service

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.test.platform.app.InstrumentationRegistry
import com.mystx.app.service.ocr.OcrShortcutBroker
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LensDeviceTest {
    @Test
    fun systemRecognizesLensCapabilities() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = checkNotNull(app.getSystemService(AccessibilityManager::class.java))
        val info = manager.installedAccessibilityServiceList.single {
            it.resolveInfo.serviceInfo.packageName == app.packageName &&
                it.resolveInfo.serviceInfo.name == AssistantService::class.java.name
        }
        assertTrue(info.flags and AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS != 0)
        assertTrue(info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS != 0)
        assertTrue(info.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT != 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            assertTrue(OcrShortcutBroker.supportsScreenText(Build.VERSION.SDK_INT))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            assertTrue(info.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT != 0)
        }
    }

    @Test
    fun bundledRecognizerReadsOnlyTheSelectedRegion() {
        val image = Bitmap.createBitmap(900, 500, Bitmap.Config.ARGB_8888)
        try {
            val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 76f
            }
            Canvas(image).apply {
                drawColor(Color.WHITE)
                drawText("PRIVATE 7924", 80f, 110f, ink)
                drawText("HELLO WORLD", 80f, 370f, ink)
            }
            val crop = Rect(40, 235, 860, 465)
            val blocks = runBlocking {
                withTimeout(60_000) {
                    MystxLensOcrEngine.recognizeTextInCrop(image, crop)
                }
            }
            val result = blocks.joinToString(" ") { it.text }.uppercase()
            assertTrue(result, "HELLO" in result && "WORLD" in result)
            assertFalse(result, "PRIVATE" in result || "7924" in result)
            assertTrue(blocks.all { crop.contains(it.bounds) })
            assertFalse(image.isRecycled)
        } finally {
            MystxLensOcrEngine.releaseResources()
            image.recycle()
        }
    }
}
