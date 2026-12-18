package com.mystx.app.service

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.PowerManager
import android.text.InputType
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.Locale

/** Checks current visible state at use time, including after a tile, permission, or ad UI. */
class LensScreenGuard(
    private val service: AccessibilityService,
    private val isSensitivePackage: (String?) -> Boolean
) {
    var failureMessage: String = "Open an app and close the notification panel, then try again."
        private set

    fun inspect(requireKeyboardHidden: Boolean = true): LensCaptureContext? {
        failureMessage = "Open an app and close the notification panel, then try again."
        val power = service.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val keyguard = service.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (power?.isInteractive == false || keyguard?.isKeyguardLocked == true) {
            failureMessage = "Unlock your device before using OCR."
            return null
        }
        val windows = runCatching { service.windows }.getOrNull() ?: return null
        try {
            // No inventory means that hidden windows cannot be ruled out. Bound the entire
            // inventory as well as node traversal; unexpected complexity must fail closed.
            if (windows.isEmpty() || windows.size > MAX_WINDOW_INVENTORY) return null
            val activeRoot = runCatching { service.rootInActiveWindow }.getOrNull() ?: return null
            try {
                val activeWindow = windows.firstOrNull { it.id == activeRoot.windowId } ?: return null
                if (!activeWindow.isOnDefaultDisplay()) {
                    failureMessage = "Move this app to the device's main display before using OCR."
                    return null
                }
                val targetWindow = selectLensApplicationWindow(
                    windows, activeRoot.windowId, activeRoot.packageName?.toString(), service.packageName
                ) ?: return null
                val targetRoot = if (targetWindow.id == activeRoot.windowId) activeRoot
                    else runCatching { targetWindow.root }.getOrNull() ?: return null
                try {
                    val manager = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return null
                    val metrics = DisplayMetrics()
                    @Suppress("DEPRECATION")
                    val display = manager.defaultDisplay
                    @Suppress("DEPRECATION")
                    display.getRealMetrics(metrics)
                    if (metrics.widthPixels <= 0 || metrics.heightPixels <= 0) return null
                    val displayBounds = Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
                    val targetBounds = Rect().also(targetWindow::getBoundsInScreen)
                    if (!Rect.intersects(displayBounds, targetBounds)) return null

                    // A whole-display screenshot includes split-screen and floating app
                    // windows, not only the active app. Every visible app must be verified.
                    val privacy = LensWindowPrivacyInspector(service.packageName, isSensitivePackage)
                    var inspectedTarget = false
                    for (window in windows) {
                        if (!window.isOnDefaultDisplay()) continue
                        if (requireKeyboardHidden && window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                            failureMessage = "Close the keyboard before selecting the screen."
                            return null
                        }
                        if (window.isFocused && window.type == AccessibilityWindowInfo.TYPE_SYSTEM) return null
                        if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                        val bounds = Rect().also(window::getBoundsInScreen)
                        if (!Rect.intersects(displayBounds, bounds)) continue

                        val root = if (window.id == targetWindow.id) targetRoot
                            else runCatching { window.root }.getOrNull()
                        val windowTitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            runCatching { window.title }.getOrNull()
                        } else null
                        try {
                            val failure = privacy.inspect(root, windowTitle).failureMessageOrNull()
                            if (failure != null) {
                                failureMessage = failure
                                return null
                            }
                            if (window.id == targetWindow.id) inspectedTarget = true
                        } finally {
                            if (root != null && root !== targetRoot && root !== activeRoot) root.recycleSafely()
                        }
                    }
                    if (!inspectedTarget) return null
                    val pkg = targetRoot.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return null
                    return LensCaptureContext(
                        pkg, targetWindow.id, metrics.widthPixels, metrics.heightPixels, display.rotation
                    )
                } finally {
                    if (targetRoot !== activeRoot) targetRoot.recycleSafely()
                }
            } finally {
                activeRoot.recycleSafely()
            }
        } catch (_: RuntimeException) {
            return null
        } finally {
            windows.forEach { window -> @Suppress("DEPRECATION") runCatching { window.recycle() } }
        }
    }

    companion object {
        private const val MAX_WINDOW_INVENTORY = 64
    }
}

/**
 * Touching our non-focusable selection overlay can make it the active window. Only that
 * exact case may resolve to the focused application underneath. Own activities (including
 * settings/ads), other overlays, system windows, and permission dialogs gain no exception.
 * Returned windows remain owned by the caller's inventory.
 */
internal fun selectLensApplicationWindow(
    windows: List<AccessibilityWindowInfo>,
    activeWindowId: Int,
    activePackage: String?,
    ownPackage: String
): AccessibilityWindowInfo? {
    val active = windows.firstOrNull { it.id == activeWindowId && it.isOnDefaultDisplay() } ?: return null
    if (active.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
        return active.takeUnless { activePackage == ownPackage }
    }
    if (active.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY || activePackage != ownPackage) return null
    return windows.singleOrNull {
        it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused && it.isOnDefaultDisplay()
    }
}

/**
 * One bounded, metadata-and-cue-only inspection shared across every visible app in a screenshot.
 * Never retains, copies, or logs inspected field values or screen text.
 */
