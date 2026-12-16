package com.mystx.app.service

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class ScreenTextWord(val text: String, val bounds: Rect)

data class ScreenTextBlock(
    val text: String,
    val bounds: Rect,
    val words: List<ScreenTextWord> = emptyList()
)

enum class LensMode(val badge: String, val actionLabel: String) {
    EXTRACT("▤ Extract", "▤  Extract Text"),
    TRANSLATE("文A Translate", "文A  Translate Area"),
    SOLVE("∑ Solve", "∑  Solve Selected"),
    SUMMARIZE("⚡ Summary", "⚡  Summarize Area"),
    REPLY("💬 Reply", "💬  Generate Replies"),
    QR_SCAN("⊞ Scan QR", "⊞  Scan QR / Links")
}

sealed class LensResult {
    data class Extraction(
        val blocks: List<ScreenTextBlock>,
        val text: String,
        val fromScreenText: Boolean = false
    ) : LensResult()
    data class InPlaceTranslations(val pairs: List<Pair<ScreenTextBlock, String>>) : LensResult()
    data class TextCard(val title: String, val body: String) : LensResult()
    data class ReplyOptions(val replies: List<String>) : LensResult()
    data class QrResults(val items: List<ScannedQrItem>) : LensResult()
    data class Error(val message: String) : LensResult()
}

/**
 * Mystx Super Lens (`~`) — 5-Mode Google Lens-style On-Screen Overlay:
 * - Translate (In-Place bubbles over exact screen bounds in 13 languages)
 * - Solve (Math / MCQ / Code Solver)
 * - Summarize (3 crisp bullets)
 * - Reply (3 tappable smart chat replies)
 * - Scan QR / Links (ML Kit QR scanner + URL extractor with 1-tap Open/Copy)
 *
 * Always keeps top red `✕` and bottom `Close` bar on top so it can NEVER freeze or trap touches.
 */
