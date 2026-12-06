package com.mystx.app.manager

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.mystx.app.BuildConfig
import com.mystx.app.MainActivity
import com.mystx.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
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
    val forceUpdate: Boolean,
    val donateUpi: String = "8106379443@fam"
) {
    val isUpdateRequired: Boolean
        get() = forceUpdate && minVersionCode > BuildConfig.VERSION_CODE && apkUrl.startsWith("https://")
}

/**
 * Firebase Firestore-controlled Real-Time Mandatory In-App Updater.
 *
 * - Foreground (`MainActivity`): uses `observeUpdatePolicy()` so ANY open screen inside Mystx
 *   immediately switches to `ForceUpdateScreen` within 1 second of publishing in Admin Console.
 * - Background (`AssistantService`): uses `checkInBackgroundIfDue()` (max 1 read per 6 hours)
 *   + instant FCM topic (`mystx_updates`) wake-up to save Firebase Spark free-tier reads.
 * - Other apps: automatically posts a high-priority "Mystx Update Available" notification.
 */
object ForceUpdateManager {

    private const val PREFS_NAME = "mystx_force_update"
    private const val DEFAULT_DONATE_UPI = "8106379443@fam"
    private const val CHANNEL_ID = "mystx_mandatory_updates"
    private const val NOTIF_ID_UPDATE = 9401
    private const val BG_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L // 6 hours
    private const val FIRESTORE_UPDATE_DOC_URL =
        "https://firestore.googleapis.com/v1/projects/mystx-by-navadeep/databases/(default)/documents/app_config/update"