internal class LensWindowPrivacyInspector(
    private val ownPackage: String,
    private val isSensitivePackage: (String?) -> Boolean,
    private val nodesPerWindow: Int = 400,
    totalNodes: Int = 1_200,
    private val maxDepth: Int = 24,
    private val maxApplicationWindows: Int = 8
) {
    enum class Result { CLEAR, SENSITIVE, PASSWORD, UNVERIFIED }

    private var nodesRemaining = totalNodes
    private var windowsInspected = 0

    /** The caller owns root. Only child/focus copies obtained here are recycled here. */
    fun inspect(root: AccessibilityNodeInfo?, windowTitle: CharSequence? = null): Result {
        if (root == null || ++windowsInspected > maxApplicationWindows) return Result.UNVERIFIED
        return try {
            val pkg = root.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return Result.UNVERIFIED
            if (pkg == ownPackage || pkg == "android" || pkg.endsWith(".permissioncontroller") ||
                isSensitivePackage(pkg)) return Result.SENSITIVE

            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            try {
                if (focused != null && isDirectSensitiveInput(focused)) return Result.PASSWORD

                val state = WindowSignalState()
                if (windowTitle != null) {
                    when (state.inspectTextCue(windowTitle, isInput = false, isButton = false)) {
                        Result.CLEAR -> Unit
                        other -> return other
                    }
                }

                var windowNodesRemaining = nodesPerWindow
                var lastSubtreeHasPlainInput = false
                var lastSubtreeHasCredentialLabel = false

                fun inspectNode(node: AccessibilityNodeInfo, depth: Int): Result {
                    if (depth > maxDepth || --windowNodesRemaining < 0 || --nodesRemaining < 0) {
                        return Result.UNVERIFIED
                    }
                    if (!node.isVisibleToUser) {
                        lastSubtreeHasPlainInput = false
                        lastSubtreeHasCredentialLabel = false
                        return Result.CLEAR
                    }
                    if (node.isPassword || isPasswordInputType(node.inputType)) return Result.PASSWORD

                    val normalizedId = normalizeResourceId(node.viewIdResourceName)
                    if (normalizedId != null) {
                        if (isExplicitSensitiveViewId(normalizedId)) return Result.PASSWORD
                        if (isOtpDisplayViewId(normalizedId)) {
                            state.markOtpDisplayCue(strict = true, strongNumeric = true)
                        }
                    }

                    val isInput = isInputCandidate(node)
                    if (isInput && isSensitiveInputNode(node, normalizedId)) return Result.PASSWORD

                    val className = node.className?.toString()
                    val isButton = className?.endsWith("Button", ignoreCase = true) == true
                    val nodeResult = state.inspectNodeMetadata(
                        node = node,
                        isInput = isInput,
                        isButton = isButton,
                        hasOtpViewId = normalizedId != null && isOtpDisplayViewId(normalizedId)
                    )
                    if (nodeResult != Result.CLEAR) return nodeResult

                    var subtreeHasPlainInput = isInput && !isSafeNonCredentialInput(node, normalizedId)
                    var subtreeHasCredentialLabel = !isInput && !isButton && isCredentialFormLabelNode(node)
                    val childCount = node.childCount
                    val propagateSubtree = childCount <= MAX_TIGHT_CONTAINER_CHILDREN && !isScrollableOrWebContainer(className)
                    val trackTightContainer = propagateSubtree && childCount >= 2

                    var previousSiblingWasCredentialLabel = false
                    var containerHasCredentialLabel = subtreeHasCredentialLabel
                    var containerHasPlainInput = subtreeHasPlainInput
                    var visibleChildren = 0
                    var singleDigitVisibleChildren = 0

                    for (index in 0 until childCount) {
                        // Missing children indicate an incomplete/stale tree, never proof of safety.
                        val child = node.getChild(index) ?: return Result.UNVERIFIED
                        try {
                            val childVisible = child.isVisibleToUser
                            lastSubtreeHasPlainInput = false
                            lastSubtreeHasCredentialLabel = false
                            val result = inspectNode(child, depth + 1)
                            if (result != Result.CLEAR) return result
                            if (childVisible) {
                                visibleChildren++
                                if (!isInputCandidate(child) && isSingleDigitNode(child)) {
                                    singleDigitVisibleChildren++
                                }
                                val childHasInput = lastSubtreeHasPlainInput
                                val childIsLabel = lastSubtreeHasCredentialLabel
                                if (previousSiblingWasCredentialLabel && childHasInput) {
                                    return Result.PASSWORD
                                }
                                if (trackTightContainer) {
                                    if (childIsLabel) containerHasCredentialLabel = true
                                    if (childHasInput) containerHasPlainInput = true
                                    if (containerHasCredentialLabel && containerHasPlainInput) {
                                        return Result.PASSWORD
                                    }
                                }
                                if (propagateSubtree) {
                                    if (childHasInput) subtreeHasPlainInput = true
                                    if (childIsLabel) subtreeHasCredentialLabel = true
                                }
                                previousSiblingWasCredentialLabel = childIsLabel
                            }
                        } finally {
                            child.recycleSafely()
                        }
                    }

                    if (visibleChildren in 4..8 && singleDigitVisibleChildren == visibleChildren) {
                        state.hasSplitDigitCodeRow = true
                    }
                    lastSubtreeHasPlainInput = propagateSubtree && subtreeHasPlainInput
                    lastSubtreeHasCredentialLabel = propagateSubtree && subtreeHasCredentialLabel
                    return Result.CLEAR
                }

                val walkResult = inspectNode(root, 0)
                if (walkResult != Result.CLEAR) return walkResult
                return state.resolveAggregateResult()
            } finally {
                if (focused != null && focused !== root) focused.recycleSafely()
            }
        } catch (_: RuntimeException) {
            Result.UNVERIFIED
        }
    }

    private class WindowSignalState {
        var hasOtpDisplayCue = false
        var hasStrictOtpCue = false
        var hasStrongNumericOtpCue = false
        var hasAlphanumericRecoveryCue = false
        var hasStandaloneNonYearCode = false
        var hasStandalone4DigitYear = false
        var hasStandaloneAlphanumericCode = false
        var hasStandaloneGroupedAlphaCode = false
        var hasSplitDigitCodeRow = false
        var hasPinLabelForPad = false
        var hasMaskedPinDots = false
        var keypadDigitMask = 0
        var hasCalculatorOrDialerCue = false

        fun markOtpDisplayCue(strict: Boolean, strongNumeric: Boolean, recovery: Boolean = false) {
            hasOtpDisplayCue = true
            if (strict) hasStrictOtpCue = true
            if (strongNumeric) hasStrongNumericOtpCue = true
            if (recovery) hasAlphanumericRecoveryCue = true
        }

        fun inspectNodeMetadata(
            node: AccessibilityNodeInfo,
            isInput: Boolean,
            isButton: Boolean,
            hasOtpViewId: Boolean
        ): Result {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                node.paneTitle?.let { pane ->
                    when (inspectTextCue(pane, isInput = false, isButton = false, hasOtpViewId = hasOtpViewId)) {
                        Result.CLEAR -> Unit
                        other -> return other
                    }
                }
                node.tooltipText?.let { tip ->
                    when (inspectTextCue(tip, isInput = isInput, isButton = isButton, hasOtpViewId = hasOtpViewId)) {
                        Result.CLEAR -> Unit
                        other -> return other
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                node.stateDescription?.let { stateDesc ->
                    when (inspectTextCue(stateDesc, isInput = isInput, isButton = isButton, hasOtpViewId = hasOtpViewId)) {
                        Result.CLEAR -> Unit
                        other -> return other
                    }
                }
            }
            node.contentDescription?.let { desc ->
                when (inspectTextCue(desc, isInput = isInput, isButton = isButton, hasOtpViewId = hasOtpViewId)) {
                    Result.CLEAR -> Unit
                    other -> return other
                }
            }
            if (!isInput) {
                node.text?.let { text ->
                    when (inspectTextCue(text, isInput = false, isButton = isButton, hasOtpViewId = hasOtpViewId)) {
                        Result.CLEAR -> Unit
                        other -> return other
                    }
                }
            }
            return Result.CLEAR
        }

        fun inspectTextCue(
            raw: CharSequence,
            isInput: Boolean,
            isButton: Boolean,
            hasOtpViewId: Boolean = false
        ): Result {
            val bounded = if (raw.length > MAX_INSPECT_TEXT_LENGTH) raw.subSequence(0, MAX_INSPECT_TEXT_LENGTH) else raw
            val normalized = normalizeCollapsed(bounded) ?: return Result.CLEAR

            if (!isInput) {
                if (hasExplicitOtpDisplayInText(normalized)) return Result.SENSITIVE
                if (!isButton && isSensitiveScreenPrompt(bounded, normalized)) return Result.PASSWORD
                if (MASKED_DOTS_REGEX.matches(normalized)) hasMaskedPinDots = true
                if (normalized.length == 1 && normalized[0] in '0'..'9') {
                    keypadDigitMask = keypadDigitMask or (1 shl (normalized[0] - '0'))
                }
                if (CALCULATOR_OR_DIALER_REGEX.matches(normalized)) {
                    hasCalculatorOrDialerCue = true
                }
                if (normalized.length <= MAX_SHORT_CODE_LENGTH) {
                    val isStandaloneNumeric = observeStandaloneCodeCandidate(normalized)
                    if (hasOtpViewId && isStandaloneNumeric) return Result.SENSITIVE
                }
            }

            if (!isButton && normalized.length <= MAX_SHORT_LABEL_LENGTH && !isQuestionOrProse(normalized)) {
                if (isPinLabelForPad(normalized)) hasPinLabelForPad = true
                observeOtpDisplayCue(normalized)
            }
            return Result.CLEAR
        }

        private fun observeStandaloneCodeCandidate(trimmed: String): Boolean {
            if (STANDALONE_5_TO_8_DIGIT_OR_GROUPED_REGEX.matches(trimmed)) {
                hasStandaloneNonYearCode = true
                return true
            }
            if (STANDALONE_4_DIGIT_REGEX.matches(trimmed)) {
                val year = trimmed.toIntOrNull()
                if (year != null && year in 1900..2099) {
                    hasStandalone4DigitYear = true
                } else {
                    hasStandaloneNonYearCode = true
                }
                return true
            }
            if (STANDALONE_ALPHANUM_OTP_REGEX.matches(trimmed)) {
                hasStandaloneAlphanumericCode = true
                return false
            }
            if (STANDALONE_GROUPED_ALPHA_CODE_REGEX.matches(trimmed)) {
                hasStandaloneGroupedAlphaCode = true
                return false
            }
            return false
        }

        private fun observeOtpDisplayCue(normalized: String) {
            if (NON_FORM_LABEL_PREFIX_REGEX.containsMatchIn(normalized)) return
            if (hasNonOtpCodeContext(normalized)) return
            if (OTP_DISPLAY_STRONG_CUE_REGEX.containsMatchIn(normalized)) {
                val recovery = RECOVERY_OR_BACKUP_CUE_REGEX.containsMatchIn(normalized)
                val strict = STRICT_OTP_CUE_REGEX.containsMatchIn(normalized)
                markOtpDisplayCue(strict = strict, strongNumeric = true, recovery = recovery)
            } else if (OTP_DISPLAY_TITLE_CUE_REGEX.containsMatchIn(normalized)) {
                markOtpDisplayCue(strict = true, strongNumeric = false, recovery = false)
            }
        }

        fun resolveAggregateResult(): Result {
            if (hasPinLabelForPad &&
                (hasMaskedPinDots || (keypadDigitMask == FULL_KEYPAD_MASK && !hasCalculatorOrDialerCue))
            ) {
                return Result.PASSWORD
            }
            if (hasOtpDisplayCue) {
                val matchedCode = hasStandaloneNonYearCode ||
                    (hasStrongNumericOtpCue && hasStandalone4DigitYear) ||
                    (hasStrictOtpCue && hasStandaloneAlphanumericCode) ||
                    (hasAlphanumericRecoveryCue && hasStandaloneGroupedAlphaCode) ||
                    (hasSplitDigitCodeRow && keypadDigitMask != FULL_KEYPAD_MASK)
                if (matchedCode) return Result.SENSITIVE
            }
            return Result.CLEAR
        }
    }
}

internal fun LensWindowPrivacyInspector.Result.failureMessageOrNull(): String? = when (this) {
    LensWindowPrivacyInspector.Result.CLEAR -> null
    LensWindowPrivacyInspector.Result.SENSITIVE ->
        "OCR is hidden while a sensitive, one-time code, or system screen is visible."
    LensWindowPrivacyInspector.Result.PASSWORD ->
        "OCR is hidden while a password or PIN field is visible."
    LensWindowPrivacyInspector.Result.UNVERIFIED ->
        "This screen could not be safely checked. Open one simpler app screen and try again."
}

private const val MAX_INSPECT_TEXT_LENGTH = 1_000
private const val MAX_SHORT_LABEL_LENGTH = 64
private const val MAX_PROMPT_LENGTH = 96
private const val MAX_SHORT_CODE_LENGTH = 24
private const val MAX_TIGHT_CONTAINER_CHILDREN = 4
private const val FULL_KEYPAD_MASK = 0x3FF

private val WHITESPACE_REGEX = Regex("""\s+""")
private val CAMEL_BOUNDARY_REGEX = Regex("""(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])""")

private val NON_SECRET_PIN_CONTEXT_REGEX = Regex(
    """\b(?:pincode|pin[\s-]+code|postal|zip|zipcode|address|delivery|shipping|billing|locality|""" +
        """city|state|map|location|drop|pinned|unpin|chat|message|conversation|post|comment|board|pinterest)\b""",
    RegexOption.IGNORE_CASE
)

private val NON_OTP_CODE_CONTEXT_REGEX = Regex(
    """\b(?:postal|zip|zipcode|pincode|pin[\s-]+code|area|country|dial(?:l?ing)?|calling|""" +
        """promo(?:tional)?|coupon|discount|voucher|offer|gift|referral|invite|affiliate|""" +
        """error|status|http|exit|return|response|reason|qr|bar|color|colour|hex|source|""" +
        """cheat|ifsc|swift|bic|iban|micr|hsn|sac|mcc|sku|item|product|order|tracking|""" +
        """booking|ticket|course|subject|branch|station|airport|currency|language|locale|""" +
        """dress|sort|routing)\s+code\b""",
    RegexOption.IGNORE_CASE
)

private val SAFE_NON_CREDENTIAL_INPUT_REGEX = Regex(
    """\b(?:search|url|web\s+address|postal|zip|zipcode|pincode|pin[\s-]+code|address|city|""" +
        """state|promo|coupon|discount|referral|comment|subject|compose)\b""",
    RegexOption.IGNORE_CASE
)

private val EXPLICIT_SENSITIVE_VIEW_ID_REGEX = Regex(
    """\b(?:(?:password|passwd|passphrase|pwd)\s+(?:input|field|entry|box|edit|text|view)|""" +
        """(?:input|field|entry|box|edit)\s+(?:password|passwd|passphrase|pwd)|""" +
        """(?:pin|passcode)\s+(?:input|field|entry|box|pad|lock|keyboard|digit)|""" +
        """(?:input|field|entry|box|keypad)\s+(?:pin|passcode)|""" +
        """pinpad|mpin|m\s+pin|tpin|t\s+pin|upi\s+pin|atm\s+pin|sim\s+pin|""" +
        """(?:otp|totp|hotp|2fa|two\s+factor|verification\s+code|security\s+code)\s+(?:input|field|entry|box|digit)|""" +
        """(?:input|field|entry|box)\s+(?:otp|totp|hotp|2fa|verification\s+code|security\s+code))\b"""
)

private val EXPLICIT_OTP_DISPLAY_VIEW_ID_REGEX = Regex(
    """\b(?:(?:otp|totp|hotp|two\s+factor|2fa|mfa|verification|security|auth|authenticator|one\s+time)\s+(?:code|codes|value|token)|""" +
        """(?:backup|recovery)\s+codes?|totp|hotp)\b"""
)

private val SENSITIVE_INPUT_VIEW_ID_REGEX = Regex(
    """\b(?:password|passwd|passphrase|pwd|passcode|""" +
        """mpin|m\s+pin|tpin|t\s+pin|epin|upi\s+pin|atm\s+pin|sim\s+pin|pin\b(?!\s+code\b)|""" +
        """otp|totp|hotp|2fa|mfa|verification\s+code|security\s+code|auth\s+code|one\s+time\s+(?:code|password|passcode))\b"""
)

private val SENSITIVE_INPUT_METADATA_REGEX = Regex(
    """\b(?:password|passphrase|passwd|pwd|passcode|secret\s+key|private\s+key|""" +
        """recovery\s+phrase|seed\s+phrase|""" +
        """mpin|m-?pin|tpin|t-?pin|epin|e-?pin|""" +
        """(?:upi|atm|card|debit|credit|sim|app|device|lock|screen\s+lock|wallet|security|secret|transaction|txn|login)[\s-]+pin(?:\s+code)?|""" +
        """pin[\s-]+number|pin\b(?!\s*code\b)|""" +
        """otp|totp|hotp|2fa|mfa|one[\s-]+time\s+(?:pass(?:word|code)|code)|""" +
        """(?:verification|security|authentication|authenticator|login|sign[\s-]?in|confirmation|2fa|two[\s-]+factor|mfa)\s+code|""" +
        """(?:4|6)[\s-]+digit\s+code)\b""",
    RegexOption.IGNORE_CASE
)

private val QUESTION_OR_PROSE_PREFIX_REGEX = Regex(
    """^(?:how\s+to|what\s+is|what\s+are|why\s+|when\s+|where\s+|if\s+|note:|tip:|step\s+\d|""" +
        """learn\s+|about\s+|resend\b|get\s+|send\s+|request\s+|forgot\b|didn't\b|did\s+not\b|""" +
        """haven't\b|have\s+not\b)""",
    RegexOption.IGNORE_CASE
)

private val NON_FORM_LABEL_PREFIX_REGEX = Regex(
    """^(?:change|manage|forgot|reset|enable|disable|turn\s+on|turn\s+off|resend|get|send|request|""" +
        """share|what|how|why|when|where|learn|about|view|show|hide|copy|use|saved|autofill)\b""",
    RegexOption.IGNORE_CASE
)

private val SENSITIVE_ENTRY_PROMPT_REGEX = Regex(
    """^(?:please\s+)?(?:enter|re-?enter|confirm|create|set|verify|type|input|provide|unlock\s+with)\s+""" +
        """(?:(?:your|the|a|an|new|current|old|4[\s-]+digit|6[\s-]+digit)\s+){0,3}""" +
        """(?:(?:upi|atm|card|debit|credit|sim|app|device|lock|screen\s+lock|wallet|security|secret|transaction|txn|login|pass)[\s-]+)?""" +
        """(?:pin\b(?!\s*code\b)|mpin|m-?pin|tpin|t-?pin|epin|passcode|password|passphrase|""" +
        """otp|one[\s-]+time\s+(?:pass(?:word|code)|code)|verification\s+code|security\s+code|""" +
        """authentication\s+code|authenticator\s+code|(?:2fa|two[\s-]+factor|mfa)\s+code|(?:4|6)[\s-]+digit\s+code)\b""",
    RegexOption.IGNORE_CASE
)

private val QUALIFIED_PIN_CODE_PROMPT_REGEX = Regex(
    """^(?:please\s+)?(?:enter|re-?enter|confirm|create|set|verify|unlock\s+with)\s+""" +
        """(?:(?:your|the|a|new|current|old)\s+){0,2}""" +
        """(?:atm|upi|sim|card|debit|credit|lock|screen\s+lock|security|secret|wallet|app|transaction|txn|4[\s-]+digit)\s+pin[\s-]+code\b""",
    RegexOption.IGNORE_CASE
)

private val STANDALONE_SENSITIVE_HEADER_REGEX = Regex(
    """^(?:otp\s+verification|pin\s+(?:verification|required|entry|lock)|passcode\s+(?:verification|required|entry|lock)|""" +
        """unlock\s+(?:with\s+)?(?:pin|passcode|password)|verify\s+(?:your\s+)?(?:otp|pin|passcode|identity\s+code)|""" +
        """enter\s+(?:4|6)[\s-]+digit\s+(?:pin|code|otp))$""",
    RegexOption.IGNORE_CASE
)

private val PROMPT_SEGMENT_SPLIT_REGEX = Regex("""[\r\n:|•]+""")

private val PIN_LABEL_WITHOUT_UNQUALIFIED_REGEX = Regex(
    """\b(?:(?:upi|atm|card|debit|credit|sim|app|device|lock|screen\s+lock|wallet|security|secret|transaction|txn|login)[\s-]+pin(?:\s+code)?|""" +
        """mpin|m-?pin|tpin|t-?pin|epin|passcode)\b""",
    RegexOption.IGNORE_CASE
)

private val PIN_LABEL_FOR_PAD_REGEX = Regex(
    """\b(?:(?:upi|atm|card|debit|credit|sim|app|device|lock|screen\s+lock|wallet|security|secret|transaction|txn|login)[\s-]+pin(?:\s+code)?|""" +
        """pin\b(?!\s*code\b)|mpin|m-?pin|tpin|t-?pin|epin|passcode)\b""",
    RegexOption.IGNORE_CASE
)

private val MASKED_DOTS_REGEX = Regex("""^[•●○▪▫◦⦁](?:\s*[•●○▪▫◦⦁]){3,11}$""")
private val MASKED_BULLETS_INPUT_REGEX = Regex("""^[•●○⦁](?:\s*[•●○⦁]){3,11}$""")
private val CALCULATOR_OR_DIALER_REGEX = Regex("""^[+=÷×*/#]$|^(?:call|dial|sin|cos|tan)$""", RegexOption.IGNORE_CASE)

private val OTPAUTH_URI_REGEX = Regex("""\botpauth://""", RegexOption.IGNORE_CASE)

private const val OTP_LABEL_PATTERN =
    """(?:otp|totp|hotp|2fa|one[\s-]+time\s+(?:pass(?:word|code)|code)|""" +
        """(?:verification|security|authentication|authenticator|login|sign[\s-]?in|confirmation|2fa|two[\s-]+factor|2[\s-]?step(?:\s+verification)?|mfa)\s+code|""" +
        """passcode|temporary\s+(?:code|pass(?:word|code)|pin)|backup\s+codes?|recovery\s+codes?)"""

private const val CODE_TOKEN_PATTERN =
    """(?<![A-Za-z0-9.#+$₹€£¥/,])(?:[A-Za-z]{1,2}-\d{4,8}|\d{4,8}|\d{3}[ -]\d{3}|\d{4}[ -]\d{4}|\d{2}[ -]\d{2}[ -]\d{2})(?![A-Za-z0-9%]|[.,:/-]\d)"""

private val SINGLE_NODE_OTP_DIRECT_REGEX = Regex(
    """\b$OTP_LABEL_PATTERN\b\s*(?::|=|-|–|\bis\b|\bare\b)?\s*(?::\s*)?(?!\s*(?:rs|inr|usd|eur|gbp)\b)[*_"'(\[]?($CODE_TOKEN_PATTERN)""",
    RegexOption.IGNORE_CASE
)

private val SINGLE_NODE_OTP_CLAUSE_REGEX = Regex(
    """\b$OTP_LABEL_PATTERN\b\s+(?:for|of|to|valid|expires?|sent|generated)[^.!?\n]{0,55}?(?:\bis\b|\bare\b|:)\s*[*_"'(\[]?($CODE_TOKEN_PATTERN)""",
    RegexOption.IGNORE_CASE
)

private const val NON_OTP_BRAND_EXCLUSION =
    """(?!promo\b|coupon\b|discount\b|voucher\b|referral\b|invite\b|zip\b|postal\b|pin\b|error\b|status\b|http\b|qr\b|bar\b|order\b|tracking\b|area\b|country\b)"""

private val SINGLE_NODE_OTP_REVERSE_REGEX = Regex(
    """($CODE_TOKEN_PATTERN)\s*(?:is\s+(?:your|the)\s+|[-–:]\s*(?:your\s+)?)(?:$NON_OTP_BRAND_EXCLUSION[A-Za-z0-9._-]+\s+){0,3}(?:$OTP_LABEL_PATTERN|$NON_OTP_BRAND_EXCLUSION[A-Za-z0-9._-]+\s+code\b(?=[^?\n]{0,90}\b(?:don't\s+share|do\s+not\s+share|never\s+share|valid\s+for|expires?\s+in|verify|sign\s+in|log\s+in)\b))""",
    RegexOption.IGNORE_CASE
)

private val SINGLE_NODE_BRAND_CODE_REGEX = Regex(
    """\byour\s+(?:$NON_OTP_BRAND_EXCLUSION[A-Za-z0-9._-]+\s+){1,3}code\b\s*(?::|=|-|–|\bis\b)\s*[*_"'(\[]?($CODE_TOKEN_PATTERN)(?=[^?\n]{0,90}\b(?:don't\s+share|do\s+not\s+share|never\s+share|valid\s+for|expires?\s+in|to\s+(?:verify|sign\s+in|log\s+in))\b)""",
    RegexOption.IGNORE_CASE
)

private val SINGLE_NODE_OTP_USE_REGEX = Regex(
    """\b(?:use|enter)\s+(?:code\s+)?[*_"'(\[]?($CODE_TOKEN_PATTERN)[*_"'\])]?\s+(?:to\s+(?:verify|sign\s+in|log\s+in|authenticate|confirm|complete\s+(?:your\s+)?(?:login|sign[\s-]?in|verification))|as\s+(?:your|the)\s+$OTP_LABEL_PATTERN)""",
    RegexOption.IGNORE_CASE
)

private val SINGLE_NODE_ALPHA_LABEL_REGEX = Regex(
    """\b(?:backup\s+codes?|recovery\s+codes?|2fa\s+codes?|two[\s-]+factor\s+codes?|totp|one[\s-]+time\s+(?:codes?|pass(?:word|code)s?))\b[^.!?\n]{0,40}?(?::|=|\bis\b|\bare\b)\s*""",
    RegexOption.IGNORE_CASE
)

private val LEADING_ALPHA_CODE_REGEX = Regex(
    """^(?:[A-Z0-9]{4,5}-[A-Z0-9]{4,5}|(?=[A-Z0-9]*\d)(?=[A-Z0-9]*[A-Z])[A-Z0-9]{5,10})\b"""
)

private val OTP_DISPLAY_STRONG_CUE_REGEX = Regex(
    """\b(?:otp|totp|hotp|2fa\s+code|mfa\s+code|two[\s-]+factor\s+code|""" +
        """one[\s-]+time\s+(?:pass(?:word|code)s?|codes?)|""" +
        """(?:verification|security|authentication|authenticator|login|sign[\s-]?in|confirmation)\s+codes?|""" +
        """passcode|backup\s+codes?|recovery\s+codes?|temporary\s+codes?|dynamic\s+codes?)\b""",
    RegexOption.IGNORE_CASE
)

private val OTP_DISPLAY_TITLE_CUE_REGEX = Regex(
    """\b(?:authenticator|two[\s-]+factor(?:\s+authentication)?|2[\s-]?step\s+verification|2fa|mfa)\b""",
    RegexOption.IGNORE_CASE
)

private val STRICT_OTP_CUE_REGEX = Regex(
    """\b(?:otp|totp|hotp|2fa|mfa|one[\s-]+time|authenticator|backup\s+codes?|recovery\s+codes?|verification\s+code|security\s+code)\b""",
    RegexOption.IGNORE_CASE
)

private val RECOVERY_OR_BACKUP_CUE_REGEX = Regex(
    """\b(?:backup\s+codes?|recovery\s+codes?)\b""",
    RegexOption.IGNORE_CASE
)

private val STANDALONE_5_TO_8_DIGIT_OR_GROUPED_REGEX = Regex(
    """^(?:[A-Za-z]{1,2}-\d{4,8}|\d{5,8}|\d{3}[ -]\d{3}|\d{4}[ -]\d{4}|\d{2}[ -]\d{2}(?:[ -]\d{2})?)$"""
)
private val STANDALONE_4_DIGIT_REGEX = Regex("""^\d{4}$""")
private val STANDALONE_ALPHANUM_OTP_REGEX = Regex("""^(?=(?:[A-Z0-9]*\d){2,})(?=[A-Z0-9]*[A-Z])[A-Z0-9]{5,10}$""")
private val STANDALONE_GROUPED_ALPHA_CODE_REGEX = Regex("""^[A-Z0-9]{4}(?:[ -][A-Z0-9]{4}){1,2}$""")

private fun normalizeCollapsed(raw: CharSequence?): String? {
    if (raw.isNullOrBlank()) return null
    val bounded = if (raw.length > MAX_INSPECT_TEXT_LENGTH) raw.subSequence(0, MAX_INSPECT_TEXT_LENGTH) else raw
    return WHITESPACE_REGEX.replace(bounded, " ").trim().ifEmpty { null }
}

private fun normalizeResourceId(viewId: String?): String? {
    if (viewId.isNullOrBlank()) return null
    val rawEntry = viewId.substringAfterLast('/').substringAfterLast(':').trim()
    if (rawEntry.isEmpty()) return null
    val withSpaces = CAMEL_BOUNDARY_REGEX.replace(rawEntry, " ")
        .replace('_', ' ')
        .replace('-', ' ')
        .replace('.', ' ')
    return WHITESPACE_REGEX.replace(withSpaces, " ").trim().lowercase(Locale.ROOT).ifEmpty { null }
}

private fun isPasswordInputType(inputType: Int): Boolean {
    val inputClass = inputType and InputType.TYPE_MASK_CLASS
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (inputClass) {
        InputType.TYPE_CLASS_TEXT ->
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        InputType.TYPE_CLASS_NUMBER ->
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}

private fun isInputCandidate(node: AccessibilityNodeInfo): Boolean {
    if (node.isEditable || node.inputType != InputType.TYPE_NULL) return true
    val className = node.className?.toString() ?: return false
    return className.endsWith("EditText", ignoreCase = true)
}

private fun isDirectSensitiveInput(node: AccessibilityNodeInfo): Boolean {
    if (node.isPassword || isPasswordInputType(node.inputType)) return true
    val normalizedId = normalizeResourceId(node.viewIdResourceName)
    if (normalizedId != null && isExplicitSensitiveViewId(normalizedId)) return true
    return isSensitiveInputNode(node, normalizedId)
}

private fun isExplicitSensitiveViewId(normalizedId: String): Boolean {
    if (hasNonSecretPinContext(normalizedId) || hasNonOtpCodeContext(normalizedId)) {
        return EXPLICIT_SENSITIVE_VIEW_ID_WITHOUT_UNQUALIFIED_PIN_REGEX.containsMatchIn(normalizedId)
    }
    return EXPLICIT_SENSITIVE_VIEW_ID_REGEX.containsMatchIn(normalizedId)
}

private val EXPLICIT_SENSITIVE_VIEW_ID_WITHOUT_UNQUALIFIED_PIN_REGEX = Regex(
    """\b(?:(?:password|passwd|passphrase|pwd)\s+(?:input|field|entry|box|edit|text|view)|""" +
        """(?:input|field|entry|box|edit)\s+(?:password|passwd|passphrase|pwd)|""" +
        """passcode\s+(?:input|field|entry|box|pad|lock|keyboard|digit)|""" +
        """(?:input|field|entry|box|keypad)\s+passcode|""" +
        """pinpad|mpin|m\s+pin|tpin|t\s+pin|upi\s+pin|atm\s+pin|sim\s+pin|""" +
        """(?:otp|totp|hotp|2fa|two\s+factor|verification\s+code|security\s+code)\s+(?:input|field|entry|box|digit)|""" +
        """(?:input|field|entry|box)\s+(?:otp|totp|hotp|2fa|verification\s+code|security\s+code))\b"""
)

private fun isOtpDisplayViewId(normalizedId: String): Boolean =
    !hasNonOtpCodeContext(normalizedId) && EXPLICIT_OTP_DISPLAY_VIEW_ID_REGEX.containsMatchIn(normalizedId)

private fun isSensitiveInputNode(node: AccessibilityNodeInfo, normalizedId: String?): Boolean {
    if (normalizedId != null && matchesSensitiveInputMetadata(normalizedId, isViewId = true)) return true
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        if (matchesSensitiveInputMetadata(node.hintText, isViewId = false)) return true
    }
    if (matchesSensitiveInputMetadata(node.contentDescription, isViewId = false)) return true
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        if (matchesSensitiveInputMetadata(node.stateDescription, isViewId = false)) return true
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        if (matchesSensitiveInputMetadata(node.tooltipText, isViewId = false)) return true
        if (matchesSensitiveInputMetadata(node.paneTitle, isViewId = false)) return true
    }
    val text = node.text
    if (!text.isNullOrBlank()) {
        val normalized = normalizeCollapsed(text)
        if (normalized != null) {
            if (MASKED_BULLETS_INPUT_REGEX.matches(normalized)) return true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText) {
                if (matchesSensitiveInputMetadata(normalized, isViewId = false)) return true
            } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                if (isSensitiveScreenPrompt(text, normalized) || isShortCredentialLabelText(normalized)) return true
            }
        }
    }
    return false
}

