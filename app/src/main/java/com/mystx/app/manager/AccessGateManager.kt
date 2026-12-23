package com.mystx.app.manager

import androidx.core.content.edit
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import com.mystx.app.ui.billing.AdUnlockActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Local feature access: active Pro, or a completed rewarded-ad pass.
 * Hosted AI allowance/payment verification remain server responsibilities; a pass is not cloud quota.
 * These local clock checks are not a server-signed lease or server-to-server ad verification.
 */
object AccessGateManager {
    private const val PREFS_NAME = "access_gate"
    private const val KEY_IS_PRO = "is_pro_cached"
    private const val KEY_PRO_EXPIRES_AT = "pro_expires_at_cached"
    private const val KEY_PASS_WALL_EXPIRY = "ad_pass_wall_expiry"
    private const val KEY_PASS_ELAPSED_EXPIRY = "ad_pass_elapsed_expiry"
    private const val PASS_PREFIX = "ad_pass_time_"
    private const val PRO_PREFIX = "pro_time_"
    private const val KEY_PRO_LEASE_EXPIRY = "pro_time_expiry"
    private const val KEY_PRO_VERIFY = "pro_time_verify"

    const val PASS_DURATION_HOURS = 6
    const val PASS_DURATION_MS = PASS_DURATION_HOURS * 60L * 60L * 1000L

    private val revision = MutableStateFlow(0L)
    /** Changes, not clock ticks. Screens can calculate a foreground countdown from one snapshot. */
    val changes = revision.asStateFlow()

    data class AccessStatus(
        val isPro: Boolean = false,
        val remainingPassMs: Long = 0L,
        val requiresProVerification: Boolean = false
    ) {
        val hasAccess: Boolean get() = isPro || remainingPassMs > 0L
    }

