package com.mystx.app.manager

import androidx.core.net.toUri
import androidx.core.content.edit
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
import com.mystx.app.BuildConfig
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.api.UpdateChecker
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
    val donateUpi: String = "peedavan630-1@okaxis"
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
    private const val CHANNEL_ID = "mystx_mandatory_updates"
    private const val NOTIF_ID_UPDATE = 9401
    private const val BG_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L // 6 hours
    private const val API_ANNOUNCEMENTS_URL = "${MystxCloudClient.API_BASE_URL}/announcements"

    interface PolicyObserver {
        fun remove()
    }

    @Volatile
    var isAppInForeground: Boolean = false

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getCachedPolicy(context: Context): UpdatePolicy? {
        val p = prefs(context)
        val minCode = p.getInt("min_version_code", 0)
        val url = p.getString("apk_url", "").orEmpty()
        if (minCode <= 0 || url.isBlank()) return null
        return UpdatePolicy(
            minVersionCode = minCode,
            latestVersionName = p.getString("latest_version_name", "Latest").orEmpty(),
            apkUrl = releaseApkUrl(url),
            changelog = p.getString("changelog", "New features and important fixes.").orEmpty(),
            forceUpdate = p.getBoolean("force_update", true),
            donateUpi = p.getString("donate_upi", "peedavan630-1@okaxis").orEmpty().ifBlank { "peedavan630-1@okaxis" }
        )
    }

    fun isUpdateRequiredCached(context: Context): Boolean =
        getCachedPolicy(context)?.isUpdateRequired == true

    private fun savePolicy(context: Context, policy: UpdatePolicy) {
        prefs(context).edit {
                putInt("min_version_code", policy.minVersionCode)
                .putString("latest_version_name", policy.latestVersionName)
                .putString("apk_url", policy.apkUrl)
                .putString("changelog", policy.changelog)
                .putBoolean("force_update", policy.forceUpdate)
                .putString("donate_upi", policy.donateUpi)
                .putLong("last_update_check_ms", System.currentTimeMillis())
            }
    }

    /**
     * Checks live update announcements from api.mystx.in/announcements on foreground open.
     */
    fun observeUpdatePolicy(
        context: Context,
        onPolicyChanged: (UpdatePolicy?) -> Unit
    ): PolicyObserver {
        val appCtx = context.applicationContext
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val worker = Thread {
            try {
                val policy = fetchUpdatePolicyBlocking(appCtx, notifyIfBackground = false)
                if (!cancelled.get() && policy != null) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        if (!cancelled.get()) onPolicyChanged(policy)
                    }
                }
            } catch (_: Exception) {
            }
        }
        worker.isDaemon = true
        worker.start()
        return object : PolicyObserver {
            override fun remove() {
                cancelled.set(true)
            }
        }
    }

    /**
     * Lightweight 6-hour throttled background check for AssistantService (saves ~90% Firebase reads).
     */
    suspend fun checkInBackgroundIfDue(context: Context): UpdatePolicy? {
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
            if (uri.userInfo != null || uri.port !in setOf(-1, 443)) return false
            val path = uri.path.orEmpty()
            (host == "github.com" && path.startsWith("/mystxnavadeep/Mystx-Releases/releases/", ignoreCase = true) &&
                path.endsWith(".apk", ignoreCase = true) && uri.rawPath == path && uri.normalize().path == path) ||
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
        fetchUpdatePolicyBlocking(context, notifyIfBackground)
    }

    private const val DEFAULT_APK_URL = UpdateChecker.LATEST_APK

    internal fun releaseApkUrl(value: String): String =
        value.trim().takeIf(::isTrustedApkUrl) ?: DEFAULT_APK_URL
    private const val API_APP_CONFIG_URL = "${MystxCloudClient.API_BASE_URL}/app-config"

    private fun httpGetText(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun fetchUpdatePolicyBlocking(
        context: Context,
        notifyIfBackground: Boolean
    ): UpdatePolicy? {
        return try {
            val candidates = mutableListOf<UpdatePolicy>()
            var anyServerSuccess = false

            // 1. Check /app-config (Admin Panel "App Config & Force Update" tab)
            httpGetText(API_APP_CONFIG_URL)?.let { cfgBody ->
                anyServerSuccess = true
                runCatching {
                    val o = JSONObject(cfgBody)
                    val minCode = o.optInt("min_version_code", o.optInt("minVersionCode", 0))
                    val forceFlag = o.optBoolean("force_update", o.optBoolean("forceUpdate", minCode > 0))
                    val apkUrl = o.optString("apk_url", o.optString("apkUrl", "")).trim()
                        .let(::releaseApkUrl)
                    val verName = o.optString("latest_version_name",
                        o.optString("latest_version", o.optString("version_name", "Latest"))
                    ).ifBlank { "Latest" }
                    val changelog = o.optString("changelog",
                        o.optString("release_notes", "Important improvements and new features.")
                    ).ifBlank { "Important improvements and new features." }
                    val upi = o.optString("donate_upi", "peedavan630-1@okaxis").ifBlank { "peedavan630-1@okaxis" }
                    if (minCode > 0) {
                        candidates.add(
                            UpdatePolicy(
                                minVersionCode = minCode,
                                latestVersionName = verName,
                                apkUrl = apkUrl,
                                changelog = changelog,
                                forceUpdate = forceFlag,
                                donateUpi = upi
                            )
                        )
                    }
                }
            }

            // 2. Check /announcements (Admin Panel "Banners, Popups & Force Update" announcements)
            httpGetText(API_ANNOUNCEMENTS_URL)?.let { annBody ->
                anyServerSuccess = true
                runCatching {
                    val root = JSONObject(annBody)
                    val arr = root.optJSONArray("announcements") ?: root.optJSONArray("items")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            val minCode = o.optInt("min_version_code", o.optInt("minVersionCode", 0))
                            val kind = o.optString("kind", "").lowercase()
                            val apkUrl = o.optString("apk_url", o.optString("apkUrl", "")).trim()
                                .let(::releaseApkUrl)
                            if (minCode > 0) {
                                candidates.add(
                                    UpdatePolicy(
                                        minVersionCode = minCode,
                                        latestVersionName = o.optString("title", "Latest").ifBlank { "Latest" },
                                        apkUrl = apkUrl,
                                        changelog = o.optString("body", "Important improvements and new features.")
                                            .ifBlank { "Important improvements and new features." },
                                        forceUpdate = kind == "force_update" || kind == "update" ||
                                            o.optBoolean("force_update", false),
                                        donateUpi = "peedavan630-1@okaxis"
                                    )
                                )
                            }
                        }
                    }
                }
            }

            val best = candidates
                .sortedWith(compareByDescending<UpdatePolicy> { it.isUpdateRequired }.thenByDescending { it.minVersionCode })
                .firstOrNull()

            if (best != null) {
                savePolicy(context, best)
                if (notifyIfBackground && best.isUpdateRequired && !isAppInForeground) {
                    postUpdateAvailableNotification(context, best)
                }
                best
            } else if (anyServerSuccess) {
                val cleared = UpdatePolicy(
                    minVersionCode = 0,
                    latestVersionName = "Latest",
                    apkUrl = DEFAULT_APK_URL,
                    changelog = "",
                    forceUpdate = false
                )
                savePolicy(context, cleared)
                cleared
            } else {
                getCachedPolicy(context)
            }
        } catch (_: Exception) {
            getCachedPolicy(context)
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
                .setSmallIcon(R.mipmap.ic_launcher)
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
            p.edit { putInt("last_notified_version_code", policy.minVersionCode) }
        } catch (_: Exception) {
        }
    }

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else true
    }

    fun openInstallUnknownAppsSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    "package:${context.packageName}".toUri()
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                context.startActivity(intent)
                return true
            } catch (_: Exception) {
                return false
            }
        }
        return false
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

            val totalBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                conn.contentLengthLong
            } else {
                // Android 6 has no getContentLengthLong; preserve a long header when
                // available and the existing unknown-size behavior otherwise.
                conn.getHeaderField("Content-Length")?.trim()?.toLongOrNull()
                    ?: conn.contentLength.toLong()
            }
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

            if (destFile.length() < 100_000L || (totalBytes > 0 && downloaded != totalBytes)) {
                destFile.delete()
                return@withContext Result.failure(IllegalStateException("Downloaded APK appears incomplete"))
            }

            // Verify downloaded APK package name matches this app
            val pkgInfo = context.packageManager.getPackageArchiveInfo(destFile.absolutePath, 0)
            if (pkgInfo?.packageName != context.packageName) {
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
            try { conn?.disconnect() } catch (_: Exception) {}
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
