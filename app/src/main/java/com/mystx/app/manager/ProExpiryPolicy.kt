package com.mystx.app.manager

import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Keep legacy blank expiries compatible without treating malformed timed records as lifetime Pro. */
internal object ProExpiryPolicy {
    private val timestampShape = Regex("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?(?:Z|[+-]\\d{2}:\\d{2})")
    private val fractionalSeconds = Regex("\\.(\\d{1,9})(?=Z$|[+-]\\d{2}:\\d{2}$)")
    private val patterns = listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
        "yyyy-MM-dd'T'HH:mm:ssZ"
    )
    private val httpDateShape = Regex("[A-Z][a-z]{2}, \\d{2} [A-Z][a-z]{2} \\d{4} \\d{2}:\\d{2}:\\d{2} GMT")

    /** A Date header is used only with a fresh successful HTTPS profile response. */
    fun parseHttpDateMillis(raw: String?): Long {
        if (raw == null || !httpDateShape.matches(raw)) return 0L
        val parser = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone("GMT")
        }
        val position = ParsePosition(0)
        val parsed = try { parser.parse(raw, position) } catch (_: RuntimeException) { null }
        return if (parsed != null && position.index == raw.length) parsed.time else 0L
    }

    /** A server refresh can repair a sealed lease, but cannot extend its real expiry. */
    fun verifiedRemainingMs(expiryMs: Long, serverNowMs: Long, localNowMs: Long): Long {
        if (expiryMs <= 0L || serverNowMs <= 0L || localNowMs <= 0L) return 0L
        return minOf(expiryMs - serverNowMs, expiryMs - localNowMs).coerceAtLeast(0L)
    }

    fun parseMillis(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        if (!timestampShape.matches(raw.trim())) return 0L
        // Supabase may return microseconds. SimpleDateFormat only accepts milliseconds;
        // normalize precision without leniently carrying extra digits into later seconds.
        val precise = fractionalSeconds.replace(raw.trim()) { match ->
            "." + match.groupValues[1].padEnd(3, '0').take(3)
        }
        // Normalize ISO offsets to the long-supported RFC 822 Z pattern for API 23.
        // The strict shape check above prevents accepting arbitrary suffixes here.
        val value = if (precise.endsWith('Z')) {
            precise.dropLast(1) + "+0000"
        } else {
            precise.dropLast(6) + precise.takeLast(6).replace(":", "")
        }
        for (pattern in patterns) {
            val parser = SimpleDateFormat(pattern, Locale.US).apply {
                isLenient = false
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val position = ParsePosition(0)
            val parsed = try { parser.parse(value, position) } catch (_: RuntimeException) { null }
            if (parsed != null && position.index == value.length) return parsed.time
        }
        return 0L
    }

    fun isExpired(raw: String?, nowMs: Long): Boolean {
        if (raw.isNullOrBlank()) return false
        val expiry = parseMillis(raw)
        return expiry <= 0L || expiry <= nowMs
    }

    fun hasValidPaidRecord(paid: Boolean, raw: String?): Boolean =
        paid && (raw.isNullOrBlank() || parseMillis(raw) > 0L)

    fun isActive(paid: Boolean, raw: String?, nowMs: Long): Boolean =
        paid && !isExpired(raw, nowMs)
}