    class AccessSnapshot internal constructor(
        private val legacyPro: Boolean,
        private val proLease: TimedAccessLease?,
        private val passLease: TimedAccessLease?,
        private val bootCount: Int?,
        private val proVerificationRequired: Boolean
    ) {
        val hasCountdown: Boolean get() =
            (proLease?.remainingAtAnchorMs ?: 0L) > 0L || (passLease?.remainingAtAnchorMs ?: 0L) > 0L

        /** Pure countdown arithmetic: no preferences, network, or system-settings reads per tick. */
        fun statusNow(): AccessStatus {
            val now = AccessTimeReading(System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount)
            val proDecision = proLease?.let { AccessTimePolicy.evaluate(it, now) }
            return AccessStatus(
                isPro = legacyPro || (proDecision?.remainingMs ?: 0L) > 0L,
                remainingPassMs = passLease?.let { AccessTimePolicy.evaluate(it, now).remainingMs } ?: 0L,
                requiresProVerification = proVerificationRequired ||
                    (proDecision?.clockDiscontinuity == true && proDecision.remainingMs == 0L)
            )
        }

        fun needsExpiryCheckpoint(status: AccessStatus): Boolean =
            (proLease != null && proLease.remainingAtAnchorMs > 0L && !status.isPro) ||
                (passLease != null && passLease.remainingAtAnchorMs > 0L && status.remainingPassMs == 0L)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun readTime(context: Context): AccessTimeReading {
        val bootCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }
            catch (_: Exception) { -1 }
        } else -1
        return AccessTimeReading(
            System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount.takeIf { it >= 0 }
        )
    }

    private fun readLease(p: SharedPreferences, prefix: String, wallExpiryMs: Long): TimedAccessLease? {
        if (!p.getBoolean(prefix + "v2", false)) return null
        return TimedAccessLease(
            wallExpiryMs,
            p.getLong(prefix + "remaining", 0L),
            AccessTimeReading(
                p.getLong(prefix + "wall", 0L),
                p.getLong(prefix + "elapsed", -1L),
                p.getInt(prefix + "boot", -1).takeIf { it >= 0 }
            )
        )
    }

    private fun SharedPreferences.Editor.putLease(prefix: String, lease: TimedAccessLease): SharedPreferences.Editor =
        putBoolean(prefix + "v2", true)
            .putLong(prefix + "remaining", lease.remainingAtAnchorMs)
            .putLong(prefix + "wall", lease.anchor.wallMs)
            .putLong(prefix + "elapsed", lease.anchor.elapsedMs)
            .putInt(prefix + "boot", lease.anchor.bootCount ?: -1)

    @Synchronized
    fun setProStatus(
        context: Context,
        isPro: Boolean,
        expiresAtMillis: Long = 0L,
        verifiedServerTimeMillis: Long? = null
    ) {
        val p = prefs(context)
        // This optional time comes only from a fresh successful HTTPS profile response.
        // Cached profile refreshes must use the default and cannot clear an elapsed seal.
        val serverNow = verifiedServerTimeMillis?.takeIf { it > 0L }
        val accepted = isPro && expiresAtMillis >= 0L &&
            (serverNow == null || expiresAtMillis == 0L || expiresAtMillis > serverNow)
        val expiry = if (accepted) expiresAtMillis else 0L
        val previousExpiry = p.getLong(KEY_PRO_EXPIRES_AT, 0L)
        val retainedExpiry = p.getLong(KEY_PRO_LEASE_EXPIRY, previousExpiry)
        if (serverNow == null && p.getBoolean(KEY_IS_PRO, false) == accepted &&
            p.getLong(KEY_PRO_EXPIRES_AT, 0L) == expiry &&
            (expiresAtMillis <= 0L ||
                (retainedExpiry == expiresAtMillis && p.getBoolean(PRO_PREFIX + "v2", false)))
        ) {
            // Profile refreshes may return the cached session. The same expiry cannot reset
            // an elapsed budget or revive it after expiry.
            snapshot(context)
            return
        }
        // Checkpoint a timed plan before deactivation. Its last-expiry tombstone remains
        // after sign-out or a cached false status, preventing false→true clock resurrection.
        if (p.getBoolean(KEY_IS_PRO, false) && previousExpiry > 0L) snapshot(context)
        p.edit {
            putBoolean(KEY_IS_PRO, accepted).putLong(KEY_PRO_EXPIRES_AT, expiry)
            val timedExpiry = expiresAtMillis.takeIf { it > 0L } ?: retainedExpiry
            if (timedExpiry > 0L) {
                val now = readTime(context)
                val stored = if (retainedExpiry > 0L) readLease(p, PRO_PREFIX, retainedExpiry) else null
                val decision = stored?.let { AccessTimePolicy.evaluate(it, now) }
                val verifiedRemaining = serverNow?.let {
                    ProExpiryPolicy.verifiedRemainingMs(timedExpiry, it, now.wallMs)
                }
                val lease = if (verifiedRemaining != null && expiresAtMillis == timedExpiry) {
                    TimedAccessLease(timedExpiry, verifiedRemaining, now)
                } else if (decision != null) {
                    // A different cached expiry also cannot replenish the old budget. A fresh
                    // verified profile will apply a genuine renewal, including a later expiry.
                    if (retainedExpiry == timedExpiry) decision.checkpoint else TimedAccessLease(
                        timedExpiry,
                        minOf(decision.remainingMs, (timedExpiry - now.wallMs).coerceAtLeast(0L)),
                        now
                    )
                } else AccessTimePolicy.start(timedExpiry, now, Long.MAX_VALUE)
                val verificationRequired = if (serverNow != null && expiresAtMillis == timedExpiry) {
                    // If the local clock is already beyond a server-active plan, ask the user
                    // to correct it and refresh again instead of treating the account as free.
                    accepted && verifiedRemaining == 0L
                } else {
                    (stored != null && p.getBoolean(KEY_PRO_VERIFY, false)) ||
                        (decision?.clockDiscontinuity == true && decision.remainingMs == 0L) ||
                        (accepted && retainedExpiry != timedExpiry && lease.remainingAtAnchorMs == 0L &&
                            timedExpiry > now.wallMs)
                }
                putLease(PRO_PREFIX, lease)
                    .putLong(KEY_PRO_LEASE_EXPIRY, timedExpiry)
                    .putBoolean(KEY_PRO_VERIFY, verificationRequired)
            }
            // A paid record with a genuinely blank paid_until keeps its historical no-expiry
            // meaning. A malformed nonblank value is rejected by the profile predicate.
        }
        revision.value += 1L
    }

    @Synchronized
    fun grantAdPass(context: Context) {
        val now = readTime(context)
        val expiry = now.wallMs + PASS_DURATION_MS
        val lease = AccessTimePolicy.start(expiry, now, PASS_DURATION_MS)
        prefs(context).edit {
                putLong(KEY_PASS_WALL_EXPIRY, expiry)
                .putLong(KEY_PASS_ELAPSED_EXPIRY, now.elapsedMs + PASS_DURATION_MS)
                .putLease(PASS_PREFIX, lease)
            }
        revision.value += 1L
    }

    @Synchronized
    fun snapshot(context: Context): AccessSnapshot {
        val p = prefs(context)
        val now = readTime(context)
        val editor = p.edit()
        var dirty = false
        var expired = false
        var proVerificationRequired = false

        val paid = p.getBoolean(KEY_IS_PRO, false)
        val proExpiry = p.getLong(KEY_PRO_EXPIRES_AT, 0L)
        val pro = if (paid && proExpiry > 0L) {
            val stored = if (p.getLong(KEY_PRO_LEASE_EXPIRY, proExpiry) == proExpiry) {
                readLease(p, PRO_PREFIX, proExpiry)
            } else null
            val original = stored ?: AccessTimePolicy.start(proExpiry, now, Long.MAX_VALUE)
            val decision = AccessTimePolicy.evaluate(original, now)
            proVerificationRequired = p.getBoolean(KEY_PRO_VERIFY, false) ||
                (decision.clockDiscontinuity && decision.remainingMs == 0L)
            if (stored != decision.checkpoint || !p.contains(KEY_PRO_LEASE_EXPIRY) ||
                p.getBoolean(KEY_PRO_VERIFY, false) != proVerificationRequired
            ) {
                editor.putLease(PRO_PREFIX, decision.checkpoint)
                    .putLong(KEY_PRO_LEASE_EXPIRY, proExpiry)
                    .putBoolean(KEY_PRO_VERIFY, proVerificationRequired)
                dirty = true
            }
            if (original.remainingAtAnchorMs > 0L && decision.remainingMs == 0L) expired = true
            decision.checkpoint
        } else null

        val passExpiry = p.getLong(KEY_PASS_WALL_EXPIRY, 0L)
        val pass = if (passExpiry > 0L) {
            val stored = readLease(p, PASS_PREFIX, passExpiry)
            val original = stored ?: AccessTimePolicy.migrateLegacyPass(
                passExpiry, p.getLong(KEY_PASS_ELAPSED_EXPIRY, 0L), now, PASS_DURATION_MS
            )
            val decision = AccessTimePolicy.evaluate(original, now)
            if (stored != decision.checkpoint) {
                editor.putLease(PASS_PREFIX, decision.checkpoint)
                // Keep the old fields consistent for code/data compatibility, but never
                // reconstruct a full-duration pass from them once v2 has been written.
                editor.putLong(KEY_PASS_ELAPSED_EXPIRY, now.elapsedMs + decision.remainingMs)
                dirty = true
            }
            if (original.remainingAtAnchorMs > 0L && decision.remainingMs == 0L) expired = true
            decision.checkpoint
        } else null

        if (dirty) editor.apply()
        if (expired) revision.value += 1L
        return AccessSnapshot(paid && proExpiry == 0L, pro, pass, now.bootCount, proVerificationRequired)
    }

    fun isPro(context: Context): Boolean = snapshot(context).statusNow().isPro

    fun remainingPassMs(context: Context): Long = snapshot(context).statusNow().remainingPassMs

    fun formatRemainingPass(remainingMs: Long): String? {
        if (remainingMs <= 0L) return null
        val seconds = (remainingMs.coerceAtMost(PASS_DURATION_MS) + 999L) / 1_000L
        return String.format(Locale.getDefault(), "%dh %02dm %02ds left", seconds / 3600L, seconds / 60L % 60L, seconds % 60L)
    }

    fun remainingPassFormatted(context: Context): String? = formatRemainingPass(remainingPassMs(context))

    fun hasAiAccess(context: Context): Boolean = snapshot(context).statusNow().hasAccess

    fun accessRequiredMessage(context: Context): String =
        if (snapshot(context).statusNow().requiresProVerification) {
            "Device time changed. Check automatic date and time, then verify your Pro subscription online in Mystx."
        } else {
            "Watch a short video to unlock 6 hours of AI (or Go Pro)."
        }

    fun launchUnlockPrompt(context: Context) {
        val status = snapshot(context).statusNow()
        if (status.isPro) return
        if (status.requiresProVerification) {
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(
                    context.applicationContext,
                    "Device time changed. Check automatic date and time, then verify your Pro subscription online in Mystx.",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }
        try {
            val intent = Intent(context.applicationContext, AdUnlockActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            context.applicationContext.startActivity(intent)
        } catch (_: Exception) {
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(
                    context.applicationContext,
                    "Could not open the unlock screen. Open Mystx to continue.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
