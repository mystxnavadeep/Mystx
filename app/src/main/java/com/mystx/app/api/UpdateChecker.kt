package com.mystx.app.api

import com.mystx.app.BuildConfig
import com.mystx.app.manager.UpdatePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object UpdateChecker {
    private const val MAX_RESPONSE_CHARS = 256 * 1024
    private const val REPO = "mystxnavadeep/Mystx-Releases"
    internal const val LATEST_API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val RELEASES = "https://github.com/$REPO/releases"
    internal const val LATEST_PAGE = "$RELEASES/latest"
    internal const val LATEST_APK = "$LATEST_PAGE/download/Mystx-latest.apk"

    internal fun isReleasePage(url: String, tag: String): Boolean =
        tag.matches(Regex("v?[0-9]+[.][0-9]+([.][0-9]+)?")) && url == "$RELEASES/tag/$tag"

    private val SEMVER_REGEX = Regex("^v?(\\d+)\\.(\\d+)(?:\\.(\\d+))?")

    // Pin the download to the version whose notes the user reviewed. Never take an
    // arbitrary download link from the body or follow a moving "latest" alias.
    internal fun optionalPolicy(json: JSONObject, currentVersionName: String): UpdatePolicy? {
        val tag = json.optString("tag_name")
        if (!isReleasePage(json.optString("html_url"), tag) ||
            !isNewerVersion(tag.removePrefix("v"), currentVersionName.removePrefix("v"))) return null
        val assets = json.optJSONArray("assets") ?: return null
        val apk = "$RELEASES/download/$tag/Mystx-$tag.apk"
        if ((0 until assets.length()).none {
                assets.optJSONObject(it)?.optString("browser_download_url") == apk
            }) return null
        return UpdatePolicy(
            minVersionCode = 0,
            latestVersionName = tag,
            apkUrl = apk,
            changelog = json.optString("body", ""),
            forceUpdate = false,
        )
    }

    suspend fun checkForUpdates(currentVersionName: String): UpdatePolicy? {
        if (!BuildConfig.ENABLE_UPDATER) return null
        return withContext(Dispatchers.IO) {
            var connection: HttpURLConnection? = null
            try {
                val url = URL(LATEST_API)
                connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "Mystx-App")
                    setRequestProperty("Accept", "application/vnd.github+json")
                    connectTimeout = 5000
                    readTimeout = 5000
                }

                if (connection.responseCode == 200) {
                    val responseBody = connection.inputStream.bufferedReader().use { reader ->
                        val sb = StringBuilder()
                        val buf = CharArray(8192)
                        var n: Int
                        while (reader.read(buf).also { n = it } != -1) {
                            if (sb.length + n > MAX_RESPONSE_CHARS) return@withContext null
                            sb.append(buf, 0, n)
                        }
                        sb.toString()
                    }

                    return@withContext optionalPolicy(JSONObject(responseBody), currentVersionName)
                }
            } catch (_: Exception) {
                // ignore network errors
            } finally {
                connection?.disconnect()
            }
            null
        }
    }

    private fun parseVersion(version: String): Triple<Int, Int, Int>? {
        val match = SEMVER_REGEX.find(version.trim()) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        val patch = match.groupValues[3].toIntOrNull() ?: 0
        return Triple(major, minor, patch)
    }

    internal fun isNewerVersion(latest: String, current: String): Boolean {
        val l = parseVersion(latest) ?: return false
        val c = parseVersion(current) ?: return false
        if (l.first != c.first) return l.first > c.first
        if (l.second != c.second) return l.second > c.second
        return l.third > c.third
    }
}
