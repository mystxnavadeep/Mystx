package com.mystx.app.manager

import android.app.Application
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class AccessGateManagerTest {
    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("access_gate", 0).edit().clear().commit()
    }

    @Test
    fun existingNoExpiryProSurvivesAndSignOutRevokesIt() {
        AccessGateManager.setProStatus(context, true)
        assertTrue(AccessGateManager.isPro(context))
        AccessGateManager.setProStatus(context, false)
        assertFalse(AccessGateManager.isPro(context))
    }

    @Test
    fun unchangedCachedProProfileDoesNotRenewAnExpiredBudget() {
        val expiry = System.currentTimeMillis() + 60_000L
        AccessGateManager.setProStatus(context, true, expiry)
        context.getSharedPreferences("access_gate", 0).edit()
            .putLong("pro_time_remaining", 0L).commit()
        AccessGateManager.setProStatus(context, true, expiry)
        assertFalse(AccessGateManager.isPro(context))
    }

    @Test
    fun signOutAndCachedSignInCannotResurrectTheSameExpiredPlan() {
        val expiry = System.currentTimeMillis() + 60_000L
        AccessGateManager.setProStatus(context, true, expiry)
        context.getSharedPreferences("access_gate", 0).edit()
            .putLong("pro_time_remaining", 0L).commit()
        AccessGateManager.setProStatus(context, false)
        AccessGateManager.setProStatus(context, true, expiry)
        assertFalse(AccessGateManager.isPro(context))
    }

    @Test
    fun cachedLaterExpiryCannotResetASealedBudget() {
        val expiry = System.currentTimeMillis() + 60_000L
        AccessGateManager.setProStatus(context, true, expiry)
        context.getSharedPreferences("access_gate", 0).edit()
            .putLong("pro_time_remaining", 0L).commit()
        AccessGateManager.setProStatus(context, true, expiry + 60_000L)
        val state = AccessGateManager.snapshot(context).statusNow()
        assertFalse(state.isPro)
        assertTrue(state.requiresProVerification)
    }

    @Test
    fun freshVerifiedProfileCanRecoverSameExpiryAfterClockCorrection() {
        val now = System.currentTimeMillis()
        val expiry = now + 60_000L
        AccessGateManager.setProStatus(context, true, expiry)
        context.getSharedPreferences("access_gate", 0).edit()
            .putLong("pro_time_remaining", 0L)
            .putBoolean("pro_time_verify", true).commit()
        assertTrue(AccessGateManager.snapshot(context).statusNow().requiresProVerification)
        AccessGateManager.setProStatus(context, true, expiry, verifiedServerTimeMillis = now)
        val state = AccessGateManager.snapshot(context).statusNow()
        assertTrue(state.isPro)
        assertFalse(state.requiresProVerification)
    }

    @Test
    fun observableProClockRollbackRequiresVerificationInsteadOfAnAd() {
        val now = System.currentTimeMillis()
        AccessGateManager.setProStatus(context, true, now + 120_000L)
        context.getSharedPreferences("access_gate", 0).edit()
            .putLong("pro_time_wall", now + 60_000L).commit()
        val state = AccessGateManager.snapshot(context).statusNow()
        assertFalse(state.isPro)
        assertTrue(state.requiresProVerification)
        assertTrue(AccessGateManager.accessRequiredMessage(context).contains("verify"))
    }

    @Test
    fun freshVerifiedRenewalCanApplyALaterExpiry() {
        val now = System.currentTimeMillis()
        val expiry = now + 60_000L
        AccessGateManager.setProStatus(context, true, expiry)
        context.getSharedPreferences("access_gate", 0).edit()
            .putLong("pro_time_remaining", 0L).commit()
        AccessGateManager.setProStatus(context, true, expiry + 60_000L, verifiedServerTimeMillis = now)
        assertTrue(AccessGateManager.isPro(context))
    }

    @Test
    fun serverExpiredPlanCannotBeRestoredByCachedDeviceTime() {
        val now = System.currentTimeMillis()
        val expiry = now + 60_000L
        AccessGateManager.setProStatus(context, true, expiry, verifiedServerTimeMillis = expiry)
        AccessGateManager.setProStatus(context, true, expiry)
        assertFalse(AccessGateManager.isPro(context))
    }

    @Test
    fun readingLegacyPassKeepsItsOriginalRemainingDuration() {
        val remaining = 2L * 60L * 60L * 1000L
        context.getSharedPreferences("access_gate", 0).edit()
            .putLong("ad_pass_wall_expiry", System.currentTimeMillis() + remaining)
            .putLong("ad_pass_elapsed_expiry", SystemClock.elapsedRealtime() + remaining)
            .commit()
        val actual = AccessGateManager.remainingPassMs(context)
        assertTrue(actual in (remaining - 5_000L)..remaining)
        assertTrue(actual < AccessGateManager.PASS_DURATION_MS)
    }
}
