package com.mystx.app.service

import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.mystx.app.BuildConfig
import com.mystx.app.manager.ForceUpdateManager
import com.mystx.app.manager.UpdatePolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Receives instant Firebase Cloud Messaging pushes on topic `mystx_updates`
 * so users in WhatsApp / Instagram / Home get alerted immediately when a new
 * Mystx update is published (100% free, zero background Firestore polling).
 */
class MystxMessagingService : FirebaseMessagingService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        if (BuildConfig.ENABLE_UPDATER) {
            subscribeToUpdatesTopic()
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        if (!BuildConfig.ENABLE_UPDATER) return
        val appCtx = applicationContext
        scope.launch {
            try {
                val policy = ForceUpdateManager.fetchUpdatePolicy(appCtx, notifyIfBackground = false)
                if (policy != null) {
                    if (policy.isUpdateRequired) {
                        ForceUpdateManager.postUpdateAvailableNotification(appCtx, policy, forceShow = true)
                    }
                    return@launch
                }

                val minCode = message.data["min_version_code"]?.toIntOrNull() ?: 0
                if (minCode > 0 && minCode <= BuildConfig.VERSION_CODE) {
                    return@launch
                }
                val titleVer = message.data["latest_version_name"]
                    ?: message.notification?.title?.removePrefix("Mystx ")?.trim()
                    ?: "Latest"
                val fallback = UpdatePolicy(
                    minVersionCode = if (minCode > 0) minCode else BuildConfig.VERSION_CODE + 1,
                    latestVersionName = titleVer,
                    apkUrl = "https://github.com/mystxnavadeep/Mystx-Releases/releases/latest/download/Mystx-latest.apk",
                    changelog = message.notification?.body ?: "Tap to update Mystx to the latest version.",
                    forceUpdate = true
                )
                ForceUpdateManager.postUpdateAvailableNotification(appCtx, fallback, forceShow = true)
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val TOPIC_UPDATES = "mystx_updates"

        fun subscribeToUpdatesTopic() {
            try {
                FirebaseMessaging.getInstance().subscribeToTopic(TOPIC_UPDATES)
            } catch (_: Exception) {
            }
        }
    }
}
