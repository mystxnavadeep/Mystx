package com.mystx.app.service

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class ScreenTextBlock(
    val text: String,
    val bounds: Rect
)

/**
 * Google Lens-style IN-PLACE Region-Select On-Screen Translator triggered by `~`.
 * - Accurate selection: only captures visible text blocks whose center OR >=55% area
 *   lies inside the user's 4-corner crop frame (never leaks off-screen scrolled captions!).
 * - IN-PLACE translation: renders each translated bubble directly over its exact original
 *   screen position (`bounds`) — NO giant full-screen popup that blocks touches or hides Close!
 * - Always-on-top `✕ Close` button, `Copy All`, and `Show Original` toggle so it can NEVER get stuck.
 */
class ScreenTranslateOverlay(
    private val context: Context,
    private val mainHandler: Handler
) {
    private val wm: WindowManager? =
        context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private var rootOverlay: View? = null
    private var onDismissedCallback: (() -> Unit)? = null

    fun getSavedLanguage(): String =
        prefs.getString(KEY_TARGET_LANG, "Tenglish") ?: "Tenglish"

    private fun saveLanguage(lang: String) {
        prefs.edit().putString(KEY_TARGET_LANG, lang).apply()
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show(
        blocks: List<ScreenTextBlock>,
        initialLangOverride: String? = null,
        onDismissed: (() -> Unit)? = null,
        onTranslateCropRequested: (
            cropRect: Rect,
            fallbackBlocks: List<ScreenTextBlock>,
            targetLang: String,
            onResult: (List<Pair<ScreenTextBlock, String>>) -> Unit
        ) -> Unit
    ) {
        mainHandler.post {
            dismiss()
            val manager = wm ?: run {
                onDismissed?.invoke()
                return@post
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) {
                onDismissed?.invoke()
                return@post
            }
            onDismissedCallback = onDismissed

            var activeLang = initialLangOverride ?: getSavedLanguage()
            if (initialLangOverride != null) saveLanguage(initialLangOverride)

            val root = FrameLayout(context)
            val dm = context.resources.displayMetrics
            val initialRect = RectF(
                dm.widthPixels * 0.08f,
                dm.heightPixels * 0.18f,
                dm.widthPixels * 0.92f,
                dm.heightPixels * 0.72f
            )

            // Layer 1: Google Lens dimmed canvas + 4-corner crop handles
            val cropView = LensCropView(context, initialRect, blocks)
            root.addView(
                cropView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )

            // Layer 2: In-Place Translated Bubbles Layer (positioned directly over original text!)
            val inPlaceLayer = FrameLayout(context)
            root.addView(
                inPlaceLayer,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )

            var lastTranslatedPairs: List<Pair<ScreenTextBlock, String>> = emptyList()
            var showingTranslations = false

            fun renderInPlaceTranslations(pairs: List<Pair<ScreenTextBlock, String>>) {
                inPlaceLayer.removeAllViews()
                val screenW = dm.widthPixels
                val safeTop = dp(122)
                val safeBottom = dm.heightPixels - dp(96)

                pairs.forEach { (block, translated) ->
                    val b = block.bounds
                    val clampedLeft = b.left.coerceIn(dp(8), (screenW - dp(96)).coerceAtLeast(dp(8)))
                    val clampedTop = b.top.coerceIn(safeTop, (safeBottom - dp(36)).coerceAtLeast(safeTop))
                    val availW = (screenW - clampedLeft - dp(8)).coerceAtLeast(dp(88))
                    val targetW = b.width().coerceIn(dp(96), availW)

                    val bubble = TextView(context).apply {
                        text = translated
                        setTextColor(Color.parseColor("#F8FAFC"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                        typeface = Typeface.DEFAULT_BOLD
                        background = pillBg("#F20B1220", 12, "#8034D399")
                        setPadding(dp(10), dp(6), dp(10), dp(6))
                        elevation = dp(6).toFloat()
                        setOnClickListener {
                            copyToClipboard(translated)
                            Toast.makeText(context, "Copied ✓", Toast.LENGTH_SHORT).show()
                        }
                    }

                    val lp = FrameLayout.LayoutParams(
                        targetW,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.START
                    ).apply {
                        leftMargin = clampedLeft
                        topMargin = clampedTop
                    }
                    inPlaceLayer.addView(bubble, lp)
                }
                showingTranslations = true
                inPlaceLayer.visibility = View.VISIBLE
            }

            // Layer 3 (ALWAYS ON TOP): Header + Language Chips + Close (✕)
            val topBar = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(42), dp(14), dp(8))
                elevation = dp(16).toFloat()
            }

            val titleRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titlePill = TextView(context).apply {
                text = "Mystx Lens Translate"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = Typeface.DEFAULT_BOLD
                background = pillBg("#E60B101B", 20, "#6634D399")
                setPadding(dp(14), dp(7), dp(14), dp(7))
            }
            titleRow.addView(titlePill)
            titleRow.addView(View(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            })
            titleRow.addView(
                TextView(context).apply {
                    text = "✕"
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = pillBg("#E6DC2626", 20, "#80FFFFFF")
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                    setOnClickListener { dismiss() }
                }
            )
            topBar.addView(titleRow)

            val langScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, dp(10), 0, 0)
            }
            val langRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val langButtons = HashMap<String, TextView>()

            fun refreshLangButtons() {
                langButtons.forEach { (lang, tv) ->
                    val selected = lang == activeLang
                    tv.background = pillBg(
                        if (selected) "#10B981" else "#E0141B29",
                        16,
                        if (selected) "#6EE7B7" else "#40FFFFFF"
                    )
                    tv.setTextColor(if (selected) Color.parseColor("#042F2E") else Color.WHITE)
                }
            }

            SUPPORTED_LANGUAGES.forEach { lang ->
                val btn = TextView(context).apply {
                    text = lang
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(6) }
                    setOnClickListener {
                        activeLang = lang
                        saveLanguage(lang)
                        refreshLangButtons()
                    }
                }
                langButtons[lang] = btn
                langRow.addView(btn)
            }
            refreshLangButtons()
            langScroll.addView(langRow)
            topBar.addView(langScroll)

            root.addView(
                topBar,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP
                )
            )

            // Layer 4 (ALWAYS ON TOP AT BOTTOM): Compact Action Pill Bar (NO giant blocking card!)
            val bottomBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(8), dp(14), dp(24))
                elevation = dp(16).toFloat()
            }

            val translateBtn = TextView(context).apply {
                text = "文A  Translate Area"
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#042F2E"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                background = pillBg("#10B981", 24, "#6EE7B7")
                setPadding(dp(16), dp(12), dp(16), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }

            val copyBtn = TextView(context).apply {
                text = "Copy"
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.DEFAULT_BOLD
                background = pillBg("#E6141B29", 24, "#40FFFFFF")
                setPadding(dp(15), dp(12), dp(15), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
            }

            val doneBtn = TextView(context).apply {
                text = "Close"
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.DEFAULT_BOLD
                background = pillBg("#E61E293B", 24, "#40FFFFFF")
                setPadding(dp(15), dp(12), dp(15), dp(12))
                setOnClickListener { dismiss() }
            }

            translateBtn.setOnClickListener {
                // If already showing translations, tapping toggles back to adjust crop box
                if (showingTranslations) {
                    inPlaceLayer.removeAllViews()
                    showingTranslations = false
                    translateBtn.text = "文A  Translate Area"
                    titlePill.text = "Mystx Lens Translate"
                    return@setOnClickListener
                }
                val cropRect = cropView.getCropRect()
                val fallbackBlocks = cropView.extractSelectedBlocks()
                translateBtn.isEnabled = false
                translateBtn.text = "Scanning OCR…"
                titlePill.text = "Reading text & translating to $activeLang…"

                onTranslateCropRequested(cropRect, fallbackBlocks, activeLang) { pairs ->
                    mainHandler.post {
                        if (rootOverlay !== root) return@post
                        translateBtn.isEnabled = true
                        if (pairs.isEmpty()) {
                            translateBtn.text = "文A  Translate Area"
                            titlePill.text = "Mystx Lens Translate"
                            Toast.makeText(context, "Translation failed — try again", Toast.LENGTH_SHORT).show()
                        } else {
                            lastTranslatedPairs = pairs
                            renderInPlaceTranslations(pairs)
                            translateBtn.text = "↺ Select Again"
                            titlePill.text = "Translated ($activeLang) · Tap text to copy"
                        }
                    }
                }
            }

            copyBtn.setOnClickListener {
                val textToCopy = if (showingTranslations && lastTranslatedPairs.isNotEmpty()) {
                    lastTranslatedPairs.joinToString("\n") { it.second }
                } else {
                    cropView.extractSelectedBlocks().joinToString("\n") { it.text }
                }
                if (textToCopy.isNotBlank()) {
                    copyToClipboard(textToCopy)
                    Toast.makeText(context, "Copied ✓", Toast.LENGTH_SHORT).show()
                    dismiss()
                } else {
                    Toast.makeText(context, "No text inside box", Toast.LENGTH_SHORT).show()
                }
            }

            bottomBar.addView(translateBtn)
            bottomBar.addView(copyBtn)
            bottomBar.addView(doneBtn)

            root.addView(
                bottomBar,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                )
            )

            // Guarantee controls are always on top of the in-place bubbles
            topBar.bringToFront()
            bottomBar.bringToFront()

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            )

            try {
                manager.addView(root, params)
                rootOverlay = root
            } catch (_: Exception) {
                rootOverlay = null
                val cb = onDismissedCallback
                onDismissedCallback = null
                cb?.invoke()
            }
        }
    }

    fun dismiss() {
        val cb = onDismissedCallback
        onDismissedCallback = null
        val v = rootOverlay
        rootOverlay = null
        if (v != null) {
            try {
                if (v.isAttachedToWindow) wm?.removeViewImmediate(v)
            } catch (_: Exception) {
                try { wm?.removeView(v) } catch (_: Exception) {}
            }
        }
        cb?.invoke()
    }

    private fun copyToClipboard(text: String) {
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Mystx Translation", text))
        } catch (_: Exception) {
        }
    }

    private fun pillBg(bgHex: String, radiusDp: Int, borderHex: String): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), Color.parseColor(borderHex))
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    /**
     * Accurate 4-corner resizable Lens Crop View:
     * Only selects blocks whose CENTER is inside the crop box OR >= 55% of their visible area
     * overlaps the crop box (completely prevents scrolled-off posts/captions from leaking in!).
     */
    private inner class LensCropView(
        ctx: Context,
        initialRect: RectF,
        private val blocks: List<ScreenTextBlock>
    ) : View(ctx) {

        private val crop = RectF(initialRect)
        private val minBoxPx = dp(80).toFloat()
        private val cornerLen = dp(26).toFloat()
        private val cornerRadius = dp(14).toFloat()
        private val touchSlop = dp(36).toFloat()

        private var dragMode = DragMode.NONE
        private var lastX = 0f
        private var lastY = 0f

        private val dimPaint = Paint().apply { color = Color.parseColor("#99000000") }
        private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#66FFFFFF")
            strokeWidth = dp(1).toFloat()
        }
        private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = dp(4).toFloat()
            strokeCap = Paint.Cap.ROUND
        }
        private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#3834D399")
        }

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }

        private fun isBlockInsideCrop(cropInt: Rect, b: Rect): Boolean {
            val interL = max(cropInt.left, b.left)
            val interT = max(cropInt.top, b.top)
            val interR = min(cropInt.right, b.right)
            val interB = min(cropInt.bottom, b.bottom)
            if (interR <= interL || interB <= interT) return false

            // 1. Center point of text block is strictly inside the crop box
            if (cropInt.contains(b.centerX(), b.centerY())) return true

            // 2. Or at least 55% of the block's area is inside the crop box
            val blockArea = max(1L, b.width().toLong() * b.height().toLong())
            val interArea = (interR - interL).toLong() * (interB - interT).toLong()
            return (interArea * 100L) >= (blockArea * 55L)
        }

        fun getCropRect(): Rect = Rect(
            crop.left.toInt(),
            crop.top.toInt(),
            crop.right.toInt(),
            crop.bottom.toInt()
        )

        fun extractSelectedBlocks(): List<ScreenTextBlock> {
            val cropInt = Rect(
                crop.left.toInt(),
                crop.top.toInt(),
                crop.right.toInt(),
                crop.bottom.toInt()
            )
            return blocks
                .filter { isBlockInsideCrop(cropInt, it.bounds) }
                .sortedWith(compareBy<ScreenTextBlock> { it.bounds.top / 24 }.thenBy { it.bounds.left })
                .distinctBy { it.text.trim() }
                .take(18)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            canvas.drawRoundRect(crop, cornerRadius, cornerRadius, clearPaint)

            val cropInt = Rect(crop.left.toInt(), crop.top.toInt(), crop.right.toInt(), crop.bottom.toInt())
            blocks.forEach { b ->
                if (isBlockInsideCrop(cropInt, b.bounds)) {
                    val clipped = RectF(
                        b.bounds.left.toFloat().coerceAtLeast(crop.left),
                        b.bounds.top.toFloat().coerceAtLeast(crop.top),
                        b.bounds.right.toFloat().coerceAtMost(crop.right),
                        b.bounds.bottom.toFloat().coerceAtMost(crop.bottom)
                    )
                    if (clipped.width() > 4f && clipped.height() > 4f) {
                        canvas.drawRoundRect(clipped, dp(6).toFloat(), dp(6).toFloat(), highlightPaint)
                    }
                }
            }

            canvas.drawRoundRect(crop, cornerRadius, cornerRadius, borderPaint)

            val l = crop.left
            val t = crop.top
            val r = crop.right
            val b = crop.bottom

            canvas.drawLine(l, t + cornerLen, l, t + cornerRadius / 2, handlePaint)
            canvas.drawLine(l + cornerRadius / 2, t, l + cornerLen, t, handlePaint)
            canvas.drawLine(r - cornerLen, t, r - cornerRadius / 2, t, handlePaint)
            canvas.drawLine(r, t + cornerRadius / 2, r, t + cornerLen, handlePaint)
            canvas.drawLine(l, b - cornerLen, l, b - cornerRadius / 2, handlePaint)
            canvas.drawLine(l + cornerRadius / 2, b, l + cornerLen, b, handlePaint)
            canvas.drawLine(r - cornerLen, b, r - cornerRadius / 2, b, handlePaint)
            canvas.drawLine(r, b - cornerRadius / 2, r, b - cornerLen, handlePaint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.x
            val y = event.y
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    dragMode = hitTest(x, y)
                    lastX = x
                    lastY = y
                    return dragMode != DragMode.NONE
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = x - lastX
                    val dy = y - lastY
                    val maxW = width.toFloat()
                    val maxH = height.toFloat()
                    when (dragMode) {
                        DragMode.TL -> {
                            crop.left = (crop.left + dx).coerceIn(dp(8).toFloat(), crop.right - minBoxPx)
                            crop.top = (crop.top + dy).coerceIn(dp(116).toFloat(), crop.bottom - minBoxPx)
                        }
                        DragMode.TR -> {
                            crop.right = (crop.right + dx).coerceIn(crop.left + minBoxPx, maxW - dp(8))
                            crop.top = (crop.top + dy).coerceIn(dp(116).toFloat(), crop.bottom - minBoxPx)
                        }
                        DragMode.BL -> {
                            crop.left = (crop.left + dx).coerceIn(dp(8).toFloat(), crop.right - minBoxPx)
                            crop.bottom = (crop.bottom + dy).coerceIn(crop.top + minBoxPx, maxH - dp(92))
                        }
                        DragMode.BR -> {
                            crop.right = (crop.right + dx).coerceIn(crop.left + minBoxPx, maxW - dp(8))
                            crop.bottom = (crop.bottom + dy).coerceIn(crop.top + minBoxPx, maxH - dp(92))
                        }
                        DragMode.MOVE -> {
                            val w = crop.width()
                            val h = crop.height()
                            val newL = (crop.left + dx).coerceIn(dp(8).toFloat(), maxW - w - dp(8))
                            val newT = (crop.top + dy).coerceIn(dp(116).toFloat(), maxH - h - dp(92))
                            crop.set(newL, newT, newL + w, newT + h)
                        }
                        DragMode.NONE -> return false
                    }
                    lastX = x
                    lastY = y
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragMode = DragMode.NONE
                    return true
                }
            }
            return false
        }

        private fun hitTest(x: Float, y: Float): DragMode {
            if (hypot(x - crop.left, y - crop.top) <= touchSlop) return DragMode.TL
            if (hypot(x - crop.right, y - crop.top) <= touchSlop) return DragMode.TR
            if (hypot(x - crop.left, y - crop.bottom) <= touchSlop) return DragMode.BL
            if (hypot(x - crop.right, y - crop.bottom) <= touchSlop) return DragMode.BR
            if (crop.contains(x, y)) return DragMode.MOVE
            return DragMode.NONE
        }
    }

    private enum class DragMode { NONE, TL, TR, BL, BR, MOVE }

    companion object {
        private const val PREFS_NAME = "mystx_lens_translate"
        private const val KEY_TARGET_LANG = "target_lang"

        val SUPPORTED_LANGUAGES = listOf(
            "Tenglish", "Hinglish", "Tanglish",
            "Telugu", "English", "Hindi", "Tamil",
            "Kannada", "Malayalam", "Marathi", "Bengali", "Gujarati", "Urdu"
        )
    }
}
