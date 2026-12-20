package com.mystx.app.ui.billing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RewardAttemptGuardTest {
    private val placement = "rewarded_test"

    private fun shown(guard: RewardAttemptGuard): Long {
        val id = guard.begin(placement)!!
        assertTrue(guard.markLoading(id, placement))
        assertTrue(guard.markShowing(id, placement))
        return id
    }

    @Test
    fun oneCompletedAttemptGrantsExactlyOneReward() {
        val guard = RewardAttemptGuard()
        val id = shown(guard)
        assertEquals(RewardAttemptGuard.Completion.REWARDED, guard.complete(id, placement, true))
        assertEquals(RewardAttemptGuard.Completion.IGNORED, guard.complete(id, placement, true))
    }

    @Test
    fun skipCancelAndFailureNeverGrantALaterReward() {
        val skipped = RewardAttemptGuard()
        val skippedId = shown(skipped)
        assertEquals(RewardAttemptGuard.Completion.SKIPPED, skipped.complete(skippedId, placement, false))
        assertEquals(RewardAttemptGuard.Completion.IGNORED, skipped.complete(skippedId, placement, true))
        val cancelled = RewardAttemptGuard()
        val cancelledId = shown(cancelled)
        cancelled.cancel()
        assertEquals(RewardAttemptGuard.Completion.IGNORED, cancelled.complete(cancelledId, placement, true))
        val failed = RewardAttemptGuard()
        val failedId = shown(failed)
        assertTrue(failed.fail(failedId))
        assertEquals(RewardAttemptGuard.Completion.IGNORED, failed.complete(failedId, placement, true))
    }

    @Test
    fun staleCallbackCannotGrantOrCancelTheNextAttempt() {
        val guard = RewardAttemptGuard()
        val old = shown(guard)
        guard.fail(old)
        val current = shown(guard)
        assertEquals(RewardAttemptGuard.Completion.IGNORED, guard.complete(old, placement, true))
        assertFalse(guard.fail(old))
        assertEquals(RewardAttemptGuard.Completion.REWARDED, guard.complete(current, placement, true))
    }

    @Test
    fun duplicateTapsAndSdkCallbacksCannotShowMultipleAds() {
        val guard = RewardAttemptGuard()
        val id = guard.begin(placement)!!
        assertNull(guard.begin(placement))
        assertTrue(guard.markLoading(id, placement))
        assertFalse(guard.markLoading(id, placement))
        assertTrue(guard.markShowing(id, placement))
        assertFalse(guard.markShowing(id, placement))
    }

    @Test
    fun rewardRequiresAMatchingShownPlacement() {
        val guard = RewardAttemptGuard()
        val id = guard.begin(placement)!!
        assertEquals(RewardAttemptGuard.Completion.IGNORED, guard.complete(id, placement, true))
        guard.markLoading(id, placement)
        guard.markShowing(id, placement)
        assertEquals(RewardAttemptGuard.Completion.IGNORED, guard.complete(id, "unrelated", true))
        assertEquals(RewardAttemptGuard.Completion.IGNORED, guard.complete(id, null, true))
        assertEquals(RewardAttemptGuard.Completion.REWARDED, guard.complete(id, placement, true))
    }
}
