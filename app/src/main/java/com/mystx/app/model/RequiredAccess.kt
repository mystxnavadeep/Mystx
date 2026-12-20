package com.mystx.app.model

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.mystx.app.service.AssistantService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class AccessStep { ACCESSIBILITY, NOTIFICATIONS, BATTERY }

/** Pause only suspends shortcuts. Consent and the Android service grant are independent. */
internal data class AccessState(
    val agreed: Boolean,
    val serviceEnabled: Boolean,
    val notifications: Boolean,
    val batteryExempt: Boolean
) {
    val missing: AccessStep? get() = when {
        !agreed || !serviceEnabled -> AccessStep.ACCESSIBILITY
        !notifications -> AccessStep.NOTIFICATIONS
        !batteryExempt -> AccessStep.BATTERY
        else -> null
    }

    val remaining: Int get() = listOf(agreed && serviceEnabled, notifications, batteryExempt).count { !it }
}

/** Check the configured component, including when a paused service has an empty event mask. */
internal fun checkServiceEnabled(context: Context): Boolean {
    val service = ComponentName(context, AssistantService::class.java)
    val configured = runCatching {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
    }.getOrNull()
    if (configured != null) {
        return configured.split(':').any { ComponentName.unflattenFromString(it) == service }
    }
    return runCatching {
        context.getSystemService(AccessibilityManager::class.java)
            ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            ?.any { it.resolveInfo.serviceInfo?.let { info -> ComponentName(info.packageName, info.name) } == service } == true
    }.getOrDefault(false)
}

internal fun isBatteryUnrestricted(context: Context) = runCatching {
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
}.getOrDefault(false)

private fun notificationsEnabled(context: Context) = runCatching {
    (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        NotificationManagerCompat.from(context).areNotificationsEnabled()
}.getOrDefault(false)

/**
 * One monitor owned by the Application. Observers only trigger a fresh Android check.
 * Never persist a granted flag or trust a settings result code.
 */
internal class RequiredAccess(private val app: Context) {
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private fun read() = AccessState(
        AccessibilityPrivacy.agreed(prefs), checkServiceEnabled(app),
        notificationsEnabled(app), isBatteryUnrestricted(app)
    )
    private val current = MutableStateFlow(read())
    val state = current.asStateFlow()

    fun refresh(): AccessState = read().also { current.value = it }

    private val consentListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == PrefKeys.ACCESS_CONSENT) refresh()
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(consentListener)
        // A system shortcut can change Mystx without changing other accessibility services.
        runCatching {
            app.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false,
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) { refresh() }
                }
            )
        }
        // These hints are device dependent. Each entry point also checks on launch and resume.
        runCatching {
            val filter = IntentFilter("android.os.action.POWER_SAVE_WHITELIST_CHANGED").apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    addAction(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
                }
            }
            ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) { refresh() }
            }, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
    }
}
