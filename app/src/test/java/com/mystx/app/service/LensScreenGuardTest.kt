package com.mystx.app.service

import android.app.Application
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class LensScreenGuardTest {
    private val nodes = ArrayList<AccessibilityNodeInfo>()
    private val windows = ArrayList<AccessibilityWindowInfo>()

    @After
    @Suppress("DEPRECATION")
    fun recycleOwnedFixtures() {
        nodes.forEach { runCatching { it.recycle() } }
        windows.forEach { runCatching { it.recycle() } }
    }

    @Test
    fun safeSameAppDialogIsAllowedButAnotherSensitiveAppIsRejected() {
        val check = inspector()
        assertEquals(Result.CLEAR, check.inspect(node()))
        assertEquals(Result.CLEAR, check.inspect(node()))
        assertEquals(Result.SENSITIVE, check.inspect(node("example.bank")))
    }

    @Test
    fun passwordInAnotherVisibleWindowIsRejected() {
        val check = inspector()
        assertEquals(Result.CLEAR, check.inspect(node()))
        val otherWindow = node("another.app")
        shadowOf(otherWindow).addChild(node(password = true))
        assertEquals(Result.PASSWORD, check.inspect(otherWindow))
    }

    @Test
    fun missingRootOrPackageNeverCountsAsVerified() {
        assertEquals(Result.UNVERIFIED, inspector().inspect(null))
        assertEquals(Result.UNVERIFIED, inspector().inspect(node(pkg = "")))
        assertEquals(Result.SENSITIVE, inspector().inspect(node(OWN_PACKAGE)))
        assertEquals(Result.SENSITIVE, inspector().inspect(node("com.android.permissioncontroller")))
    }

    @Test
    fun passwordAfterPerWindowBudgetCannotBeMistakenForSafe() {
        val root = node()
        repeat(3) { shadowOf(root).addChild(node()) }
        shadowOf(root).addChild(node(password = true))
        assertEquals(Result.UNVERIFIED, inspector(nodesPerWindow = 3).inspect(root))
    }

    @Test
    fun passwordBeyondDepthLimitCannotBeMistakenForSafe() {
        val root = node()
        val child = node()
        shadowOf(root).addChild(child)
        shadowOf(child).addChild(node(password = true))
        assertEquals(Result.UNVERIFIED, inspector(maxDepth = 1).inspect(root))
    }

    @Test
    fun overallNodeBudgetIsSharedAcrossApplicationWindows() {
        val check = inspector(totalNodes = 3)
        val firstWindow = node()
        shadowOf(firstWindow).addChild(node())
        assertEquals(Result.CLEAR, check.inspect(firstWindow))
        val secondWindow = node("another.app")
        shadowOf(secondWindow).addChild(node(password = true))
        assertEquals(Result.UNVERIFIED, check.inspect(secondWindow))
    }

    @Test
    fun excessApplicationWindowsAreUnverifiedEvenWithSmallTrees() {
        val check = inspector(maxApplicationWindows = 2)
        assertEquals(Result.CLEAR, check.inspect(node()))
        assertEquals(Result.CLEAR, check.inspect(node()))
        assertEquals(Result.UNVERIFIED, check.inspect(node()))
    }

    @Test
    fun touchingOwnOverlayUsesOnlyTheFocusedApplicationUnderneath() {
        val focusedApp = window(10, AccessibilityWindowInfo.TYPE_APPLICATION, focused = true)
        val otherApp = window(11, AccessibilityWindowInfo.TYPE_APPLICATION)
        val ownOverlay = window(20, AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY)
        assertSame(
            focusedApp,
            selectLensApplicationWindow(listOf(ownOverlay, otherApp, focusedApp), 20, OWN_PACKAGE, OWN_PACKAGE)
        )
        // An actual app touched by the user remains the target, even before input focus moves.
        assertSame(
            otherApp,
            selectLensApplicationWindow(listOf(ownOverlay, otherApp, focusedApp), 11, "other.app", OWN_PACKAGE)
        )
    }

    @Test
    fun foreignOverlaysAndOwnActivitiesCannotUseOverlayException() {
        val app = window(10, AccessibilityWindowInfo.TYPE_APPLICATION, focused = true)
        val foreignOverlay = window(20, AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY)
        val ownActivity = window(30, AccessibilityWindowInfo.TYPE_APPLICATION)
        val systemDialog = window(40, AccessibilityWindowInfo.TYPE_SYSTEM)
        val windows = listOf(app, foreignOverlay, ownActivity, systemDialog)
        assertNull(selectLensApplicationWindow(windows, 20, "other.overlay", OWN_PACKAGE))
        assertNull(selectLensApplicationWindow(windows, 30, OWN_PACKAGE, OWN_PACKAGE))
        assertNull(selectLensApplicationWindow(windows, 40, "android", OWN_PACKAGE))
    }

    @Test
    fun ownOverlayWithoutExactlyOneFocusedAppIsRejected() {
        val overlay = window(20, AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY)
        val app = window(10, AccessibilityWindowInfo.TYPE_APPLICATION)
        assertNull(selectLensApplicationWindow(listOf(overlay, app), 20, OWN_PACKAGE, OWN_PACKAGE))
        shadowOf(app).setFocused(true)
        val secondFocused = window(11, AccessibilityWindowInfo.TYPE_APPLICATION, focused = true)
        assertNull(selectLensApplicationWindow(listOf(overlay, app, secondFocused), 20, OWN_PACKAGE, OWN_PACKAGE))
    }

    @Test
    @Config(sdk = [30])
    fun aFocusedAppOnAnotherDisplayCannotReceiveTheOverlayHandoff() {
        val overlay = window(20, AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY)
        val app = window(10, AccessibilityWindowInfo.TYPE_APPLICATION, focused = true)
        shadowOf(overlay).setDisplayId(0)
        shadowOf(app).setDisplayId(2)
        assertNull(selectLensApplicationWindow(listOf(overlay, app), 20, OWN_PACKAGE, OWN_PACKAGE))
    }

    private fun inspector(
        nodesPerWindow: Int = 400,
        totalNodes: Int = 1_200,
        maxDepth: Int = 24,
        maxApplicationWindows: Int = 8
    ) = LensWindowPrivacyInspector(
        OWN_PACKAGE, { it == "example.bank" }, nodesPerWindow, totalNodes, maxDepth, maxApplicationWindows
    )

    @Suppress("DEPRECATION")
    private fun node(pkg: String = "safe.app", password: Boolean = false): AccessibilityNodeInfo =
        AccessibilityNodeInfo.obtain().apply {
            packageName = pkg
            isVisibleToUser = true
            isPassword = password
            // Real nodes returned to a service are sealed. Keep findFocus's framework
            // precondition while the shadow supplies deterministic child relationships.
            ReflectionHelpers.callInstanceMethod<Void>(
                this, "setSealed", ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType!!, true)
            )
            nodes.add(this)
        }

    @Suppress("DEPRECATION")
    private fun window(id: Int, type: Int, focused: Boolean = false): AccessibilityWindowInfo =
        AccessibilityWindowInfo.obtain().also {
            shadowOf(it).setId(id)
            shadowOf(it).setType(type)
            shadowOf(it).setFocused(focused)
            windows.add(it)
        }

    companion object {
        private const val OWN_PACKAGE = "com.mystx.app"
    }
}

private typealias Result = LensWindowPrivacyInspector.Result
