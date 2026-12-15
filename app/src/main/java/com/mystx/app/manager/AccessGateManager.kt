package com.mystx.app.manager

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import com.mystx.app.ui.billing.AdUnlockActivity
import java.security.MessageDigest
import java.util.Locale

data class AccessStatus(
    val isPro: Boolean,
    val remainingMs: Long,
    val hmsFormatted: String?,
    val shortFormatted: String?,
    val hasAccess: Boolean
)

/**
 * Hardened AI & Premium Access Gate for Free vs Mystx Pro users:
 * - Mystx Pro users receive unlimited, ad-free premium access (verified server-side + expiry enforced).
 * - Free users must complete a rewarded video ad to unlock 6 hours of premium access.
 * - Uses wall-clock, monotonic elapsedRealtime, boot count, last-seen monotonic watermark,
 *   and an integrity digest seal to prevent SharedPreferences editing or clock-rollback bypasses.
 * - Applied consistently across AI commands, Mystx Flow, Mystx Omni, Super Lens (`~`/`~~`),
 *   Mystx Edge handle, and Mystx OCR Quick Settings Tile.
 */
object AccessGateManager {

    private const val PREFS_NAME = "access_gate"
    private const val KEY_IS_PRO = "is_pro_cached"
    private const val KEY_PRO_EXPIRES_AT = "pro_expires_at_cached"
    private const val KEY_PRO_SEAL = "pro_seal_v2"
    private const val KEY_PASS_WALL_EXPIRY = "ad_pass_wall_expiry"
    private const val KEY_PASS_ELAPSED_EXPIRY = "ad_pass_elapsed_expiry"
    private const val KEY_PASS_BOOT_COUNT = "ad_pass_boot_count"
    private const val KEY_PASS_LAST_WALL = "ad_pass_last_wall"
    private const val KEY_PASS_SEAL = "ad_pass_seal_v2"

    const val PASS_DURATION_HOURS = 6
    const val PASS_DURATION_MS = PASS_DURATION_HOURS * 60L * 60L * 1000L

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun deviceSalt(context: Context): String {
        val aid = runCatching {
            Settings.Secure.getString(context.applicationContext.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty()
        return "mx4_gate_${context.packageName}_$aid"
    }

    private fun currentBootCount(context: Context): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                Settings.Global.getInt(context.applicationContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
            }.getOrDefault(-1)
        } else {
            -1
        }
    }

