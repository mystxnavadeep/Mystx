package com.mystx.app.service.ocr

import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import com.mystx.app.R
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Optional OCR-only accessibility overlay. No capture, permissions, or access policy lives here.
 * The service supplies eligibility and removes the handle before capturing a screen.
 *
 * hide() revokes the last eligibility, so changing a preference cannot reshow the handle during
 * capture. Restore it with update(true) only after the service verifies the new screen/session.
 */
class OcrEdgeHandleController(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val onEnabledChanged: () -> Unit,
    private val onTap: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var eligible = false
    private var destroyed = false
    private var handle: FrameLayout? = null
    private var visualHandle: FrameLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var lastRendered: RenderState? = null
    private var dragging = false
    private var lastTapAt = -1_000L

    private data class SafeBounds(
        val leftInset: Int,
        val rightInset: Int,
        val top: Int,
        val bottom: Int
    )

    private data class RenderState(val settings: OcrEdgeSettings, val bounds: SafeBounds)

    private val refreshRunnable = Runnable { refresh() }
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == OcrEdgePreferences.KEY_ENABLED) {
            // Require fresh eligibility when re-enabled, even if the screen never changed.
            onMain { if (!destroyed) onEnabledChanged() }
        } else if (OcrEdgePreferences.isPreference(key)) {
            handler.removeCallbacks(refreshRunnable)
            handler.post(refreshRunnable)
        }
    }
    private val componentCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            onMain {
                dragging = false
                lastRendered = null
                refresh()
            }
        }

        override fun onLowMemory() = Unit
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        context.registerComponentCallbacks(componentCallbacks)
    }

    val isEnabled: Boolean
        get() = !destroyed && OcrEdgePreferences.read(prefs).enabled

    fun update(eligible: Boolean) {
        onMain {
            if (destroyed) return@onMain
            this.eligible = eligible
            refresh()
        }
    }

    fun hide() = update(false)

    fun destroy() {
        onMain {
            if (destroyed) return@onMain
            destroyed = true
            eligible = false
            prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
            context.unregisterComponentCallbacks(componentCallbacks)
            handler.removeCallbacksAndMessages(null)
            removeHandle()
        }
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else handler.post { action() }
    }

    private fun refresh() {
        if (destroyed) return
        val settings = OcrEdgePreferences.read(prefs)
        if (!eligible || !settings.enabled || !OcrShortcutBroker.supportsScreenText(Build.VERSION.SDK_INT)) {
            removeHandle()
            return
        }
        val manager = windowManager ?: return
        // Window-change events during dragging must not snap back to the last saved position.
        if (dragging && handle != null) return
        val bounds = safeBounds()
        val rendered = RenderState(settings, bounds)
        if (rendered == lastRendered && handle != null) return

        val height = dp(settings.heightDp).coerceAtMost((bounds.bottom - bounds.top).coerceAtLeast(1))
        val travel = (bounds.bottom - bounds.top - height).coerceAtLeast(0)
        val params = WindowManager.LayoutParams(
            dp(48),
            height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or (if (settings.side == OcrEdgeSide.LEFT) Gravity.LEFT else Gravity.RIGHT)
            x = if (settings.side == OcrEdgeSide.LEFT) bounds.leftInset else bounds.rightInset
            y = bounds.top + (travel * settings.verticalPosition).roundToInt()
            title = context.getString(R.string.ocr_edge_title)
            alpha = settings.opacity
        }

        val current = handle ?: createHandle()
        updateVisual(settings)
        try {
            if (handle == null) {
                manager.addView(current, params)
                handle = current
            } else {
                manager.updateViewLayout(current, params)
            }
            layoutParams = params
            lastRendered = rendered
        } catch (_: RuntimeException) {
            // A disconnect/lock/window-token change may race an eligibility update.
            removeHandle()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createHandle(): FrameLayout {
        val outer = FrameLayout(context).apply {
            contentDescription = context.getString(R.string.ocr_edge_content_description)
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setOnClickListener {
                val now = SystemClock.elapsedRealtime()
                if (eligible && !destroyed && now - lastTapAt >= 600L) {
                    lastTapAt = now
                    onTap()
                }
            }
        }
        val pill = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.rgb(15, 118, 110))
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_ocr_scan)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(3), dp(3), dp(3), dp(3))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        pill.addView(icon, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        outer.addView(pill)
        visualHandle = pill

        var downX = 0f
        var downY = 0f
        var initialWindowY = 0
        outer.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    initialWindowY = layoutParams?.y ?: 0
                    dragging = false
                    view.isPressed = true
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(event.rawX - downX) > touchSlop || abs(event.rawY - downY) > touchSlop) {
                        dragging = true
                        view.isPressed = false
                    }
                    if (dragging) {
                        val params = layoutParams
                        val attached = handle
                        if (params != null && attached != null) {
                            val bounds = safeBounds()
                            params.y = (initialWindowY + event.rawY - downY).roundToInt()
                                .coerceIn(bounds.top, (bounds.bottom - params.height).coerceAtLeast(bounds.top))
                            try {
                                windowManager?.updateViewLayout(attached, params)
                            } catch (_: RuntimeException) {
                                removeHandle()
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    view.isPressed = false
                    val wasDragging = dragging
                    dragging = false
                    if (wasDragging) saveDragPosition() else view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    val wasDragging = dragging
                    dragging = false
                    if (wasDragging) saveDragPosition()
                    true
                }
                else -> false
            }
        }
        return outer
    }

    private fun updateVisual(settings: OcrEdgeSettings) {
        visualHandle?.layoutParams = FrameLayout.LayoutParams(
            dp(24),
            FrameLayout.LayoutParams.MATCH_PARENT,
            if (settings.side == OcrEdgeSide.LEFT) Gravity.LEFT else Gravity.RIGHT
        ).apply {
            setMargins(dp(2), dp(4), dp(2), dp(4))
        }
    }

    private fun saveDragPosition() {
        val params = layoutParams ?: return
        val bounds = safeBounds()
        val travel = (bounds.bottom - bounds.top - params.height).coerceAtLeast(0)
        val position = if (travel == 0) 0.5f else (params.y - bounds.top).toFloat() / travel
        OcrEdgePreferences.saveVerticalPosition(prefs, position)
        lastRendered = null
        refresh()
    }

    private fun safeBounds(): SafeBounds {
        val fallbackHeight = context.resources.displayMetrics.heightPixels
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val metrics = windowManager?.currentWindowMetrics
                if (metrics != null) {
                    val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                    )
                    return SafeBounds(
                        leftInset = insets.left,
                        rightInset = insets.right,
                        top = insets.top + dp(8),
                        bottom = (metrics.bounds.height() - insets.bottom - dp(8))
                            .coerceAtLeast(insets.top + dp(9))
                    )
                }
            } catch (_: RuntimeException) {
                // Configuration changes can invalidate a WindowManager metrics snapshot.
            }
        }
        return SafeBounds(0, 0, dp(32), (fallbackHeight - dp(32)).coerceAtLeast(dp(33)))
    }

    private fun removeHandle() {
        dragging = false
        val old = handle
        handle = null
        visualHandle = null
        layoutParams = null
        lastRendered = null
        if (old != null) {
            try {
                windowManager?.removeViewImmediate(old)
            } catch (_: RuntimeException) {
                // Already detached by the system.
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).roundToInt()
}
