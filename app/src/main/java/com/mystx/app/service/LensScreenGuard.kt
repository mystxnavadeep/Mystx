package com.mystx.app.service

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.PowerManager
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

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
                        try {
                            when (privacy.inspect(root)) {
                                LensWindowPrivacyInspector.Result.CLEAR -> Unit
                                LensWindowPrivacyInspector.Result.SENSITIVE -> {
                                    failureMessage = "OCR is hidden while a sensitive or system screen is visible."
                                    return null
                                }
                                LensWindowPrivacyInspector.Result.PASSWORD -> {
                                    failureMessage = "OCR is hidden while a password field is visible."
                                    return null
                                }
                                LensWindowPrivacyInspector.Result.UNVERIFIED -> {
                                    failureMessage = "This screen could not be safely checked. Open one simpler app screen and try again."
                                    return null
                                }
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

/** One bounded, metadata-only inspection shared across every visible app in a screenshot. */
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
    fun inspect(root: AccessibilityNodeInfo?): Result {
        if (root == null || ++windowsInspected > maxApplicationWindows) return Result.UNVERIFIED
        return try {
            val pkg = root.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return Result.UNVERIFIED
            if (pkg == ownPackage || pkg == "android" || pkg.endsWith(".permissioncontroller") ||
                isSensitivePackage(pkg)) return Result.SENSITIVE

            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            try {
                if (focused?.isPassword == true) return Result.PASSWORD
            } finally {
                if (focused != null && focused !== root) focused.recycleSafely()
            }

            var windowNodesRemaining = nodesPerWindow
            fun inspectNode(node: AccessibilityNodeInfo, depth: Int): Result {
                if (depth > maxDepth || --windowNodesRemaining < 0 || --nodesRemaining < 0) {
                    return Result.UNVERIFIED
                }
                if (!node.isVisibleToUser) return Result.CLEAR
                if (node.isPassword) return Result.PASSWORD
                for (index in 0 until node.childCount) {
                    // Missing children indicate an incomplete/stale tree, never proof of safety.
                    val child = node.getChild(index) ?: return Result.UNVERIFIED
                    try {
                        val result = inspectNode(child, depth + 1)
                        if (result != Result.CLEAR) return result
                    } finally {
                        child.recycleSafely()
                    }
                }
                return Result.CLEAR
            }
            inspectNode(root, 0)
        } catch (_: RuntimeException) {
            Result.UNVERIFIED
        }
    }
}

private fun AccessibilityWindowInfo.isOnDefaultDisplay(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.R || displayId == Display.DEFAULT_DISPLAY

private fun AccessibilityNodeInfo.recycleSafely() {
    @Suppress("DEPRECATION")
    runCatching { recycle() }
}

internal enum class LensWindowAction { BLOCK, SHADE, RECHECK }

/**
 * Window inventory changes can be package-less, including adding/removing our own
 * handle. An event identifies its sender, not necessarily the foreground app.
 * RECHECK still requires the live window guard before showing or capturing anything.
 */
internal fun lensWindowAction(
    sender: String?,
    ownPackage: String,
    passwordFocused: Boolean,
    restricted: (String) -> Boolean
): LensWindowAction = when {
    passwordFocused -> LensWindowAction.BLOCK
    sender == "com.android.systemui" -> LensWindowAction.SHADE
    sender.isNullOrBlank() || sender == ownPackage -> LensWindowAction.RECHECK
    restricted(sender) -> LensWindowAction.BLOCK
    else -> LensWindowAction.RECHECK
}
