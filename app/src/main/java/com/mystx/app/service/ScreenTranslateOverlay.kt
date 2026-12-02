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
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.hypot

data class ScreenTextBlock(
    val text: String,
    val bounds: Rect
)

/**
 * Google Lens-style Region-Select On-Screen Translator triggered by typing `~`.
 * - Renders a full-screen dimmed overlay (`TYPE_ACCESSIBILITY_OVERLAY`, zero extra permissions)
 *   with a clear, resizable 4-corner-handle crop frame (`┌ ┐ └ ┘`) just like Google Lens.
 * - Highlights detected text blocks inside the selected region and translates ONLY the text
 *   inside the user's crop box into their chosen language (Telugu, Tenglish, English, Hindi, Tamil).
 */
class ScreenTranslateOverlay(
    private val context: Context,
    private val mainHandler: Handler
) {
    private val wm: WindowManager? =
        context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private var rootOverlay: View? = null
    private var resultCard: LinearLayout? = null
    private var resultTextView: TextView? = null
    private var translateBtn: TextView? = null

    fun getSavedLanguage(): String =
        prefs.getString(KEY_TARGET_LANG, "Tenglish") ?: "Tenglish"

    private fun saveLanguage(lang: String) {
        prefs.edit().putString(KEY_TARGET_LANG, lang).apply()
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show(
        blocks: List<ScreenTextBlock>,
        initialLangOverride: String? = null,
        onTranslateRequested: (selectedText: String, targetLang: String, onResult: (String) -> Unit) -> Unit
    ) {
        mainHandler.post {
            dismiss()
            val manager = wm ?: return@post
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) return@post

            var activeLang = initialLangOverride ?: getSavedLanguage()
            if (initialLangOverride != null) saveLanguage(initialLangOverride)

            val root = FrameLayout(context)
            val dm = context.resources.displayMetrics
            val initialRect = RectF(
                dm.widthPixels * 0.10f,
                dm.heightPixels * 0.22f,
                dm.widthPixels * 0.90f,
                dm.heightPixels * 0.56f
            )

            // 1. Google Lens-style dimmed canvas with clear cutout & 4 white corner crop handles
            val cropView = LensCropView(context, initialRect, blocks)
            root.addView(
                cropView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )

            // 2. Top Floating Bar: Title + Language Selector Chips + Close (✕)
            val topBar = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(42), dp(14), dp(8))
            }

            val titleRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(
                TextView(context).apply {
                    text = "Mystx Lens Translate"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = pillBg("#CC0B101B", 20, "#4D34D399")
                    setPadding(dp(14), dp(7), dp(14), dp(7))
                }
            )
            titleRow.addView(View(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            })
            titleRow.addView(
                TextView(context).apply {
                    text = "✕"
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = pillBg("#CC0B101B", 20, "#40FFFFFF")
                    layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
                    setOnClickListener { dismiss() }
                }
            )
            topBar.addView(titleRow)

            // Language picker strip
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
                        if (selected) "#10B981" else "#CC141B29",
                        16,
                        if (selected) "#34D399" else "#38FFFFFF"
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

            // 3. Bottom Area: Frosted Glass Translation Result Card + Action Pill Bar
            val bottomCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(8), dp(14), dp(26))
            }

            val resCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                background = pillBg("#F50B101B", 18, "#5534D399")
                setPadding(dp(14), dp(12), dp(14), dp(12))
                elevation = dp(10).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }
            val resHeader = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val resHeaderLabel = TextView(context).apply {
                text = "Translation"
                setTextColor(Color.parseColor("#34D399"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            resHeader.addView(resHeaderLabel)
            resHeader.addView(
                TextView(context).apply {
                    text = "Copy"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = pillBg("#2634D399", 12, "#5534D399")
                    setPadding(dp(10), dp(4), dp(10), dp(4))
                    setOnClickListener {
                        val txt = resultTextView?.text?.toString().orEmpty()
                        if (txt.isNotBlank()) {
                            copyToClipboard(txt)
                            Toast.makeText(context, "Translation copied ✓", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            )
            resCard.addView(resHeader)

            val resScroll = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            }
            val resText = TextView(context).apply {
                setTextColor(Color.parseColor("#F8FAFC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                setLineSpacing(dp(3).toFloat(), 1f)
            }
            resultTextView = resText
            resScroll.addView(resText)
            resCard.addView(resScroll)
            resultCard = resCard
            bottomCol.addView(resCard)

            // Action Buttons Row
            val actionRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }

            val tBtn = TextView(context).apply {
                text = "文A  Translate Selected Area"
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#042F2E"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                background = pillBg("#10B981", 24, "#6EE7B7")
                setPadding(dp(18), dp(12), dp(18), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener {
                    val selectedText = cropView.extractSelectedText()
                    if (selectedText.isBlank()) {
                        Toast.makeText(context, "Move box over text to translate", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    resHeaderLabel.text = "Translating to $activeLang…"
                    resultTextView?.text = "…"
                    resCard.visibility = View.VISIBLE
                    isEnabled = false
                    onTranslateRequested(selectedText, activeLang) { output ->
                        mainHandler.post {
                            if (rootOverlay !== root) return@post
                            resHeaderLabel.text = "Translated ($activeLang)"
                            resultTextView?.text = output
                            resCard.visibility = View.VISIBLE
                            isEnabled = true
                        }
                    }
                }
            }
            translateBtn = tBtn
            actionRow.addView(tBtn)

            actionRow.addView(
                TextView(context).apply {
                    text = "Copy"
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = pillBg("#E6141B29", 24, "#40FFFFFF")
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    setOnClickListener {
                        val selectedText = cropView.extractSelectedText()
                        if (selectedText.isNotBlank()) {
                            copyToClipboard(selectedText)
                            Toast.makeText(context, "Selected text copied ✓", Toast.LENGTH_SHORT).show()
                            dismiss()
                        } else {
                            Toast.makeText(context, "No text inside box", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            )
            bottomCol.addView(actionRow)

            root.addView(
                bottomCol,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                )
            )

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
            }
        }
    }

    fun dismiss() {
        val v = rootOverlay ?: return
        rootOverlay = null
        resultCard = null
        resultTextView = null
        translateBtn = null
        try {
            if (v.isAttachedToWindow) wm?.removeViewImmediate(v)
        } catch (_: Exception) {
            try { wm?.removeView(v) } catch (_: Exception) {}
        }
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
     * Custom Canvas view implementing the Google Lens 4-corner resizable crop frame
     * with live text-block highlighting inside the selection box.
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
        private val touchSlop = dp(34).toFloat()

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

        fun extractSelectedText(): String {
            val cropInt = Rect(
                crop.left.toInt(),
                crop.top.toInt(),
                crop.right.toInt(),
                crop.bottom.toInt()
            )
            return blocks
                .filter { Rect.intersects(cropInt, it.bounds) }
                .sortedWith(compareBy<ScreenTextBlock> { it.bounds.top / 24 }.thenBy { it.bounds.left })
                .map { it.text.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString("\n")
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            // 1. Dimmed screen backdrop
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            // 2. Clear cutout window
            canvas.drawRoundRect(crop, cornerRadius, cornerRadius, clearPaint)

            // 3. Highlight detected text blocks inside the selected region (Google Lens style)
            val cropInt = Rect(crop.left.toInt(), crop.top.toInt(), crop.right.toInt(), crop.bottom.toInt())
            blocks.forEach { b ->
                if (Rect.intersects(cropInt, b.bounds)) {
                    val clipped = RectF(
                        b.bounds.left.toFloat().coerceAtLeast(crop.left),
                        b.bounds.top.toFloat().coerceAtLeast(crop.top),
                        b.bounds.right.toFloat().coerceAtMost(crop.right),
                        b.bounds.bottom.toFloat().coerceAtMost(crop.bottom)
                    )
                    if (clipped.width() > 4f && clipped.height() > 4f) {
                        canvas.drawRoundRect(clipped, dp(4).toFloat(), dp(4).toFloat(), highlightPaint)
                    }
                }
            }

            // 4. Subtle outline + 4 bright Google Lens corner brackets (┌ ┐ └ ┘)
            canvas.drawRoundRect(crop, cornerRadius, cornerRadius, borderPaint)

            val l = crop.left
            val t = crop.top
            val r = crop.right
            val b = crop.bottom

            // Top-left
            canvas.drawLine(l, t + cornerLen, l, t + cornerRadius / 2, handlePaint)
            canvas.drawLine(l + cornerRadius / 2, t, l + cornerLen, t, handlePaint)
            // Top-right
            canvas.drawLine(r - cornerLen, t, r - cornerRadius / 2, t, handlePaint)
            canvas.drawLine(r, t + cornerRadius / 2, r, t + cornerLen, handlePaint)
            // Bottom-left
            canvas.drawLine(l, b - cornerLen, l, b - cornerRadius / 2, handlePaint)
            canvas.drawLine(l + cornerRadius / 2, b, l + cornerLen, b, handlePaint)
            // Bottom-right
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
                            crop.top = (crop.top + dy).coerceIn(dp(110).toFloat(), crop.bottom - minBoxPx)
                        }
                        DragMode.TR -> {
                            crop.right = (crop.right + dx).coerceIn(crop.left + minBoxPx, maxW - dp(8))
                            crop.top = (crop.top + dy).coerceIn(dp(110).toFloat(), crop.bottom - minBoxPx)
                        }
                        DragMode.BL -> {
                            crop.left = (crop.left + dx).coerceIn(dp(8).toFloat(), crop.right - minBoxPx)
                            crop.bottom = (crop.bottom + dy).coerceIn(crop.top + minBoxPx, maxH - dp(100))
                        }
                        DragMode.BR -> {
                            crop.right = (crop.right + dx).coerceIn(crop.left + minBoxPx, maxW - dp(8))
                            crop.bottom = (crop.bottom + dy).coerceIn(crop.top + minBoxPx, maxH - dp(100))
                        }
                        DragMode.MOVE -> {
                            val w = crop.width()
                            val h = crop.height()
                            val newL = (crop.left + dx).coerceIn(dp(8).toFloat(), maxW - w - dp(8))
                            val newT = (crop.top + dy).coerceIn(dp(110).toFloat(), maxH - h - dp(100))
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
