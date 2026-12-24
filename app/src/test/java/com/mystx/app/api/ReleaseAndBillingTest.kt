package com.mystx.app.api

import com.mystx.app.manager.ForceUpdateManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ReleaseAndBillingTest {
    @Test fun publicReleasesAreIndependentOfSourceVisibility() {
        val root = "https://github.com/mystxnavadeep/Mystx-Releases/releases"
        assertEquals("https://api.github.com/repos/mystxnavadeep/Mystx-Releases/releases/latest", UpdateChecker.LATEST_API)
        assertEquals("$root/latest", UpdateChecker.LATEST_PAGE)
        assertTrue(UpdateChecker.isReleasePage("$root/tag/v2.0.90", "v2.0.90"))
        assertFalse(UpdateChecker.isReleasePage("$root/tag/v2.0.89", "v2.0.90"))
        assertFalse(UpdateChecker.isReleasePage("$root/tag/../login", "../login"))
        assertEquals("$root/latest/download/Mystx-latest.apk",
            ForceUpdateManager.releaseApkUrl("https://github.com/mystxnavadeep/Mystx/releases/download/v2.0.61/Mystx.apk"))
        val pinned = "$root/download/v2.0.90/Mystx-v2.0.90.apk"
        assertEquals(pinned, ForceUpdateManager.releaseApkUrl(pinned))
        assertFalse(ForceUpdateManager.isTrustedApkUrl("$root/../../other/app.apk"))
    }

    @Test fun defaultPlansMatchProductionAndCanBeOverridden() {
        val plan = LiveAppConfig()
        assertEquals(50, plan.dailyAiLimit)
        assertTrue(plan.matchesPlan("monthly", 99))
        assertTrue(plan.matchesPlan("6months", 549))
        assertFalse(plan.matchesPlan("monthly", 549))
        assertFalse(plan.matchesPlan("unknown", 99))
        assertTrue(plan.copy(proMonthlyInr = 120).matchesPlan("monthly", 120))
    }

    @Test fun onlyConfirmedPaymentSubmissionsGetReceipts() {
        assertTrue(MystxCloudClient.paymentSubmissionResult(200, """{"ok":true}""").isSuccess)
        assertTrue(MystxCloudClient.paymentSubmissionResult(202, """{"status":"pending"}""").isSuccess)
        for (code in listOf(0, 302, 401, 404, 500)) {
            assertTrue(MystxCloudClient.paymentSubmissionResult(code, """{"ok":true}""").isFailure)
        }
        for (body in listOf("", "<html>", "{}", """{"ok":false}""", """{"ok":true,"error":"failed"}""")) {
            assertTrue(MystxCloudClient.paymentSubmissionResult(200, body).isFailure)
        }
    }
}