private fun isSafeNonCredentialInput(node: AccessibilityNodeInfo, normalizedId: String?): Boolean {
    if (normalizedId != null && SAFE_NON_CREDENTIAL_INPUT_REGEX.containsMatchIn(normalizedId)) return true
    val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) normalizeCollapsed(node.hintText) else null
    if (hint != null && SAFE_NON_CREDENTIAL_INPUT_REGEX.containsMatchIn(hint)) return true
    val desc = normalizeCollapsed(node.contentDescription)
    return desc != null && SAFE_NON_CREDENTIAL_INPUT_REGEX.containsMatchIn(desc)
}

private fun isCredentialFormLabelNode(node: AccessibilityNodeInfo): Boolean {
    val label = normalizeCollapsed(node.text) ?: normalizeCollapsed(node.contentDescription) ?: return false
    return isShortCredentialLabelText(label)
}

private fun isShortCredentialLabelText(normalized: String): Boolean {
    if (normalized.length > 48 || isQuestionOrProse(normalized)) return false
    if (NON_FORM_LABEL_PREFIX_REGEX.containsMatchIn(normalized)) return false
    return matchesSensitiveInputMetadata(normalized, isViewId = false)
}

private fun matchesSensitiveInputMetadata(raw: CharSequence?, isViewId: Boolean): Boolean {
    val normalized = normalizeCollapsed(raw) ?: return false
    if (normalized.length > 96) return false
    if (isViewId) {
        if (hasNonSecretPinContext(normalized) || hasNonOtpCodeContext(normalized)) {
            return SENSITIVE_INPUT_METADATA_WITHOUT_UNQUALIFIED_REGEX.containsMatchIn(normalized)
        }
        return SENSITIVE_INPUT_VIEW_ID_REGEX.containsMatchIn(normalized)
    }
    if (hasNonSecretPinContext(normalized) || hasNonOtpCodeContext(normalized)) {
        return SENSITIVE_INPUT_METADATA_WITHOUT_UNQUALIFIED_REGEX.containsMatchIn(normalized)
    }
    return SENSITIVE_INPUT_METADATA_REGEX.containsMatchIn(normalized)
}

