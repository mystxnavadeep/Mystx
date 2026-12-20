package com.mystx.app.model

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.mystx.app.service.AssistantService
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RequiredAccessTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val prefs get() = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val service get() = ComponentName(app, AssistantService::class.java).flattenToString()
    private val power get() = shadowOf(app.getSystemService(PowerManager::class.java)!!)
    private val notifications get() = shadowOf(app.getSystemService(NotificationManager::class.java)!!)

    private fun enableServices(services: String) {
        Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, services)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Before
    fun clearSettings() {
        prefs.edit().clear().apply()
        enableServices("")
    }

    @Test
    fun allCombinationsRequireBothConsentAndEverySetting() {
        for (mask in 0..15) {
            val state = AccessState(mask and 1 != 0, mask and 2 != 0, mask and 4 != 0, mask and 8 != 0)
            val missing = buildList {
                if (mask and 3 != 3) add(AccessStep.ACCESSIBILITY)
                if (mask and 4 == 0) add(AccessStep.NOTIFICATIONS)
                if (mask and 8 == 0) add(AccessStep.BATTERY)
            }
            assertEquals("mask $mask", missing.firstOrNull(), state.missing)
            assertEquals("mask $mask", missing.size, state.remaining)
        }
    }

    @Test
    fun denialAndOldOnboardingFlagsCannotSkipAnyStep() {
        prefs.edit().putBoolean(PrefKeys.AUTH_SKIPPED_GUEST, true)
            .putBoolean(PrefKeys.QUICK_START_COMPLETED, true)
            .putBoolean(PrefKeys.NOTIFICATIONS_REQUESTED, true).apply()
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        power.setIgnoringBatteryOptimizations(app.packageName, false)
        val access = RequiredAccess(app)
        assertEquals(3, access.state.value.remaining)
        enableServices(service)
        assertEquals(AccessStep.ACCESSIBILITY, access.refresh().missing)
        AccessibilityPrivacy.setConsent(prefs, true)
        assertEquals(AccessStep.NOTIFICATIONS, access.state.value.missing)
        assertEquals(AccessStep.NOTIFICATIONS, access.refresh().missing)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notifications.setNotificationsEnabled(true)
        assertEquals(AccessStep.BATTERY, access.refresh().missing)
        power.setIgnoringBatteryOptimizations(app.packageName, true)
        assertNull(access.refresh().missing)
    }

    @Test
    fun eachRevocationReopensJustThatSettingAndRestoringItUnlocks() {
        AccessibilityPrivacy.setConsent(prefs, true)
        enableServices(service)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notifications.setNotificationsEnabled(true)
        power.setIgnoringBatteryOptimizations(app.packageName, true)
        val access = RequiredAccess(app)
        assertNull(access.state.value.missing)
        enableServices("example.Other/.Reader")
        assertEquals(AccessStep.ACCESSIBILITY, access.state.value.missing)
        enableServices("example.Other/.Reader:$service")
        assertNull(access.state.value.missing)

        notifications.setNotificationsEnabled(false)
        app.sendBroadcast(Intent(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(AccessStep.NOTIFICATIONS, access.state.value.missing)
        notifications.setNotificationsEnabled(true)
        assertNull(access.refresh().missing)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertEquals(AccessStep.NOTIFICATIONS, access.refresh().missing)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertNull(access.refresh().missing)

        power.setIgnoringBatteryOptimizations(app.packageName, false)
        assertEquals(AccessStep.BATTERY, access.refresh().missing)
        power.setIgnoringBatteryOptimizations(app.packageName, true)
        assertNull(access.refresh().missing)
        prefs.edit().putBoolean(PrefKeys.PAUSE_TYPING, true).apply()
        assertNull(access.refresh().missing)
        assertFalse(AccessibilityPrivacy.active(prefs))
        AccessibilityPrivacy.setConsent(prefs, false)
        assertEquals(AccessStep.ACCESSIBILITY, access.state.value.missing)
        assertTrue(access.state.value.serviceEnabled)
        AccessibilityPrivacy.setConsent(prefs, true)
        assertNull(access.state.value.missing)
        assertTrue(prefs.getBoolean(PrefKeys.PAUSE_TYPING, false))
    }

    @Test
    fun similarPackageOtherServiceAndMalformedSettingsDoNotGrantAccess() {
        enableServices("invalid:" + app.packageName + "/.OtherService:" +
            app.packageName + ".preview/" + AssistantService::class.java.name)
        assertFalse(checkServiceEnabled(app))
        enableServices("invalid:" + ComponentName(app, AssistantService::class.java).flattenToShortString())
        assertTrue(checkServiceEnabled(app))
    }

    @Test
    @Config(sdk = [23])
    fun oldAndroidUsesBatterySettingWithoutRuntimeNotificationsPrompt() {
        AccessibilityPrivacy.setConsent(prefs, true)
        enableServices(service)
        power.setIgnoringBatteryOptimizations(app.packageName, false)
        val access = RequiredAccess(app)
        assertEquals(AccessStep.BATTERY, access.state.value.missing)
        power.setIgnoringBatteryOptimizations(app.packageName, true)
        assertNull(access.refresh().missing)
    }
}