class ScreenTranslateOverlay(
    private val context: Context,
    private val mainHandler: Handler
) {
    private val wm: WindowManager? =
        context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private var rootOverlay: View? = null
    private var frozenPreview: ImageView? = null
    private var dismissCallback: (() -> Unit)? = null
    private var cancelActionCallback: (() -> Unit)? = null

    fun getSavedLanguage(): String =
        prefs.getString(KEY_TARGET_LANG, "Tenglish") ?: "Tenglish"

    private fun saveLanguage(lang: String) {
        prefs.edit().putString(KEY_TARGET_LANG, lang).apply()
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show(
        blocks: List<ScreenTextBlock>,
        screenshot: Bitmap? = null,
        sourceWidth: Int = context.resources.displayMetrics.widthPixels,
        sourceHeight: Int = context.resources.displayMetrics.heightPixels,
        initialLangOverride: String? = null,
        initialMode: LensMode = LensMode.TRANSLATE,
        onDismissed: (() -> Unit)? = null,
        onCancelAction: () -> Unit = {},
        onRunLensAction: (
            mode: LensMode,
            cropRect: Rect,
            fallbackBlocks: List<ScreenTextBlock>,
            targetLang: String,
            script: OcrScript,
            onResult: (LensResult) -> Unit
        ) -> Unit
    ) {
        check(Looper.myLooper() == mainHandler.looper) { "Lens must open on the main thread" }
        run showOverlay@ {
            dismiss()
            val manager = wm ?: run { onDismissed?.invoke(); return@showOverlay }

            dismissCallback = onDismissed
            cancelActionCallback = onCancelAction
            MystxLensOcrEngine.warmUp()
            var activeMode = initialMode
            var activeLang = initialLangOverride ?: getSavedLanguage()
            var activeScript = OcrScript.fromPreference(prefs.getString(KEY_OCR_SCRIPT, null))
            if (initialLangOverride != null) saveLanguage(initialLangOverride)

            val root = FrameLayout(context)
            val dm = android.util.DisplayMetrics().also {
                @Suppress("DEPRECATION")
                manager.defaultDisplay.getRealMetrics(it)
            }
            // The selected pixels stay stable while underlying applications animate or scroll.
            screenshot?.let { frozen ->
                val preview = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_XY
                    setImageBitmap(frozen)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                frozenPreview = preview
                root.addView(preview, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            val initialRect = RectF(
                dm.widthPixels * 0.08f,
                dm.heightPixels * 0.19f,
                dm.widthPixels * 0.92f,
                dm.heightPixels * 0.68f
            )

            // Layer 1: Google Lens 4-corner resizable crop box
            val cropView = LensCropView(context, initialRect, blocks, sourceWidth, sourceHeight)
            fun directExtract() = activeMode == LensMode.EXTRACT && (screenshot != null || blocks.isNotEmpty())
            cropView.setTextSelectionMode(directExtract())
            root.addView(
                cropView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )

            // Layer 2: In-Place Translated Bubbles Layer (for Translate mode)
            val inPlaceLayer = FrameLayout(context)
            root.addView(
                inPlaceLayer,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )

            // Layer 3: Compact Capped-Height Result Sheet (for Solve / Summary / Reply / QR — NEVER covers top ✕!)
            val resultSheetContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                background = pillBg("#F7FAF8F3", 18, "#B30F766E")
                setPadding(dp(14), dp(12), dp(14), dp(12))
                elevation = dp(12).toFloat()
            }
            val sheetLp = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                leftMargin = dp(14)
                rightMargin = dp(14)
                bottomMargin = dp(86)
            }
            root.addView(resultSheetContainer, sheetLp)

            var hasActiveResult = false
            var lastCopyText = ""
            var processing = false
            var requestSerial = 0L
            var copyButton: TextView? = null
            var actionsButton: TextView? = null
            lateinit var requestAction: (LensMode, Boolean) -> Unit
            var refreshViewport: () -> Unit = {}

            fun clearResults(clearCopy: Boolean = true) {
                inPlaceLayer.removeAllViews()
                resultSheetContainer.removeAllViews()
                resultSheetContainer.visibility = View.GONE
                hasActiveResult = false
                if (clearCopy) lastCopyText = ""
                actionsButton?.isEnabled = lastCopyText.isNotBlank() && !processing
            }

            fun renderInPlaceTranslations(pairs: List<Pair<ScreenTextBlock, String>>) {
                clearResults()
                val screenW = dm.widthPixels
                val safeTop = dp(158)
                val safeBottom = dm.heightPixels - dp(92)
                lastCopyText = pairs.joinToString("\n") { it.second }

                val minLeft = dp(8)
                val maxLeft = (screenW - dp(112)).coerceAtLeast(minLeft)
                val maxTop = (safeBottom - dp(36)).coerceAtLeast(safeTop)

                val placedBottoms = ArrayList<Pair<Int, Int>>() // (leftX, bottomY) to prevent overlap
                val minGapY = dp(34)

                pairs.forEachIndexed { idx, (block, translated) ->
                    if (translated.isBlank()) return@forEachIndexed
                    val b = cropView.mapBoundsToView(block.bounds)
                    val clampedLeft = if (maxLeft <= minLeft) minLeft else b.left.coerceIn(minLeft, maxLeft)
                    var clampedTop = if (maxTop <= safeTop) safeTop else b.top.coerceIn(safeTop, maxTop)
                    for ((prevX, prevBottom) in placedBottoms) {
                        if (kotlin.math.abs(prevX - clampedLeft) < dp(110) && clampedTop < prevBottom) {
                            clampedTop = prevBottom.coerceAtMost(maxTop)
                        }
                    }
                    placedBottoms.add(clampedLeft to (clampedTop + minGapY))

                    val availW = (screenW - clampedLeft - dp(8)).coerceAtLeast(dp(64))
                    val minW = dp(88).coerceAtMost(availW)
                    val targetW = b.width().coerceIn(minW, availW)

                    val bubble = TextView(context).apply {
                        text = translated
                        setTextColor(Color.parseColor("#1C1917"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                        typeface = Typeface.DEFAULT_BOLD
                        background = pillBg("#F5FAF8F3", 12, "#CC0F766E")
                        setPadding(dp(10), dp(6), dp(10), dp(6))
                        elevation = dp(6).toFloat()
                        alpha = 0f
                        setOnClickListener {
                            if (copyToClipboard(translated)) {
                                Toast.makeText(context, "Copied ✓", Toast.LENGTH_SHORT).show()
                            }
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
                    bubble.animate().alpha(1f).setStartDelay((idx * 18L).coerceAtMost(180L)).setDuration(140L).start()
                }
                hasActiveResult = true
            }

            fun renderCompactSheet(title: String, buildContent: (LinearLayout) -> Unit) {
                clearResults(clearCopy = false)
                val header = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, 0, 0, dp(8))
                }
                header.addView(
                    TextView(context).apply {
                        text = title
                        setTextColor(Color.parseColor("#0F766E"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                        typeface = Typeface.DEFAULT_BOLD
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                )
                if (lastCopyText.isNotBlank()) {
                    header.addView(
                        TextView(context).apply {
                            text = "Copy All"
                            setTextColor(Color.parseColor("#0F766E"))
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                            typeface = Typeface.DEFAULT_BOLD
                            background = pillBg("#E6F4F1", 10, "#4D0F766E")
                            setPadding(dp(10), dp(4), dp(10), dp(4))
                            setOnClickListener {
                                if (copyToClipboard(lastCopyText)) {
                                    Toast.makeText(context, "Copied ✓", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    )
                }
                header.addView(
                    TextView(context).apply {
                        text = "Hide"
                        setTextColor(Color.parseColor("#57534E"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = Typeface.DEFAULT_BOLD
                        setPadding(dp(12), dp(3), dp(4), dp(3))
                        setOnClickListener { clearResults() }
                    }
                )
                resultSheetContainer.addView(header)

                val maxSheetH = (dm.heightPixels * 0.36f).toInt()
                val scroll = ScrollView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                val innerCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                }
                buildContent(innerCol)
                scroll.addView(innerCol)
                resultSheetContainer.addView(scroll)

                // Strictly cap height so top bar & ✕ Close are NEVER covered!
                resultSheetContainer.post {
                    if (scroll.height > maxSheetH) {
                        scroll.layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            maxSheetH
                        )
                    }
                }
                resultSheetContainer.alpha = 0f
                resultSheetContainer.visibility = View.VISIBLE
                resultSheetContainer.animate().alpha(1f).setDuration(140L).start()
                hasActiveResult = true
            }

            // Layer 4 (ALWAYS ON TOP): Header + 5 Mode Tabs + Language Strip + Red ✕ Close
            val topBar = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(40), dp(14), dp(6))
                elevation = dp(18).toFloat()
            }

            val titleRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titlePill = TextView(context).apply {
                text = "Mystx Super Lens"
                setTextColor(Color.parseColor("#1C1917"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = Typeface.DEFAULT_BOLD
                background = pillBg("#F2FAF8F3", 20, "#990F766E")
                setPadding(dp(14), dp(7), dp(14), dp(7))
            }
            titleRow.addView(titlePill)
            titleRow.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
            val scriptButton = TextView(context).apply {
                text = if (activeScript == OcrScript.DEVANAGARI) "Read: Hindi" else "Read: Latin"
                contentDescription = "OCR reading script. Tap to switch Latin and Hindi."
                setTextColor(Color.parseColor("#0F766E"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.DEFAULT_BOLD
                background = pillBg("#F2FAF8F3", 16, "#990F766E")
                setPadding(dp(9), dp(10), dp(9), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
            }
            titleRow.addView(scriptButton)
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

            // 5-Mode Selector Strip (Translate · Solve · Summary · Reply · Scan QR)
            val modeScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, dp(8), 0, 0)
            }
            val modeRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val modeButtons = HashMap<LensMode, TextView>()

            // Language Selector Strip (shown in Translate & Reply modes)
            val langScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, dp(6), 0, 0)
            }
            val langRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val langButtons = HashMap<String, TextView>()

            val primaryBtn = TextView(context).apply {
                text = activeMode.actionLabel
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                background = pillBg("#0F766E", 24, "#99F6E4")
                setPadding(dp(16), dp(12), dp(16), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }

            fun setProcessing(value: Boolean) {
                processing = value
                cropView.isEnabled = !value
                scriptButton.isEnabled = !value
                modeButtons.values.forEach { it.isEnabled = !value }
                langButtons.values.forEach { it.isEnabled = !value }
                copyButton?.isEnabled = !value && (!directExtract() || lastCopyText.isNotBlank())
                actionsButton?.isEnabled = !value && lastCopyText.isNotBlank()
                primaryBtn.isEnabled = true
                primaryBtn.text = if (value) "Cancel" else if (directExtract()) {
                    if (cropView.hasRecognizedText()) "Select all" else "Scan screen"
                } else activeMode.actionLabel
            }

            scriptButton.setOnClickListener {
                activeScript = if (activeScript == OcrScript.LATIN) OcrScript.DEVANAGARI else OcrScript.LATIN
                prefs.edit().putString(KEY_OCR_SCRIPT, activeScript.preferenceValue).apply()
                scriptButton.text = if (activeScript == OcrScript.DEVANAGARI) "Read: Hindi" else "Read: Latin"
                clearResults()
                cropView.clearRecognizedBlocks()
                primaryBtn.text = activeMode.actionLabel
                titlePill.text = "Mystx Super Lens"
                if (directExtract()) requestAction(LensMode.EXTRACT, false)
            }

            cropView.onSelectionChanged = {
                if (directExtract()) {
                    lastCopyText = cropView.selectedText()
                    copyButton?.isEnabled = lastCopyText.isNotBlank() && !processing
                    actionsButton?.isEnabled = lastCopyText.isNotBlank() && !processing
                    titlePill.text = if (lastCopyText.isBlank()) "Tap or drag text" else "Text selected"
                    primaryBtn.text = "Select all"
                } else {
                    clearResults()
                    primaryBtn.text = activeMode.actionLabel
                    titlePill.text = "Mystx Super Lens"
                }
            }

            fun refreshModeUi() {
                modeButtons.forEach { (m, tv) ->
                    val sel = m == activeMode
                    tv.background = pillBg(
                        if (sel) "#0F766E" else "#F0FAF8F3",
                        16,
                        if (sel) "#0F766E" else "#590F766E"
                    )
                    tv.setTextColor(if (sel) Color.WHITE else Color.parseColor("#1C1917"))
                }
                langScroll.visibility = if (activeMode == LensMode.TRANSLATE || activeMode == LensMode.REPLY) {
                    View.VISIBLE
                } else View.GONE
                if (!hasActiveResult) {
                    primaryBtn.text = if (directExtract()) {
                        if (cropView.hasRecognizedText()) "Select all" else "Scan screen"
                    } else activeMode.actionLabel
                }
                copyButton?.isEnabled = !processing && (!directExtract() || lastCopyText.isNotBlank())
            }

            LensMode.entries.forEach { mode ->
                val btn = TextView(context).apply {
                    text = mode.badge
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(6) }
                    setOnClickListener {
                        if (activeMode != mode) {
                            activeMode = mode
                            clearResults()
                            cropView.setTextSelectionMode(directExtract())
                            cropView.clearRecognizedBlocks()
                            titlePill.text = "Mystx Super Lens"
                            refreshModeUi()
                            root.post { refreshViewport() }
                            if (directExtract()) requestAction(LensMode.EXTRACT, false)
                        }
                    }
                }
                modeButtons[mode] = btn
                modeRow.addView(btn)
            }
            modeScroll.addView(modeRow)
            topBar.addView(modeScroll)

            fun refreshLangButtons() {
                langButtons.forEach { (lang, tv) ->
                    val selected = lang == activeLang
                    tv.background = pillBg(
                        if (selected) "#0F766E" else "#EBFAF8F3",
                        14,
                        if (selected) "#0F766E" else "#4D0F766E"
                    )
                    tv.setTextColor(if (selected) Color.WHITE else Color.parseColor("#1C1917"))
                }
            }

            SUPPORTED_LANGUAGES.forEach { lang ->
                val btn = TextView(context).apply {
                    text = lang
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(5) }
                    setOnClickListener {
                        activeLang = lang
                        saveLanguage(lang)
                        clearResults()
                        primaryBtn.text = activeMode.actionLabel
                        titlePill.text = "Mystx Super Lens"
                        refreshLangButtons()
                    }
                }
                langButtons[lang] = btn
                langRow.addView(btn)
            }
            refreshLangButtons()
            langScroll.addView(langRow)
            topBar.addView(langScroll)
            refreshModeUi()

            root.addView(
                topBar,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP
                )
            )

            // Layer 5 (ALWAYS ON TOP AT BOTTOM): Primary Action + Copy + Close
            val bottomBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(8), dp(14), dp(22))
                elevation = dp(18).toFloat()
            }

            requestAction = { requestedMode, copyOnSuccess ->
                val fullScreen = directExtract() && requestedMode == LensMode.EXTRACT
                val cropRect = if (fullScreen) Rect(0, 0, sourceWidth, sourceHeight) else cropView.getCropRect()
                val fallback = if (fullScreen) blocks else cropView.extractSelectedBlocks()
                val request = ++requestSerial
                val requestedLanguage = activeLang
                clearResults()
                if (fullScreen) cropView.clearRecognizedBlocks()
                setProcessing(true)
                titlePill.text = if (fullScreen) "Scanning screen…" else requestedMode.badge + "…"

                onRunLensAction(requestedMode, cropRect, fallback, requestedLanguage, activeScript) { result ->
                    mainHandler.post {
                        if (rootOverlay !== root || request != requestSerial) return@post
                        try {
                        setProcessing(false)
                        when (result) {
                            is LensResult.Extraction -> {
                                cropView.showRecognizedBlocks(result.blocks)
                                if (fullScreen) {
                                    // Keep the screenshot visible instead of covering it with a result sheet.
                                    lastCopyText = ""
                                    copyButton?.isEnabled = false
                                    primaryBtn.text = "Select all"
                                    titlePill.text = if (result.fromScreenText) "Select app text" else "Tap or drag text"
                                } else {
                                lastCopyText = result.text
                                if (copyOnSuccess && copyToClipboard(result.text)) {
                                    Toast.makeText(context, "Copied ✓", Toast.LENGTH_SHORT).show()
                                    dismiss()
                                } else {
                                    val title = if (result.fromScreenText) "Available screen text · local" else "Extracted text · on device"
                                    renderCompactSheet(title) { col ->
                                        col.addView(TextView(context).apply {
                                            text = result.text
                                            setTextColor(Color.parseColor("#1C1917"))
                                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                                            setLineSpacing(dp(3).toFloat(), 1f)
                                        })
                                    }
                                    primaryBtn.text = "↺ Select Again"
                                    titlePill.text = "Text ready · Copy"
                                }
                                }
                            }
                            is LensResult.InPlaceTranslations -> {
                                if (result.pairs.size <= MAX_TRANSLATION_BUBBLES) {
                                    renderInPlaceTranslations(result.pairs)
                                } else {
                                    // Dense selections get a complete scrollable result.
                                    lastCopyText = result.pairs.joinToString("\n") { it.second }
                                    renderCompactSheet("Full translation · " + requestedLanguage) { col ->
                                        col.addView(TextView(context).apply {
                                            text = lastCopyText
                                            setTextColor(Color.parseColor("#1C1917"))
                                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                                        })
                                    }
                                }
                                primaryBtn.text = "↺ Select Again"
                                titlePill.text = "Translated ($activeLang) · Tap text to copy"
                            }
                            is LensResult.TextCard -> {
                                lastCopyText = result.body
                                renderCompactSheet(result.title) { col ->
                                    col.addView(
                                        TextView(context).apply {
                                            text = result.body
                                            setTextColor(Color.parseColor("#1C1917"))
                                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                                            setLineSpacing(dp(3).toFloat(), 1f)
                                        }
                                    )
                                }
                                primaryBtn.text = "↺ Select Again"
                                titlePill.text = result.title
                            }
                            is LensResult.ReplyOptions -> {
                                lastCopyText = result.replies.firstOrNull().orEmpty()
                                renderCompactSheet("Smart Replies ($activeLang) · Tap to Copy") { col ->
                                    result.replies.forEach { reply ->
                                        col.addView(
                                            TextView(context).apply {
                                                text = "💬  $reply"
                                                setTextColor(Color.parseColor("#1C1917"))
                                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                                                background = pillBg("#FFFFFF", 12, "#660F766E")
                                                setPadding(dp(12), dp(10), dp(12), dp(10))
                                                layoutParams = LinearLayout.LayoutParams(
                                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                                    ViewGroup.LayoutParams.WRAP_CONTENT
                                                ).apply { bottomMargin = dp(8) }
                                                setOnClickListener {
                                                    if (copyToClipboard(reply)) {
                                                        Toast.makeText(context, "Reply copied — paste in chat ✓", Toast.LENGTH_SHORT).show()
                                                        dismiss()
                                                    }
                                                }
                                            }
                                        )
                                    }
                                }
                                primaryBtn.text = "↺ Select Again"
                                titlePill.text = "Tap any reply to copy"
                            }
                            is LensResult.QrResults -> {
                                lastCopyText = result.items.firstOrNull()?.rawValue.orEmpty()
                                renderCompactSheet("Scanned QR / Links (${result.items.size})") { col ->
                                    result.items.forEach { qr ->
                                        val parsedUri = runCatching { Uri.parse(qr.rawValue) }.getOrNull()
                                        val isCleartextHttp = qr.rawValue.startsWith("http://", ignoreCase = true)
                                        val isUpi = qr.rawValue.startsWith("upi://", ignoreCase = true)
                                        val detailHint = when {
                                            isUpi -> parsedUri?.getQueryParameter("pa")?.let { "Payee: $it" } ?: "UPI Payment Intent"
                                            isCleartextHttp -> "Unencrypted http:// link (copy recommended)"
                                            qr.isUrl -> parsedUri?.host?.let { "Host: $it" } ?: qr.displayLabel
                                            else -> qr.displayLabel
                                        }

                                        val row = LinearLayout(context).apply {
                                            orientation = LinearLayout.VERTICAL
                                            background = pillBg("#FFFFFF", 12, "#660F766E")
                                            setPadding(dp(12), dp(10), dp(12), dp(10))
                                            layoutParams = LinearLayout.LayoutParams(
                                                ViewGroup.LayoutParams.MATCH_PARENT,
                                                ViewGroup.LayoutParams.WRAP_CONTENT
                                            ).apply { bottomMargin = dp(8) }
                                        }
                                        row.addView(
                                            TextView(context).apply {
                                                text = "${qr.displayLabel} · $detailHint"
                                                setTextColor(if (isCleartextHttp) Color.parseColor("#B45309") else Color.parseColor("#0F766E"))
                                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                                                typeface = Typeface.DEFAULT_BOLD
                                            }
                                        )
                                        row.addView(
                                            TextView(context).apply {
                                                text = qr.rawValue
                                                setTextColor(Color.parseColor("#1C1917"))
                                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                                            }
                                        )
                                        val actions = LinearLayout(context).apply {
                                            orientation = LinearLayout.HORIZONTAL
                                            setPadding(0, dp(8), 0, 0)
                                        }
                                        actions.addView(
                                            TextView(context).apply {
                                                text = "Copy"
                                                setTextColor(Color.parseColor("#1C1917"))
                                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                                                typeface = Typeface.DEFAULT_BOLD
                                                background = pillBg("#F2EFE9", 10, "#4D0F766E")
                                                setPadding(dp(12), dp(6), dp(12), dp(6))
                                                setOnClickListener {
                                                    if (copyToClipboard(qr.rawValue)) {
                                                        Toast.makeText(context, "Copied ✓", Toast.LENGTH_SHORT).show()
                                                        dismiss()
                                                    }
                                                }
                                            }
                                        )
                                        if (qr.isUrl && !isCleartextHttp) {
                                            actions.addView(
                                                TextView(context).apply {
                                                    text = if (isUpi) "Open UPI App" else "Open Link"
                                                    setTextColor(Color.WHITE)
                                                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                                                    typeface = Typeface.DEFAULT_BOLD
                                                    background = pillBg("#0F766E", 10, "#80FFFFFF")
                                                    setPadding(dp(12), dp(6), dp(12), dp(6))
                                                    layoutParams = LinearLayout.LayoutParams(
                                                        ViewGroup.LayoutParams.WRAP_CONTENT,
                                                        ViewGroup.LayoutParams.WRAP_CONTENT
                                                    ).apply { marginStart = dp(8) }
                                                    setOnClickListener {
                                                        try {
                                                            val i = Intent(Intent.ACTION_VIEW, Uri.parse(qr.rawValue)).apply {
                                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                            }
                                                            context.startActivity(i)
                                                            dismiss()
                                                        } catch (_: Exception) {
                                                            Toast.makeText(context, "No app available to open link", Toast.LENGTH_SHORT).show()
                                                        }
                                                    }
                                                }
                                            )
                                        }
                                        row.addView(actions)
                                        col.addView(row)
                                    }
                                }
                                primaryBtn.text = "↺ Scan Again"
                                titlePill.text = "QR / Link Found"
                            }
                            is LensResult.Error -> {
                                primaryBtn.text = if (fullScreen) "Scan screen" else activeMode.actionLabel
                                titlePill.text = if (fullScreen) "Scan failed · Retry" else "Mystx Super Lens"
                                Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                            }
                        }
                        actionsButton?.isEnabled = lastCopyText.isNotBlank() && !processing
                        } catch (_: Throwable) {
                            setProcessing(false)
                            primaryBtn.text = activeMode.actionLabel
                            titlePill.text = "Mystx Super Lens"
                            Toast.makeText(context, "Could not render selection — try a smaller area", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }

            primaryBtn.setOnClickListener {
                if (processing) {
                    ++requestSerial
                    onCancelAction()
                    setProcessing(false)
                    titlePill.text = "Cancelled · selection kept"
                } else if (directExtract() && cropView.hasRecognizedText()) {
                    cropView.selectAllText()
                } else if (hasActiveResult) {
                    clearResults()
                    primaryBtn.text = activeMode.actionLabel
                    titlePill.text = "Mystx Super Lens"
                } else {
                    requestAction(activeMode, false)
                }
            }

            val copyBtn = TextView(context).apply {
                text = "Copy"
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#1C1917"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.DEFAULT_BOLD
                background = pillBg("#F2FAF8F3", 24, "#800F766E")
                setPadding(dp(15), dp(12), dp(15), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    if (lastCopyText.isNotBlank()) {
                        if (copyToClipboard(lastCopyText)) {
                            Toast.makeText(context, "Copied ✓", Toast.LENGTH_SHORT).show()
                            dismiss()
                        }
                    } else if (!directExtract()) {
                        // Crop modes can still run a local copy of the selected area.
                        requestAction(LensMode.EXTRACT, true)
                    }
                }
            }
            copyButton = copyBtn
            copyBtn.isEnabled = !directExtract()

            val smartBtn = TextView(context).apply {
                text = "Actions"
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#0F766E"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                background = pillBg("#F2FAF8F3", 24, "#800F766E")
                setPadding(dp(9), dp(12), dp(9), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                isEnabled = false
                setOnClickListener {
                    val selection = lastCopyText
                    if (selection.isBlank() || processing) return@setOnClickListener
                    if (selection.length > 16_000) {
                        Toast.makeText(context, "Select up to 16,000 characters for smart actions.", Toast.LENGTH_LONG).show()
                        return@setOnClickListener
                    }
                    try {
                        val intent = com.mystx.app.ui.processtext.SmartTextActionsActivity.createIntent(context, selection)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                        dismiss()
                    } catch (_: Exception) {
                        Toast.makeText(context, "Could not open smart actions.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            actionsButton = smartBtn

            val closeBtn = TextView(context).apply {
                text = "Close"
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#57534E"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.DEFAULT_BOLD
                background = pillBg("#F2EFE9", 24, "#6657534E")
                setPadding(dp(15), dp(12), dp(15), dp(12))
                setOnClickListener { dismiss() }
            }

            bottomBar.addView(primaryBtn)
            bottomBar.addView(copyBtn)
            bottomBar.addView(smartBtn)
            bottomBar.addView(closeBtn)

            root.addView(
                bottomBar,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                )
            )

            topBar.bringToFront()
            bottomBar.bringToFront()

            // Fit the whole captured screen between controls in Extract mode. The image
            // and touch/highlight layer always share the identical viewport, so even
            // text at the original screen edges remains reachable and correctly mapped.
            refreshViewport = viewport@{
                if (rootOverlay !== root || root.width <= 0 || root.height <= 0) return@viewport
                val direct = directExtract() && screenshot != null
                val top = if (direct) topBar.bottom.coerceIn(0, root.height) else 0
                val bottom = if (direct) bottomBar.top.coerceIn(top, root.height) else root.height
                if (bottom <= top || sourceWidth <= 0 || sourceHeight <= 0) return@viewport
                val scale = min(root.width.toFloat() / sourceWidth, (bottom - top).toFloat() / sourceHeight)
                val targetW = if (direct) (sourceWidth * scale).toInt().coerceAtLeast(1) else root.width
                val targetH = if (direct) (sourceHeight * scale).toInt().coerceAtLeast(1) else root.height
                val x = (root.width - targetW) / 2
                val y = top + (bottom - top - targetH) / 2
                listOfNotNull(frozenPreview, cropView).forEach { child ->
                    val old = child.layoutParams as FrameLayout.LayoutParams
                    if (old.width != targetW || old.height != targetH || old.leftMargin != x || old.topMargin != y) {
                        child.layoutParams = FrameLayout.LayoutParams(targetW, targetH, Gravity.TOP or Gravity.LEFT).apply {
                            leftMargin = x
                            topMargin = y
                        }
                    }
                }
                root.setBackgroundColor(if (direct) Color.BLACK else Color.TRANSPARENT)
            }
            root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> refreshViewport() }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_SECURE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            try {
                manager.addView(root, params)
                rootOverlay = root
                root.post {
                    refreshViewport()
                    if (rootOverlay === root && directExtract() && !processing && !cropView.hasRecognizedText()) {
                        requestAction(LensMode.EXTRACT, false)
                    }
                }
            } catch (_: Exception) {
                frozenPreview?.setImageDrawable(null)
                frozenPreview = null
                rootOverlay = null
                val callback = dismissCallback
                dismissCallback = null
                cancelActionCallback = null
                callback?.invoke()
            }
        }
    }

    fun dismiss() {
        cancelActionCallback?.invoke()
        cancelActionCallback = null
        // The source owner may recycle after this returns, even if removal is asynchronous.
        frozenPreview?.setImageDrawable(null)
        frozenPreview = null
        val cb = dismissCallback
        dismissCallback = null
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

    private fun copyToClipboard(text: String): Boolean {
        return try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: throw IllegalStateException("Clipboard unavailable")
            cm.setPrimaryClip(ClipData.newPlainText("Mystx Lens", text))
            true
        } catch (_: Exception) {
            Toast.makeText(context, "Could not copy this text. Keep the result and try a smaller selection.", Toast.LENGTH_LONG).show()
            false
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

    private inner class LensCropView(
        ctx: Context,
        initialRect: RectF,
        private val blocks: List<ScreenTextBlock>,
        private val sourceWidth: Int,
        private val sourceHeight: Int
    ) : View(ctx) {

        private val crop = RectF(initialRect)
        private var displayedBlocks = blocks
        private var textSelectionMode = false
        private val textSelection = LensTextSelection()
        private var selectingText = false
        private val availableTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#7034D399")
            style = Paint.Style.STROKE
            strokeWidth = dp(1).coerceAtLeast(1).toFloat()
        }
        private val selectedTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#8059A5FF")
        }

        fun setTextSelectionMode(enabled: Boolean) {
            textSelectionMode = enabled
            textSelection.clear()
            selectingText = false
            invalidate()
        }

        fun hasRecognizedText() = textSelection.hasText
        fun selectedText() = textSelection.selectedText()
        fun selectAllText() {
            textSelection.selectAll()
            onSelectionChanged?.invoke()
            invalidate()
        }

        var onSelectionChanged: (() -> Unit)? = null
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

        fun getCropRect(): Rect {
            val sx = sourceWidth.coerceAtLeast(1).toFloat() / width.coerceAtLeast(1)
            val sy = sourceHeight.coerceAtLeast(1).toFloat() / height.coerceAtLeast(1)
            return Rect(
                kotlin.math.floor(crop.left * sx).toInt().coerceIn(0, sourceWidth),
                kotlin.math.floor(crop.top * sy).toInt().coerceIn(0, sourceHeight),
                kotlin.math.ceil(crop.right * sx).toInt().coerceIn(0, sourceWidth),
                kotlin.math.ceil(crop.bottom * sy).toInt().coerceIn(0, sourceHeight)
            )
        }

        fun mapBoundsToView(bounds: Rect): Rect {
            val sx = width.toFloat() / sourceWidth.coerceAtLeast(1)
            val sy = height.toFloat() / sourceHeight.coerceAtLeast(1)
            return Rect(
                kotlin.math.floor(bounds.left * sx).toInt(),
                kotlin.math.floor(bounds.top * sy).toInt(),
                kotlin.math.ceil(bounds.right * sx).toInt(),
                kotlin.math.ceil(bounds.bottom * sy).toInt()
            )
        }

        fun showRecognizedBlocks(result: List<ScreenTextBlock>) {
            displayedBlocks = result
            if (textSelectionMode) textSelection.setBlocks(result)
            invalidate()
        }

        fun clearRecognizedBlocks() {
            displayedBlocks = blocks
            textSelection.clear()
            selectingText = false
            invalidate()
        }

        private fun isBlockInsideCrop(cropInt: Rect, b: Rect): Boolean {
            val interL = max(cropInt.left, b.left)
            val interT = max(cropInt.top, b.top)
            val interR = min(cropInt.right, b.right)
            val interB = min(cropInt.bottom, b.bottom)
            if (interR <= interL || interB <= interT) return false
            if (cropInt.contains(b.centerX(), b.centerY())) return true
            val blockArea = max(1L, b.width().toLong() * b.height().toLong())
            val interArea = (interR - interL).toLong() * (interB - interT).toLong()
            return (interArea * 100L) >= (blockArea * 55L)
        }

        fun extractSelectedBlocks(): List<ScreenTextBlock> {
            val cropInt = getCropRect()
            return blocks
                .filter { isBlockInsideCrop(cropInt, it.bounds) }
                .sortedWith(compareBy<ScreenTextBlock> { it.bounds.top / 24 }.thenBy { it.bounds.left })
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (textSelectionMode) {
                textSelection.units.forEachIndexed { index, unit ->
                    val rect = RectF(mapBoundsToView(unit.bounds))
                    canvas.drawRoundRect(rect, dp(3).toFloat(), dp(3).toFloat(),
                        if (textSelection.isSelected(index)) selectedTextPaint else availableTextPaint)
                }
                return
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            canvas.drawRoundRect(crop, cornerRadius, cornerRadius, clearPaint)

            val cropInt = getCropRect()
            displayedBlocks.forEach { b ->
                if (isBlockInsideCrop(cropInt, b.bounds)) {
                    val viewBounds = mapBoundsToView(b.bounds)
                    val clipped = RectF(
                        viewBounds.left.toFloat().coerceAtLeast(crop.left),
                        viewBounds.top.toFloat().coerceAtLeast(crop.top),
                        viewBounds.right.toFloat().coerceAtMost(crop.right),
                        viewBounds.bottom.toFloat().coerceAtMost(crop.bottom)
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
            if (!isEnabled) return true
            val x = event.x
            val y = event.y
            if (textSelectionMode) {
                val sx = sourceWidth.toFloat() / width.coerceAtLeast(1)
                val sy = sourceHeight.toFloat() / height.coerceAtLeast(1)
                val hit = textSelection.hit(x * sx, y * sy, dp(18) * max(sx, sy))
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        selectingText = hit != null
                        if (hit != null) textSelection.begin(hit) else textSelection.clearSelection()
                        onSelectionChanged?.invoke()
                        invalidate()
                    }
                    MotionEvent.ACTION_MOVE -> if (selectingText && hit != null) {
                        textSelection.extend(hit)
                        onSelectionChanged?.invoke()
                        invalidate()
                    }
                    MotionEvent.ACTION_UP -> {
                        if (selectingText && hit != null) {
                            textSelection.extend(hit)
                            onSelectionChanged?.invoke()
                            invalidate()
                        }
                        selectingText = false
                        performClick()
                    }
                    MotionEvent.ACTION_CANCEL -> selectingText = false
                }
                return true
            }
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    dragMode = hitTest(x, y)
                    lastX = x
                    lastY = y
                    return dragMode != DragMode.NONE
                }
                MotionEvent.ACTION_MOVE -> {
                    try {
                        val dx = x - lastX
                        val dy = y - lastY
                        val maxW = width.toFloat().coerceAtLeast(minBoxPx + dp(16))
                        val maxH = height.toFloat().coerceAtLeast(minBoxPx + dp(250))
                        fun safeClamp(v: Float, lo: Float, hi: Float): Float =
                            if (hi <= lo) lo else v.coerceIn(lo, hi)

                        val minX = dp(8).toFloat()
                        val maxX = (maxW - dp(8)).coerceAtLeast(minX + minBoxPx)
                        val minY = dp(146).toFloat()
                        val maxY = (maxH - dp(92)).coerceAtLeast(minY + minBoxPx)

                        when (dragMode) {
                            DragMode.TL -> {
                                crop.left = safeClamp(crop.left + dx, minX, crop.right - minBoxPx)
                                crop.top = safeClamp(crop.top + dy, minY, crop.bottom - minBoxPx)
                            }
                            DragMode.TR -> {
                                crop.right = safeClamp(crop.right + dx, crop.left + minBoxPx, maxX)
                                crop.top = safeClamp(crop.top + dy, minY, crop.bottom - minBoxPx)
                            }
                            DragMode.BL -> {
                                crop.left = safeClamp(crop.left + dx, minX, crop.right - minBoxPx)
                                crop.bottom = safeClamp(crop.bottom + dy, crop.top + minBoxPx, maxY)
                            }
                            DragMode.BR -> {
                                crop.right = safeClamp(crop.right + dx, crop.left + minBoxPx, maxX)
                                crop.bottom = safeClamp(crop.bottom + dy, crop.top + minBoxPx, maxY)
                            }
                            DragMode.MOVE -> {
                                val w = crop.width().coerceAtMost(maxX - minX)
                                val h = crop.height().coerceAtMost(maxY - minY)
                                val newL = safeClamp(crop.left + dx, minX, maxX - w)
                                val newT = safeClamp(crop.top + dy, minY, maxY - h)
                                crop.set(newL, newT, newL + w, newT + h)
                            }
                            DragMode.NONE -> return false
                        }
                        lastX = x
                        lastY = y
                        displayedBlocks = blocks
                        onSelectionChanged?.invoke()
                        invalidate()
                        return true
                    } catch (_: Throwable) {
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragMode = DragMode.NONE
                    return true
                }
            }
            return false
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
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
        private const val KEY_OCR_SCRIPT = "ocr_script"
        private const val MAX_TRANSLATION_BUBBLES = 28

        val SUPPORTED_LANGUAGES = listOf(
            "Tenglish", "Hinglish", "Tanglish",
            "Telugu", "English", "Hindi", "Tamil",
            "Kannada", "Malayalam", "Marathi", "Bengali", "Gujarati", "Urdu"
        )
    }
}
