package com.mystx.app.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.mystx.app.api.GeminiClient
import com.mystx.app.api.OpenAICompatibleClient
import com.mystx.app.manager.AccessGateManager
import com.mystx.app.manager.CommandManager
import com.mystx.app.manager.CommandStudioStore
import com.mystx.app.manager.ForceUpdateManager
import com.mystx.app.manager.KeyManager
import com.mystx.app.manager.StatsManager
import com.mystx.app.model.Command
import com.mystx.app.model.CommandType
import com.mystx.app.model.MystxVaultStore
import com.mystx.app.model.PromptPlaceholders
import com.mystx.app.model.RichCommand
import com.mystx.app.ui.processtext.ProcessTextEdit
import com.mystx.app.ui.processtext.ProcessTextReplacementBridge
import com.mystx.app.ui.processtext.resolveProcessTextEdit
import com.mystx.app.R
import com.mystx.app.MystxApp
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class AssistantService : AccessibilityService() {

    private lateinit var keyManager: KeyManager
    private lateinit var commandManager: CommandManager
    private lateinit var commandStudioStore: CommandStudioStore
    private lateinit var statsManager: StatsManager
    private val client = GeminiClient()
    private val openAIClient = OpenAICompatibleClient()
    private val serviceJob = SupervisorJob()
    // Any exception escaping a coroutine launched from the accessibility service would kill
    // the whole process with no UI to crash into (the Settings toggle stays "on" regardless,
    // so the Dashboard just shows the service as inactive). Log and swallow instead.
    private val serviceScope = CoroutineScope(
        serviceJob + Dispatchers.IO +
            CoroutineExceptionHandler { _, e ->
                Log.w(TAG, "uncaught exception in service scope", e)
            }
    )
    private val isProcessing = java.util.concurrent.atomic.AtomicBoolean(false)
    private val handler = Handler(Looper.getMainLooper())
    private var triggerLastChars = setOf<Char>()
    private var cachedPrefix = CommandManager.DEFAULT_PREFIX
    private var cachedTranslatePrefix = ""
    @Volatile
    private var currentJob: Job? = null
    private var processingResetRunnable: Runnable? = null
    // Intentionally single-level undo (toggle between current and previous text).
    // Tracks the source node's identity to prevent cross-field undo corruption.
    @Volatile
    private var lastOriginalText: String? = null
    @Volatile
    private var lastUndoSourceId: String? = null
    @Volatile
    private var lastCopiedText: String? = null
    @Volatile
    private var lastReplacedText: String? = null
    @Volatile
    private var lastReplacedAt = 0L
    @Volatile
    private var lastFocusFallbackAt = 0L
    @Volatile
    private var lastReplacedSource: AccessibilityNodeInfo? = null
    private var verifyRunnable: Runnable? = null
    /** (clipboard, originalClip, clipLabel) for a paste-fallback restore that has not run yet. */
    private var pendingClipRestore: Triple<ClipboardManager, ClipData?, String>? = null
    private var lastTriggerRefresh = 0L
    private var upiSafeManager: UpiSafeShortcutManager? = null
    private var vaultStore: MystxVaultStore? = null
    private var vaultPickerOverlay: VaultPickerOverlay? = null
    private var screenTranslateOverlay: ScreenTranslateOverlay? = null
    @Volatile
    private var lensLaunchSeq = 0L
    @Volatile
    private var lensHidKeyboard = false
    @Volatile
    private var pendingVaultNode: AccessibilityNodeInfo? = null
    @Volatile
    private var vaultLookupJob: Job? = null
    @Volatile
    private var lastPowerGatePromptAt = 0L
    @Volatile
    private var lastBgUpdateCheckElapsed = 0L
    private var watchdogRunnable: Runnable? = null
    private var commandsPrefs: SharedPreferences? = null
    private var studioPrefs: SharedPreferences? = null
    private var settingsPrefs: SharedPreferences? = null
    private var ocrEdge: OcrEdgeHandle? = null
    private var ocrShortcutActive = false
    private var lensSessionActive = false

    /** Fail closed for a missing window, lock screen, system UI, banking or password fields. */
    private fun canOpenOcrShortcut(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val lock = getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
        if (lock == null || lock.isKeyguardLocked) return false
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return false
        try {
            val pkg = root.packageName?.toString() ?: return false
            if (pkg == packageName || pkg == "com.android.systemui" || isSensitivePackage(pkg)) return false
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            try {
                if (root.isPassword || focused?.isPassword == true) return false
            } finally {
                if (focused != null && focused !== root) focused.safeRecycle()
            }
            return true
        } catch (_: Exception) {
            return false
        } finally {
            root.safeRecycle()
        }
    }

    private fun refreshOcrEdge() {
        val enabled = settingsPrefs?.getBoolean(OcrEdgeHandle.PREF_ENABLED, false) == true
        if (!isConnectedLive || !enabled || lensSessionActive || !canOpenOcrShortcut()) {
            ocrEdge?.hide()
            return
        }
        val edge = ocrEdge ?: OcrEdgeHandle(this) { openOcrShortcut() }.also { ocrEdge = it }
        edge.show()
    }

    private fun openOcrShortcut() {
        if (!isConnectedLive || lensSessionActive || screenTranslateOverlay == null || isProcessing.get()) return
        if (!canOpenOcrShortcut()) {
            android.widget.Toast.makeText(this, "OCR unavailable on this screen", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        dismissAutocompleteOverlay()
        dismissVaultOverlay()
        ocrEdge?.hide()
        ocrShortcutActive = true
        val started = triggerSuperLensSession(null, "", null, LensMode.OCR, shortcutOnly = true)
        if (!started) {
            ocrShortcutActive = false
            refreshOcrEdge()
        }
    }

    private val prefChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
        if (changedKey == OcrEdgeHandle.PREF_ENABLED) handler.post { refreshOcrEdge() }
        try {
            if (::commandManager.isInitialized) {
                lastTriggerRefresh = 0L
                updateTriggers()
            }
        } catch (_: Throwable) {
        }
    }
    private var overlayToastInitialized = false
    private val overlayToast by lazy {
        overlayToastInitialized = true
        OverlayToast(this@AssistantService, handler)
    }
    private var autocompleteOverlayInitialized = false
    private val autocompleteOverlay by lazy {
        autocompleteOverlayInitialized = true
        CommandAutocompleteOverlay(this@AssistantService, handler)
    }

    /**
     * Stable identity for the field an undo point belongs to.
     *
     * Uses [AccessibilityNodeInfo.hashCode], which the framework overrides to derive from the
     * source node id (accessibility view id + virtual descendant id) and window id — so it is
     * a per-node value, not an identity hash, and it is equal across the successive node
     * instances the same field produces.
     *
     * This deliberately does NOT prefer viewIdResourceName, which it used to: that is the less
     * precise of the two. Sibling fields built from one layout share a resource name, so a
     * RecyclerView of identical rows or a multi-field form collapsed to a single id and undo
     * could be applied to the wrong field — exactly the corruption the check exists to prevent.
     */
    private fun sourceId(source: AccessibilityNodeInfo): String = source.hashCode().toString()

    companion object {
        private var shortcutService: java.lang.ref.WeakReference<AssistantService>? = null

        /** Invoked only by the non-exported tile trampoline; no external broadcast. */
        fun requestOcrShortcut(): Boolean {
            val service = shortcutService?.get() ?: return false
            if (!isConnectedLive) return false
            service.handler.postDelayed({
                if (isConnectedLive && shortcutService?.get() === service) service.openOcrShortcut()
            }, 650L)
            return true
        }

        private val _connectedFlow = MutableStateFlow(false)
        val connectedFlow: StateFlow<Boolean> = _connectedFlow.asStateFlow()

        @Volatile
        var isConnectedLive: Boolean = false
            private set

        private fun setConnectedLive(connected: Boolean) {
            isConnectedLive = connected
            _connectedFlow.value = connected
        }

        private const val TAG = "MystxService"
        private val PHONE_SEARCH_REGEX = Regex("""@phone\s+([^\n\r]{1,20})$""", RegexOption.IGNORE_CASE)
        const val TRIGGER_REFRESH_INTERVAL_MS = 5_000L
        const val PROCESSING_WATCHDOG_MS = 120_000L
        const val WATCHDOG_FORCE_RESET_DELAY_MS = 1_500L
        const val FOCUS_FALLBACK_MIN_INTERVAL_MS = 300L
        const val MAX_DEPTH = 20
        const val NODE_BUDGET = 250
        const val MAX_SCREEN_TEXT_CHARS = 4000
        val SPINNER_FRAMES = arrayOf("◐", "◓", "◑", "◒")

        val DOUBLE_TILDE_REGEX = Regex(
            """(?:^|\s)(~~(?:tenglish|hinglish|tanglish|heng|teng|tang|te|en|hi|ta|kn|ml|mr|bn|gu|ur)?)\s*$""",
            RegexOption.IGNORE_CASE
        )

        val TILDE_PILLS = listOf("文A Lens", "OCR Copy", "∑ Solve", "⚡ Summary", "💬 Reply", "⊞ Scan QR", "~teng", "~heng", "~te", "~en")
        val TILDE_SHORTCUT_TOKENS = listOf("~teng", "~heng", "~te", "~en", "~hi")

        val TILDE_LANG_OVERRIDES = mapOf(
            "~tenglish" to "Tenglish",
            "~teng" to "Tenglish",
            "~hinglish" to "Hinglish",
            "~heng" to "Hinglish",
            "~tanglish" to "Tanglish",
            "~tang" to "Tanglish",
            "~te" to "Telugu",
            "~en" to "English",
            "~hi" to "Hindi",
            "~ta" to "Tamil",
            "~kn" to "Kannada",
            "~ml" to "Malayalam",
            "~mr" to "Marathi",
            "~bn" to "Bengali",
            "~gu" to "Gujarati",
            "~ur" to "Urdu"
        )

        val SENSITIVE_PACKAGES = setOf(
            "com.android.systemui",
            // Password managers
            "com.agilebits.onepassword",
            "com.onepassword.android",
            "com.x8bit.bitwarden",
            "com.dashlane",
            "com.lastpass.lpandroid",
            "keepass2android.keepass2android",
            "keepass2android.keepass2android_nonet",
            "com.kunzisoft.keepass.free",
            "com.kunzisoft.keepass.libre",
            "com.kunzisoft.keepass.pro",
            "com.callpod.android_apps.keeper",
            "com.nordpass.android.app.password.manager",
            "proton.android.pass",
            "com.enpass.android",
            // Authenticators / 2FA
            "com.google.android.apps.authenticator2",
            "com.authy.authy",
            "com.azure.authenticator",
            "com.duosecurity.duomobile",
            "org.fedorahosted.freeotp",
            "org.fedorahosted.freeotpplus",
            "com.yubico.yubioath",
            "com.beemdevelopment.aegis",
            // Payments / wallets
            "com.google.android.apps.walletnfcrel",
            "com.google.android.apps.nbu.paisa.user",
            "com.phonepe.app",
            "net.one97.paytm",
            "com.paypal.android.p2pmobile",
            "com.venmo",
            "com.squareup.cash"
        )

        val SENSITIVE_PACKAGE_KEYWORDS = listOf(
            "1password",
            "bitwarden",
            "keepass",
            "dashlane",
            "lastpass",
            "authenticator",
            "password",
            "keychain",
            "bank",
            "banking",
            "wallet",
            "payment",
            ".pay.",
            ".pay"
        )
    }

    private fun isSensitivePackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        val lower = pkg.lowercase(Locale.ROOT)
        if (lower in SENSITIVE_PACKAGES) return true
        return SENSITIVE_PACKAGE_KEYWORDS.any { keyword ->
            if (keyword == ".pay") lower.endsWith(".pay") else lower.contains(keyword)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        setConnectedLive(true)
        try {
            keyManager = (applicationContext as MystxApp).keyManager
            commandManager = CommandManager(applicationContext)
            commandStudioStore = CommandStudioStore(applicationContext, commandManager)
            statsManager = (applicationContext as? MystxApp)?.statsManager ?: StatsManager(applicationContext)
            commandsPrefs = applicationContext.getSharedPreferences("commands", Context.MODE_PRIVATE).also {
                it.registerOnSharedPreferenceChangeListener(prefChangeListener)
            }
            studioPrefs = applicationContext.getSharedPreferences("command_studio", Context.MODE_PRIVATE).also {
                it.registerOnSharedPreferenceChangeListener(prefChangeListener)
            }
            settingsPrefs = applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE).also {
                it.registerOnSharedPreferenceChangeListener(prefChangeListener)
            }
            updateTriggers()
            upiSafeManager?.detachOverlay()
            upiSafeManager = UpiSafeShortcutManager(this, handler).also { it.onServiceStarted() }
            vaultStore = MystxVaultStore(applicationContext).also { store ->
                vaultPickerOverlay?.dismissAll()
                cancelPendingLensAndRestoreKeyboard()
                vaultPickerOverlay = VaultPickerOverlay(this, handler, store)
                screenTranslateOverlay = ScreenTranslateOverlay(this, handler)
                shortcutService = java.lang.ref.WeakReference(this)
                handler.post { refreshOcrEdge() }
                serviceScope.launch(Dispatchers.IO) {
                    try { store.refreshInstalledAppsCache(force = true) } catch (_: Throwable) {}
                }
            }
            serviceScope.launch {
                ForceUpdateManager.checkInBackgroundIfDue(applicationContext)
            }
        } catch (e: Throwable) {
            setConnectedLive(false)
            // This callback runs on the binder thread with no framework guard: an exception
            // here propagates to AccessibilityManagerService, which drops the service into the
            // "crashed services" limbo with the toggle still on. Log and degrade instead — the
            // event path and command path already handle an uninitialized manager (#125).
            Log.w(TAG, "onServiceConnected failed; service will stay inert until re-enabled", e)
        }
    }

    private fun updateTriggers() {
        cachedPrefix = commandManager.getTriggerPrefix()
        cachedTranslatePrefix = "${cachedPrefix}translate:"
        val cmds = commandManager.getCommands()
        triggerLastChars = (cmds.mapNotNull { it.trigger.lastOrNull() } + CommandManager.QUICK_TRANSLATE_LAST_CHARS).toSet()
        lastTriggerRefresh = System.currentTimeMillis()
    }

    private fun startWatchdog() {
        watchdogRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            if (isProcessing.get()) {
                val stuckJob = currentJob
                stuckJob?.cancel()
                // Let the cancelled job's finally block release isProcessing cleanly;
                // only force-reset if still stuck after cleanup.
                handler.postDelayed({
                    if (isProcessing.get() && (currentJob === stuckJob || currentJob == null)) {
                        isProcessing.set(false)
                    }
                }, WATCHDOG_FORCE_RESET_DELAY_MS)
            }
        }
        watchdogRunnable = runnable
        handler.postDelayed(runnable, PROCESSING_WATCHDOG_MS)
    }

    private fun cancelWatchdog() {
        watchdogRunnable?.let { handler.removeCallbacks(it) }
        watchdogRunnable = null
    }

    private fun cancelPendingProcessingReset() {
        processingResetRunnable?.let { handler.removeCallbacks(it) }
        processingResetRunnable = null
    }

    private fun scheduleProcessingReset() {
        cancelPendingProcessingReset()
        val runnable = Runnable { isProcessing.set(false) }
        processingResetRunnable = runnable
        if (!handler.postDelayed(runnable, 500)) {
            isProcessing.set(false)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            handleAccessibilityEvent(event)
        } catch (e: Throwable) {
            // AccessibilityNodeInfo methods throw IllegalStateException when the underlying
            // view is gone or the node was already recycled by the time we call into it — a
            // real race in the Accessibility API, not something we can fully prevent by
            // checking first. Nothing here ran inside a coroutine, so nothing catches this on
            // its own: an accessibility service has no foreground UI to crash into, so an
            // uncaught exception silently kills the whole service process. The Settings toggle
            // stays "on" (that flag is independent of whether the process is alive), so the
            // user sees the Dashboard go inactive with no error and no way to tell why. See
            // #125 — swallow and drop the event instead of taking the service down with it.
            Log.w(TAG, "dropping accessibility event", e)
            try { event?.source?.safeRecycle() } catch (_: Throwable) {}
        }
    }

    private fun handleAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            upiSafeManager?.onForegroundPackageChanged(event.packageName?.toString())
            if (ocrShortcutActive && isSensitivePackage(event.packageName?.toString())) {
                cancelPendingLensAndRestoreKeyboard()
            }
            handler.post { refreshOcrEdge() }
            val elapsed = SystemClock.elapsedRealtime()
            if (elapsed - lastBgUpdateCheckElapsed >= 15L * 60L * 1000L) {
                lastBgUpdateCheckElapsed = elapsed
                serviceScope.launch {
                    ForceUpdateManager.checkInBackgroundIfDue(applicationContext)
                }
            }
            return
        }
        if (event?.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) return
        val eventPkg = event.packageName?.toString()
        if (eventPkg == packageName) return
        if (isSensitivePackage(eventPkg)) {
            dismissAutocompleteOverlay()
            dismissVaultOverlay()
            cancelPendingLensAndRestoreKeyboard()
            return
        }
        if (!::keyManager.isInitialized) return

        // Some hosts (WeChat-style editors, WebView fields) emit text-changed events whose
        // source node is null or already recycled. Fall back to the focused input node of the
        // active window before giving up — see #125 / #131. The root lookup is a binder call on
        // the main thread, so it is throttled: hosts that flood null-source events are rare, and
        // skipping an occasional event is harmless for trigger detection.
        val source = event.source ?: run {
            val now = SystemClock.elapsedRealtime()
            if (now - lastFocusFallbackAt < FOCUS_FALLBACK_MIN_INTERVAL_MS) return
            lastFocusFallbackAt = now
            findFocusedEditableSource()
        } ?: return

        var handedOff = false
        try {
            if (isSensitivePackage(source.packageName?.toString())) {
                dismissAutocompleteOverlay()
                dismissVaultOverlay()
                cancelPendingLensAndRestoreKeyboard()
                source.safeRecycle()
                handedOff = true
                return
            }
            if (source.isPassword) {
                dismissAutocompleteOverlay()
                dismissVaultOverlay()
                cancelPendingLensAndRestoreKeyboard()
                source.safeRecycle()
                handedOff = true
                return
            }
            val text = source.text?.toString() ?: run {
                source.safeRecycle()
                handedOff = true
                return
            }
            if (handlePendingProcessTextReplacement(event, source, text)) {
                handedOff = true
                return
            }
            if (isProcessing.get()) {
                dismissAutocompleteOverlay()
                dismissVaultOverlay()
                source.safeRecycle()
                handedOff = true
                return
            }
            if (text.isEmpty()) {
                dismissAutocompleteOverlay()
                dismissVaultOverlay()
                verifyRunnable?.let { handler.removeCallbacks(it) }
                lastReplacedText = null
                val prev = lastReplacedSource
                lastReplacedSource = null
                if (prev != null && prev !== source) {
                    prev.safeRecycle()
                }
                source.safeRecycle()
                handedOff = true
                return
            }

            // Skip events where text matches what we just replaced (prevents IME re-commit race)
            val replaced = lastReplacedText
            if (replaced != null && text == replaced &&
                System.currentTimeMillis() - lastReplacedAt < 1000) {
                source.safeRecycle()
                handedOff = true
                return
            }

            if (System.currentTimeMillis() - lastTriggerRefresh > TRIGGER_REFRESH_INTERVAL_MS) {
                updateTriggers()
            }

            // 0ms Inline Math Calculator (=), !Actions (!freefire, !numsave, !wa, !timer, !flash), @vars & @vault popup
            if (handleMystxPowerTriggers(source, text, eventPkg)) {
                dismissAutocompleteOverlay()
                source.safeRecycle()
                handedOff = true
                return
            }

            val lastChar = text[text.length - 1]
            if (!triggerLastChars.contains(lastChar)) {
                if (!lastChar.isLetterOrDigit() || !text.contains(cachedTranslatePrefix)) {
                    updateAutocompleteForText(text, source)
                    source.safeRecycle()
                    handedOff = true
                    return
                }
            }

            val command = commandManager.findCommand(text) ?: run {
                updateAutocompleteForText(text, source)
                source.safeRecycle()
                handedOff = true
                return
            }

            dismissAutocompleteOverlay()

            val richCommand = commandStudioStore.getRichForCommand(command)
            if (!richCommand.enabled) {
                source.safeRecycle()
                handedOff = true
                return
            }

            val precedingText = text.substring(0, text.length - richCommand.trigger.length)
            val cleanText = precedingText.trim()

            if (richCommand.trigger.endsWith("undo") && richCommand.isBuiltIn) {
                if (!isProcessing.compareAndSet(false, true)) {
                    source.safeRecycle()
                    handedOff = true
                    return
                }
                startWatchdog()
                cancelPendingProcessingReset()
                currentJob?.cancel()
                handedOff = true
                handleUndo(source, cleanText)
                return
            }

            if (richCommand.isBuiltIn && (richCommand.trigger.endsWith("copy") || richCommand.trigger.endsWith("cut") ||
                richCommand.trigger.endsWith("paste") || richCommand.trigger.endsWith("replace"))) {
                if (!isProcessing.compareAndSet(false, true)) {
                    source.safeRecycle()
                    handedOff = true
                    return
                }
                startWatchdog()
                cancelPendingProcessingReset()
                currentJob?.cancel()
                handedOff = true
                handleClipboardCommand(source, precedingText, command)
                return
            }

            when (richCommand.type) {
                CommandType.TEXT_REPLACER -> {
                    if (!isProcessing.compareAndSet(false, true)) {
                        source.safeRecycle()
                        handedOff = true
                        return
                    }
                    startWatchdog()
                    cancelPendingProcessingReset()
                    currentJob?.cancel()
                    handedOff = true
                    currentJob = serviceScope.launch {
                        val thisJob = coroutineContext[Job]
                        try {
                            withContext(Dispatchers.Main) {
                                val replacerOk = replaceText(source, precedingText + richCommand.promptTemplate)
                                if (!replacerOk) {
                                    // Don't record an undo point, a CONFIRM haptic or a usage stat
                                    // for a replacement the field silently refused.
                                    performHapticFeedback(HapticFeedbackConstants.REJECT)
                                    showToast(getString(R.string.toast_replace_failed))
                                } else {
                                    lastOriginalText = precedingText
                                    lastUndoSourceId = sourceId(source)
                                    performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                                    statsManager.recordUsage(richCommand.trigger)
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            withContext(Dispatchers.Main) {
                                showToast(getString(R.string.toast_replace_failed))
                            }
                        } finally {
                            withContext(NonCancellable + Dispatchers.Main) {
                                if (currentJob === thisJob) {
                                    cancelWatchdog()
                                    scheduleProcessingReset()
                                }
                            }
                            recycleIfUnowned(source)
                        }
                    }
                }
                CommandType.AI -> {
                    val requiresInputText = cleanText.isEmpty() && !richCommand.trigger.endsWith("reply") && !richCommand.promptTemplate.contains("{screen_text}")
                    if (requiresInputText) {
                        source.safeRecycle()
                        handedOff = true
                        return
                    }
                    if (!isProcessing.compareAndSet(false, true)) {
                        source.safeRecycle()
                        handedOff = true
                        return
                    }
                    startWatchdog()
                    cancelPendingProcessingReset()
                    currentJob?.cancel()
                    handedOff = true
                    processCommand(source, cleanText, richCommand)
                }
            }
        } catch (e: Exception) {
            // Ensure even fallback nodes from findFocusedEditableSource() are recycled on exception.
            if (!handedOff) {
                recycleIfUnowned(source)
            }
            throw e
        }
    }

    /**
     * Best-effort source for text-changed events that arrive without one: the focused input
     * node of the active window. Returns null when unavailable; the caller treats the result
     * exactly like a null event.source and recycles it like one. All node access is guarded —
     * the root can be stale the moment we ask (#125).
     *
     * Two-stage: `findFocus(FOCUS_INPUT)` keeps precedence (it surfaces sources upstream
     * accepts), and a bounded recursive search for an editable+focused node runs only when
     * `findFocus` reports nothing — some hosts expose the input deeper in the tree than
     * `findFocus` reaches.
     *
     * Ownership: when `findFocus` returns non-null, this method recycles `root` and returns the
     * focused node. When `findFocus` returns null, ownership of `root` is transferred to
     * [FocusedEditableFinder] which recycles every visited node except the match it returns
     * (or all on miss). The outer catch's `safeRecycle` is a safety net for the rare case where
     * an exception escapes before the finder takes ownership; double-recycle is benign
     * (`safeRecycle` catches `IllegalStateException`, and on API 33+ `recycle()` is a no-op).
     */
    private fun dismissAutocompleteOverlay() {
        if (autocompleteOverlayInitialized) {
            handler.post { autocompleteOverlay.dismiss() }
        }
    }

    private fun extractPartialTriggerToken(text: String, prefix: String): String? {
        if (text.isEmpty() || prefix.isEmpty()) return null
        if (text.last().isWhitespace()) return null
        var tokenStart = text.length
        while (tokenStart > 0 && !text[tokenStart - 1].isWhitespace()) {
            tokenStart--
        }
        val token = text.substring(tokenStart)
        if (!token.startsWith(prefix)) return null
        val suffixLen = token.length - prefix.length
        if (suffixLen !in 0..12) return null
        return token
    }

    private fun updateAutocompleteForText(text: String, source: AccessibilityNodeInfo? = null) {
        if (!::commandManager.isInitialized || !::commandStudioStore.isInitialized) return
        val prefix = commandManager.getTriggerPrefix()
        val partialToken = extractPartialTriggerToken(text, prefix)
        if (partialToken == null) {
            if (autocompleteOverlayInitialized) {
                handler.post { autocompleteOverlay.dismissAnimated() }
            }
            return
        }
        val matches = commandStudioStore.getRichCommands()
            .asSequence()
            .filter { it.enabled && it.trigger.startsWith(partialToken, ignoreCase = true) }
            .map { Command(it.trigger, it.promptTemplate, it.isBuiltIn, it.type) }
            .take(6)
            .toList()
        if (matches.isEmpty()) {
            if (autocompleteOverlayInitialized) {
                handler.post { autocompleteOverlay.dismissAnimated() }
            }
            return
        }
        val anchorTopPx = try {
            source?.let { node ->
                val rect = android.graphics.Rect()
                node.getBoundsInScreen(rect)
                rect.top.takeIf { it > 0 }
            }
        } catch (_: Exception) {
            null
        }
        handler.post {
            if (isProcessing.get()) {
                autocompleteOverlay.dismiss()
                return@post
            }
            autocompleteOverlay.show(matches, anchorTopPx) { selected ->
                onAutocompleteCommandSelected(selected, partialToken)
            }
        }
    }

    private fun onAutocompleteCommandSelected(selected: Command, partialToken: String) {
        if (isProcessing.get() || !::commandManager.isInitialized || !::commandStudioStore.isInitialized) return
        val focused = findFocusedEditableSource() ?: return
        var handedOff = false
        try {
            if (isSensitivePackage(focused.packageName?.toString()) || focused.isPassword) {
                focused.safeRecycle()
                handedOff = true
                return
            }
            val currentText = focused.text?.toString() ?: ""
            val precedingText = when {
                currentText.endsWith(partialToken, ignoreCase = true) ->
                    currentText.substring(0, currentText.length - partialToken.length)
                else -> {
                    val activePartial = extractPartialTriggerToken(currentText, commandManager.getTriggerPrefix())
                    if (activePartial != null && currentText.endsWith(activePartial)) {
                        currentText.substring(0, currentText.length - activePartial.length)
                    } else {
                        currentText
                    }
                }
            }
            val richCommand = commandStudioStore.getRichForCommand(selected)
            val cleanText = precedingText.trim()
            val canRunAiImmediately = richCommand.enabled &&
                richCommand.type == CommandType.AI &&
                (cleanText.isNotEmpty() || richCommand.trigger.endsWith("reply") || richCommand.promptTemplate.contains("{screen_text}"))

            if (canRunAiImmediately) {
                if (!isProcessing.compareAndSet(false, true)) {
                    focused.safeRecycle()
                    handedOff = true
                    return
                }
                startWatchdog()
                cancelPendingProcessingReset()
                currentJob?.cancel()
                handedOff = true
                processCommand(focused, cleanText, richCommand)
            } else {
                handedOff = true
                val updatedText = precedingText + selected.trigger
                serviceScope.launch {
                    try {
                        replaceText(focused, updatedText)
                    } catch (_: Exception) {
                    } finally {
                        withContext(NonCancellable + Dispatchers.Main) {
                            recycleIfUnowned(focused)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (!handedOff) {
                recycleIfUnowned(focused)
            }
            Log.w(TAG, "autocomplete selection failed", e)
        }
    }

    private fun findFocusedEditableSource(): AccessibilityNodeInfo? {
        val root = try {
            rootInActiveWindow
        } catch (e: Exception) {
            Log.w(TAG, "focused-node fallback: root unavailable", e)
            null
        } ?: return null
        try {
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused === root) {
                if (root.isPassword) {
                    root.safeRecycle()
                    return null
                }
                return root
            }
            if (focused != null) {
                root.safeRecycle()
                if (focused.isPassword) {
                    focused.safeRecycle()
                    return null
                }
                return focused
            }
            // Second stage: findFocus found nothing, so walk the tree for an editable+focused
            // node. The walk recycles every visited node except the match it returns.
            val found = FocusedEditableFinder.find(AccessibilityFocusNode(root)) as? AccessibilityFocusNode
            return found?.node
        } catch (e: Exception) {
            Log.w(TAG, "focused-node fallback failed", e)
            root.safeRecycle()
            return null
        }
    }

    private fun handlePendingProcessTextReplacement(
        event: AccessibilityEvent,
        source: AccessibilityNodeInfo,
        afterText: String
    ): Boolean {
        val request = ProcessTextReplacementBridge.current(SystemClock.elapsedRealtime())
            ?: return false
        // Require a known source package that matches the event package to prevent cross-app
        // replacement hijacking.
        val eventPackage = event.packageName?.toString() ?: return false
        if (request.sourcePackage == null || eventPackage != request.sourcePackage) {
            return false
        }
        val beforeText = event.beforeText?.toString() ?: return false
        val edit = resolveProcessTextEdit(
            beforeText = beforeText,
            afterText = afterText,
            fromIndex = event.fromIndex,
            removedCount = event.removedCount,
            addedCount = event.addedCount,
            request = request
        )
        if (edit == ProcessTextEdit.Unrelated) {
            return false
        }
        if (edit is ProcessTextEdit.Appended && isProcessing.get()) {
            // A command is already running. Leave the request pending and the field untouched
            // instead of consuming the request and swallowing the user's keystroke — a later
            // text-changed event inside the bridge TTL can still apply it (#125).
            // Do NOT recycle `source` when returning false; the caller still owns it.
            return false
        }
        if (!ProcessTextReplacementBridge.consume(request)) {
            return false
        }
        if (edit == ProcessTextEdit.Replaced) {
            source.safeRecycle()
            return true
        }

        edit as ProcessTextEdit.Appended
        if (!isProcessing.compareAndSet(false, true)) {
            // Lost a race with a new command after the pre-check; the request is already
            // consumed, so drop this edit rather than clobbering the command's field writes.
            source.safeRecycle()
            return true
        }
        startWatchdog()
        cancelPendingProcessingReset()
        currentJob = serviceScope.launch {
            val thisJob = coroutineContext[Job]
            try {
                val replaced = replaceText(source, edit.correctedText)
                if (replaced) {
                    lastOriginalText = beforeText
                    lastUndoSourceId = sourceId(source)
                } else {
                    withContext(Dispatchers.Main) {
                        showToast(getString(R.string.toast_replace_failed))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    showToast(getString(R.string.toast_replace_failed))
                }
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    if (currentJob === thisJob) {
                        cancelWatchdog()
                        scheduleProcessingReset()
                    }
                    recycleIfUnowned(source)
                }
            }
        }
        return true
    }

    private fun processCommand(source: AccessibilityNodeInfo, text: String, command: RichCommand) {
        if (!keyManager.keystoreAvailable) {
            // keys_keystore_error rather than toast_keystore_unavailable: the latter tells the
            // user to reinstall, which destroys every key, command and setting, and does not
            // address the usual cause (the KeyStore key being invalidated by a lock-screen
            // change, where re-adding the keys is enough). Both strings are already localized.
            handler.post { overlayToast.show(getString(R.string.keys_keystore_error)) }
            cancelWatchdog()
            isProcessing.set(false)
            recycleIfUnowned(source)
            return
        }

        currentJob = serviceScope.launch {
            val thisJob = coroutineContext[Job]
            val originalText = text
            var spinnerJob: Job? = null
            try {
                val lang = PromptPlaceholders.languageFromTrigger(command.trigger)
                val appPackage = source.packageName?.toString()

                val needsScreenText = command.promptTemplate.contains("{screen_text}") || command.trigger.endsWith("reply")
                val screenTextStr = if (needsScreenText) {
                    val root = try { rootInActiveWindow } catch (e: Exception) { null }
                    extractScreenText(root, source)
                } else null

                // Prompt injection defense: never interpolate untrusted screen text into the
                // system prompt. Replace {screen_text} with a pointer and pass the screen context
                // strictly inside the user payload fenced in <screen_context>...</screen_context>.
                val sanitizedTemplate = command.promptTemplate
                    .replace("{screen_text}", "the <screen_context> block in the user input")
                val placeholderContext = PromptPlaceholders.Context(
                    text = text,
                    language = lang,
                    tone = null,
                    instruction = null,
                    app = appPackage,
                    screenText = null
                )
                val finalPrompt = PromptPlaceholders.render(sanitizedTemplate, placeholderContext)
                val userPayload = if (needsScreenText && !screenTextStr.isNullOrBlank()) {
                    if (text.isBlank()) {
                        "<screen_context>\n$screenTextStr\n</screen_context>"
                    } else {
                        "$text\n\n<screen_context>\n$screenTextStr\n</screen_context>"
                    }
                } else {
                    text
                }

                // Bypass cache whenever screen context is involved to prevent cross-conversation
                // cache collisions on ?reply or {screen_text} commands.
                val cachedResponse = if (needsScreenText) {
                    null
                } else {
                    com.mystx.app.model.HistoryManager.findCachedResponse(applicationContext, originalText, command.trigger)
                }
                val outcome = if (cachedResponse != null) {
                    CommandOutcome.Success(cachedResponse)
                } else {
                    withTimeout(90_000) {
                        runTextCommand(
                            applicationContext, keyManager, client, openAIClient,
                            finalPrompt, userPayload,
                            modelOverride = command.modelOverride,
                            temperatureOverride = command.temperature
                        ) { spinnerJob = startInlineSpinner(source, originalText) }
                    }
                }
                // From the first attempt onward the field holds the spinner glyph instead of the
                // user's text, so every outcome below starts by taking it back out. No spinner
                // means no usable key was ever found and the field was never touched — a failed
                // no-op write must not produce a "could not restore your text" prefix.
                val fieldWasAltered = spinnerJob != null
                spinnerJob?.cancelAndJoin()
                spinnerJob = null

                when (outcome) {
                    is CommandOutcome.Success -> {
                        if (!replaceText(source, outcome.text)) {
                            // The field rejected the write. Restore the user's text, and don't
                            // record an undo point or a CONFIRM haptic for text that never landed.
                            replaceText(source, originalText)
                            performHapticFeedback(HapticFeedbackConstants.REJECT)
                            showToast(getString(R.string.toast_replace_failed))
                        } else {
                            lastOriginalText = originalText
                            lastUndoSourceId = sourceId(source)
                            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                            statsManager.recordUsage(command.trigger)
                            com.mystx.app.model.HistoryManager.addEntry(applicationContext, originalText, command.trigger, outcome.text, false)
                        }
                    }
                    is CommandOutcome.Refusal -> {
                        replaceText(source, originalText)
                        performHapticFeedback(HapticFeedbackConstants.REJECT)
                        showToast(getString(R.string.error_safety_blocked))
                    }
                    // Nothing was sent, so there is nothing to restore.
                    is CommandOutcome.Unavailable -> showToast(outcome.message)
                    is CommandOutcome.Failure -> {
                        val restoredOk = !fieldWasAltered || replaceText(source, originalText)
                        performHapticFeedback(HapticFeedbackConstants.REJECT)
                        showToast(
                            if (restoredOk) outcome.message
                            else getString(R.string.toast_restore_failed) + "\n" + outcome.message
                        )
                    }
                }
            } catch (e: TimeoutCancellationException) {
                spinnerJob?.cancelAndJoin()
                // If the restore fails the field is left holding the spinner glyph, which
                // matters more to the user than the timeout itself — say so rather than
                // swallowing it (both strings already exist in every locale).
                var restoreFailed = false
                try { restoreFailed = !replaceText(source, originalText) } catch (_: Exception) { restoreFailed = true }
                showToast(
                    if (restoreFailed) getString(R.string.toast_restore_failed) + "\n" + getString(R.string.toast_request_timed_out)
                    else getString(R.string.toast_request_timed_out)
                )
            } catch (e: CancellationException) {
                withContext(NonCancellable + Dispatchers.Main) {
                    spinnerJob?.cancel()
                    // Only restore if this job still owns the field. The watchdog clears
                    // isProcessing as soon as it cancels, so a new command can start while this
                    // handler is still running under NonCancellable — and restoring the old text
                    // then would overwrite what the newer job has already written.
                    if (currentJob === thisJob) {
                        try { replaceText(source, originalText) } catch (_: Exception) {}
                    }
                }
                throw e
            } catch (e: Exception) {
                spinnerJob?.cancelAndJoin()
                // showToast() dismisses any visible toast first, so the previous code's
                // restore-failure toast was destroyed microseconds later by the error toast
                // below — making it unreadable. Combine them instead.
                var restoreFailed = false
                try { restoreFailed = !replaceText(source, originalText) } catch (_: Exception) { restoreFailed = true }
                val mapped = mapErrorMessage(e.message ?: "Unknown error")
                showToast(if (restoreFailed) getString(R.string.toast_restore_failed) + "\n" + mapped else mapped)
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    if (currentJob === thisJob) {
                        cancelWatchdog()
                        scheduleProcessingReset()
                    }
                    spinnerJob?.cancel()
                    recycleIfUnowned(source)
                }
            }
        }
    }

    private fun handleUndo(source: AccessibilityNodeInfo, currentText: String) {
        currentJob = serviceScope.launch {
            val thisJob = coroutineContext[Job]
            try {
                val previousText = lastOriginalText
                val undoId = lastUndoSourceId
                if (previousText == null || undoId != sourceId(source)) {
                    performHapticFeedback(HapticFeedbackConstants.REJECT)
                    showToast(getString(R.string.toast_nothing_to_undo))
                } else if (replaceText(source, previousText)) {
                    // Commit the new undo point only after the write succeeded. Doing it first
                    // meant a silently-failed replace destroyed the saved original text.
                    lastOriginalText = currentText
                    performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                } else {
                    performHapticFeedback(HapticFeedbackConstants.REJECT)
                    showToast(getString(R.string.toast_undo_failed))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showToast(getString(R.string.toast_undo_failed))
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    if (currentJob === thisJob) {
                        cancelWatchdog()
                        scheduleProcessingReset()
                    }
                    recycleIfUnowned(source)
                }
            }
        }
    }

    private fun handleClipboardCommand(source: AccessibilityNodeInfo, precedingText: String, command: Command) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        currentJob = serviceScope.launch {
            val thisJob = coroutineContext[Job]
            try {
                val trigger = command.trigger
                when {
                    trigger.endsWith("copy") -> {
                        val textToCopy = precedingText.trim()
                        if (textToCopy.isEmpty()) {
                            performHapticFeedback(HapticFeedbackConstants.REJECT)
                            showToast(getString(R.string.toast_nothing_to_copy))
                        } else {
                            // The success decision must be made OUTSIDE the inner withContext:
                            // return@withContext exits only that lambda, so the success toast
                            // still fired — and since showToast dismisses the previous toast, it
                            // hid the failure message entirely.
                            val wrote = withContext(Dispatchers.Main) {
                                replaceText(source, precedingText, callerOwnsClipboard = true)
                            }
                            if (wrote) {
                                lastCopiedText = textToCopy
                                withContext(Dispatchers.Main) {
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Mystx", textToCopy))
                                }
                                performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                                showToast(getString(R.string.toast_copied))
                                statsManager.recordUsage(command.trigger)
                            } else {
                                performHapticFeedback(HapticFeedbackConstants.REJECT)
                                showToast(getString(R.string.toast_replace_failed))
                            }
                        }
                    }
                    trigger.endsWith("cut") -> {
                        val textToCut = precedingText.trim()
                        if (textToCut.isEmpty()) {
                            performHapticFeedback(HapticFeedbackConstants.REJECT)
                            showToast(getString(R.string.toast_nothing_to_cut))
                        } else {
                            val wrote = withContext(Dispatchers.Main) {
                                replaceText(source, "", callerOwnsClipboard = true)
                            }
                            if (wrote) {
                                lastCopiedText = textToCut
                                lastOriginalText = precedingText
                                lastUndoSourceId = sourceId(source)
                                withContext(Dispatchers.Main) {
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Mystx", textToCut))
                                }
                                performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                                showToast(getString(R.string.toast_cut))
                                statsManager.recordUsage(command.trigger)
                            } else {
                                // Never claim "Cut to clipboard" while the text is still there.
                                performHapticFeedback(HapticFeedbackConstants.REJECT)
                                showToast(getString(R.string.toast_replace_failed))
                            }
                        }
                    }
                    trigger.endsWith("paste") -> handlePasteInto(source, precedingText, keepPrefix = precedingText, command = command)
                    trigger.endsWith("replace") -> handlePasteInto(source, precedingText, keepPrefix = "", command = command)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showToast(getString(R.string.toast_clipboard_failed))
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    if (currentJob === thisJob) {
                        cancelWatchdog()
                        scheduleProcessingReset()
                    }
                    recycleIfUnowned(source)
                }
            }
        }
    }

    /**
     * Handles `?paste` and `?replace`.
     *
     * [keepPrefix] is the text to keep in front of the pasted content: the text preceding
     * the trigger for `?paste`, empty for `?replace`.
     *
     * Prefers [pasteFromSystemClipboard], which drives the target app's own paste action so
     * the *real* system clipboard is used. The previous implementation read the clipboard
     * itself and fell back to [lastCopiedText], which could never work for text copied in
     * another app: an accessibility service is not the focused window and not the default
     * IME, and framework ClipboardService gates OP_READ_CLIPBOARD on exactly that — so
     * `primaryClip` was always null and `?paste` reported "Clipboard is empty" for anything
     * Mystx had not copied itself. Writing is not gated, which is why `?copy` works and
     * why the fallback below can still stage text on the clipboard.
     */
    private suspend fun handlePasteInto(
        source: AccessibilityNodeInfo,
        precedingText: String,
        keepPrefix: String,
        command: Command
    ) {
        val pasted = pasteFromSystemClipboard(source, keepPrefix)
        if (pasted != null) {
            lastOriginalText = precedingText
            lastUndoSourceId = sourceId(source)
            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            statsManager.recordUsage(command.trigger)
            return
        }

        // Either the clipboard is empty or the field ignored ACTION_SET_TEXT / ACTION_PASTE.
        // Fall back to the only clipboard content this service is allowed to know about: what
        // it last copied itself.
        val fallback = lastCopiedText
        if (fallback.isNullOrEmpty()) {
            performHapticFeedback(HapticFeedbackConstants.REJECT)
            showToast(getString(R.string.toast_clipboard_empty))
            return
        }
        if (replaceText(source, keepPrefix + fallback)) {
            lastOriginalText = precedingText
            lastUndoSourceId = sourceId(source)
            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            statsManager.recordUsage(command.trigger)
        } else {
            performHapticFeedback(HapticFeedbackConstants.REJECT)
            showToast(getString(R.string.toast_replace_failed))
        }
    }

    /**
     * Strips the trigger, puts the caret after [keepPrefix], and asks the target app to paste.
     * The app performs the read under its own window focus, so this honours text copied
     * anywhere on the device without Mystx ever reading the clipboard.
     *
     * Returns the resulting field text, or null when the field does not offer a paste action,
     * the app refused a step, or the paste landed somewhere unexpected. The field is left
     * untouched in the first case and holding [keepPrefix] in the others, both of which the
     * caller's fallback can recover from.
     */
    private suspend fun pasteFromSystemClipboard(
        source: AccessibilityNodeInfo,
        keepPrefix: String
    ): String? = withContext(Dispatchers.Main) {
        if (!source.refresh()) return@withContext null
        // Check before touching anything: TextView only advertises ACTION_PASTE when the field is
        // editable, has a selection, AND hasPrimaryClip() is true. Without this guard an empty
        // clipboard still got the trigger stripped by the setFieldText below, so the command
        // silently ate the user's "?paste" and then reported the clipboard was empty.
        val pasteSupported = source.actionList.any {
            it.id == AccessibilityNodeInfo.ACTION_PASTE
        }
        if (!pasteSupported) return@withContext null
        if (!setFieldText(source, keepPrefix)) return@withContext null
        delay(50)
        if (!source.refresh()) return@withContext null
        // Bail out if the field silently rejected the write, otherwise the paste would land
        // on top of the still-present trigger text.
        if (source.text?.toString() != keepPrefix) return@withContext null

        val caret = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, keepPrefix.length)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, keepPrefix.length)
        }
        source.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, caret)
        if (!source.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return@withContext null

        delay(100)
        if (!source.refresh()) return@withContext null
        val after = source.text?.toString() ?: return@withContext null
        // Nothing added => empty clipboard or an ignored paste. Not starting with keepPrefix
        // => the app ignored ACTION_SET_SELECTION and pasted somewhere else; treat both as a
        // failure so the caller's fallback can put the field into a known state.
        if (after == keepPrefix || !after.startsWith(keepPrefix)) return@withContext null
        scheduleTextVerification(source, after)
        after
    }

    /**
     * Writes [newText] into [source]. Returns false when the field could not be updated.
     * It previously returned Unit and signalled failure by returning early, which made every
     * failure invisible: handleUndo had already overwritten its saved original text, and the
     * restore paths could not tell a real restore from a silent no-op.
     */
    private suspend fun replaceText(
        source: AccessibilityNodeInfo,
        newText: String,
        // When the caller owns the clipboard after this call (?copy / ?cut), the paste fallback
        // must not restore or clear it — that destroyed the very clip the command just placed.
        callerOwnsClipboard: Boolean = false
    ): Boolean = withContext(Dispatchers.Main) {
        var currentSource = source
        var sourceIsOwned = false
        val expectedPackage = try { source.packageName?.toString() } catch (_: Exception) { null }
        val expectedSourceId = try { sourceId(source) } catch (_: Exception) { null }

        fun refreshOrFallback(): Boolean {
            if (currentSource.refresh()) return true
            val fallback = findFocusedEditableSource() ?: return false
            val fallbackPkg = try { fallback.packageName?.toString() } catch (_: Exception) { null }
            val fallbackId = try { sourceId(fallback) } catch (_: Exception) { null }
            val fallbackIsPassword = try { fallback.isPassword } catch (_: Exception) { true }
            if (fallbackIsPassword ||
                expectedPackage == null || fallbackPkg != expectedPackage ||
                expectedSourceId == null || fallbackId != expectedSourceId
            ) {
                fallback.safeRecycle()
                return false
            }
            if (sourceIsOwned && currentSource !== lastReplacedSource) currentSource.safeRecycle()
            currentSource = fallback
            sourceIsOwned = true
            return true
        }

        try {
            if (!refreshOrFallback()) return@withContext false
            val bundle = Bundle()
            bundle.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)

            val success = currentSource.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle)

            if (success) {
                // Verify the text actually persisted — some apps (Firefox, Google Keep)
                // return true but don't update their internal text state
                delay(100)
                if (!refreshOrFallback()) {
                    // The node was recycled during the verification delay. Reading .text now
                    // would throw IllegalStateException; report the write as unverified and let
                    // the caller's failure path handle it instead of failing the replacement.
                    return@withContext false
                }
                val currentText = currentSource.text?.toString()
                if (currentText == newText) {
                    scheduleTextVerification(currentSource, newText)
                    return@withContext true // Text persisted
                }
                // Some editors (WebView-based, Samsung Notes, Keep) accept ACTION_SET_TEXT but
                // commit asynchronously — give them one longer window before declaring the write
                // ignored, so note-apps don't get a spurious clipboard fallback (#125).
                delay(400)
                if (!refreshOrFallback()) return@withContext false
                val settledText = currentSource.text?.toString()
                if (settledText == newText) {
                    scheduleTextVerification(currentSource, newText)
                    return@withContext true // Text persisted late
                }
                // Text didn't persist, fall through to clipboard fallback
            }

            // Clipboard fallback: select all + paste (goes through app's input pipeline)
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val oldClip = clipboard.primaryClip
            val clipLabel = "mystx_paste_${System.currentTimeMillis()}"
            val newClip = ClipData.newPlainText(clipLabel, newText)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                newClip.description.extras = android.os.PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            }
            clipboard.setPrimaryClip(newClip)

            if (!refreshOrFallback() || currentSource.text == null) {
                // We already replaced the clipboard above; bail out without leaving our temp clip
                // (which holds the transformed text) as the user's clipboard.
                if (!callerOwnsClipboard) restoreClipboard(clipboard, oldClip, clipLabel)
                return@withContext false
            }
            val selectAllArgs = Bundle()
            selectAllArgs.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
            selectAllArgs.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, currentSource.text?.length ?: 0)
            currentSource.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selectAllArgs)

            val pasted = currentSource.performAction(AccessibilityNodeInfo.ACTION_PASTE)

            if (pasted) {
                scheduleTextVerification(currentSource, newText)
            }

            if (!callerOwnsClipboard) {
                // Deliberately does NOT touch `source`: scheduleTextVerification recycles the node
                // at +300ms, so source.refresh() here threw IllegalStateException on API < 33.
                // pendingClipRestore lets onInterrupt/onDestroy run this synchronously — both flush
                // the handler, which previously cancelled it and left Mystx's temp clip (the
                // transformed text) as the user's clipboard indefinitely.
                val currentPending = Triple(clipboard, oldClip, clipLabel)
                pendingClipRestore = currentPending
                handler.postDelayed({
                    try {
                        restoreClipboard(clipboard, oldClip, clipLabel)
                    } catch (_: Exception) {
                    } finally {
                        if (pendingClipRestore === currentPending) {
                            pendingClipRestore = null
                        }
                    }
                }, 500)
            }
            // Report what the paste action actually returned. Returning an unconditional true here
            // silently defeated every caller's failure check.
            pasted
        } finally {
            if (sourceIsOwned && currentSource !== lastReplacedSource) {
                currentSource.safeRecycle()
            }
        }
    }

    /**
     * Puts the user's clipboard back after the paste fallback in [replaceText], checking the
     * unique clip label first so anything the user copied in the meantime is never clobbered.
     * On API 28+, clears the primary clip cleanly when [oldClip] is unavailable instead of
     * writing an empty string or stale [lastCopiedText].
     */
    private fun restoreClipboard(clipboard: ClipboardManager, oldClip: ClipData?, ourClipLabel: String) {
        try {
            val currentLabel = clipboard.primaryClipDescription?.label?.toString()
            if (currentLabel != null && currentLabel != ourClipLabel) return // user copied something newer
            if (oldClip != null) {
                clipboard.setPrimaryClip(oldClip)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                clipboard.clearPrimaryClip()
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    private fun AccessibilityNodeInfo.safeRecycle() {
        try { recycle() } catch (_: Exception) {}
    }

    /** Recycle source only if scheduleTextVerification didn't take ownership. */
    private fun recycleIfUnowned(source: AccessibilityNodeInfo) {
        if (lastReplacedSource !== source) {
            source.safeRecycle()
        }
    }

    private fun scheduleTextVerification(source: AccessibilityNodeInfo, expectedText: String) {
        lastReplacedText = expectedText
        lastReplacedAt = System.currentTimeMillis()
        // Recycle the previous source if it's a different node
        val prev = lastReplacedSource
        if (prev != null && prev !== source) {
            prev.safeRecycle()
        }
        lastReplacedSource = source
        verifyRunnable?.let { handler.removeCallbacks(it) }
        val capturedSource = source
        val runnable = Runnable {
            try {
                if (!capturedSource.refresh()) return@Runnable
                val currentText = capturedSource.text?.toString()
                val isImeClobber = currentText != null && currentText.isNotEmpty() && expectedText.startsWith(currentText)
                if (isImeClobber && currentText != expectedText && currentText.length < expectedText.length) {
                    val bundle = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, expectedText)
                    }
                    capturedSource.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle)
                }
            } catch (_: Exception) {
            } finally {
                // Only recycle if this source is still the current one (not replaced by a newer command)
                if (lastReplacedSource === capturedSource) {
                    lastReplacedText = null
                    capturedSource.safeRecycle()
                    lastReplacedSource = null
                }
            }
        }
        verifyRunnable = runnable
        if (!handler.postDelayed(runnable, 300)) {
            lastReplacedText = null
            lastReplacedAt = 0L
            lastReplacedSource = null
        }
    }

    private fun setFieldText(source: AccessibilityNodeInfo, text: String): Boolean {
        if (!source.refresh()) return false
        val bundle = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return source.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle)
    }

    private fun startInlineSpinner(source: AccessibilityNodeInfo, baseText: String): Job {
        return serviceScope.launch(Dispatchers.Main) {
            var frameIndex = 0
            try {
                while (isActive) {
                    if (!setFieldText(source, "$baseText ${SPINNER_FRAMES[frameIndex]}")) break
                    frameIndex = (frameIndex + 1) % SPINNER_FRAMES.size
                    delay(200)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The node was recycled or the view went away mid-request; stop the spinner
                // instead of letting an unhandled exception kill the service. The AI result
                // path still restores the original text. See #125.
                Log.w(TAG, "spinner node went stale; stopping spinner", e)
            }
        }
    }

    /**
     * Runs a paste-fallback clipboard restore that has not fired yet. Both onInterrupt and
     * onDestroy call handler.removeCallbacksAndMessages(null), which cancelled the pending
     * +500ms restore and left Mystx's temp clip (the user's transformed text) on the
     * clipboard for good.
     */
    private fun flushPendingClipRestore() {
        val pending = pendingClipRestore ?: return
        pendingClipRestore = null
        restoreClipboard(pending.first, pending.second, pending.third)
    }

    private fun mapErrorMessage(raw: String): String = getString(ErrorMessages.map(raw))

    private suspend fun showToast(msg: String) = withContext(Dispatchers.Main) {
        overlayToast.show(msg)
    }

    @Suppress("DEPRECATION")
    private fun performHapticFeedback(feedbackType: Int) {
        handler.post {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager ?: return@post
                    val vibrator = vibratorManager.defaultVibrator
                    if (!vibrator.hasVibrator()) return@post
                    when (feedbackType) {
                        HapticFeedbackConstants.CONFIRM ->
                            vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
                        HapticFeedbackConstants.REJECT ->
                            vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK))
                    }
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    @Suppress("DEPRECATION")
                    val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return@post
                    if (!vibrator.hasVibrator()) return@post
                    when (feedbackType) {
                        HapticFeedbackConstants.CONFIRM ->
                            vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
                        HapticFeedbackConstants.REJECT ->
                            vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK))
                    }
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    @Suppress("DEPRECATION")
                    val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return@post
                    if (!vibrator.hasVibrator()) return@post
                    vibrator.vibrate(VibrationEffect.createOneShot(40L, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return@post
                    if (!vibrator.hasVibrator()) return@post
                    vibrator.vibrate(40L)
                }
            } catch (_: Exception) {}
        }
    }

    private fun dismissVaultOverlay() {
        vaultPickerOverlay?.dismissPicker()
        clearPendingVaultNode()
    }

    private fun clearPendingVaultNode() {
        vaultLookupJob?.cancel()
        vaultLookupJob = null
        val old = pendingVaultNode
        pendingVaultNode = null
        old?.let { recycleIfUnowned(it) }
    }

    private fun safeObtainNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        return try {
            AccessibilityNodeInfo.obtain(node)
        } catch (_: Throwable) {
            null
        }
    }

    private fun obtainPendingVaultNode(source: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        clearPendingVaultNode()
        return (safeObtainNode(source) ?: findFocusedEditableSource())?.also {
            pendingVaultNode = it
        }
    }

    private fun consumePendingVaultNode(expected: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (expected == null) return null
        val node = pendingVaultNode
        return if (node === expected) {
            pendingVaultNode = null
            node
        } else {
            null
        }
    }

    private fun launchPowerReplace(node: AccessibilityNodeInfo?, updatedText: String) {
        val nodeCopy = safeObtainNode(node) ?: findFocusedEditableSource() ?: return
        lastReplacedText = updatedText
        lastReplacedAt = System.currentTimeMillis()
        serviceScope.launch(Dispatchers.Main.immediate) {
            try {
                if (replaceText(nodeCopy, updatedText)) {
                    lastReplacedText = updatedText
                    lastReplacedAt = System.currentTimeMillis()
                }
            } catch (_: Throwable) {
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    recycleIfUnowned(nodeCopy)
                }
            }
        }
    }

    private fun handleMystxPowerTriggers(
        source: AccessibilityNodeInfo,
        text: String,
        eventPkg: String?
    ): Boolean {
        val lastSpace = text.indexOfLast { it.isWhitespace() }
        val activeTokenCandidate = if (lastSpace >= 0) text.substring(lastSpace + 1) else text
        val hasPowerSyntax = activeTokenCandidate.startsWith("@") ||
            activeTokenCandidate.startsWith("!") ||
            DOUBLE_TILDE_REGEX.containsMatchIn(text) ||
            MystxPowerEngine.tryEvaluateInlineMath(text) != null ||
            (vaultStore != null && MystxPowerEngine.tryExpandInstantAtVariable(text, vaultStore!!) != null) ||
            PHONE_SEARCH_REGEX.containsMatchIn(text) ||
            (text.endsWith(" ") && Regex("""(?:^|\s)!\s*\S+.* $""").containsMatchIn(text))

        // Enforce 6-Hour Ad Unlock / Pro Gate for @, !, =, and ~~ triggers (single ~ is gated on pill tap so ~500 works freely).
        if (hasPowerSyntax && !AccessGateManager.hasAiAccess(applicationContext)) {
            dismissVaultOverlay()
            val now = System.currentTimeMillis()
            if (now - lastPowerGatePromptAt > 8_000L) {
                lastPowerGatePromptAt = now
                overlayToast.show("Watch 1 ad to unlock Mystx for 6 hours")
                AccessGateManager.launchUnlockPrompt(applicationContext)
            }
            return false
        }

        // 0. Double tilde `~~` opens Super Lens directly (single `~` shows non-intrusive pill bar below)
        DOUBLE_TILDE_REGEX.find(text)?.let { m ->
            val token = m.groupValues[1].lowercase(Locale.ROOT)
            val singleForm = token.removePrefix("~")
            val langOverride = if (singleForm.length > 1) TILDE_LANG_OVERRIDES[singleForm] else null
            val cleanedText = text.removeRange(m.range).trimEnd()
            dismissVaultOverlay()
            return triggerSuperLensSession(
                targetNode = source,
                cleanedText = cleanedText,
                langOverride = langOverride,
                initialMode = LensMode.TRANSLATE
            )
        }

        // 1. 0ms Inline Math Calculator (= or = , supports * / × ÷ + - ^ and % of)
        MystxPowerEngine.tryEvaluateInlineMath(text)?.let { res ->
            val updated = text.substring(0, res.matchStart) + res.replacement
            dismissVaultOverlay()
            launchPowerReplace(source, updated)
            return true
        }

        val store = vaultStore ?: return false

        // 2. ! Instant Actions & App Launcher (on trailing Space: !numsave1234567890 nava, !freefire, !wa, !timer, !flash)
        MystxPowerEngine.tryExecuteBangAction(this, text, store)?.let { action ->
            val cleaned = text.substring(0, action.matchStart).trimEnd()
            dismissVaultOverlay()
            overlayToast.show(action.statusToast)
            launchPowerReplace(source, cleaned)
            return true
        }

        // 3. Instant @date / @time / @now / @split 2400/4 (on trailing Space)
        MystxPowerEngine.tryExpandInstantAtVariable(text, store)?.let { res ->
            val updated = text.substring(0, res.matchStart) + res.replacement
            dismissVaultOverlay()
            launchPowerReplace(source, updated)
            return true
        }

        // Active token detection for Glassmorphism `~`, `@`, and `!` Popups
        val lastSpaceIdx = text.indexOfLast { it.isWhitespace() }
        val activeToken = if (lastSpaceIdx >= 0) text.substring(lastSpaceIdx + 1) else text
        val tokenStart = if (lastSpaceIdx >= 0) lastSpaceIdx + 1 else 0
        val prefixBeforeToken = text.substring(0, tokenStart)

        // 3b. Sleek non-intrusive `~` Super Lens pill bar (does NOT hijack `~500`; dismisses if user keeps typing normal text)
        val lowerActiveTok = activeToken.lowercase(Locale.ROOT)
        val isTildeSuggestion = lowerActiveTok == "~" ||
            (lowerActiveTok.startsWith("~") && TILDE_SHORTCUT_TOKENS.any { it.startsWith(lowerActiveTok) })
        if (isTildeSuggestion) {
            val capturedNode = obtainPendingVaultNode(source) ?: return false
            vaultPickerOverlay?.showAtTagBar(TILDE_PILLS) { chosenPill ->
                val node = consumePendingVaultNode(capturedNode) ?: return@showAtTagBar
                try {
                    val (mode, lang) = when (chosenPill) {
                        "OCR Copy" -> LensMode.OCR to null
                        "∑ Solve" -> LensMode.SOLVE to null
                        "⚡ Summary" -> LensMode.SUMMARIZE to null
                        "💬 Reply" -> LensMode.REPLY to null
                        "⊞ Scan QR" -> LensMode.QR_SCAN to null
                        "~teng" -> LensMode.TRANSLATE to "Tenglish"
                        "~heng" -> LensMode.TRANSLATE to "Hinglish"
                        "~te" -> LensMode.TRANSLATE to "Telugu"
                        "~en" -> LensMode.TRANSLATE to "English"
                        else -> LensMode.TRANSLATE to null
                    }
                    triggerSuperLensSession(
                        targetNode = node,
                        cleanedText = prefixBeforeToken.trimEnd(),
                        langOverride = lang,
                        initialMode = mode
                    )
                } finally {
                    recycleIfUnowned(node)
                }
            }
            return true
        }

        // 4. `@phone <search>` live contact search (async on Dispatchers.IO — zero main-thread IPC!)
        PHONE_SEARCH_REGEX.find(text)?.let { m ->
            val query = m.groupValues[1].trim()
            val beforePhone = text.substring(0, m.range.first)
            val capturedNode = obtainPendingVaultNode(source) ?: return false
            vaultLookupJob = serviceScope.launch(Dispatchers.IO) {
                val contacts = store.getItemsForTag("@phone", query)
                if (!isActive) return@launch
                handler.post {
                    if (pendingVaultNode !== capturedNode) return@post
                    if (contacts.isNotEmpty()) {
                        vaultPickerOverlay?.showVaultPicker(
                            tag = "@phone · $query",
                            items = contacts,
                            targetPackage = eventPkg,
                            onSelectText = { selected ->
                                consumePendingVaultNode(capturedNode)?.let { node ->
                                    launchPowerReplace(node, beforePhone + selected.value)
                                    recycleIfUnowned(node)
                                }
                            },
                            onShareFile = {
                                consumePendingVaultNode(capturedNode)?.let { recycleIfUnowned(it) }
                            }
                        )
                    } else {
                        dismissVaultOverlay()
                    }
                }
            }
            return true
        }

        // 5. `@` Frosted Glass Popup (typing `@` shows all categories; exact `@mail`/`@phone`/`@resume`/`@upiqr` opens item list!)
        if (activeToken.startsWith("@")) {
            val isExactKnownTag = activeToken.length >= 2 && (
                activeToken.equals("@phone", ignoreCase = true) ||
                activeToken.equals("@mail", ignoreCase = true) ||
                store.getAvailableAtTags().any { it.equals(activeToken, ignoreCase = true) }
            )
            if (isExactKnownTag) {
                val capturedNode = obtainPendingVaultNode(source) ?: return false
                val tokLower = activeToken.lowercase(Locale.ROOT)
                vaultLookupJob = serviceScope.launch(Dispatchers.IO) {
                    val exactItems = store.getItemsForTag(activeToken)
                    if (!isActive) return@launch
                    handler.post {
                        if (pendingVaultNode !== capturedNode) return@post
                        if (exactItems.isNotEmpty()) {
                            vaultPickerOverlay?.showVaultPicker(
                                tag = tokLower,
                                items = exactItems,
                                targetPackage = eventPkg,
                                onSelectText = { selected ->
                                    consumePendingVaultNode(capturedNode)?.let { node ->
                                        launchPowerReplace(node, prefixBeforeToken + selected.value)
                                        recycleIfUnowned(node)
                                    }
                                },
                                onShareFile = {
                                    consumePendingVaultNode(capturedNode)?.let { node ->
                                        launchPowerReplace(node, prefixBeforeToken.trimEnd())
                                        recycleIfUnowned(node)
                                    }
                                }
                            )
                        } else {
                            val matchingTags = store.getAvailableAtTags().filter {
                                it.startsWith(activeToken, ignoreCase = true)
                            }
                            if (matchingTags.isNotEmpty()) {
                                vaultPickerOverlay?.showAtTagBar(matchingTags) { chosenTag ->
                                    if (pendingVaultNode !== capturedNode) return@showAtTagBar
                                    val instant = MystxPowerEngine.tryExpandInstantAtVariable("$chosenTag ", store)
                                    if (instant != null) {
                                        consumePendingVaultNode(capturedNode)?.let { node ->
                                            launchPowerReplace(node, prefixBeforeToken + instant.replacement)
                                            recycleIfUnowned(node)
                                        }
                                        return@showAtTagBar
                                    }
                                    consumePendingVaultNode(capturedNode)?.let { node ->
                                        launchPowerReplace(node, "$prefixBeforeToken$chosenTag ")
                                        recycleIfUnowned(node)
                                    }
                                    val tip = if (chosenTag == "@split") {
                                        "Type @split 2400/4 then Space"
                                    } else {
                                        "Add items under $chosenTag in Mystx Vault"
                                    }
                                    overlayToast.show(tip)
                                }
                            } else {
                                dismissVaultOverlay()
                            }
                        }
                    }
                }
                return true
            }

            // Show glass pill bar of matching `@` tags when user typed `@` or partial `@m`
            val matchingTags = store.getAvailableAtTags().filter {
                it.startsWith(activeToken, ignoreCase = true)
            }
            if (matchingTags.isNotEmpty()) {
                val capturedNode = obtainPendingVaultNode(source) ?: return false
                vaultPickerOverlay?.showAtTagBar(matchingTags) { chosenTag ->
                    if (pendingVaultNode !== capturedNode) return@showAtTagBar
                    // Instant @date / @time
                    val instant = MystxPowerEngine.tryExpandInstantAtVariable("$chosenTag ", store)
                    if (instant != null) {
                        consumePendingVaultNode(capturedNode)?.let { node ->
                            launchPowerReplace(node, prefixBeforeToken + instant.replacement)
                            recycleIfUnowned(node)
                        }
                        return@showAtTagBar
                    }
                    // Load tag items off the main thread before showing glass item list
                    vaultLookupJob?.cancel()
                    vaultLookupJob = serviceScope.launch(Dispatchers.IO) {
                        val tagItems = store.getItemsForTag(chosenTag)
                        if (!isActive) return@launch
                        handler.post {
                            if (pendingVaultNode !== capturedNode) return@post
                            if (tagItems.isNotEmpty()) {
                                vaultPickerOverlay?.showVaultPicker(
                                    tag = chosenTag,
                                    items = tagItems,
                                    targetPackage = eventPkg,
                                    onSelectText = { selected ->
                                        consumePendingVaultNode(capturedNode)?.let { liveNode ->
                                            launchPowerReplace(liveNode, prefixBeforeToken + selected.value)
                                            recycleIfUnowned(liveNode)
                                        }
                                    },
                                    onShareFile = {
                                        consumePendingVaultNode(capturedNode)?.let { liveNode ->
                                            launchPowerReplace(liveNode, prefixBeforeToken.trimEnd())
                                            recycleIfUnowned(liveNode)
                                        }
                                    }
                                )
                            } else {
                                consumePendingVaultNode(capturedNode)?.let { node ->
                                    launchPowerReplace(node, "$prefixBeforeToken$chosenTag ")
                                    recycleIfUnowned(node)
                                }
                                val tip = if (chosenTag == "@split") {
                                    "Type @split 2400/4 then Space"
                                } else {
                                    "Add items under $chosenTag in Mystx Vault"
                                }
                                overlayToast.show(tip)
                            }
                        }
                    }
                }
                return true
            }
        }

        // 6. `!` Frosted Glass Popup (typing `!` or `!fr` shows all App Shortcuts + !numsave, !wa, !timer, !flash!)
        if (activeToken.startsWith("!")) {
            val suggestions = MystxPowerEngine.getBangSuggestions(store, activeToken)
            if (suggestions.isNotEmpty()) {
                val capturedNode = obtainPendingVaultNode(source)
                vaultPickerOverlay?.showBangBar(suggestions) { chosen ->
                    val node = consumePendingVaultNode(capturedNode)
                    if (capturedNode != null && node == null) return@showBangBar
                    try {
                        when {
                            chosen.packageName != null -> {
                                launchPowerReplace(node, prefixBeforeToken.trimEnd())
                                val launched = MystxPowerEngine.launchPackage(this, chosen.packageName)
                                overlayToast.show(
                                    if (launched) "Launching ${chosen.label}"
                                    else "Allow Background Pop-up permission in Settings"
                                )
                            }
                            chosen.trigger == "!flash" -> {
                                launchPowerReplace(node, prefixBeforeToken.trimEnd())
                                MystxPowerEngine.toggleFlashlight(applicationContext)
                            }
                            chosen.autoInsertTemplate != null -> {
                                launchPowerReplace(node, prefixBeforeToken + chosen.autoInsertTemplate)
                            }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        node?.let { recycleIfUnowned(it) }
                    }
                }
                return true
            }
        }

        dismissVaultOverlay()
        return false
    }

    override fun onInterrupt() {
        cancelPendingLensAndRestoreKeyboard()
        ocrEdge?.hide()
        flushPendingClipRestore()
        isProcessing.set(false)
        currentJob?.cancel()
        serviceJob.cancelChildren()
        handler.removeCallbacksAndMessages(null)
        lastReplacedText = null
        lastReplacedAt = 0L
        lastReplacedSource?.safeRecycle()
        lastReplacedSource = null
        dismissVaultOverlay()
        if (overlayToastInitialized) {
            overlayToast.dismiss()
        }
        if (autocompleteOverlayInitialized) {
            autocompleteOverlay.dismiss()
        }
    }

    private fun hideSoftKeyboardForLens() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                softKeyboardController.setShowMode(SHOW_MODE_HIDDEN)
                lensHidKeyboard = true
            } catch (_: Throwable) {
            }
        }
    }

    private fun restoreSoftKeyboard() {
        if (!lensHidKeyboard) return
        lensHidKeyboard = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                softKeyboardController.setShowMode(SHOW_MODE_AUTO)
            } catch (_: Throwable) {
            }
        }
    }

    private fun cancelPendingLensAndRestoreKeyboard() {
        lensLaunchSeq++
        screenTranslateOverlay?.dismiss()
        lensSessionActive = false
        ocrShortcutActive = false
        restoreSoftKeyboard()
        handler.post { refreshOcrEdge() }
    }

    private fun triggerSuperLensSession(
        targetNode: AccessibilityNodeInfo?,
        cleanedText: String,
        langOverride: String?,
        initialMode: LensMode,
        shortcutOnly: Boolean = false
    ): Boolean {
        if (!AccessGateManager.hasAiAccess(applicationContext)) {
            val now = System.currentTimeMillis()
            if (now - lastPowerGatePromptAt > 8_000L) {
                lastPowerGatePromptAt = now
                overlayToast.show("Watch 1 ad to unlock Mystx for 6 hours")
                AccessGateManager.launchUnlockPrompt(applicationContext)
            }
            return false
        }

        val mySeq = ++lensLaunchSeq
        lensSessionActive = true
        ocrEdge?.hide()
        // A global OCR shortcut must never replace/clear the user's focused field.
        if (!shortcutOnly) {
            launchPowerReplace(targetNode, cleanedText)
            hideSoftKeyboardForLens()
        }

        serviceScope.launch {
            var handedBitmapToOverlay = false
            var capturedBitmap: Bitmap? = null
            try {
                // Wait for keyboard hide animation & text cleanup before taking screenshot.
                delay(360L)
                if (mySeq != lensLaunchSeq) return@launch

                val fallbackBlocks = withContext(Dispatchers.Main) {
                    if (mySeq != lensLaunchSeq) emptyList() else collectVisibleScreenTextBlocks()
                }
                if (mySeq != lensLaunchSeq) return@launch
                if (shortcutOnly && !withContext(Dispatchers.Main) { canOpenOcrShortcut() }) return@launch

                capturedBitmap = MystxLensOcrEngine.captureScreenBitmap(this@AssistantService)
                val overlay = screenTranslateOverlay
                if (mySeq != lensLaunchSeq || overlay == null) return@launch

                handedBitmapToOverlay = true
                overlay.show(
                    blocks = fallbackBlocks,
                    initialLangOverride = langOverride,
                    initialMode = initialMode,
                    ocrOnly = shortcutOnly,
                    onDismissed = {
                        MystxLensOcrEngine.recycleBitmapSafely(capturedBitmap)
                        if (mySeq == lensLaunchSeq) {
                            lensSessionActive = false
                            ocrShortcutActive = false
                            restoreSoftKeyboard()
                            handler.post { refreshOcrEdge() }
                        }
                    }
                ) { mode, cropRect, a11yFallback, targetLang, script, onResult ->
                    serviceScope.launch {
                        try {
                            if (mode == LensMode.QR_SCAN) {
                                val qrFound = if (capturedBitmap != null && !capturedBitmap.isRecycled) {
                                    MystxLensOcrEngine.scanQrInCrop(capturedBitmap, cropRect)
                                } else emptyList()
                                val scanBlocks = if (capturedBitmap != null && !capturedBitmap.isRecycled) {
                                    MystxLensOcrEngine.recognizeTextInCrop(capturedBitmap, cropRect, script)
                                } else a11yFallback
                                val urlRegex = Regex("""(?:https?://|upi://)[^\s"'<>]+""", RegexOption.IGNORE_CASE)
                                val textLinks = scanBlocks
                                    .flatMap { urlRegex.findAll(it.text).map { m -> m.value.trimEnd('.', ',', ')') }.toList() }
                                    .distinct()
                                    .map { ScannedQrItem(it, if (it.startsWith("upi://", true)) "UPI Link" else "Detected Link", true) }
                                val all = (qrFound + textLinks).distinctBy { it.rawValue }
                                onResult(
                                    if (all.isEmpty()) LensResult.Error("No QR code or link found in selected box")
                                    else LensResult.QrResults(all)
                                )
                                return@launch
                            }

                            val ocrBlocks = if (capturedBitmap != null && !capturedBitmap.isRecycled) {
                                MystxLensOcrEngine.recognizeTextInCrop(capturedBitmap, cropRect, script)
                                    .sortedWith(compareBy<ScreenTextBlock> { it.bounds.top }.thenBy { it.bounds.left })
                            } else emptyList()
                            val allBlocks = if (ocrBlocks.isNotEmpty()) ocrBlocks else a11yFallback
                            // Keep raw extraction complete. Existing translation UI can only display 28 bubbles.
                            if (mode == LensMode.TRANSLATE && allBlocks.size > 28) {
                                onResult(LensResult.Error("Too many text blocks for in-place translation. Select a smaller area or use OCR Copy."))
                                return@launch
                            }
                            val selectedBlocks = allBlocks
                            if (selectedBlocks.isEmpty()) {
                                onResult(LensResult.Error("No text found inside the box"))
                                return@launch
                            }

                            val combinedText = selectedBlocks.joinToString("\n") { it.text.trim() }

                            val result = when (mode) {
                                LensMode.TRANSLATE -> {
                                    val numberedPayload = selectedBlocks.mapIndexed { idx, b ->
                                        val cleanBlock = b.text
                                            .replace("\r", " ")
                                            .replace("\n", " ")
                                            .replace("|||", "|")
                                            .trim()
                                        "${idx + 1}|||$cleanBlock"
                                    }.joinToString("\n")
                                    runLensCommand(
                                        prompt = buildLensTranslatePrompt(targetLang),
                                        input = numberedPayload,
                                        refusalMessage = "Could not translate"
                                    ) { out ->
                                        LensResult.InPlaceTranslations(parseBatchTranslations(selectedBlocks, out))
                                    }
                                }
                                LensMode.SOLVE -> runLensCommand(
                                    prompt = "Solve the following math, MCQ, exam, or coding problem clearly. Lead with the exact final answer, followed by 2-3 short step-by-step lines.",
                                    input = combinedText,
                                    refusalMessage = "Could not solve this"
                                ) { out -> LensResult.TextCard("∑ Solution", out) }
                                LensMode.SUMMARIZE -> runLensCommand(
                                    prompt = "Summarize the following text into exactly 3 crisp, easy-to-read bullet points. No intro or outro.",
                                    input = combinedText,
                                    refusalMessage = "Could not summarize"
                                ) { out -> LensResult.TextCard("⚡ 3-Point Summary", out) }
                                LensMode.REPLY -> runLensCommand(
                                    prompt = "Based on this chat conversation, write exactly 3 short, natural reply options in $targetLang (1: Short & Chill, 2: Friendly, 3: Witty). Output ONLY the 3 replies, one per line, without numbering or quotes.",
                                    input = combinedText,
                                    refusalMessage = "Could not generate replies"
                                ) { out ->
                                    val replies = out.lines()
                                        .map { it.trim().removePrefix("-").removePrefix("•").replace(Regex("""^\d+[.)]\s*"""), "").trim() }
                                        .filter { it.isNotBlank() }
                                        .take(3)
                                    if (replies.isEmpty()) LensResult.Error("No replies generated")
                                    else LensResult.ReplyOptions(replies)
                                }
                                LensMode.QR_SCAN -> LensResult.Error("No QR code found")
                                LensMode.OCR -> LensResult.TextCard(
                                    if (ocrBlocks.isNotEmpty()) "OCR · Extracted text" else "Accessibility · Extracted text",
                                    combinedText
                                )
                            }
                            onResult(result)
                        } catch (e: Throwable) {
                            onResult(LensResult.Error(e.message ?: "Lens failed"))
                        }
                    }
                }
            } finally {
                if (!handedBitmapToOverlay) {
                    MystxLensOcrEngine.recycleBitmapSafely(capturedBitmap)
                    if (mySeq == lensLaunchSeq) {
                        lensSessionActive = false
                        ocrShortcutActive = false
                        restoreSoftKeyboard()
                        handler.post { refreshOcrEdge() }
                    }
                }
            }
        }
        return true
    }

    private suspend fun runLensCommand(
        prompt: String,
        input: String,
        refusalMessage: String,
        onSuccess: (String) -> LensResult
    ): LensResult {
        val outcome = withTimeout(60_000) {
            runTextCommand(applicationContext, keyManager, client, openAIClient, prompt, input)
        }
        return when (outcome) {
            is CommandOutcome.Success -> onSuccess(outcome.text)
            is CommandOutcome.Failure -> LensResult.Error(outcome.message)
            is CommandOutcome.Unavailable -> LensResult.Error(outcome.message)
            is CommandOutcome.Refusal -> LensResult.Error(refusalMessage)
        }
    }

    private fun buildLensTranslatePrompt(targetLang: String): String {
        val styleRule = when (targetLang) {
            "Tenglish" -> "natural conversational Tenglish (Telugu written in English letters, friendly everyday tone)"
            "Hinglish" -> "natural conversational Hinglish (Hindi written in English letters, friendly everyday tone)"
            "Tanglish" -> "natural conversational Tanglish (Tamil written in English letters, friendly everyday tone)"
            else -> "natural $targetLang"
        }
        return "Translate each numbered line below into $styleRule. Keep the EXACT same `N|||translation` format with one line per item, no extra commentary."
    }

    private fun parseBatchTranslations(
        selectedBlocks: List<ScreenTextBlock>,
        responseText: String
    ): List<Pair<ScreenTextBlock, String>> {
        val parsed = HashMap<Int, String>()
        val nonEmptyLines = responseText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        nonEmptyLines.forEach { clean ->
            val sep = clean.indexOf("|||")
            if (sep > 0) {
                val idx = clean.substring(0, sep).filter { it.isDigit() }.toIntOrNull()
                val value = clean.substring(sep + 3).trim()
                if (idx != null && value.isNotBlank()) parsed[idx] = value
            }
        }
        return selectedBlocks.mapIndexed { idx, b ->
            val fallbackLine = nonEmptyLines.getOrNull(idx)
                ?.replace(Regex("""^\d+\s*(?:\|\|\||[.):-])\s*"""), "")
                ?.trim()
                .orEmpty()
            b to (parsed[idx + 1] ?: fallbackLine.ifBlank { b.text })
        }
    }

    private fun collectVisibleScreenTextBlocks(skipSource: AccessibilityNodeInfo? = null): List<ScreenTextBlock> {
        val out = ArrayList<ScreenTextBlock>()
        val root = try { rootInActiveWindow } catch (_: Throwable) { null } ?: return out
        val rootPkg = try { root.packageName?.toString() } catch (_: Throwable) { null }
        if (isSensitivePackage(rootPkg)) {
            if (root !== skipSource) root.safeRecycle()
            return out
        }
        val dm = resources.displayMetrics

        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 24 || out.size >= 160) return
            try {
                val isSkipped = try {
                    skipSource != null && (node === skipSource || node == skipSource)
                } catch (_: Throwable) {
                    false
                }
                if (isSkipped) return
                val isVisible = try { node.isVisibleToUser } catch (_: Throwable) { true }
                if (!isVisible) return
                val txt = node.text?.toString()?.trim().orEmpty()
                if (txt.isNotEmpty() && !node.isPassword && !node.isEditable && txt.length <= 500) {
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    val onScreen = r.right > 0 && r.bottom > 0 && r.left < dm.widthPixels && r.top < dm.heightPixels
                    if (!r.isEmpty && onScreen && r.width() > 10 && r.height() > 10 && r.height() < (dm.heightPixels * 0.65f)) {
                        out.add(ScreenTextBlock(txt, r))
                    }
                }
                val count = node.childCount
                for (i in 0 until count) {
                    if (out.size >= 160) break
                    val child = try { node.getChild(i) } catch (_: Throwable) { null } ?: continue
                    try {
                        walk(child, depth + 1)
                    } finally {
                        child.safeRecycle()
                    }
                }
            } catch (_: Throwable) {
            }
        }

        try {
            walk(root, 0)
        } finally {
            if (root !== skipSource) root.safeRecycle()
        }
        return out
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep AccessibilityService alive when user swipes Mystx away from Recents on HyperOS/MIUI
    }

    override fun onUnbind(intent: Intent?): Boolean {
        setConnectedLive(false)
        shortcutService = null
        ocrEdge?.hide()
        cancelPendingLensAndRestoreKeyboard()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        setConnectedLive(false)
        shortcutService = null
        ocrEdge?.hide()
        ocrEdge = null
        try {
            upiSafeManager?.detachOverlay()
            vaultPickerOverlay?.dismissAll()
            cancelPendingLensAndRestoreKeyboard()
            screenTranslateOverlay = null
            clearPendingVaultNode()
            vaultPickerOverlay = null
            vaultStore = null
            upiSafeManager = null
        } catch (_: Throwable) {
        }
        super.onDestroy()
        try {
            commandsPrefs?.unregisterOnSharedPreferenceChangeListener(prefChangeListener)
            studioPrefs?.unregisterOnSharedPreferenceChangeListener(prefChangeListener)
            settingsPrefs?.unregisterOnSharedPreferenceChangeListener(prefChangeListener)
            commandsPrefs = null
            studioPrefs = null
            settingsPrefs = null
            flushPendingClipRestore()
            isProcessing.set(false)
            lastReplacedText = null
            lastReplacedAt = 0L
            lastReplacedSource?.safeRecycle()
            lastReplacedSource = null
            handler.removeCallbacksAndMessages(null)
            if (overlayToastInitialized) {
                overlayToast.dismiss()
            }
            if (autocompleteOverlayInitialized) {
                autocompleteOverlay.dismiss()
            }
            serviceScope.cancel()
        } catch (_: Throwable) {
        }
    }

    private fun extractScreenText(root: AccessibilityNodeInfo?, skipNode: AccessibilityNodeInfo?): String {
        if (root == null) return ""
        val rootPkg = try { root.packageName?.toString() } catch (_: Exception) { null }
        if (isSensitivePackage(rootPkg)) {
            if (root !== skipNode) root.safeRecycle()
            return ""
        }

        val sb = StringBuilder()
        val visited = mutableSetOf<String>()
        var remainingBudget = NODE_BUDGET

        fun traverse(node: AccessibilityNodeInfo, depth: Int) {
            try {
                if (depth > MAX_DEPTH || remainingBudget <= 0 || sb.length >= MAX_SCREEN_TEXT_CHARS) return
                remainingBudget--

                val id = try { sourceId(node) } catch (_: Exception) { return }
                if (!visited.add(id)) return

                val isSkip = try { node === skipNode || node == skipNode } catch (_: Exception) { false }
                if (isSkip) return

                val isPassword = try { node.isPassword } catch (_: Exception) { true }
                if (isPassword) return

                val visible = try { node.isVisibleToUser } catch (_: Exception) { false }
                if (visible) {
                    val nodeText = try {
                        node.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
                            ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
                    } catch (_: Exception) {
                        null
                    }
                    if (!nodeText.isNullOrBlank()) {
                        val remaining = MAX_SCREEN_TEXT_CHARS - sb.length
                        if (remaining > 0) {
                            if (sb.isNotEmpty() && remaining > 1) {
                                sb.append('\n')
                            }
                            val allowed = MAX_SCREEN_TEXT_CHARS - sb.length
                            if (allowed > 0) {
                                sb.append(if (nodeText.length > allowed) nodeText.substring(0, allowed) else nodeText)
                            }
                        }
                    }
                }

                if (sb.length >= MAX_SCREEN_TEXT_CHARS || remainingBudget <= 0 || depth >= MAX_DEPTH) return

                val childCount = try { node.childCount } catch (_: Exception) { 0 }
                for (i in 0 until childCount) {
                    if (remainingBudget <= 0 || sb.length >= MAX_SCREEN_TEXT_CHARS) break
                    val child = try { node.getChild(i) } catch (_: Exception) { null }
                    if (child != null) {
                        traverse(child, depth + 1)
                    }
                }
            } finally {
                if (node !== skipNode) {
                    node.safeRecycle()
                }
            }
        }

        traverse(root, 0)
        return sb.toString().trim().take(MAX_SCREEN_TEXT_CHARS)
    }
}
