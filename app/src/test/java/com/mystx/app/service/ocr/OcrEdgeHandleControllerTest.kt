package com.mystx.app.service.ocr

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OcrEdgeHandleControllerTest {
    @Test fun recheckingAnEligibleWindowKeepsTheHandleAndItsTapTarget() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = app.getSharedPreferences("edge_tap_test", Context.MODE_PRIVATE)
        OcrEdgePreferences.save(prefs, OcrEdgeSettings(enabled = true))
        var taps = 0
        val controller = OcrEdgeHandleController(app, prefs) { taps++ }
        fun handle(): View? = ReflectionHelpers.getField(controller, "handle")
        try {
            controller.update(true)
            val view = checkNotNull(handle())
            controller.update(true)
            assertSame(view, handle())
            val now = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(now, now, action, 5f, 10f, 0)
                try {
                    assertTrue(view.dispatchTouchEvent(event))
                } finally {
                    event.recycle()
                }
            }
            assertEquals(1, taps)
            controller.hide()
            assertNull(handle())
            view.performClick()
            assertEquals(1, taps)
            controller.update(true)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(checkNotNull(handle()).isAttachedToWindow)
        } finally {
            controller.destroy()
        }
        assertNull(handle())
    }
}