private val SENSITIVE_INPUT_METADATA_WITHOUT_UNQUALIFIED_REGEX = Regex(
    """\b(?:password|passphrase|passwd|pwd|passcode|secret\s+key|private\s+key|""" +
        """recovery\s+phrase|seed\s+phrase|mpin|m-?pin|tpin|t-?pin|epin|""" +
        """(?:upi|atm|card|debit|credit|sim|app|device|lock|screen\s+lock|wallet|security|secret|transaction|txn|login)[\s-]+pin(?:\s+code)?|""" +
        """otp|totp|hotp|2fa|mfa|one[\s-]+time\s+(?:pass(?:word|code)|code)|""" +
        """(?:verification|security|authentication|authenticator|login|sign[\s-]?in|confirmation|2fa|two[\s-]+factor|mfa)\s+code)\b""",
    RegexOption.IGNORE_CASE
)

private fun isQuestionOrProse(normalized: String): Boolean =
    normalized.endsWith('?') || QUESTION_OR_PROSE_PREFIX_REGEX.containsMatchIn(normalized)

private fun hasNonSecretPinContext(normalized: String): Boolean =
    NON_SECRET_PIN_CONTEXT_REGEX.containsMatchIn(normalized)

private fun hasNonOtpCodeContext(normalized: String): Boolean =
    NON_OTP_CODE_CONTEXT_REGEX.containsMatchIn(normalized)

