package com.mystx.app.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessTimePolicyTest {
    private val hour = 60L * 60L * 1000L
    private val duration = 6L * hour
    private val issued = AccessTimeReading(1_800_000_000_000L, 30L * hour, 10)
    private fun pass() = AccessTimePolicy.start(issued.wallMs + duration, issued, duration)

    @Test
    fun elapsedTimeConsumesTheExistingPass() {
        val now = issued.copy(wallMs = issued.wallMs + hour, elapsedMs = issued.elapsedMs + hour)
        assertEquals(5L * hour, AccessTimePolicy.evaluate(pass(), now).remainingMs)
    }

    @Test
    fun elapsedExpiryNeverFallsBackToAnUnexpiredWallClock() {
        val now = issued.copy(wallMs = issued.wallMs + 5L * hour, elapsedMs = issued.elapsedMs + 7L * hour)
        val expired = AccessTimePolicy.evaluate(pass(), now)
        assertEquals(0L, expired.remainingMs)
        val corrected = now.copy(wallMs = issued.wallMs + hour)
        assertEquals(0L, AccessTimePolicy.evaluate(expired.checkpoint, corrected).remainingMs)
    }

    @Test
    fun observableRollbackInvalidatesRewardedPass() {
        val now = issued.copy(wallMs = issued.wallMs + hour / 2L, elapsedMs = issued.elapsedMs + hour)
        val result = AccessTimePolicy.evaluate(pass(), now)
        assertTrue(result.clockRollback)
        assertEquals(0L, result.remainingMs)
    }

    @Test
    fun timedLeaseRollbackStaysSealedAfterTheClockIsCorrected() {
        val now = issued.copy(wallMs = issued.wallMs - hour, elapsedMs = issued.elapsedMs + hour)
        val result = AccessTimePolicy.evaluate(pass(), now)
        assertTrue(result.clockRollback)
        assertEquals(0L, result.remainingMs)
        val later = now.copy(wallMs = now.wallMs + 5L * hour, elapsedMs = now.elapsedMs + 5L * hour)
        assertEquals(0L, AccessTimePolicy.evaluate(result.checkpoint, later).remainingMs)
    }

    @Test
    fun sameBootForwardJumpIsDistinguishedFromOrdinaryElapsedExpiry() {
        val jumped = issued.copy(wallMs = issued.wallMs + 8L * hour, elapsedMs = issued.elapsedMs + hour)
        val result = AccessTimePolicy.evaluate(pass(), jumped)
        assertEquals(0L, result.remainingMs)
        assertTrue(result.clockDiscontinuity)
        val expired = issued.copy(wallMs = issued.wallMs + duration, elapsedMs = issued.elapsedMs + duration)
        assertTrue(!AccessTimePolicy.evaluate(pass(), expired).clockDiscontinuity)
    }

    @Test
    fun rebootRetainsOnlyTheOriginalRemainder() {
        val rebooted = AccessTimeReading(issued.wallMs + 2L * hour, 1_000L, 11)
        val first = AccessTimePolicy.evaluate(pass(), rebooted)
        assertEquals(4L * hour, first.remainingMs)
        val secondBoot = AccessTimeReading(issued.wallMs + 3L * hour, 500L, 12)
        assertEquals(3L * hour, AccessTimePolicy.evaluate(first.checkpoint, secondBoot).remainingMs)
    }

    @Test
    fun rebootWithClockBeforeCheckpointDoesNotRenewAccess() {
        val later = issued.copy(wallMs = issued.wallMs + hour, elapsedMs = issued.elapsedMs + hour)
        val checkpoint = AccessTimePolicy.evaluate(pass(), later).checkpoint
        val rebooted = AccessTimeReading(issued.wallMs, 500L, 11)
        assertEquals(0L, AccessTimePolicy.evaluate(checkpoint, rebooted).remainingMs)
    }

    @Test
    fun api23UptimeResetIsNotComparedWithOldUptime() {
        val old = pass().copy(anchor = issued.copy(bootCount = null))
        val now = AccessTimeReading(issued.wallMs + 2L * hour, 500L)
        assertEquals(4L * hour, AccessTimePolicy.evaluate(old, now).remainingMs)
    }

    @Test
    fun migrationKeepsTwoHoursRatherThanGrantingSix() {
        val now = issued.copy(wallMs = issued.wallMs + 4L * hour, elapsedMs = issued.elapsedMs + 4L * hour)
        val migrated = AccessTimePolicy.migrateLegacyPass(
            issued.wallMs + duration, issued.elapsedMs + duration, now, duration
        )
        assertEquals(2L * hour, migrated.remainingAtAnchorMs)
        assertEquals(issued.wallMs + duration, migrated.wallExpiryMs)
    }

    @Test
    fun migrationAfterRebootPreservesValidWallRemainder() {
        val now = AccessTimeReading(issued.wallMs + 4L * hour, 500L, 11)
        val migrated = AccessTimePolicy.migrateLegacyPass(
            issued.wallMs + duration, issued.elapsedMs + duration, now, duration
        )
        assertEquals(2L * hour, migrated.remainingAtAnchorMs)
    }

    @Test
    fun migrationDoesNotResurrectElapsedLegacyPassAfterRollback() {
        val now = issued.copy(wallMs = issued.wallMs + 5L * hour, elapsedMs = issued.elapsedMs + 7L * hour)
        assertEquals(0L, AccessTimePolicy.migrateLegacyPass(
            issued.wallMs + duration, issued.elapsedMs + duration, now, duration
        ).remainingAtAnchorMs)
    }

    @Test
    fun impossibleLegacyDurationIsNotConvertedToFreshPass() {
        assertEquals(0L, AccessTimePolicy.migrateLegacyPass(
            issued.wallMs + duration + hour, issued.elapsedMs + duration, issued, duration
        ).remainingAtAnchorMs)
    }
}