    @Volatile
    var isAppInForeground: Boolean = false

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
            forceUpdate = p.getBoolean("force_update", true),
            donateUpi = p.getString("donate_upi", "8106379443@fam").orEmpty().ifBlank { "8106379443@fam" }
        )
    }

    fun isUpdateRequiredCached(context: Context): Boolean =
        getCachedPolicy(context)?.isUpdateRequired == true

    private fun savePolicy(context: Context, policy: UpdatePolicy) {
        prefs(context).edit()
            .putInt("min_version_code", policy.minVersionCode)
            .putString("latest_version_name", policy.latestVersionName)
            .putString("apk_url", policy.apkUrl)
            .putString("changelog", policy.changelog)
            .putBoolean("force_update", policy.forceUpdate)
            .putString("donate_upi", policy.donateUpi)
            .putLong("last_update_check_ms", System.currentTimeMillis())
            .apply()
    }

    /**
     * Real-time Firestore listener — attach in MainActivity (foreground only) and remove in onDispose.
     */
    fun observeUpdatePolicy(
        context: Context,
        onPolicyChanged: (UpdatePolicy?) -> Unit
    ): ListenerRegistration? {
        if (!BuildConfig.ENABLE_UPDATER) return null
        val appCtx = context.applicationContext
        return try {
            FirebaseFirestore.getInstance()
                .collection("app_config")
                .document("update")
                .addSnapshotListener { snap, err ->
                    if (err != null || snap == null || !snap.exists()) return@addSnapshotListener
                    val policy = parseSnapshot(snap) ?: return@addSnapshotListener
                    savePolicy(appCtx, policy)
                    onPolicyChanged(policy)
                    if (policy.isUpdateRequired && !isAppInForeground) {
                        postUpdateAvailableNotification(appCtx, policy)
                    }
                }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseSnapshot(snap: DocumentSnapshot): UpdatePolicy? {
        val minCode = (snap.getLong("min_version_code") ?: 0L).toInt()
        val apkUrl = snap.getString("apk_url")?.trim().orEmpty()
        if (minCode <= 0 || apkUrl.isBlank()) return null
        return UpdatePolicy(
            minVersionCode = minCode,
            latestVersionName = snap.getString("latest_version_name")?.trim().orEmpty().ifBlank { "Latest" },
            apkUrl = apkUrl,
            changelog = snap.getString("changelog")?.trim().orEmpty()
                .ifBlank { "Important improvements and new features." },
            forceUpdate = snap.getBoolean("force_update") ?: true,
            donateUpi = snap.getString("donate_upi")?.trim().orEmpty().ifBlank { "8106379443@fam" }
        )
    }

    /**
     * Lightweight 6-hour throttled background check for AssistantService (saves ~90% Firebase reads).
     */
    suspend fun checkInBackgroundIfDue(context: Context): UpdatePolicy? {
        if (!BuildConfig.ENABLE_UPDATER) return null
        val lastCheck = prefs(context).getLong("last_update_check_ms", 0L)
        if (System.currentTimeMillis() - lastCheck < BG_CHECK_INTERVAL_MS) {
            return getCachedPolicy(context)
        }
        return fetchUpdatePolicy(context, notifyIfBackground = true)
    }

    fun isTrustedApkUrl(apkUrl: String): Boolean {
        val trimmed = apkUrl.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return false
        return try {
            val uri = java.net.URI(trimmed)
            val host = uri.host?.lowercase().orEmpty()
            val path = uri.path.orEmpty()
            (host == "github.com" && path.startsWith("/mystxnavadeep/", ignoreCase = true)) ||
                host == "objects.githubusercontent.com" ||
                host == "release-assets.githubusercontent.com"
        } catch (_: Exception) {
            false
        }
    }

    suspend fun fetchUpdatePolicy(
        context: Context,
        notifyIfBackground: Boolean = false
    ): UpdatePolicy? = withContext(Dispatchers.IO) {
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
            val donateUpi = fields.optJSONObject("donate_upi")?.optString("stringValue").orEmpty().ifBlank { DEFAULT_DONATE_UPI }

            val policy = UpdatePolicy(minCode, latestName, apkUrl, changelog, force, donateUpi)
            savePolicy(context, policy)

            if (notifyIfBackground && policy.isUpdateRequired && !isAppInForeground) {
                postUpdateAvailableNotification(context, policy)
            }
            policy
        } catch (_: Exception) {
            getCachedPolicy(context)
        } finally {
            conn?.disconnect()
        }
    }

    fun postUpdateAvailableNotification(
        context: Context,
        policy: UpdatePolicy,
        forceShow: Boolean = false
    ) {
        val appCtx = context.applicationContext
        val p = prefs(appCtx)
        val lastNotified = p.getInt("last_notified_version_code", 0)
        if (!forceShow && lastNotified >= policy.minVersionCode) return

        try {
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !nm.areNotificationsEnabled()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Mystx App Updates",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Alerts you immediately when a new Mystx update is available."
                }
                nm.createNotificationChannel(ch)
            }

            val openIntent = Intent(appCtx, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("from_update_notification", true)
            }
            val pi = PendingIntent.getActivity(
                appCtx,
                NOTIF_ID_UPDATE,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notif = NotificationCompat.Builder(appCtx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Mystx v${policy.latestVersionName} Update Available")
                .setContentText("Tap to update right inside Mystx and continue using all features.")
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        "A new Mystx update (v${policy.latestVersionName}) is ready. Tap to update right inside the app.\n${policy.changelog}"
                    )
                )
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()

            nm.notify(NOTIF_ID_UPDATE, notif)
            p.edit().putInt("last_notified_version_code", policy.minVersionCode).apply()
        } catch (_: Exception) {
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
                    Uri.parse("package:${context.packageName}")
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
        if (!isTrustedApkUrl(apkUrl)) {
            return@withContext Result.failure(SecurityException("Untrusted update URL blocked"))
        }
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
            var lastReportedPct = -1
            var lastReportMs = 0L
            val buffer = ByteArray(16 * 1024)

            conn.inputStream.use { input ->
                destFile.outputStream().use { output ->
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        coroutineContext.ensureActive()
                        output.write(buffer, 0, read)
                        downloaded += read
                        val pct = if (totalBytes > 0L) ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
                        val now = System.currentTimeMillis()
                        if (pct != lastReportedPct || (now - lastReportMs) >= 120L) {
                            lastReportedPct = pct
                            lastReportMs = now
                            withContext(Dispatchers.Main.immediate) {
                                onProgress(pct, downloaded, totalBytes)
                            }
                        }
                    }
                }
            }

            if (destFile.length() < 100_000L) {
                destFile.delete()
                return@withContext Result.failure(IllegalStateException("Downloaded APK appears incomplete"))
            }

            // Verify downloaded APK package name matches this app
            val pkgInfo = context.packageManager.getPackageArchiveInfo(destFile.absolutePath, 0)
            if (pkgInfo != null && pkgInfo.packageName != context.packageName) {
                destFile.delete()
                return@withContext Result.failure(SecurityException("APK package mismatch"))
            }

            withContext(Dispatchers.Main.immediate) {
                onProgress(100, downloaded, totalBytes.coerceAtLeast(downloaded))
            }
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