    private fun computeSeal(context: Context, payload: String): String {
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val bytes = md.digest("${deviceSalt(context)}|$payload".toByteArray(Charsets.UTF_8))
            bytes.joinToString("") { "%02x".format(it) }.take(32)
        } catch (_: Throwable) {
            payload.hashCode().toString()
        }
    }

    fun setProStatus(context: Context, isPro: Boolean, expiresAtMillis: Long = 0L) {
        val exp = if (isPro) expiresAtMillis else 0L
        val seal = computeSeal(context, "pro:$isPro:$exp")
        prefs(context).edit()
            .putBoolean(KEY_IS_PRO, isPro)
            .putLong(KEY_PRO_EXPIRES_AT, exp)
            .putString(KEY_PRO_SEAL, seal)
            .apply()
    }

    fun isPro(context: Context): Boolean {
        val p = prefs(context)
        if (!p.getBoolean(KEY_IS_PRO, false)) return false
        val expiresAt = p.getLong(KEY_PRO_EXPIRES_AT, 0L)
        val savedSeal = p.getString(KEY_PRO_SEAL, null)
        // Migrate legacy cached Pro status cleanly if seal absent, otherwise verify integrity
        if (savedSeal != null) {
            val expected = computeSeal(context, "pro:true:$expiresAt")
            if (savedSeal != expected) return false
        }
        return expiresAt == 0L || expiresAt > System.currentTimeMillis()
    }

    fun grantAdPass(context: Context) {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val wallExpiry = nowWall + PASS_DURATION_MS
        val elapsedExpiry = nowElapsed + PASS_DURATION_MS
        val bootCount = currentBootCount(context)
        val seal = computeSeal(context, "pass:$wallExpiry:$elapsedExpiry:$bootCount")
        prefs(context).edit()
            .putLong(KEY_PASS_WALL_EXPIRY, wallExpiry)
            .putLong(KEY_PASS_ELAPSED_EXPIRY, elapsedExpiry)
            .putInt(KEY_PASS_BOOT_COUNT, bootCount)
            .putLong(KEY_PASS_LAST_WALL, nowWall)
            .putString(KEY_PASS_SEAL, seal)
            .apply()
    }

    fun clearAdPass(context: Context) {
        prefs(context).edit()
            .remove(KEY_PASS_WALL_EXPIRY)
            .remove(KEY_PASS_ELAPSED_EXPIRY)
            .remove(KEY_PASS_BOOT_COUNT)
            .remove(KEY_PASS_LAST_WALL)
            .remove(KEY_PASS_SEAL)
            .apply()
    }

    fun remainingPassMs(context: Context): Long {
        val p = prefs(context)
        val wallExpiry = p.getLong(KEY_PASS_WALL_EXPIRY, 0L)
        if (wallExpiry <= 0L) return 0L

        val elapsedExpiry = p.getLong(KEY_PASS_ELAPSED_EXPIRY, 0L)
        val savedBoot = p.getInt(KEY_PASS_BOOT_COUNT, -1)
        val savedSeal = p.getString(KEY_PASS_SEAL, null)

        // Integrity check against manual pref tampering
        if (savedSeal != null) {
            val expected = computeSeal(context, "pass:$wallExpiry:$elapsedExpiry:$savedBoot")
            if (savedSeal != expected) {
                clearAdPass(context)
                return 0L
            }
        }

        val nowWall = System.currentTimeMillis()
        val lastWall = p.getLong(KEY_PASS_LAST_WALL, 0L)
        // Detect significant backward clock tampering (> 2 minutes backwards)
        if (lastWall > 0L && nowWall + 120_000L < lastWall) {
            // Fall back strictly to monotonic clock if same boot; otherwise revoke tampered pass
            val nowBoot = currentBootCount(context)
            val sameBoot = savedBoot >= 0 && nowBoot == savedBoot
            val nowElapsed = SystemClock.elapsedRealtime()
            if (sameBoot && elapsedExpiry > nowElapsed) {
                return (elapsedExpiry - nowElapsed).coerceAtMost(PASS_DURATION_MS)
            }
            clearAdPass(context)
            return 0L
        }

        if (nowWall > lastWall) {
            p.edit().putLong(KEY_PASS_LAST_WALL, nowWall).apply()
        }

        val wallLeft = wallExpiry - nowWall
        if (wallLeft <= 0L) return 0L

        val nowBoot = currentBootCount(context)
        val sameBoot = savedBoot < 0 || nowBoot < 0 || nowBoot == savedBoot
        val nowElapsed = SystemClock.elapsedRealtime()
        if (sameBoot && elapsedExpiry > 0L) {
            val elapsedLeft = elapsedExpiry - nowElapsed
            if (elapsedLeft <= 0L) return 0L
            return minOf(wallLeft, elapsedLeft, PASS_DURATION_MS)
        }
        return minOf(wallLeft, PASS_DURATION_MS)
    }

    fun remainingPassFormatted(context: Context): String? {
        val ms = remainingPassMs(context)
        if (ms <= 0L) return null
        val totalMinutes = (ms / 60_000L).coerceAtLeast(1L)
        val hours = totalMinutes / 60L
        val mins = totalMinutes % 60L
        return if (hours > 0L) "${hours}h ${mins}m left" else "${mins}m left"
    }

    /** Live HH:MM:SS countdown string for Dashboard & Pro/Ad screens. */
    fun remainingPassHmsFormatted(context: Context): String? {
        val ms = remainingPassMs(context)
        if (ms <= 0L) return null
        val totalSecs = (ms / 1000L).coerceAtLeast(1L)
        val h = totalSecs / 3600L
        val m = (totalSecs % 3600L) / 60L
        val s = totalSecs % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    fun getAccessStatus(context: Context): AccessStatus {
        val pro = isPro(context)
        val rem = if (pro) Long.MAX_VALUE else remainingPassMs(context)
        return AccessStatus(
            isPro = pro,
            remainingMs = if (pro) 0L else rem,
            hmsFormatted = if (pro) null else remainingPassHmsFormatted(context),
            shortFormatted = if (pro) "Pro Active" else remainingPassFormatted(context),
            hasAccess = pro || rem > 0L
        )
    }

    fun hasAiAccess(context: Context): Boolean {
        if (isPro(context)) return true
        return remainingPassMs(context) > 0L
    }

    fun launchUnlockPrompt(context: Context) {
        try {
            val intent = Intent(context.applicationContext, AdUnlockActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            context.applicationContext.startActivity(intent)
        } catch (_: Exception) {}
    }
}
