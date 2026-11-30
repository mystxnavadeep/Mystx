package com.mystx.app.manager

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.mystx.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class UpdatePolicy(
    val minVersionCode: Int,
    val latestVersionName: String,
    val apkUrl: String,
    val changelog: String,
    val forceUpdate: Boolean
) {
    val isUpdateRequired: Boolean
        get() = forceUpdate && minVersionCode > BuildConfig.VERSION_CODE && apkUrl.startsWith("https://")
}

/**
 * Firebase Firestore-controlled Mandatory In-App Updater.
 *
 * Firestore Document Path: `app_config/update` (Project: `mystx-by-navadeep`)
 * Fields:
 *   - `min_version_code` (integer): minimum allowed versionCode (older versions are blocked)
 *   - `latest_version_name` (string): e.g. "2.0.20"
 *   - `apk_url` (string): direct HTTPS download URL to the signed release APK
 *   - `changelog` (string): release notes shown on the mandatory update screen
 *   - `force_update` (boolean): true to enforce mandatory update
 */
object ForceUpdateManager {

    private const val PREFS_NAME = "mystx_force_update"
    private const val DEFAULT_DONATE_UPI = "8106379443@fam"
    private const val FIRESTORE_UPDATE_DOC_URL =
        "https://firestore.googleapis.com/v1/projects/mystx-by-navadeep/databases/(default)/documents/app_config/update"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getDonateUpi(context: Context): String =
        prefs(context).getString("donate_upi", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_DONATE_UPI

    fun getCachedPolicy(context: Context): UpdatePolicy? {
        val p = prefs(context)
        val minCode = p.getInt("min_version_code", 0)
        val url = p.getString("apk_url", "").orEmpty()
        if (minCode <= 0 || url.isBlank()) return null
        return UpdatePolicy(
            minVersionCode = minCode,
            latestVersionName = p.getString("latest_version_name", "Latest").orEmpty(),
            apkUrl = url,
            changelog = p.getString("changelog", "New features and important fixes.").orEmpty(),
            forceUpdate = p.getBoolean("force_update", true)
        )
    }

    fun isUpdateRequiredCached(context: Context): Boolean =
        getCachedPolicy(context)?.isUpdateRequired == true

    suspend fun fetchUpdatePolicy(context: Context): UpdatePolicy? = withContext(Dispatchers.IO) {
        if (!BuildConfig.ENABLE_UPDATER) return@withContext null
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(FIRESTORE_UPDATE_DOC_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
            }
            if (conn.responseCode != 200) return@withContext getCachedPolicy(context)

            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val fields = JSONObject(body).optJSONObject("fields") ?: return@withContext getCachedPolicy(context)

            val minCode = fields.optJSONObject("min_version_code")?.optString("integerValue")?.toIntOrNull() ?: 0
            val latestName = fields.optJSONObject("latest_version_name")?.optString("stringValue").orEmpty().ifBlank { "Latest" }
            val apkUrl = fields.optJSONObject("apk_url")?.optString("stringValue").orEmpty().trim()
            val changelog = fields.optJSONObject("changelog")?.optString("stringValue").orEmpty()
                .ifBlank { "Important improvements and security updates." }
            val force = fields.optJSONObject("force_update")?.optBoolean("booleanValue", true) ?: true
            val donateUpi = fields.optJSONObject("donate_upi")?.optString("stringValue").orEmpty().trim()

            val policy = UpdatePolicy(minCode, latestName, apkUrl, changelog, force)
            prefs(context).edit()
                .putInt("min_version_code", minCode)
                .putString("latest_version_name", latestName)
                .putString("apk_url", apkUrl)
                .putString("changelog", changelog)
                .putBoolean("force_update", force)
                .apply {
                    if (donateUpi.isNotBlank()) putString("donate_upi", donateUpi)
                }
                .apply()

            policy
        } catch (_: Exception) {
            getCachedPolicy(context)
        } finally {
            conn?.disconnect()
        }
    }

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else true
    }

    fun openInstallUnknownAppsSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    android.net.Uri.parse("package:${context.packageName}")
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                context.startActivity(intent)
            } catch (_: Exception) {
            }
        }
    }

    suspend fun downloadApk(
        context: Context,
        apkUrl: String,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val destFile = File(updatesDir, "mystx_update.apk")
            if (destFile.exists()) destFile.delete()

            conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 30_000
            }
            if (conn.responseCode !in 200..299) {
                return@withContext Result.failure(IllegalStateException("Download failed (HTTP ${conn.responseCode})"))
            }

            val totalBytes = conn.contentLengthLong
            var downloaded = 0L
            var lastPct = -1
            val buffer = ByteArray(16 * 1024)

            conn.inputStream.use { input ->
                destFile.outputStream().use { output ->
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        downloaded += read
                        val pct = if (totalBytes > 0L) ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(pct, downloaded, totalBytes)
                        }
                    }
                }
            }

            if (destFile.length() < 100_000L) {
                return@withContext Result.failure(IllegalStateException("Downloaded APK appears incomplete"))
            }
            onProgress(100, downloaded, totalBytes.coerceAtLeast(downloaded))
            Result.success(destFile)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            conn?.disconnect()
        }
    }

    fun launchApkInstaller(context: Context, apkFile: File): Boolean {
        return try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
