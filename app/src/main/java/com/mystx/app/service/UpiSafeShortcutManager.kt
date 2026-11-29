package com.mystx.app.service

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.mystx.app.R

/**
 * Manages UPI/Banking Auto-OFF (disableSelf) and clean Active/Paused notifications,
 * designed to pair seamlessly with Android's built-in 1-click Accessibility Floating Button.
 */
class UpiSafeShortcutManager(
    private val service: AccessibilityService,
    private val mainHandler: Handler
) {
    private val notificationManager: NotificationManager? =
        service.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    private var lastForegroundPkg: String? = null
    private var buttonCallback: AccessibilityButtonController.AccessibilityButtonCallback? = null

    fun onServiceStarted() {
        ensureNotificationChannel()
        notificationManager?.cancel(NOTIF_ID_PAUSED)
        postActiveNotification()
        observeAccessibilityButton()
    }

    fun onForegroundPackageChanged(pkg: String?) {
        if (pkg.isNullOrBlank() || pkg == lastForegroundPkg) return
        if (pkg == "com.android.systemui" || pkg == "android") return
        lastForegroundPkg = pkg

        if (isUpiOrBankingApp(pkg)) {
            pauseForUpiAndNotify("Paused for payment app")
        }
    }

    fun pauseForUpiAndNotify(reason: String = "Mystx paused for UPI / Banking") {
        mainHandler.post {
            notificationManager?.cancel(NOTIF_ID_ACTIVE)
            postPausedReenableNotification(reason)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    service.disableSelf()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun observeAccessibilityButton() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        try {
            val controller = service.accessibilityButtonController
            saveButtonAvailable(controller.isAccessibilityButtonAvailable)
            val cb = object : AccessibilityButtonController.AccessibilityButtonCallback() {
                override fun onAvailabilityChanged(
                    controller: AccessibilityButtonController?,
                    available: Boolean
                ) {
                    saveButtonAvailable(available)
                }
            }
            buttonCallback = cb
            controller.registerAccessibilityButtonCallback(cb, mainHandler)
        } catch (_: Exception) {
        }
    }

    private fun saveButtonAvailable(available: Boolean) {
        try {
            service.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("a11y_button_available", available)
                .apply()
        } catch (_: Exception) {
        }
    }

    fun detachOverlay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                buttonCallback?.let { service.accessibilityButtonController.unregisterAccessibilityButtonCallback(it) }
            } catch (_: Exception) {
            }
            buttonCallback = null
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Mystx Accessibility & UPI Safe Mode",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Shows Accessibility ON status and 1-tap re-enable after UPI/Banking auto-pause."
                setShowBadge(false)
            }
            notificationManager?.createNotificationChannel(channel)
        }
    }

    private fun postActiveNotification() {
        try {
            val settingsIntent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            val pi = PendingIntent.getActivity(
                service,
                201,
                settingsIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(service, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Mystx Accessibility ON ✓")
                .setContentText("Auto-pauses on PhonePe, BHIM, Paytm & GPay. Tap your Accessibility Floating Button anytime.")
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            notificationManager?.notify(NOTIF_ID_ACTIVE, notif)
        } catch (_: Exception) {
        }
    }

    private fun postPausedReenableNotification(reason: String) {
        try {
            val settingsIntent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            val pi = PendingIntent.getActivity(
                service,
                202,
                settingsIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(service, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Mystx Paused for UPI · Tap to Turn ON")
                .setContentText("$reason. Tap your Accessibility Floating Button (1 click) or tap here to turn Mystx ON.")
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        "$reason. Finished paying? Tap your Accessibility Floating Button once (1 click) or tap this notification to turn Mystx back ON."
                    )
                )
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            notificationManager?.notify(NOTIF_ID_PAUSED, notif)
        } catch (_: Exception) {
        }
    }

    private fun isUpiOrBankingApp(pkg: String): Boolean {
        val lower = pkg.lowercase()
        if (lower in UPI_BANKING_PACKAGES) return true
        return UPI_BANKING_KEYWORDS.any { lower.contains(it) }
    }

    companion object {
        private const val CHANNEL_ID = "mystx_upi_safe_channel"
        private const val NOTIF_ID_ACTIVE = 9101
        private const val NOTIF_ID_PAUSED = 9102

        private val UPI_BANKING_PACKAGES = setOf(
            "com.phonepe.app",
            "in.org.npci.upiapp",
            "net.one97.paytm",
            "com.google.android.apps.nbu.paisa.user",
            "com.dreamplug.androidapp",
            "com.fampay.in",
            "com.naviapp",
            "money.super.payments",
            "com.sbi.lotusintouch",
            "com.sbi.sbifreedomplus",
            "com.snapwork.hdfc",
            "com.csam.icici.bank.imobile",
            "com.axis.mobile",
            "com.msf.kbank.mobile",
            "com.bankofbaroda.mconnect",
            "com.canarabank.mobility",
            "com.freecharge.android",
            "com.mobikwik_new",
            "in.amazon.mShop.android.shopping"
        )

        private val UPI_BANKING_KEYWORDS = listOf(
            "phonepe", "paytm", "bhim", "upiapp", "yono", "imobile", "hdfc", "netbanking"
        )
    }
}
