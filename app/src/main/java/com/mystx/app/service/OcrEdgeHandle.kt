package com.mystx.app.service

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/** Opt-in small touch target. No screen capture until the user taps it. */
class OcrEdgeHandle(private val context: Context, private val onTap: () -> Unit) {
    companion object { const val PREF_ENABLED = "ocr_edge_enabled" }
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var handle: View? = null
    private fun dp(n: Int) = (context.resources.displayMetrics.density * n + .5f).toInt()
    fun show() {
        if (handle != null) return
        val view = TextView(context).apply {
            text = "OCR"
            textSize = 9f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            contentDescription = "Open Mystx OCR"
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC0F766E"))
                cornerRadius = dp(12).toFloat()
            }
            setOnClickListener { onTap() }
        }
        val params = WindowManager.LayoutParams(dp(34), dp(48),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
        }
        try { wm.addView(view, params); handle = view } catch (_: Exception) {}
    }
    fun hide() {
        val view = handle ?: return
        handle = null
        runCatching { wm.removeViewImmediate(view) }
    }
}
