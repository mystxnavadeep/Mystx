package com.mystx.app.service

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** Conservative, offline link cleaning. Preserve encoding, fragments and signed links. */
internal object SmartLinkCleaner {
    private val trackers = setOf("fbclid", "gclid", "dclid", "msclkid", "igshid")
    private val signatures = setOf("signature", "sig", "token", "access_token", "key", "auth", "expires")
    fun clean(value: String): String? {
        val trimmed = value.trim()
        if (trimmed.length > 2048) return null
        return try {
            val uri = URI(trimmed)
            if (uri.scheme?.lowercase(Locale.ROOT) !in listOf("https", "http") ||
                uri.host.isNullOrBlank() || uri.rawUserInfo != null) return null
            val query = uri.rawQuery ?: return trimmed
            val parts = query.split('&')
            val keys = parts.map { URLDecoder.decode(it.substringBefore('='), "UTF-8").lowercase(Locale.ROOT) }
            if (keys.any { it in signatures || it.startsWith("x-amz-") || it.startsWith("x-goog-") }) return trimmed
            val kept = parts.filterIndexed { i, _ -> !keys[i].startsWith("utm_") && keys[i] !in trackers }
            if (kept.size == parts.size) return trimmed
            uri.scheme + "://" + uri.rawAuthority + uri.rawPath +
                (if (kept.isNotEmpty()) "?" + kept.joinToString("&") else "") +
                (uri.rawFragment?.let { "#" + it } ?: "")
        } catch (_: Exception) { null }
    }
}
