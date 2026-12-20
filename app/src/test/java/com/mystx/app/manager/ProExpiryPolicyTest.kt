package com.mystx.app.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProExpiryPolicyTest {
    private val epoch2000 = 946_684_800_000L

    @Test
    fun blankExpiryRetainsExistingPaidLegacyMeaning() {
        assertTrue(ProExpiryPolicy.isActive(true, null, epoch2000))
        assertTrue(ProExpiryPolicy.isActive(true, " ", epoch2000))
        assertFalse(ProExpiryPolicy.isActive(false, null, epoch2000))
    }

    @Test
    fun malformedNonblankExpiryNeverBecomesLifetimePro() {
        listOf("invalid", "2099-02-30T00:00:00Z", "2099-01-01T00:00:00Z trailing", "2099-01-01").forEach {
            assertFalse(it, ProExpiryPolicy.isActive(true, it, epoch2000))
        }
    }

    @Test
    fun validTimestampHasAnExactExpiryBoundary() {
        assertEquals(epoch2000, ProExpiryPolicy.parseMillis("2000-01-01T00:00:00Z"))
        assertTrue(ProExpiryPolicy.isActive(true, "2000-01-01T00:00:00Z", epoch2000 - 1L))
        assertFalse(ProExpiryPolicy.isActive(true, "2000-01-01T00:00:00Z", epoch2000))
    }

    @Test
    fun serverMicrosecondsAreNormalizedWithoutRollingTimeForward() {
        assertEquals(epoch2000 + 123L, ProExpiryPolicy.parseMillis("2000-01-01T00:00:00.123456+00:00"))
        assertEquals(epoch2000 + 100L, ProExpiryPolicy.parseMillis("2000-01-01T00:00:00.1Z"))
    }

    @Test
    fun validOffsetAndLeapDayRemainSupported() {
        assertEquals(epoch2000, ProExpiryPolicy.parseMillis("2000-01-01T05:30:00+05:30"))
        assertTrue(ProExpiryPolicy.parseMillis("2000-02-29T00:00:00Z") > epoch2000)
    }

    @Test
    fun paidRecordValidityDoesNotTreatAnExpiredTimestampAsMissing() {
        assertTrue(ProExpiryPolicy.hasValidPaidRecord(true, "2000-01-01T00:00:00Z"))
        assertFalse(ProExpiryPolicy.hasValidPaidRecord(true, "null"))
        assertFalse(ProExpiryPolicy.hasValidPaidRecord(true, "broken-date"))
        assertFalse(ProExpiryPolicy.hasValidPaidRecord(false, null))
    }

    @Test
    fun httpsDateParsingRequiresTheCompleteStandardDate() {
        assertEquals(epoch2000, ProExpiryPolicy.parseHttpDateMillis("Sat, 01 Jan 2000 00:00:00 GMT"))
        assertEquals(0L, ProExpiryPolicy.parseHttpDateMillis("Sat, 01 Jan 2000 00:00:00 GMT junk"))
        assertEquals(0L, ProExpiryPolicy.parseHttpDateMillis("Tue, 30 Feb 2000 00:00:00 GMT"))
        assertEquals(0L, ProExpiryPolicy.parseHttpDateMillis(null))
    }

    @Test
    fun verifiedBudgetCannotOutliveServerExpiryWhenDeviceClockIsBehind() {
        val expiry = epoch2000 + 60_000L
        assertEquals(20_000L, ProExpiryPolicy.verifiedRemainingMs(expiry, epoch2000 + 40_000L, epoch2000))
        assertEquals(0L, ProExpiryPolicy.verifiedRemainingMs(expiry, expiry, epoch2000))
    }

    @Test
    fun anAheadClockRequiresCorrectionBeforeRecovery() {
        val expiry = epoch2000 + 60_000L
        assertEquals(10_000L, ProExpiryPolicy.verifiedRemainingMs(expiry, epoch2000, epoch2000 + 50_000L))
        assertEquals(0L, ProExpiryPolicy.verifiedRemainingMs(expiry, epoch2000, expiry))
    }
}
