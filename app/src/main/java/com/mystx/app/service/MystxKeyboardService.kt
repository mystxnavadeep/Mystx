package com.mystx.app.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import com.mystx.app.MystxApp
import com.mystx.app.api.GeminiClient
import com.mystx.app.api.OpenAICompatibleClient
import com.mystx.app.manager.CommandManager
import com.mystx.app.manager.CommandStudioStore
import com.mystx.app.manager.KeyManager
import com.mystx.app.model.HistoryManager
import com.mystx.app.model.KeyboardStyle
import com.mystx.app.model.PrefKeys
import com.mystx.app.model.RichCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Mystx AI Keyboard (InputMethodService) — full-featured Android keyboard with:
 * - 6 familiar OEM skins (Pixel Dark/Light, Samsung One UI, HyperOS/Poco, Vivo Origin, Realme/OnePlus)
 * - Live `/command` autocomplete & auto-execution (works like Accessibility with ZERO BHIM/Paytm alerts)
 * - Real-time word suggestions & contraction autocorrect
 * - Built-in categorized Emoji picker with Recent history
 * - Built-in Clipboard manager with Pin, Delete, and 1-tap fresh Paste suggestion
 * - Floating key preview popup, top-row long-press digits (q-p -> 1-0), spacebar cursor swipe,
 *   auto-capitalization, double-space period, hold-to-delete Backspace, and dynamic Send/Search/Enter key.
 */
class MystxKeyboardService : InputMethodService() {

    private enum class PanelMode { KEYS, EMOJI, CLIPBOARD, AI_COMMANDS }
    private enum class KeyLayout { LETTERS, SYMBOLS_1, SYMBOLS_2 }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeJob: Job? = null

    private lateinit var keyManager: KeyManager
    private lateinit var commandManager: CommandManager
    private lateinit var studioStore: CommandStudioStore
    private lateinit var clipboardStore: KeyboardClipboardManager
    private lateinit var wordEngine: KeyboardWordEngine
    private val geminiClient = GeminiClient()
    private val openAIClient = OpenAICompatibleClient()

    private var rootLayout: LinearLayout? = null
    private var stripContainer: LinearLayout? = null
    private var toolbarActionsContainer: LinearLayout? = null
    private var bodyContainer: FrameLayout? = null

    private var previewPopup: PopupWindow? = null
    private var previewLabel: TextView? = null

    private var style: KeyboardStyle = KeyboardStyle.PIXEL_DARK
    private var panelMode: PanelMode = PanelMode.KEYS
    private var keyLayout: KeyLayout = KeyLayout.LETTERS
    private var selectedEmojiCategory: Int = 1 // Default to Smileys
    private var isShift = false
    private var isCapsLock = false
    private var lastShiftTapMs = 0L
    private var lastSpaceTapMs = 0L
    private var autoReturnToUserKeyboard = false
    private var transientStatus: String? = null
    private var cachedCommands: List<RichCommand> = emptyList()

    private val clearStatusRunnable = Runnable {
        transientStatus = null
        refreshSuggestionStrip()
    }

    private val repeatDeleteRunnable = object : Runnable {
        override fun run() {
            currentInputConnection?.deleteSurroundingText(1, 0)
            refreshSuggestionStrip()
            mainHandler.postDelayed(this, 60L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        keyManager = (applicationContext as? MystxApp)?.keyManager ?: KeyManager(applicationContext)
        commandManager = CommandManager(applicationContext)
        studioStore = CommandStudioStore(applicationContext, commandManager)
        clipboardStore = KeyboardClipboardManager(applicationContext).apply {
            onChanged = {
                mainHandler.post {
                    if (panelMode == PanelMode.CLIPBOARD) renderBody()
                    refreshSuggestionStrip()
                }
            }
            startListening()
        }
        wordEngine = KeyboardWordEngine(applicationContext).apply {
            onAsyncSuggestionsReady = { _, _ ->
                mainHandler.post { refreshSuggestionStrip() }
            }
        }
        reloadPrefsAndCommands()
    }

    override fun onDestroy() {
        dismissKeyPreview()
        mainHandler.removeCallbacks(repeatDeleteRunnable)
        mainHandler.removeCallbacks(clearStatusRunnable)
        clipboardStore.stopListening()
        wordEngine.close()
        activeJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun reloadPrefsAndCommands() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        style = KeyboardStyle.fromKey(prefs.getString(PrefKeys.KEYBOARD_STYLE, PrefKeys.DEFAULT_KEYBOARD_STYLE))
        autoReturnToUserKeyboard = prefs.getBoolean("ime_auto_return", false)
        cachedCommands = try {
            studioStore.getRichCommands().filter { it.enabled }
        } catch (_: Exception) {
            emptyList()
        }
    }

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(3), dp(4), dp(3), dp(8))
        }
        rootLayout = root