private fun isSensitiveScreenPrompt(rawBounded: CharSequence, normalized: String): Boolean {
    if (normalized.length > MAX_PROMPT_LENGTH || isQuestionOrProse(normalized)) return false
    val segments = PROMPT_SEGMENT_SPLIT_REGEX.split(rawBounded)
    for (segment in segments) {
        val clean = normalizeCollapsed(segment) ?: continue
        if (clean.isEmpty() || isQuestionOrProse(clean)) continue
        if (QUALIFIED_PIN_CODE_PROMPT_REGEX.containsMatchIn(clean)) return true
        if (STANDALONE_SENSITIVE_HEADER_REGEX.matches(clean)) return true
        if (SENSITIVE_ENTRY_PROMPT_REGEX.containsMatchIn(clean)) {
            if (!hasNonSecretPinContext(clean) && !hasNonOtpCodeContext(clean)) return true
            if (SENSITIVE_INPUT_METADATA_WITHOUT_UNQUALIFIED_REGEX.containsMatchIn(clean)) return true
        }
    }
    return false
}

private fun isPinLabelForPad(normalized: String): Boolean {
    if (normalized.length > 48 || isQuestionOrProse(normalized)) return false
    if (hasNonSecretPinContext(normalized)) return PIN_LABEL_WITHOUT_UNQUALIFIED_REGEX.containsMatchIn(normalized)
    return PIN_LABEL_FOR_PAD_REGEX.containsMatchIn(normalized)
}

