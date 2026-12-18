package com.mystx.app.service

import android.app.Application
import android.os.Build
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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

    @Test
    fun visibleAndWebPasswordInputTypesInUnlistedAppsAreRejected() {
        val visiblePwdRoot = node("unlisted.vault.app")
        shadowOf(visiblePwdRoot).addChild(
            node(
                pkg = "unlisted.vault.app",
                editable = true,
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            )
        )
        assertEquals(Result.PASSWORD, inspector().inspect(visiblePwdRoot))

        val webPwdRoot = node("unlisted.browser.app")
        shadowOf(webPwdRoot).addChild(
            node(
                pkg = "unlisted.browser.app",
                editable = true,
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            )
        )
        assertEquals(Result.PASSWORD, inspector().inspect(webPwdRoot))

        val numberPwdRoot = node("unlisted.fintech.app")
        shadowOf(numberPwdRoot).addChild(
            node(
                pkg = "unlisted.fintech.app",
                editable = true,
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            )
        )
        assertEquals(Result.PASSWORD, inspector().inspect(numberPwdRoot))

        // TYPE_TEXT_VARIATION_URI shares the 0x10 variation bit with TYPE_NUMBER_VARIATION_PASSWORD.
        val uriFieldRoot = node("safe.browser.app")
        shadowOf(uriFieldRoot).addChild(
            node(
                pkg = "safe.browser.app",
                editable = true,
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
                text = "https://example.com"
            )
        )
        assertEquals(Result.CLEAR, inspector().inspect(uriFieldRoot))
    }

    @Test
    fun unlistedPinAndOtpInputFieldsAreRejectedWithoutIsPasswordFlag() {
        val pinHintRoot = node("unlisted.fintech.app")
        shadowOf(pinHintRoot).addChild(
            node(
                pkg = "unlisted.fintech.app",
                editable = true,
                inputType = InputType.TYPE_CLASS_NUMBER,
                hintText = "Enter 4-digit PIN"
            )
        )
        assertEquals(Result.PASSWORD, inspector().inspect(pinHintRoot))

        val viewIdRoot = node("unlisted.fintech.app")
        shadowOf(viewIdRoot).addChild(
            node(
                pkg = "unlisted.fintech.app",
                editable = true,
                inputType = InputType.TYPE_CLASS_NUMBER,
                viewId = "com.unlisted.fintech:id/upiPinInput"
            )
        )
        assertEquals(Result.PASSWORD, inspector().inspect(viewIdRoot))

        val maskedBulletsRoot = node("unlisted.lock.app")
        shadowOf(maskedBulletsRoot).addChild(
            node(
                pkg = "unlisted.lock.app",
                editable = true,
                text = "••••••"
            )
        )
        assertEquals(Result.PASSWORD, inspector().inspect(maskedBulletsRoot))

        val siblingLabelRoot = node("unlisted.fintech.app")
        shadowOf(siblingLabelRoot).addChild(node("unlisted.fintech.app", text = "MPIN"))
        shadowOf(siblingLabelRoot).addChild(
            node("unlisted.fintech.app", editable = true, inputType = InputType.TYPE_CLASS_NUMBER)
        )
        assertEquals(Result.PASSWORD, inspector().inspect(siblingLabelRoot))

        val wrappedInputRoot = node("unlisted.auth.app")
        val inputWrapper = node("unlisted.auth.app")
        shadowOf(inputWrapper).addChild(node("unlisted.auth.app", editable = true))
        val labelWrapper = node("unlisted.auth.app")
        shadowOf(labelWrapper).addChild(node("unlisted.auth.app", text = "Password"))
        shadowOf(wrappedInputRoot).addChild(inputWrapper)
        shadowOf(wrappedInputRoot).addChild(labelWrapper)
        assertEquals(Result.PASSWORD, inspector().inspect(wrappedInputRoot))

        val showingHintRoot = node("unlisted.auth.app")
        shadowOf(showingHintRoot).addChild(
            node(
                pkg = "unlisted.auth.app",
                editable = true,
                text = "Enter PIN",
                showingHintText = true
            )
        )
        assertEquals(Result.PASSWORD, inspector().inspect(showingHintRoot))
    }

    @Test
    @Config(sdk = [30])
    fun stateDescriptionOtpInputIsRejected() {
        val root = node("unlisted.sso.app")
        shadowOf(root).addChild(
            node(
                pkg = "unlisted.sso.app",
                editable = true,
                inputType = InputType.TYPE_CLASS_NUMBER,
                stateDescription = "6-digit verification code"
            )
        )
        assertEquals(Result.PASSWORD, inspector().inspect(root))
    }

    @Test
    fun customPinPadScreensWithoutEditTextAreRejected() {
        val promptRoot = node("unlisted.locker.app")
        shadowOf(promptRoot).addChild(node("unlisted.locker.app", text = "Enter your passcode"))
        assertEquals(Result.PASSWORD, inspector().inspect(promptRoot))

        val keypadRoot = node("unlisted.locker.app")
        shadowOf(keypadRoot).addChild(node("unlisted.locker.app", text = "PIN"))
        for (digit in 0..9) {
            shadowOf(keypadRoot).addChild(
                node("unlisted.locker.app", text = digit.toString(), className = "android.widget.Button")
            )
        }
        assertEquals(Result.PASSWORD, inspector().inspect(keypadRoot))

        val dotsRoot = node("unlisted.locker.app")
        shadowOf(dotsRoot).addChild(node("unlisted.locker.app", text = "Change PIN"))
        shadowOf(dotsRoot).addChild(node("unlisted.locker.app", text = "● ● ○ ○"))
        assertEquals(Result.PASSWORD, inspector().inspect(dotsRoot))

        val paneTitleRoot = node("unlisted.locker.app", paneTitle = "Unlock with PIN")
        assertEquals(Result.PASSWORD, inspector().inspect(paneTitleRoot))

        val windowTitlePinRoot = node("unlisted.locker.app")
        assertEquals(Result.PASSWORD, inspector().inspect(windowTitlePinRoot, windowTitle = "Enter 4-digit PIN"))
    }

    @Test
    fun explicitSingleNodeOneTimeCodesInUnlistedAppsAreRejected() {
        val blockedMessages = listOf(
            "Your OTP is 482910.",
            "Your OTP is *482910*",
            "G-482910 is your Google verification code.",
            "482 910 is your Instagram code. Don't share it.",
            "Your Uber code is 4829. Never share this code.",
            "Your Bank OTP for transaction of Rs 500 is 839201. Do not share.",
            "Use 482910 to verify your account",
            "One-time passcode: 731-904",
            "otpauth://totp/Example:alice?secret=JBSWY3DPEHPK3PXP",
            "Backup codes: ABCD-EFGH"
        )
        for (message in blockedMessages) {
            val root = node("unlisted.messaging.app")
            shadowOf(root).addChild(node("unlisted.messaging.app", text = message))
            assertEquals("Expected SENSITIVE for: $message", Result.SENSITIVE, inspector().inspect(root))
        }
    }

    @Test
    fun multiNodeAuthenticatorAndOneTimeCodeDisplaysAreRejected() {
        val splitAuthRoot = node("unlisted.totp.app")
        shadowOf(splitAuthRoot).addChild(node("unlisted.totp.app", text = "One-time code"))
        shadowOf(splitAuthRoot).addChild(node("unlisted.totp.app", text = "482 910"))
        assertEquals(Result.SENSITIVE, inspector().inspect(splitAuthRoot))

        val windowTitleAuthRoot = node("unlisted.totp.app")
        shadowOf(windowTitleAuthRoot).addChild(node("unlisted.totp.app", text = "482910"))
        assertEquals(Result.SENSITIVE, inspector().inspect(windowTitleAuthRoot, windowTitle = "Authenticator"))

        val steamStyleRoot = node("unlisted.gaming.app")
        shadowOf(steamStyleRoot).addChild(node("unlisted.gaming.app", text = "2FA code"))
        shadowOf(steamStyleRoot).addChild(node("unlisted.gaming.app", text = "X7K9M"))
        assertEquals(Result.SENSITIVE, inspector().inspect(steamStyleRoot))

        val viewIdCodeRoot = node("unlisted.totp.app")
        shadowOf(viewIdCodeRoot).addChild(
            node("unlisted.totp.app", text = "482 910", viewId = "com.unlisted.totp:id/totpCode")
        )
        assertEquals(Result.SENSITIVE, inspector().inspect(viewIdCodeRoot))

        val splitDigitRowRoot = node("unlisted.sms.app")
        shadowOf(splitDigitRowRoot).addChild(node("unlisted.sms.app", text = "Your verification code"))
        val digitRow = node("unlisted.sms.app")
        listOf("4", "8", "2", "9", "1", "0").forEach { d ->
            shadowOf(digitRow).addChild(node("unlisted.sms.app", text = d))
        }
        shadowOf(splitDigitRowRoot).addChild(digitRow)
        assertEquals(Result.SENSITIVE, inspector().inspect(splitDigitRowRoot))

        val yearLikeFourDigitOtpRoot = node("unlisted.sms.app")
        shadowOf(yearLikeFourDigitOtpRoot).addChild(node("unlisted.sms.app", text = "OTP"))
        shadowOf(yearLikeFourDigitOtpRoot).addChild(node("unlisted.sms.app", text = "2025"))
        assertEquals(Result.SENSITIVE, inspector().inspect(yearLikeFourDigitOtpRoot))

        val recoveryCodesRoot = node("unlisted.auth.app")
        shadowOf(recoveryCodesRoot).addChild(node("unlisted.auth.app", text = "Recovery codes"))
        shadowOf(recoveryCodesRoot).addChild(node("unlisted.auth.app", text = "A1B2-C3D4"))
        assertEquals(Result.SENSITIVE, inspector().inspect(recoveryCodesRoot))
    }

    @Test
    fun ordinaryNumbersPostalPinCodesAndNormalOcrScreensRemainAllowed() {
        val safeTexts = listOf(
            "Order #482910 shipped today",
            "Total: ₹1,499.00",
            "No OTP needed for Rs 1500 purchase",
            "Call +91 98765 43210",
            "PIN code: 500001",
            "Enter delivery pincode",
            "Enter your PIN code",
            "Promo code: 123456",
            "Coupon code: 502026",
            "ZIP code: 94043",
            "Error code: 404",
            "Meeting code: 482 910",
            "What is an OTP? A 6-digit number sent by SMS.",
            "Did you receive the verification code?",
            "Pin this message to top",
            "Drop a pin on the map",
            "Forgot password?",
            "Resend OTP",
            "Two-factor authentication"
        )
        for (text in safeTexts) {
            val root = node("safe.reader.app")
            shadowOf(root).addChild(node("safe.reader.app", text = text))
            assertEquals("Expected CLEAR for: $text", Result.CLEAR, inspector().inspect(root))
        }

        val postalInputRoot = node("safe.shopping.app")
        shadowOf(postalInputRoot).addChild(node("safe.shopping.app", text = "PIN code"))
        shadowOf(postalInputRoot).addChild(
            node(
                pkg = "safe.shopping.app",
                editable = true,
                inputType = InputType.TYPE_CLASS_NUMBER,
                hintText = "Enter PIN code",
                text = "560001",
                viewId = "com.safe.shopping:id/et_pincode"
            )
        )
        assertEquals(Result.CLEAR, inspector().inspect(postalInputRoot))

        val calculatorRoot = node("safe.calculator.app")
        for (digit in 0..9) {
            shadowOf(calculatorRoot).addChild(
                node("safe.calculator.app", text = digit.toString(), className = "android.widget.Button")
            )
        }
        shadowOf(calculatorRoot).addChild(node("safe.calculator.app", text = "+", className = "android.widget.Button"))
        shadowOf(calculatorRoot).addChild(node("safe.calculator.app", text = "=", className = "android.widget.Button"))
        shadowOf(calculatorRoot).addChild(node("safe.calculator.app", text = "482910"))
        assertEquals(Result.CLEAR, inspector().inspect(calculatorRoot))

        val dialerRoot = node("safe.dialer.app")
        for (digit in 0..9) {
            shadowOf(dialerRoot).addChild(
                node("safe.dialer.app", text = digit.toString(), className = "android.widget.Button")
            )
        }
        shadowOf(dialerRoot).addChild(node("safe.dialer.app", text = "*", className = "android.widget.Button"))
        shadowOf(dialerRoot).addChild(node("safe.dialer.app", text = "#", className = "android.widget.Button"))
        shadowOf(dialerRoot).addChild(node("safe.dialer.app", text = "Call", className = "android.widget.Button"))
        shadowOf(dialerRoot).addChild(node("safe.dialer.app", text = "+91 98765 43210"))
        assertEquals(Result.CLEAR, inspector().inspect(dialerRoot))

        val playStoreAuthRoot = node("safe.store.app")
        shadowOf(playStoreAuthRoot).addChild(node("safe.store.app", text = "Google Authenticator"))
        shadowOf(playStoreAuthRoot).addChild(node("safe.store.app", text = "2026"))
        assertEquals(Result.CLEAR, inspector().inspect(playStoreAuthRoot))

        val browserArticleRoot = node("safe.browser.app", className = "android.widget.LinearLayout")
        shadowOf(browserArticleRoot).addChild(
            node(
                pkg = "safe.browser.app",
                editable = true,
                inputType = InputType.TYPE_CLASS_TEXT,
                hintText = "Search or type web address",
                viewId = "com.safe.browser:id/url_bar"
            )
        )
        val webView = node("safe.browser.app", className = "android.webkit.WebView")
        shadowOf(webView).addChild(node("safe.browser.app", text = "Password"))
        shadowOf(webView).addChild(node("safe.browser.app", text = "10:45"))
        shadowOf(browserArticleRoot).addChild(webView)
        assertEquals(Result.CLEAR, inspector().inspect(browserArticleRoot))
    }

    @Test
    fun invisibleSensitiveNodesDoNotBlockVisibleSafeScreen() {
        val root = node("safe.tabs.app")
        shadowOf(root).addChild(node("safe.tabs.app", text = "Regular invoice total: 482910"))
        shadowOf(root).addChild(
            node(
                pkg = "safe.tabs.app",
                visibleToUser = false,
                text = "Your OTP is 731904"
            )
        )
        shadowOf(root).addChild(
            node(
                pkg = "safe.tabs.app",
                visibleToUser = false,
                editable = true,
                hintText = "Enter PIN"
            )
        )
        assertEquals(Result.CLEAR, inspector().inspect(root))
    }

    @Test
    fun failureMessagesRemainGenericAndLeakFree() {
        assertNull(Result.CLEAR.failureMessageOrNull())
        for (blocked in listOf(Result.SENSITIVE, Result.PASSWORD, Result.UNVERIFIED)) {
            val message = blocked.failureMessageOrNull()
            assertTrue(message != null && message.isNotBlank())
            assertFalse(message!!.contains("482910"))
        }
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
    private fun node(
        pkg: String = "safe.app",
        password: Boolean = false,
        text: CharSequence? = null,
        hintText: CharSequence? = null,
        contentDescription: CharSequence? = null,
        viewId: String? = null,
        editable: Boolean = false,
        inputType: Int = InputType.TYPE_NULL,
        className: CharSequence? = null,
        paneTitle: CharSequence? = null,
        tooltipText: CharSequence? = null,
        stateDescription: CharSequence? = null,
        visibleToUser: Boolean = true,
        showingHintText: Boolean = false
    ): AccessibilityNodeInfo =
        AccessibilityNodeInfo.obtain().apply {
            packageName = pkg
            isVisibleToUser = visibleToUser
            isPassword = password
            isEditable = editable
            this.inputType = inputType
            if (className != null) this.className = className
            if (text != null) this.text = text
            if (contentDescription != null) this.contentDescription = contentDescription
            if (viewId != null) viewIdResourceName = viewId
            if (hintText != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                this.hintText = hintText
            }
            if (showingHintText && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                isShowingHintText = true
            }
            if (paneTitle != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                this.paneTitle = paneTitle
            }
            if (tooltipText != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                this.tooltipText = tooltipText
            }
            if (stateDescription != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                this.stateDescription = stateDescription
            }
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
