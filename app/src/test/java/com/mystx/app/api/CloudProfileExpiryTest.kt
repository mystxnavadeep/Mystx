package com.mystx.app.api

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.mystx.app.manager.ProExpiryPolicy
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class CloudProfileExpiryTest {
    @Test
    @Config(sdk = [23])
    fun isoOffsetsAndMicrosecondsParseOnMinimumSdk() {
        assertEquals(946_684_800_123L, ProExpiryPolicy.parseMillis("2000-01-01T05:30:00.123456+05:30"))
    }

    @Test
    fun absentJsonNullAndBlankKeepLegacyNoExpiryMeaning() {
        val missing = JSONObject()
        val explicitNull = JSONObject().put("paid_until", JSONObject.NULL)
        val blank = JSONObject().put("paid_until", " ")
        listOf(missing, explicitNull, blank).forEach {
            assertNull(MystxCloudClient.readPaidUntil(it, "paid_until"))
        }
    }

    @Test
    fun literalNullOrMalformedNonblankIsRejectedRatherThanLifetimePro() {
        listOf("null", "broken-date", "2099-02-30T00:00:00Z").forEach { raw ->
            val value = MystxCloudClient.readPaidUntil(JSONObject().put("paid_until", raw), "paid_until")
            val session = CloudSession("test-token", "", "test-user", "", "", isPaid = true, paidUntil = value)
            assertFalse(MystxCloudClient.hasValidProRecord(session))
        }
    }

    @Test
    fun cachedSessionWithActualJsonNullRetainsPaidLegacyCompatibility() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val raw = JSONObject()
            .put("accessToken", "test-token")
            .put("userId", "test-user")
            .put("isPaid", true)
            .put("paidUntil", JSONObject.NULL)
        context.getSharedPreferences("mystx_cloud_session", 0).edit()
            .putString("session_blob", raw.toString()).commit()
        val session = MystxCloudClient.getSession(context)
        assertTrue(session != null)
        assertNull(session?.paidUntil)
        assertTrue(MystxCloudClient.hasValidProRecord(session))
    }
}
