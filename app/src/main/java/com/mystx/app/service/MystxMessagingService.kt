package com.mystx.app.service

import androidx.core.net.toUri
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.mystx.app.model.PrefKeys
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.mystx.app.MainActivity
import com.mystx.app.R
import com.mystx.app.manager.ForceUpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Receives instant Firebase Cloud Messaging (FCM HTTP v1) push notifications
 * sent from admin.mystx.in on topics `all_users` and `mystx_updates`.
 */
class MystxMessagingService : FirebaseMessagingService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        // A refresh can race an opt-out. Reconcile with the user's choice without logging the token.
        getSharedPreferences("settings", MODE_PRIVATE).edit { putBoolean(REGISTRATION_PENDING, true) }
        syncPreference(applicationContext)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val appCtx = applicationContext
        if (!getSharedPreferences("settings", MODE_PRIVATE).getBoolean(PrefKeys.PUSH_UPDATES, false)) return
        val pushType = message.data["type"]?.lowercase().orEmpty()
        val title = message.notification?.title ?: message.data["title"] ?: "Mystx"
        val body = message.notification?.body ?: message.data["body"] ?: ""
        val linkUrl = message.data["url"]?.trim().orEmpty()

        if (pushType == "update") {
            scope.launch {
                val policy = ForceUpdateManager.fetchUpdatePolicy(appCtx, notifyIfBackground = false)
                if (policy != null && policy.isUpdateRequired) {
                    ForceUpdateManager.postUpdateAvailableNotification(appCtx, policy, forceShow = true)
                } else {
                    showGeneralNotification(appCtx, title, body.ifBlank { "A new Mystx update is available." }, linkUrl)
                }
            }
        } else {
            showGeneralNotification(appCtx, title, body, linkUrl)
        }
    }

    private fun showGeneralNotification(context: Context, title: String, body: String, linkUrl: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_GENERAL,
                    "Mystx Updates & Announcements",
                    NotificationManager.IMPORTANCE_HIGH
                )
                nm.createNotificationChannel(channel)
            }
            val tapIntent = if (linkUrl.startsWith("https://", ignoreCase = true)) {
                Intent(Intent.ACTION_VIEW, linkUrl.toUri()).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
            }
            val pending = PendingIntent.getActivity(
                context,
                (System.currentTimeMillis() and 0x7FFF).toInt(),
                tapIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(context, CHANNEL_GENERAL)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pending)
                .build()
            nm.notify((System.currentTimeMillis() % 100000).toInt(), notif)
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_GENERAL = "mystx_general"
        const val TOPIC_UPDATES = "mystx_updates"
        const val TOPIC_ALL_USERS = "all_users"

        private const val REGISTRATION_PENDING = "firebase_registration_may_exist"

        fun available(context: Context): Boolean = FirebaseApp.getApps(context).isNotEmpty()

        /** A previous build subscribed at startup. Clear old registrations once on upgrade.
         * Deleting the token invalidates its topic subscriptions. Keep a retry flag when offline. */
        fun syncPreference(context: Context) {
            if (!available(context)) return
            val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            val enabled = prefs.getBoolean(PrefKeys.PUSH_UPDATES, false)
            val previouslyRegistered = prefs.getBoolean(REGISTRATION_PENDING, false) ||
                (!prefs.contains(REGISTRATION_PENDING) && !prefs.contains(PrefKeys.PUSH_UPDATES) &&
                    runCatching {
                        val info = context.packageManager.getPackageInfo(context.packageName, 0)
                        info.lastUpdateTime > info.firstInstallTime
                    }.getOrDefault(false))
            if (!prefs.contains(PrefKeys.PUSH_UPDATES)) prefs.edit { putBoolean(PrefKeys.PUSH_UPDATES, false) }
            if (!enabled && !previouslyRegistered) return
            runCatching {
                val fcm = FirebaseMessaging.getInstance()
                fcm.isAutoInitEnabled = enabled
                prefs.edit { putBoolean(REGISTRATION_PENDING, true) }
                if (enabled) {
                    fcm.subscribeToTopic(TOPIC_UPDATES)
                    fcm.subscribeToTopic(TOPIC_ALL_USERS)
                } else {
                    fcm.deleteToken().addOnSuccessListener {
                        if (prefs.getBoolean(PrefKeys.PUSH_UPDATES, false)) {
                            syncPreference(context.applicationContext)
                        } else {
                            prefs.edit { putBoolean(REGISTRATION_PENDING, false) }
                        }
                    }
                }
            }
        }
    }
}
