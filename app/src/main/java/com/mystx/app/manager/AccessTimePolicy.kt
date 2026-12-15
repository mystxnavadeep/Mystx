package com.mystx.app.manager

/** A clock reading is kept with the lease, so elapsed time is never compared across known boots. */
internal data class AccessTimeReading(
    val wallMs: Long,
    val elapsedMs: Long,
    val bootCount: Int? = null
)

internal data class TimedAccessLease(
    val wallExpiryMs: Long,
    val remainingAtAnchorMs: Long,
    val anchor: AccessTimeReading
)

internal data class AccessTimeDecision(
    val remainingMs: Long,
    val checkpoint: TimedAccessLease,
    val clockRollback: Boolean = false,
    val clockDiscontinuity: Boolean = clockRollback
)

/**
 * Pure, bounded local-time policy. This is not proof of an ad or a server-issued entitlement.
 * A reboot can only retain the smaller of the stored budget and the original wall expiry.
 * A trusted server clock/receipt is required to prove time spent while a device was powered off.
 */
internal object AccessTimePolicy {
    // Permit small clock corrections; a large rollback never renews a rewarded pass.
    const val CLOCK_TOLERANCE_MS = 2_000L

    fun start(wallExpiryMs: Long, now: AccessTimeReading, maxDurationMs: Long): TimedAccessLease =
        TimedAccessLease(
            wallExpiryMs = wallExpiryMs,
            remainingAtAnchorMs = (wallExpiryMs - now.wallMs).coerceIn(0L, maxDurationMs),
            anchor = now
        )

    fun evaluate(
        lease: TimedAccessLease,
        now: AccessTimeReading
    ): AccessTimeDecision {
        fun stopped(rollback: Boolean = false, discontinuity: Boolean = rollback) = AccessTimeDecision(
            0L,
            lease.copy(remainingAtAnchorMs = 0L, anchor = now),
            clockRollback = rollback,
            clockDiscontinuity = discontinuity
        )

        if (lease.remainingAtAnchorMs <= 0L) return AccessTimeDecision(0L, lease)
        if (lease.wallExpiryMs <= 0L ||
            lease.anchor.wallMs <= 0L || lease.anchor.elapsedMs < 0L ||
            now.wallMs <= 0L || now.elapsedMs < 0L
        ) return stopped()

        val wallDelta = now.wallMs - lease.anchor.wallMs
        val elapsedDelta = now.elapsedMs - lease.anchor.elapsedMs
        val knownBoots = now.bootCount != null && lease.anchor.bootCount != null
        val rebooted = if (knownBoots) {
            now.bootCount != lease.anchor.bootCount
        } else {
            // API 23 has no BOOT_COUNT. A lower uptime or a newer wall/uptime origin is
            // evidence of reboot (or a forward clock adjustment, which cannot add budget).
            elapsedDelta < 0L || wallDelta - elapsedDelta > CLOCK_TOLERANCE_MS
        }

        val remaining: Long
        val rollback: Boolean
        if (!rebooted) {
            if (elapsedDelta < 0L) return stopped(rollback = true)
            val elapsedLeft = lease.remainingAtAnchorMs - elapsedDelta
            // Never fall back to wall time after the monotonic budget has expired.
            if (elapsedLeft <= 0L) return stopped()
            rollback = wallDelta + CLOCK_TOLERANCE_MS < elapsedDelta
            if (rollback) return stopped(rollback = true)
            remaining = minOf(elapsedLeft, lease.wallExpiryMs - now.wallMs)
        } else {
            rollback = wallDelta < -CLOCK_TOLERANCE_MS
            if (rollback) return stopped(rollback = true)
            remaining = minOf(
                lease.remainingAtAnchorMs - wallDelta.coerceAtLeast(0L),
                lease.wallExpiryMs - now.wallMs
            )
        }
        if (remaining <= 0L) return stopped(
            rollback,
            // A known same-boot forward clock jump can falsely cross a paid expiry too.
            // Reboot wall time still consumes the bounded budget normally.
            discontinuity = rollback || (!rebooted && wallDelta - elapsedDelta > CLOCK_TOLERANCE_MS)
        )

        return AccessTimeDecision(
            remainingMs = remaining.coerceAtMost(lease.remainingAtAnchorMs),
            checkpoint = lease.copy(
                remainingAtAnchorMs = remaining.coerceAtMost(lease.remainingAtAnchorMs),
                anchor = now
            ),
            clockRollback = rollback
        )
    }

    /** Preserve the original legacy expiry; migration never grants a fresh duration. */
    fun migrateLegacyPass(
        wallExpiryMs: Long,
        elapsedExpiryMs: Long,
        now: AccessTimeReading,
        durationMs: Long
    ): TimedAccessLease {
        var left = wallExpiryMs - now.wallMs
        val issuedWall = wallExpiryMs - durationMs
        if (left <= 0L || left > durationMs || now.wallMs < issuedWall) left = 0L

        if (left > 0L && elapsedExpiryMs >= durationMs) {
            val issuedElapsed = elapsedExpiryMs - durationMs
            val elapsedAge = now.elapsedMs - issuedElapsed
            val wallAge = now.wallMs - issuedWall
            if (elapsedAge >= 0L) {
                val shift = wallAge - elapsedAge
                when {
                    shift < -CLOCK_TOLERANCE_MS -> left = 0L
                    shift <= CLOCK_TOLERANCE_MS ->
                        left = minOf(left, (elapsedExpiryMs - now.elapsedMs).coerceAtLeast(0L))
                    // A newer boot/forward wall adjustment preserves only the original wall remainder.
                }
            }
        }
        return TimedAccessLease(wallExpiryMs, left.coerceIn(0L, durationMs), now)
    }
}
