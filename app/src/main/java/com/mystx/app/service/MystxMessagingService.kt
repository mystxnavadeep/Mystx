package com.mystx.app.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.mystx.app.BuildConfig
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
        subscribeToUpdatesTopic()
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val appCtx = applicationContext
        val pushType = message.data["type"]?.lowercase().orEmpty()
        val title = message.notification?.title ?: message.data["title"] ?: "Mystx"
        val body = message.notification?.body ?: message.data["body"] ?: ""
        val linkUrl = message.data["url"]?.trim().orEmpty()

        if (pushType == "update") {
            if (!BuildConfig.ENABLE_UPDATER) return
            scope.launch {
                try {
                    val policy = ForceUpdateManager.fetchUpdatePolicy(appCtx, notifyIfBackground = false)
                    if (policy != null && policy.isUpdateRequired) {
                        ForceUpdateManager.postUpdateAvailableNotification(appCtx, policy, forceShow = true)
                    } else {
                        showGeneralNotification(appCtx, title, body.ifBlank { "A new Mystx update is available." }, linkUrl)
                    }
                } catch (_: Exception) {
                }
            }
        } else {
            showGeneralNotification(appCtx, title, body, linkUrl)
        }
    }

    private fun showGeneralNotification(context: Context, title: String, body: String, linkUrl: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !nm.areNotificationsEnabled()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_GENERAL,
                    "Mystx Updates & Announcements",
                    NotificationManager.IMPORTANCE_HIGH
                )
                nm.createNotificationChannel(channel)
            }
            val tapIntent = if (linkUrl.startsWith("https://", ignoreCase = true)) {
                Intent(Intent.ACTION_VIEW, Uri.parse(linkUrl)).apply {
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
                .setSmallIcon(R.drawable.ic_notification)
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

        fun subscribeToUpdatesTopic() {
            try {
                val fcm = FirebaseMessaging.getInstance()
                if (BuildConfig.ENABLE_UPDATER) {
                    fcm.subscribeToTopic(TOPIC_UPDATES)
                }
                fcm.subscribeToTopic(TOPIC_ALL_USERS)
            } catch (_: Exception) {
            }
        }
    }
}
