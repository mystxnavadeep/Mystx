package com.mystx.app.service

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import android.net.Uri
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
import kotlin.math.max
import kotlin.math.min

data class ScreenTextBlock(
    val text: String,
    val bounds: Rect
)

enum class LensMode(val badge: String, val actionLabel: String) {
    TRANSLATE("文A Translate", "文A  Translate Area"),
    SOLVE("∑ Solve", "∑  Solve Selected"),
    SUMMARIZE("⚡ Summary", "⚡  Summarize Area"),
    REPLY("💬 Reply", "💬  Generate Replies"),
    QR_SCAN("⊞ Scan QR", "⊞  Scan QR / Links"),
    OCR("OCR Copy", "Extract Text")
}

sealed class LensResult {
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
    private var dismissCallback: (() -> Unit)? = null

    fun getSavedLanguage(): String =
        prefs.getString(KEY_TARGET_LANG, "Tenglish") ?: "Tenglish"

    private fun saveLanguage(lang: String) {
        prefs.edit().putString(KEY_TARGET_LANG, lang).apply()
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show(
        blocks: List<ScreenTextBlock>,
        initialLangOverride: String? = null,
        initialMode: LensMode = LensMode.TRANSLATE,
        ocrOnly: Boolean = false,
        onDismissed: (() -> Unit)? = null,
        onRunLensAction: (
            mode: LensMode,
            cropRect: Rect,
            fallbackBlocks: List<ScreenTextBlock>,
            targetLang: String,
            script: LensOcrScript,
            onResult: (LensResult) -> Unit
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

            dismissCallback = onDismissed
            MystxLensOcrEngine.warmUp()
            var activeMode = initialMode
            var activeLang = initialLangOverride ?: getSavedLanguage()
            var activeScript = runCatching {
                LensOcrScript.valueOf(prefs.getString("ocr_script", "LATIN") ?: "LATIN")
            }.getOrDefault(LensOcrScript.LATIN)
            if (initialLangOverride != null) saveLanguage(initialLangOverride)

            val root = FrameLayout(context)
            val dm = context.resources.displayMetrics
            val initialRect = RectF(
                dm.widthPixels * 0.08f,
                dm.heightPixels * 0.19f,
                dm.widthPixels * 0.92f,
                dm.heightPixels * 0.68f
            )

            // Layer 1: Google Lens 4-corner resizable crop box
            val cropView = LensCropView(context, initialRect, blocks)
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

            fun clearResults() {
                inPlaceLayer.removeAllViews()
                resultSheetContainer.removeAllViews()
                resultSheetContainer.visibility = View.GONE
                hasActiveResult = false
                lastCopyText = ""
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

                pairs.take(28).forEachIndexed { idx, (block, translated) ->
                    if (translated.isBlank()) return@forEachIndexed
                    val b = block.bounds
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
                    bubble.animate().alpha(1f).setStartDelay((idx * 18L).coerceAtMost(180L)).setDuration(140L).start()
                }
                hasActiveResult = true
            }

            fun renderCompactSheet(title: String, buildContent: (LinearLayout) -> Unit) {
                clearResults()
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
                                copyToClipboard(lastCopyText)
                                Toast.makeText(context, "Copied ✓", Toast.LENGTH_SHORT).show()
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
                    primaryBtn.text = activeMode.actionLabel
                }
            }

            val scriptButton = TextView(context).apply {
                text = "OCR: ${activeScript.label}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#1C1917"))
                background = pillBg("#F0FAF8F3", 16, "#590F766E")
                setPadding(dp(12), dp(6), dp(12), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                setOnClickListener {
                    if (!primaryBtn.isEnabled) return@setOnClickListener
                    activeScript = if (activeScript == LensOcrScript.LATIN) LensOcrScript.DEVANAGARI else LensOcrScript.LATIN
                    text = "OCR: ${activeScript.label}"
                    prefs.edit().putString("ocr_script", activeScript.name).apply()
                    clearResults()
                    refreshModeUi()
                }
            }
            modeRow.addView(scriptButton)
            LensMode.entries.filter { !ocrOnly || it == LensMode.OCR }.forEach { mode ->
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
                        if (!primaryBtn.isEnabled) return@setOnClickListener
                        activeMode = mode
                        clearResults()
                        titlePill.text = "Mystx Super Lens"
                        refreshModeUi()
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
                        if (!primaryBtn.isEnabled) return@setOnClickListener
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

            primaryBtn.setOnClickListener {
                if (hasActiveResult) {
                    clearResults()
                    primaryBtn.text = activeMode.actionLabel
                    titlePill.text = "Mystx Super Lens"
                    return@setOnClickListener
                }
                val cropRect = cropView.getCropRect()
                val fallback = cropView.extractSelectedBlocks()
                primaryBtn.isEnabled = false
                primaryBtn.text = "Processing…"
                titlePill.text = "${activeMode.badge}…"

                onRunLensAction(activeMode, cropRect, fallback, activeLang, activeScript) { result ->
                    mainHandler.post {
                        if (rootOverlay !== root) return@post
                        primaryBtn.isEnabled = true
                        when (result) {
                            is LensResult.InPlaceTranslations -> {
                                renderInPlaceTranslations(result.pairs)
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
                                                    copyToClipboard(reply)
                                                    Toast.makeText(context, "Reply copied — paste in chat ✓", Toast.LENGTH_SHORT).show()
                                                    dismiss()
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
                                                    copyToClipboard(qr.rawValue)
                                                    Toast.makeText(context, "Copied ✓", Toast.LENGTH_SHORT).show()
                                                    dismiss()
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
                                                            if (i.resolveActivity(context.packageManager) != null &&
                                                                MystxPowerEngine.startActivitySafely(context, i)
                                                            ) {
                                                                dismiss()
                                                                return@setOnClickListener
                                                            }
                                                            Toast.makeText(context, "No app available to open link", Toast.LENGTH_SHORT).show()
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
                                primaryBtn.text = activeMode.actionLabel
                                titlePill.text = "Mystx Super Lens"
                                Toast.makeText(context, result.message, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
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
                    if (!primaryBtn.isEnabled) return@setOnClickListener
                    val txt = if (hasActiveResult && lastCopyText.isNotBlank()) {
                        lastCopyText
                    } else {
                        cropView.extractSelectedBlocks().joinToString("\n") { it.text }
                    }
                    if (txt.isNotBlank()) {
                        copyToClipboard(txt)
                        Toast.makeText(context, "Copied ✓", Toast.LENGTH_SHORT).show()
                        dismiss()
                    } else {
                        Toast.makeText(context, "No text inside box", Toast.LENGTH_SHORT).show()
                    }
                }
            }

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
                val cb = dismissCallback
                dismissCallback = null
                cb?.invoke()
            }
        }
    }

    fun dismiss() {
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

    private fun copyToClipboard(text: String) {
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Mystx Lens", text))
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

        fun getCropRect(): Rect = Rect(
            crop.left.toInt(),
            crop.top.toInt(),
            crop.right.toInt(),
            crop.bottom.toInt()
        )

        private fun isBlockInsideCrop(cropInt: Rect, b: Rect): Boolean {
            val interL = max(cropInt.left, b.left)
            val interT = max(cropInt.top, b.top)
            val interR = min(cropInt.right, b.right)
            val interB = min(cropInt.bottom, b.bottom)
            if (interR <= interL || interB <= interT) return false
            // Accessibility provides entire node strings, not cropped pixels. Only
            // include fully enclosed nodes to avoid copying text outside the selection.
            return cropInt.contains(b)
        }

        fun extractSelectedBlocks(): List<ScreenTextBlock> {
            val cropInt = getCropRect()
            return blocks
                .filter { isBlockInsideCrop(cropInt, it.bounds) }
                .sortedWith(compareBy<ScreenTextBlock> { it.bounds.top / 24 }.thenBy { it.bounds.left })
                .distinctBy { it.text.trim() to it.bounds }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            canvas.drawRoundRect(crop, cornerRadius, cornerRadius, clearPaint)

            val cropInt = getCropRect()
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
                            crop.top = (crop.top + dy).coerceIn(dp(146).toFloat(), crop.bottom - minBoxPx)
                        }
                        DragMode.TR -> {
                            crop.right = (crop.right + dx).coerceIn(crop.left + minBoxPx, maxW - dp(8))
                            crop.top = (crop.top + dy).coerceIn(dp(146).toFloat(), crop.bottom - minBoxPx)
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
                            val newT = (crop.top + dy).coerceIn(dp(146).toFloat(), maxH - h - dp(92))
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
