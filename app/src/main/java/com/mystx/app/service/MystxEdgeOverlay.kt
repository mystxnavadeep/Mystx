package com.mystx.app.service

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import com.mystx.app.model.PrefKeys
import kotlin.math.abs

/**
 * Mystx Edge — Keyboard-Free Floating OCR Handle.
 *
 * Strictly opens Super Lens OCR selection on tap (never general AI commands or Vault).
 * - Uses TYPE_ACCESSIBILITY_OVERLAY inside AssistantService (zero extra overlay permission).
 * - Adjustable side (Left/Right), vertical position (drag vertically), size, and transparency.
 * - Optional enable/disable setting in Settings & Dashboard.
 * - Automatically hidden on sensitive screens (banking, password managers, lockscreen, password fields).
 */
class MystxEdgeOverlay(
    private val context: Context,
    private val mainHandler: Handler,
    private val onOpenOcr: () -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private var rootView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isTemporarilyHidden = false

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    fun refresh() {
        mainHandler.post {
            val enabled = prefs.getBoolean(PrefKeys.EDGE_HANDLE_ENABLED, false)
            if (!enabled || isTemporarilyHidden || !com.mystx.app.model.AccessibilityPrivacy.active(prefs)) {
                detachInternal()
                return@post
            }
            attachOrUpdateInternal()
        }
    }

    fun setTemporarilyHidden(hidden: Boolean) {
        if (isTemporarilyHidden == hidden) return
        isTemporarilyHidden = hidden
        refresh()
    }

    fun detach() {
        mainHandler.post { detachInternal() }
    }

    private fun detachInternal() {
        val v = rootView ?: return
        try {
            wm?.removeViewImmediate(v)
        } catch (_: Throwable) {
            try { wm?.removeView(v) } catch (_: Throwable) {}
        }
        rootView = null
        layoutParams = null
    }

    private fun attachOrUpdateInternal() {
        val manager = wm ?: return
        val dm = context.resources.displayMetrics
        val side = prefs.getString(PrefKeys.EDGE_HANDLE_SIDE, "right") ?: "right"
        val isRight = !side.equals("left", ignoreCase = true)
        val yFraction = prefs.getFloat(PrefKeys.EDGE_HANDLE_Y_FRACTION, 0.44f).coerceIn(0.14f, 0.84f)
        val sizeTier = prefs.getInt(PrefKeys.EDGE_HANDLE_SIZE, 1).coerceIn(0, 2)
        val alphaVal = prefs.getFloat(PrefKeys.EDGE_HANDLE_ALPHA, 0.58f).coerceIn(0.15f, 0.92f)

        val handleHeightDp = when (sizeTier) {
            0 -> 50
            2 -> 94
            else -> 72
        }
        val handleWidthDp = 18
        val touchWidthDp = 28

        val yPx = (dm.heightPixels * yFraction).toInt() - dp(handleHeightDp) / 2
        val gravity = Gravity.TOP or if (isRight) Gravity.END else Gravity.START

        val existing = rootView
        val existingLp = layoutParams
        if (existing != null && existingLp != null) {
            existingLp.gravity = gravity
            existingLp.y = yPx
            existingLp.width = dp(touchWidthDp)
            existingLp.height = dp(handleHeightDp + 12)
            existing.alpha = alphaVal
            updatePillDrawable(existing, isRight, handleWidthDp, handleHeightDp)
            try {
                manager.updateViewLayout(existing, existingLp)
            } catch (_: Throwable) {
                detachInternal()
                attachOrUpdateInternal()
            }
            return
        }

        val container = FrameLayout(context).apply {
            alpha = alphaVal
            contentDescription = "Mystx Edge OCR Handle"
        }

        val pill = View(context).apply {
            tag = "edge_pill"
        }
        val pillLp = FrameLayout.LayoutParams(dp(handleWidthDp), dp(handleHeightDp)).apply {
            this.gravity = (if (isRight) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
        }
        container.addView(pill, pillLp)
        updatePillDrawable(container, isRight, handleWidthDp, handleHeightDp)

        val lp = WindowManager.LayoutParams(
            dp(touchWidthDp),
            dp(handleHeightDp + 12),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            this.gravity = gravity
            x = 0
            y = yPx
        }

        var downRawY = 0f
        var startY = 0
        var moved = false
        val slop = dp(10)

        container.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawY = event.rawY
                    startY = lp.y
                    moved = false
                    v.animate().scaleX(1.18f).scaleY(1.06f).setDuration(90).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - downRawY
                    if (abs(dy) > slop) {
                        moved = true
                        val minY = (dm.heightPixels * 0.12f).toInt()
                        val maxY = (dm.heightPixels * 0.86f).toInt() - lp.height
                        lp.y = (startY + dy.toInt()).coerceIn(minY, maxY.coerceAtLeast(minY))
                        try { manager.updateViewLayout(v, lp) } catch (_: Throwable) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
                    if (moved) {
                        val newFrac = ((lp.y + lp.height / 2f) / dm.heightPixels.toFloat()).coerceIn(0.14f, 0.84f)
                        prefs.edit().putFloat(PrefKeys.EDGE_HANDLE_Y_FRACTION, newFrac).apply()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        onOpenOcr()
                    }
                    true
                }
                else -> false
            }
        }

        try {
            manager.addView(container, lp)
            rootView = container
            layoutParams = lp
        } catch (_: Throwable) {
            rootView = null
            layoutParams = null
        }
    }

    private fun updatePillDrawable(container: View, isRight: Boolean, widthDp: Int, heightDp: Int) {
        val pill = container.findViewWithTag<View>("edge_pill") ?: return
        val lp = pill.layoutParams as? FrameLayout.LayoutParams
        if (lp != null) {
            lp.width = dp(widthDp)
            lp.height = dp(heightDp)
            lp.gravity = (if (isRight) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
            pill.layoutParams = lp
        }
        val r = dp(10).toFloat()
        val radii = if (isRight) {
            floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
        } else {
            floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
        }
        pill.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.parseColor("#CC07242D"),
                Color.parseColor("#E6297E92"),
                Color.parseColor("#CC07242D")
            )
        ).apply {
            cornerRadii = radii
            setStroke(dp(1), Color.parseColor("#B380C6D0"))
        }
    }
}