        // Top Bar: Dynamic Suggestion / Slash-Command / Paste Strip + Compact Quick-Action Icons
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(42)
            ).apply { bottomMargin = dp(4) }
            setPadding(dp(4), dp(2), dp(4), dp(2))
        }

        val stripScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        stripContainer = strip
        stripScroll.addView(strip)
        topBar.addView(stripScroll)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        toolbarActionsContainer = actions
        topBar.addView(actions)
        root.addView(topBar)

        // Main Keyboard / Emoji / Clipboard / AI Commands Body
        val body = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        bodyContainer = body
        root.addView(body)

        applyThemeAndRender()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        reloadPrefsAndCommands()
        clipboardStore.syncFromSystem(markFresh = false)
        panelMode = PanelMode.KEYS
        keyLayout = KeyLayout.LETTERS
        transientStatus = null
        updateAutoCapState()
        applyThemeAndRender()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        dismissKeyPreview()
        mainHandler.removeCallbacks(repeatDeleteRunnable)
        super.onFinishInputView(finishingInput)
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (panelMode == PanelMode.KEYS) {
            refreshSuggestionStrip()
        }
    }

    private fun applyThemeAndRender() {
        rootLayout?.setBackgroundColor(Color.parseColor(style.boardBg))
        renderToolbarActions()
        refreshSuggestionStrip()
        renderBody()
    }

    private fun renderToolbarActions() {
        val container = toolbarActionsContainer ?: return
        container.removeAllViews()

        val items = listOf(
            Triple("✨", panelMode == PanelMode.AI_COMMANDS) {
                panelMode = if (panelMode == PanelMode.AI_COMMANDS) PanelMode.KEYS else PanelMode.AI_COMMANDS
                applyThemeAndRender()
            },
            Triple("📋", panelMode == PanelMode.CLIPBOARD) {
                clipboardStore.syncFromSystem(markFresh = false)
                panelMode = if (panelMode == PanelMode.CLIPBOARD) PanelMode.KEYS else PanelMode.CLIPBOARD
                applyThemeAndRender()
            },
            Triple("🎨", false) {
                cycleKeyboardStyle()
            },
            Triple("🌐", false) {
                switchBackToUserKeyboard()
            }
        )

        items.forEach { (icon, active, onClick) ->
            val btn = TextView(this).apply {
                text = icon
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                background = roundedBg(
                    bgHex = if (active) style.enterBg else style.chipBg,
                    radiusDp = 10,
                    borderHex = if (active) style.enterBg else style.chipBorder
                )
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(32)).apply {
                    marginStart = dp(4)
                }
                setOnClickListener {
                    performTapHaptic(it)
                    onClick()
                }
            }
            container.addView(btn)
        }
    }

    private fun cycleKeyboardStyle() {
        val styles = KeyboardStyle.entries
        val next = styles[(styles.indexOf(style) + 1) % styles.size]
        style = next
        getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit()
            .putString(PrefKeys.KEYBOARD_STYLE, next.key)
            .apply()
        showTransientStatus("Style: ${next.label}", 1600L)
        applyThemeAndRender()
    }

    private fun showTransientStatus(message: String, durationMs: Long = 2400L) {
        transientStatus = message
        mainHandler.removeCallbacks(clearStatusRunnable)
        refreshSuggestionStrip()
        if (durationMs > 0L) {
            mainHandler.postDelayed(clearStatusRunnable, durationMs)
        }
    }

    // -------------------------------------------------------------------------
    // Top Suggestion / Slash-Command / Fresh-Paste Strip
    // -------------------------------------------------------------------------

    private fun extractActiveToken(): String {
        val before = currentInputConnection?.getTextBeforeCursor(80, 0)?.toString().orEmpty()
        if (before.isEmpty() || before.last().isWhitespace()) return ""
        val lastSpaceIdx = before.indexOfLast { it.isWhitespace() }
        return if (lastSpaceIdx >= 0) before.substring(lastSpaceIdx + 1) else before
    }

    private fun refreshSuggestionStrip() {
        val container = stripContainer ?: return
        container.removeAllViews()

        // 1. Transient status (e.g. "Running /heng...", "Done /heng ✓")
        val status = transientStatus
        if (!status.isNullOrBlank()) {
            container.addView(
                TextView(this).apply {
                    text = status
                    setTextColor(Color.parseColor(style.accentHex))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                }
            )
            return
        }

        val token = extractActiveToken()

        // 2. Live Slash-Command Autocomplete (e.g., user typed "/", "/h", "/hen", "/heng")
        if (token.startsWith("/")) {
            val matches = cachedCommands.filter {
                it.trigger.startsWith(token, ignoreCase = true) ||
                    (token.length > 1 && it.name.contains(token.removePrefix("/"), ignoreCase = true))
            }.take(6)

            if (matches.isNotEmpty()) {
                matches.forEachIndexed { idx, cmd ->
                    val isExact = cmd.trigger.equals(token, ignoreCase = true)
                    val chip = TextView(this).apply {
                        text = if (isExact) "▶ ${cmd.trigger}" else "⚡ ${cmd.trigger} · ${cmd.name}"
                        setTextColor(Color.parseColor(if (isExact || idx == 0) style.enterFg else style.keyFg))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        typeface = Typeface.DEFAULT_BOLD
                        background = roundedBg(
                            bgHex = if (isExact || idx == 0) style.enterBg else style.chipBg,
                            radiusDp = 12,
                            borderHex = if (isExact || idx == 0) style.enterBg else style.chipBorder
                        )
                        setPadding(dp(11), dp(6), dp(11), dp(6))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = dp(6) }
                        setOnClickListener {
                            performTapHaptic(it)
                            runCommandOnCurrentInput(cmd, partialTokenToStrip = token)
                        }
                    }
                    container.addView(chip)
                }
                return
            }
        }

        // 3. Real-time Word Suggestions & Contraction Autocorrect
        if (token.isNotEmpty() && token.all { it.isLetter() || it == '\'' }) {
            val suggestions = wordEngine.suggest(token, limit = 3)
            if (suggestions.isNotEmpty()) {
                suggestions.forEachIndexed { index, word ->
                    if (index > 0) {
                        container.addView(
                            View(this).apply {
                                setBackgroundColor(Color.parseColor(style.chipBorder))
                                layoutParams = LinearLayout.LayoutParams(dp(1), dp(18)).apply {
                                    marginStart = dp(2)
                                    marginEnd = dp(2)
                                }
                            }
                        )
                    }
                    val pill = TextView(this).apply {
                        text = word
                        setTextColor(Color.parseColor(if (index == 0) style.accentHex else style.keyFg))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        typeface = if (index == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                        setPadding(dp(12), dp(6), dp(12), dp(6))
                        setOnClickListener {
                            performTapHaptic(it)
                            applyWordSuggestion(token, word)
                        }
                    }
                    container.addView(pill)
                }
                return
            }
        }

        // 4. Fresh Clipboard 1-Tap Paste Suggestion (when idle)
        val freshClip = clipboardStore.getFreshPasteSuggestion()
        if (freshClip != null) {
            val preview = freshClip.text.replace("\n", " ").take(26) +
                if (freshClip.text.length > 26) "…" else ""
            container.addView(
                TextView(this).apply {
                    text = "📋 $preview"
                    setTextColor(Color.parseColor(style.keyFg))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    background = roundedBg(style.chipBg, 14, style.chipBorder)
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(6) }
                    setOnClickListener {
                        performTapHaptic(it)
                        currentInputConnection?.commitText(freshClip.text, 1)
                        refreshSuggestionStrip()
                    }
                }
            )
            return
        }

        // 5. Idle Quick AI Command Chips (top 3 enabled commands)
        val quickCmds = cachedCommands.take(4)
        if (quickCmds.isNotEmpty()) {
            quickCmds.forEach { cmd ->
                container.addView(
                    TextView(this).apply {
                        text = cmd.trigger
                        setTextColor(Color.parseColor(style.keyFg))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                        background = roundedBg(style.chipBg, 12, style.chipBorder)
                        setPadding(dp(10), dp(5), dp(10), dp(5))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = dp(6) }
                        setOnClickListener {
                            performTapHaptic(it)
                            runCommandOnCurrentInput(cmd)
                        }
                    }
                )
            }
        } else {
            container.addView(
                TextView(this).apply {
                    text = "Mystx · ${style.label}"
                    setTextColor(Color.parseColor(style.subFg))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                }
            )
        }
    }

    private fun applyWordSuggestion(currentToken: String, replacement: String) {
        val ic = currentInputConnection ?: return
        ic.beginBatchEdit()
        ic.deleteSurroundingText(currentToken.length, 0)
        ic.commitText("$replacement ", 1)
        ic.endBatchEdit()
        wordEngine.learnWord(replacement)
        updateAutoCapState()
        refreshSuggestionStrip()
    }

    // -------------------------------------------------------------------------
    // AI Command Execution (matches Accessibility trigger behavior)
    // -------------------------------------------------------------------------

    private fun runCommandOnCurrentInput(cmd: RichCommand, partialTokenToStrip: String? = null) {
        val ic = currentInputConnection ?: return
        val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)?.text?.toString()
        val before = ic.getTextBeforeCursor(4000, 0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(1000, 0)?.toString().orEmpty()
        val fullText = (extracted ?: (before + after)).trim()

        if (fullText.isBlank()) {
            showTransientStatus("Type some text first")
            return
        }

        val tokenToDrop = when {
            !partialTokenToStrip.isNullOrBlank() && fullText.endsWith(partialTokenToStrip, ignoreCase = true) ->
                partialTokenToStrip
            fullText.endsWith(cmd.trigger, ignoreCase = true) ->
                cmd.trigger
            else -> null
        }

        val cleanInput = if (tokenToDrop != null) {
            fullText.dropLast(tokenToDrop.length).trim()
        } else {
            fullText
        }

        if (cleanInput.isBlank()) {
            showTransientStatus("Type text before ${cmd.trigger}")
            return
        }

        if (panelMode == PanelMode.AI_COMMANDS) {
            panelMode = PanelMode.KEYS
            renderToolbarActions()
            renderBody()
        }

        activeJob?.cancel()
        showTransientStatus("Running ${cmd.trigger}...", durationMs = 0L)
        activeJob = scope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    runTextCommand(
                        context = applicationContext,
                        keyManager = keyManager,
                        geminiClient = geminiClient,
                        openAIClient = openAIClient,
                        prompt = cmd.promptTemplate,
                        text = cleanInput,
                        modelOverride = cmd.modelOverride,
                        temperatureOverride = cmd.temperature
                    )
                }
                when (outcome) {
                    is CommandOutcome.Success -> {
                        val liveIc = currentInputConnection
                        if (liveIc != null) {
                            liveIc.beginBatchEdit()
                            val curBefore = liveIc.getTextBeforeCursor(10000, 0)?.length ?: 0
                            val curAfter = liveIc.getTextAfterCursor(10000, 0)?.length ?: 0
                            liveIc.deleteSurroundingText(curBefore, curAfter)
                            liveIc.commitText(outcome.text, 1)
                            liveIc.endBatchEdit()
                        }
                        try {
                            withContext(Dispatchers.IO) {
                                HistoryManager.addEntry(
                                    context = applicationContext,
                                    originalText = cleanInput,
                                    commandTrigger = cmd.trigger,
                                    response = outcome.text,
                                    isSelection = false
                                )
                            }
                        } catch (_: Exception) {
                        }
                        showTransientStatus("Done ${cmd.trigger} ✓", 2000L)
                        if (autoReturnToUserKeyboard) {
                            switchBackToUserKeyboard()
                        }
                    }
                    is CommandOutcome.Failure -> showTransientStatus(outcome.message.take(44), 3200L)
                    is CommandOutcome.Unavailable -> showTransientStatus(outcome.message.take(44), 3200L)
                    is CommandOutcome.Refusal -> showTransientStatus("Model declined request", 3000L)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showTransientStatus("Failed: ${e.message?.take(34) ?: "error"}", 3200L)
            }
        }
    }

    private fun checkInlineSlashTriggerBeforeSpace(): Boolean {
        val token = extractActiveToken()
        if (!token.startsWith("/") || token.length < 2) return false
        val matched = cachedCommands.firstOrNull { it.trigger.equals(token, ignoreCase = true) }
            ?: return false
        runCommandOnCurrentInput(matched, partialTokenToStrip = token)
        return true
    }

    // -------------------------------------------------------------------------
    // Body Renderer (Keys / Emoji / Clipboard / AI Commands)
    // -------------------------------------------------------------------------

    private fun renderBody() {
        val body = bodyContainer ?: return
        body.removeAllViews()
        when (panelMode) {
            PanelMode.KEYS -> body.addView(buildKeypadView())
            PanelMode.EMOJI -> body.addView(buildEmojiPanelView())
            PanelMode.CLIPBOARD -> body.addView(buildClipboardPanelView())
            PanelMode.AI_COMMANDS -> body.addView(buildAiCommandsPanelView())
        }
    }

    // -------------------------------------------------------------------------
    // 1. Real Keyboard Keypad (QWERTY + 2-page Symbols + Number Hints + Swipe Space)
    // -------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun buildKeypadView(): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val showNumRow = style.showNumberRow && keyLayout == KeyLayout.LETTERS
        val keyHeight = if (showNumRow) dp(44) else dp(48)

        if (showNumRow) {
            val numRow = createRowLayout(0)
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").forEach { d ->
                numRow.addView(buildCharKey(d, null, 1f, dp(36), isDigitRow = true))
            }
            container.addView(numRow)
        }

        val row1Keys: List<Pair<String, String?>>
        val row2Keys: List<String>
        val row3Keys: List<String>

        when (keyLayout) {
            KeyLayout.LETTERS -> {
                val digits = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
                val top = listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p")
                row1Keys = top.mapIndexed { i, k ->
                    k to if (showNumRow) null else digits[i]
                }
                row2Keys = listOf("a", "s", "d", "f", "g", "h", "j", "k", "l")
                row3Keys = listOf("z", "x", "c", "v", "b", "n", "m")
            }
            KeyLayout.SYMBOLS_1 -> {
                row1Keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { it to null }
                row2Keys = listOf("@", "#", "₹", "_", "&", "-", "+", "(", ")", "/")
                row3Keys = listOf("*", "\"", "'", ":", ";", "!", "?")
            }
            KeyLayout.SYMBOLS_2 -> {
                row1Keys = listOf("~", "`", "|", "•", "√", "π", "÷", "×", "§", "Δ").map { it to null }
                row2Keys = listOf("£", "¢", "€", "¥", "^", "°", "=", "{", "}", "\\")
                row3Keys = listOf("%", "©", "®", "™", "✓", "[", "]")
            }
        }

        // Row 1
        val r1 = createRowLayout(0)
        row1Keys.forEach { (k, hint) ->
            val display = if (keyLayout == KeyLayout.LETTERS && (isShift || isCapsLock)) k.uppercase() else k
            r1.addView(buildCharKey(display, hint, 1f, keyHeight))
        }
        container.addView(r1)

        // Row 2
        val r2 = createRowLayout(if (keyLayout == KeyLayout.LETTERS) dp(14) else 0)
        row2Keys.forEach { k ->
            val display = if (keyLayout == KeyLayout.LETTERS && (isShift || isCapsLock)) k.uppercase() else k
            r2.addView(buildCharKey(display, null, 1f, keyHeight))
        }
        container.addView(r2)

        // Row 3: Shift/SymPage + Keys + Backspace
        val r3 = createRowLayout(0)
        val leftActionLabel = when (keyLayout) {
            KeyLayout.LETTERS -> if (isCapsLock) "⇪" else if (isShift) "⬆" else "⇧"
            KeyLayout.SYMBOLS_1 -> "=\\<"
            KeyLayout.SYMBOLS_2 -> "?123"
        }
        val shiftActive = keyLayout == KeyLayout.LETTERS && (isShift || isCapsLock)
        r3.addView(
            buildSpecialKey(
                label = leftActionLabel,
                weight = 1.45f,
                heightPx = keyHeight,
                bgHex = if (shiftActive) style.enterBg else style.specialKeyBg,
                fgHex = if (shiftActive) style.enterFg else style.keyFg
            ) {
                when (keyLayout) {
                    KeyLayout.LETTERS -> {
                        val now = System.currentTimeMillis()
                        if (now - lastShiftTapMs < 350L && isShift) {
                            isCapsLock = !isCapsLock
                            isShift = isCapsLock
                        } else if (isCapsLock) {
                            isCapsLock = false
                            isShift = false
                        } else {
                            isShift = !isShift
                        }
                        lastShiftTapMs = now
                    }
                    KeyLayout.SYMBOLS_1 -> keyLayout = KeyLayout.SYMBOLS_2
                    KeyLayout.SYMBOLS_2 -> keyLayout = KeyLayout.SYMBOLS_1
                }
                renderBody()
            }
        )

        row3Keys.forEach { k ->
            val display = if (keyLayout == KeyLayout.LETTERS && (isShift || isCapsLock)) k.uppercase() else k
            r3.addView(buildCharKey(display, null, 1f, keyHeight))
        }

        // Backspace with hold-to-delete
        val bsKey = buildSpecialKey(
            label = "⌫",
            weight = 1.45f,
            heightPx = keyHeight,
            bgHex = style.specialKeyBg,
            fgHex = style.keyFg
        ) {}
        bsKey.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    performTapHaptic(v)
                    currentInputConnection?.deleteSurroundingText(1, 0)
                    updateAutoCapState()
                    refreshSuggestionStrip()
                    mainHandler.postDelayed(repeatDeleteRunnable, 360L)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    mainHandler.removeCallbacks(repeatDeleteRunnable)
                    true
                }
                else -> false
            }
        }
        r3.addView(bsKey)
        container.addView(r3)

        // Row 4: ?123 | 😊 | , | Space (swipe cursor!) | . | Action/Enter
        val r4 = createRowLayout(0)
        r4.addView(
            buildSpecialKey(
                label = if (keyLayout == KeyLayout.LETTERS) "?123" else "ABC",
                weight = 1.35f,
                heightPx = keyHeight,
                bgHex = style.specialKeyBg,
                fgHex = style.keyFg
            ) {
                keyLayout = if (keyLayout == KeyLayout.LETTERS) KeyLayout.SYMBOLS_1 else KeyLayout.LETTERS
                renderBody()
            }
        )

        r4.addView(
            buildSpecialKey(
                label = "😊",
                weight = 1.0f,
                heightPx = keyHeight,
                bgHex = style.specialKeyBg,
                fgHex = style.keyFg
            ) {
                panelMode = PanelMode.EMOJI
                applyThemeAndRender()
            }
        )

        r4.addView(buildCharKey(if (keyLayout == KeyLayout.LETTERS) "," else "/", "!", 0.9f, keyHeight))
        r4.addView(buildSpaceKey(weight = 3.8f, heightPx = keyHeight))
        r4.addView(buildCharKey(".", "?", 0.9f, keyHeight))

        r4.addView(
            buildSpecialKey(
                label = resolveEnterLabel(),
                weight = 1.55f,
                heightPx = keyHeight,
                bgHex = style.enterBg,
                fgHex = style.enterFg,
                radiusDp = style.enterRadiusDp
            ) {
                handleEnterAction()
            }
        )
        container.addView(r4)

        return container
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildCharKey(
        label: String,
        longPressChar: String?,
        weight: Float,
        heightPx: Int,
        isDigitRow: Boolean = false
    ): View {
        val wrapper = FrameLayout(this).apply {
            background = keyStateDrawable(style.keyBg, style.keyPressedBg, style.keyRadiusDp)
            layoutParams = LinearLayout.LayoutParams(0, heightPx, weight).apply {
                setMargins(dp(2), dp(3), dp(2), dp(3))
            }
        }

        val mainText = TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(style.keyFg))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isDigitRow) 15f else 19f)
            typeface = Typeface.DEFAULT
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        wrapper.addView(mainText)

        if (!longPressChar.isNullOrEmpty()) {
            val hintText = TextView(this).apply {
                text = longPressChar
                setTextColor(Color.parseColor(style.subFg))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                setPadding(0, dp(2), dp(4), 0)
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END
                )
            }
            wrapper.addView(hintText)
        }

        var longPressTriggered = false
        val longPressRunnable = Runnable {
            if (!longPressChar.isNullOrEmpty()) {
                longPressTriggered = true
                performTapHaptic(wrapper)
                showKeyPreview(wrapper, longPressChar)
                commitCharacter(longPressChar)
            }
        }

        wrapper.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    longPressTriggered = false
                    performTapHaptic(v)
                    showKeyPreview(v, label)
                    if (!longPressChar.isNullOrEmpty()) {
                        mainHandler.postDelayed(longPressRunnable, 340L)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    mainHandler.removeCallbacks(longPressRunnable)
                    dismissKeyPreview()
                    if (!longPressTriggered) {
                        commitCharacter(label)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    mainHandler.removeCallbacks(longPressRunnable)
                    dismissKeyPreview()
                    true
                }
                else -> false
            }
        }

        return wrapper
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildSpaceKey(weight: Float, heightPx: Int): TextView {
        var downX = 0f
        var swiped = false
        val stepPx = dp(16).toFloat()

        return TextView(this).apply {
            text = style.label
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(style.subFg))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            background = keyStateDrawable(style.keyBg, style.keyPressedBg, style.keyRadiusDp)
            layoutParams = LinearLayout.LayoutParams(0, heightPx, weight).apply {
                setMargins(dp(2), dp(3), dp(2), dp(3))
            }
            setOnTouchListener { v, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        downX = event.x
                        swiped = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.x - downX
                        if (abs(dx) >= stepPx) {
                            swiped = true
                            val steps = (dx / stepPx).toInt()
                            val keyCode = if (steps > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                            repeat(abs(steps)) {
                                sendDownUpKeyEvents(keyCode)
                            }
                            performTapHaptic(v)
                            downX = event.x
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        v.isPressed = false
                        if (!swiped) {
                            performTapHaptic(v)
                            handleSpaceTap()
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        v.isPressed = false
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun handleSpaceTap() {
        val token = extractActiveToken()
        if (checkInlineSlashTriggerBeforeSpace()) return

        if (token.length >= 3 && token.all { it.isLetter() || it == '\'' }) {
            wordEngine.learnWord(token)
        }

        val now = System.currentTimeMillis()
        val ic = currentInputConnection
        val before2 = ic?.getTextBeforeCursor(2, 0)?.toString().orEmpty()
        if (now - lastSpaceTapMs < 380L && before2.length == 2 && before2[1] == ' ' && before2[0].isLetterOrDigit()) {
            ic?.deleteSurroundingText(1, 0)
            ic?.commitText(". ", 1)
        } else {
            ic?.commitText(" ", 1)
        }
        lastSpaceTapMs = now
        updateAutoCapState()
        refreshSuggestionStrip()
    }

    private fun commitCharacter(charText: String) {
        currentInputConnection?.commitText(charText, 1)
        if (isShift && !isCapsLock) {
            isShift = false
            renderBody()
        } else {
            updateAutoCapState()
        }
        refreshSuggestionStrip()
    }

    private fun updateAutoCapState() {
        if (isCapsLock || keyLayout != KeyLayout.LETTERS) return
        val info = currentInputEditorInfo
        val inputType = info?.inputType ?: 0
        val wantsCapSentences = (inputType and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) != 0 ||
            (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT
        val before = currentInputConnection?.getTextBeforeCursor(3, 0)?.toString().orEmpty()
        val shouldCap = wantsCapSentences && (
            before.isEmpty() ||
                before.endsWith(". ") ||
                before.endsWith("! ") ||
                before.endsWith("? ") ||
                before.endsWith("\n")
            )
        if (shouldCap != isShift) {
            isShift = shouldCap
            if (panelMode == PanelMode.KEYS && bodyContainer != null) {
                renderBody()
            }
        }
    }

    private fun resolveEnterLabel(): String {
        val action = (currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        return when (action) {
            EditorInfo.IME_ACTION_SEND -> "➤"
            EditorInfo.IME_ACTION_SEARCH -> "🔍"
            EditorInfo.IME_ACTION_GO -> "Go"
            EditorInfo.IME_ACTION_NEXT -> "Next"
            EditorInfo.IME_ACTION_DONE -> "✓"
            else -> "↵"
        }
    }

    private fun handleEnterAction() {
        val ic = currentInputConnection ?: return
        val token = extractActiveToken()
        if (token.startsWith("/") && checkInlineSlashTriggerBeforeSpace()) return

        val action = (currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val noEnterAction = ((currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (!noEnterAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
        updateAutoCapState()
        refreshSuggestionStrip()
    }

    // -------------------------------------------------------------------------
    // Floating Key Preview Popup (Gboard / Samsung One UI style)
    // -------------------------------------------------------------------------

    private fun showKeyPreview(anchor: View, label: String) {
        try {
            if (previewPopup == null) {
                val tv = TextView(this).apply {
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                    typeface = Typeface.DEFAULT_BOLD
                }
                previewLabel = tv
                previewPopup = PopupWindow(tv, dp(48), dp(54), false).apply {
                    isTouchable = false
                    isClippingEnabled = false
                }
            }
            previewLabel?.apply {
                text = label
                setTextColor(Color.parseColor(style.keyFg))
                background = roundedBg(style.keyPressedBg, 10, style.accentHex)
            }
            val loc = IntArray(2)
            anchor.getLocationInWindow(loc)
            val x = loc[0] + (anchor.width - dp(48)) / 2
            val y = loc[1] - dp(58)
            val popup = previewPopup ?: return
            if (popup.isShowing) {
                popup.update(x, y, dp(48), dp(54))
            } else {
                popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
            }
        } catch (_: Exception) {
        }
    }

    private fun dismissKeyPreview() {
        try {
            if (previewPopup?.isShowing == true) {
                previewPopup?.dismiss()
            }
        } catch (_: Exception) {
        }
    }

    // -------------------------------------------------------------------------
    // 2. Categorized Emoji Picker Panel
    // -------------------------------------------------------------------------

    private fun buildEmojiPanelView(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(236)
            )
        }

        // Category tab bar
        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(36)
            ).apply { bottomMargin = dp(4) }
        }

        EMOJI_CATEGORIES.forEachIndexed { idx, (icon, _) ->
            val selected = idx == selectedEmojiCategory
            tabsRow.addView(
                TextView(this).apply {
                    text = icon
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                    background = if (selected) {
                        roundedBg(style.chipBg, 8, style.accentHex)
                    } else null
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        setMargins(dp(2), dp(2), dp(2), dp(2))
                    }
                    setOnClickListener {
                        performTapHaptic(it)
                        selectedEmojiCategory = idx
                        renderBody()
                    }
                }
            )
        }
        panel.addView(tabsRow)

        // Scrollable 8-column Emoji grid
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(4))
        }

        val emojis = if (selectedEmojiCategory == 0) {
            getRecentEmojis()
        } else {
            EMOJI_CATEGORIES[selectedEmojiCategory].second
        }

        if (emojis.isEmpty()) {
            grid.addView(
                TextView(this).apply {
                    text = "Tap any emoji to save it to Recent"
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor(style.subFg))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(dp(12), dp(40), dp(12), dp(40))
                }
            )
        } else {
            val cols = 8
            emojis.chunked(cols).forEach { chunk ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(40)
                    )
                }
                chunk.forEach { emoji ->
                    row.addView(
                        TextView(this).apply {
                            text = emoji
                            gravity = Gravity.CENTER
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                            setOnClickListener {
                                performTapHaptic(it)
                                currentInputConnection?.commitText(emoji, 1)
                                recordRecentEmoji(emoji)
                            }
                        }
                    )
                }
                repeat(cols - chunk.size) {
                    row.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                    })
                }
                grid.addView(row)
            }
        }
        scroll.addView(grid)
        panel.addView(scroll)

        // Footer: ABC + Backspace
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(40)
            ).apply { topMargin = dp(4) }
        }
        footer.addView(
            buildSpecialKey("ABC", 1.3f, dp(36), style.specialKeyBg, style.keyFg) {
                panelMode = PanelMode.KEYS
                applyThemeAndRender()
            }
        )
        footer.addView(
            TextView(this).apply {
                text = "Mystx Emoji"
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(style.subFg))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 3f)
            }
        )
        footer.addView(
            buildSpecialKey("⌫", 1.3f, dp(36), style.specialKeyBg, style.keyFg) {
                currentInputConnection?.deleteSurroundingText(1, 0)
            }
        )
        panel.addView(footer)

        return panel
    }

    private fun getRecentEmojis(): List<String> {
        val raw = getSharedPreferences("mystx_ime_emoji", Context.MODE_PRIVATE)
            .getString("recent", null).orEmpty()
        return if (raw.isBlank()) {
            listOf("😂", "🔥", "❤️", "🙏", "👍", "😭", "😎", "🎉")
        } else {
            raw.split("|").filter { it.isNotBlank() }
        }
    }

    private fun recordRecentEmoji(emoji: String) {
        val list = getRecentEmojis().toMutableList()
        list.remove(emoji)
        list.add(0, emoji)
        val trimmed = list.take(24)
        getSharedPreferences("mystx_ime_emoji", Context.MODE_PRIVATE)
            .edit()
            .putString("recent", trimmed.joinToString("|"))
            .apply()
    }

    // -------------------------------------------------------------------------
    // 3. Built-in Clipboard History Panel
    // -------------------------------------------------------------------------

    private fun buildClipboardPanelView(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(236)
            )
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(2), dp(6), dp(6))
        }
        header.addView(
            TextView(this).apply {
                text = "← ABC"
                setTextColor(Color.parseColor(style.accentHex))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(6), dp(4), dp(10), dp(4))
                setOnClickListener {
                    performTapHaptic(it)
                    panelMode = PanelMode.KEYS
                    applyThemeAndRender()
                }
            }
        )
        header.addView(
            TextView(this).apply {
                text = "Clipboard"
                setTextColor(Color.parseColor(style.keyFg))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
        )
        header.addView(
            TextView(this).apply {
                text = "Clear"
                setTextColor(Color.parseColor(style.subFg))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                background = roundedBg(style.chipBg, 8, style.chipBorder)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setOnClickListener {
                    performTapHaptic(it)
                    clipboardStore.clearUnpinned()
                    renderBody()
                }
            }
        )
        panel.addView(header)

        val entries = clipboardStore.getEntries()
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), 0, dp(4), dp(4))
        }

        if (entries.isEmpty()) {
            listLayout.addView(
                TextView(this).apply {
                    text = "Copied text will appear here.\nCopy anything and tap 📋 to paste."
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor(style.subFg))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(dp(16), dp(48), dp(16), dp(48))
                }
            )
        } else {
            entries.chunked(2).forEach { pair ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                pair.forEach { entry ->
                    row.addView(buildClipboardCard(entry))
                }
                if (pair.size == 1) {
                    row.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                    })
                }
                listLayout.addView(row)
            }
        }
        scroll.addView(listLayout)
        panel.addView(scroll)
        return panel
    }

    private fun buildClipboardCard(entry: ClipboardEntry): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(
                bgHex = style.keyBg,
                radiusDp = 10,
                borderHex = if (entry.pinned) style.accentHex else style.chipBorder
            )
            setPadding(dp(9), dp(7), dp(9), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(3), dp(3), dp(3), dp(3))
            }
            setOnClickListener {
                performTapHaptic(it)
                currentInputConnection?.commitText(entry.text, 1)
                panelMode = PanelMode.KEYS
                applyThemeAndRender()
            }
        }

        card.addView(
            TextView(this).apply {
                text = entry.text
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(Color.parseColor(style.keyFg))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            }
        )

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(4), 0, 0)
        }
        actions.addView(
            TextView(this).apply {
                text = if (entry.pinned) "📌" else "📍"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(6), dp(2), dp(6), dp(2))
                setOnClickListener {
                    performTapHaptic(it)
                    clipboardStore.togglePin(entry.id)
                    renderBody()
                }
            }
        )
        actions.addView(
            TextView(this).apply {
                text = "✕"
                setTextColor(Color.parseColor(style.subFg))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(6), dp(2), dp(2), dp(2))
                setOnClickListener {
                    performTapHaptic(it)
                    clipboardStore.deleteEntry(entry.id)
                    renderBody()
                }
            }
        )
        card.addView(actions)
        return card
    }

    // -------------------------------------------------------------------------
    // 4. Full AI Commands Drawer Panel
    // -------------------------------------------------------------------------

    private fun buildAiCommandsPanelView(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(236)
            )
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(2), dp(6), dp(6))
        }
        header.addView(
            TextView(this).apply {
                text = "← ABC"
                setTextColor(Color.parseColor(style.accentHex))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(6), dp(4), dp(10), dp(4))
                setOnClickListener {
                    performTapHaptic(it)
                    panelMode = PanelMode.KEYS
                    applyThemeAndRender()
                }
            }
        )
        header.addView(
            TextView(this).apply {
                text = "Mystx AI Commands (${cachedCommands.size})"
                setTextColor(Color.parseColor(style.keyFg))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
        )
        panel.addView(header)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), 0, dp(4), dp(6))
        }

        if (cachedCommands.isEmpty()) {
            listLayout.addView(
                TextView(this).apply {
                    text = "No enabled commands.\nAdd commands in Mystx → Studio."
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor(style.subFg))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(dp(16), dp(48), dp(16), dp(48))
                }
            )
        } else {
            cachedCommands.chunked(2).forEach { pair ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                pair.forEach { cmd ->
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        background = roundedBg(style.keyBg, 10, style.chipBorder)
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            setMargins(dp(3), dp(3), dp(3), dp(3))
                        }
                        setOnClickListener {
                            performTapHaptic(it)
                            runCommandOnCurrentInput(cmd)
                        }
                    }
                    card.addView(
                        TextView(this).apply {
                            text = cmd.trigger
                            setTextColor(Color.parseColor(style.accentHex))
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                        }
                    )
                    card.addView(
                        TextView(this).apply {
                            text = cmd.name
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setTextColor(Color.parseColor(style.keyFg))
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        }
                    )
                    row.addView(card)
                }
                if (pair.size == 1) {
                    row.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                    })
                }
                listLayout.addView(row)
            }
        }
        scroll.addView(listLayout)
        panel.addView(scroll)
        return panel
    }

    // -------------------------------------------------------------------------
    // Shared UI & Utility Helpers
    // -------------------------------------------------------------------------

    private fun switchBackToUserKeyboard() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                if (switchToPreviousInputMethod()) return
            } else {
                @Suppress("DEPRECATION")
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                val token = window?.window?.attributes?.token
                if (imm != null && token != null && imm.switchToLastInputMethod(token)) return
            }
        } catch (_: Exception) {
        }
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showInputMethodPicker()
        } catch (_: Exception) {
        }
    }

    private fun createRowLayout(horizontalPaddingPx: Int): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(horizontalPaddingPx, 0, horizontalPaddingPx, 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

    private fun buildSpecialKey(
        label: String,
        weight: Float,
        heightPx: Int,
        bgHex: String,
        fgHex: String,
        radiusDp: Int = style.keyRadiusDp,
        onTap: () -> Unit
    ): TextView =
        TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(fgHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (label.length > 2) 13f else 17f)
            typeface = Typeface.DEFAULT_BOLD
            background = keyStateDrawable(bgHex, style.keyPressedBg, radiusDp)
            layoutParams = LinearLayout.LayoutParams(0, heightPx, weight).apply {
                setMargins(dp(2), dp(3), dp(2), dp(3))
            }
            setOnClickListener {
                performTapHaptic(it)
                onTap()
            }
        }

    private fun keyStateDrawable(normalHex: String, pressedHex: String, radiusDp: Int): StateListDrawable {
        val pressed = GradientDrawable().apply {
            setColor(Color.parseColor(pressedHex))
            cornerRadius = dp(radiusDp).toFloat()
        }
        val normal = GradientDrawable().apply {
            setColor(Color.parseColor(normalHex))
            cornerRadius = dp(radiusDp).toFloat()
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    private fun roundedBg(bgHex: String, radiusDp: Int, borderHex: String? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = dp(radiusDp).toFloat()
            if (borderHex != null) {
                setStroke(dp(1), Color.parseColor(borderHex))
            }
        }

    private fun performTapHaptic(view: View) {
        try {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        } catch (_: Exception) {
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    companion object {
        private val EMOJI_CATEGORIES: List<Pair<String, List<String>>> = listOf(
            "🕒" to emptyList(),
            "😀" to listOf(
                "😀", "😃", "😄", "😁", "😆", "😅", "🤣", "😂",
                "🙂", "🙃", "😉", "😊", "😇", "🥰", "😍", "🤩",
                "😘", "😗", "😚", "😋", "😛", "😜", "🤪", "😝",
                "🤑", "🤗", "🤭", "🤫", "🤔", "🤐", "🤨", "😐",
                "😑", "😶", "😏", "😒", "🙄", "😬", "😌", "😔",
                "😪", "😴", "😷", "🤒", "🤕", "🤢", "🤮", "🥵",
                "🥶", "🥴", "😵", "🤯", "🤠", "🥳", "😎", "🤓",
                "😕", "😟", "😮", "😲", "😳", "🥺", "😢", "😭",
                "😤", "😠", "😡", "🤬", "😈", "💀", "🤡", "👻"
            ),
            "👋" to listOf(
                "👋", "🤚", "🖐️", "✋", "🖖", "👌", "🤌", "🤏",
                "✌️", "🤞", "🤟", "🤘", "🤙", "👈", "👉", "👆",
                "👇", "☝️", "👍", "👎", "✊", "👊", "🤛", "🤜",
                "👏", "🙌", "👐", "🤲", "🤝", "🙏", "💪", "🫡"
            ),
            "❤️" to listOf(
                "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍",
                "🤎", "💔", "❤️‍🔥", "❣️", "💕", "💞", "💓", "💗",
                "💖", "💘", "💝", "💟", "🫶", "💋", "💯", "💢"
            ),
            "🔥" to listOf(
                "🔥", "✨", "⚡", "💥", "💫", "🌟", "⭐", "🎉",
                "🎊", "🎈", "🎁", "🏆", "🥇", "🎯", "🚀", "💎",
                "👑", "🎶", "🎵", "🎧", "🎮", "🎬", "📸", "💡"
            ),
            "🐶" to listOf(
                "🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼",
                "🐨", "🐯", "🦁", "🐮", "🐷", "🐸", "🐵", "🦄",
                "🦋", "🐝", "🐞", "🐢", "🐍", "🐬", "🌸", "🌹"
            ),
            "🍕" to listOf(
                "🍕", "🍔", "🍟", "🌭", "🥪", "🌮", "🌯", "🍗",
                "🍖", "🍛", "🍜", "🍝", "🍣", "🍩", "🍪", "🎂",
                "🍰", "🍫", "🍿", "☕", "🍵", "🧋", "🥤", "🍺"
            ),
            "⚡" to listOf(
                "📱", "💻", "⌨️", "🖥️", "⌚", "📷", "🔋", "🔌",
                "📞", "📧", "📩", "📦", "📝", "📌", "📎", "🔒",
                "🔓", "🔑", "⚙️", "🛠️", "🔔", "⏰", "📅", "✅"
            )
        )
    }
}