private fun hasExplicitOtpDisplayInText(normalized: String): Boolean {
    if (OTPAUTH_URI_REGEX.containsMatchIn(normalized)) return true
    if (SINGLE_NODE_OTP_DIRECT_REGEX.containsMatchIn(normalized) ||
        SINGLE_NODE_OTP_CLAUSE_REGEX.containsMatchIn(normalized) ||
        SINGLE_NODE_OTP_REVERSE_REGEX.containsMatchIn(normalized) ||
        SINGLE_NODE_BRAND_CODE_REGEX.containsMatchIn(normalized) ||
        SINGLE_NODE_OTP_USE_REGEX.containsMatchIn(normalized)
    ) {
        return true
    }
    var searchFrom = 0
    while (searchFrom < normalized.length) {
        val match = SINGLE_NODE_ALPHA_LABEL_REGEX.find(normalized, searchFrom) ?: break
        val afterIndex = match.range.last + 1
        if (afterIndex < normalized.length &&
            LEADING_ALPHA_CODE_REGEX.containsMatchIn(normalized.substring(afterIndex))
        ) {
            return true
        }
        searchFrom = afterIndex
    }
    return false
}

private fun isSingleDigitNode(node: AccessibilityNodeInfo): Boolean {
    val text = node.text?.toString()?.trim() ?: return false
    return text.length == 1 && text[0] in '0'..'9'
}

private fun isScrollableOrWebContainer(className: String?): Boolean {
    if (className.isNullOrBlank()) return false
    return className.endsWith("WebView", ignoreCase = true) ||
        className.endsWith("RecyclerView", ignoreCase = true) ||
        className.endsWith("ListView", ignoreCase = true) ||
        className.endsWith("ScrollView", ignoreCase = true)
}

private fun AccessibilityWindowInfo.isOnDefaultDisplay(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.R || displayId == Display.DEFAULT_DISPLAY

private fun AccessibilityNodeInfo.recycleSafely() {
    @Suppress("DEPRECATION")
    runCatching { recycle() }
}
