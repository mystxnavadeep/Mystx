package com.mystx.app.service

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mystx.app.api.CloudSession
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.model.AccessibilityPrivacy
import com.mystx.app.model.AccessibilityPrivacy.AppAccess
import com.mystx.app.model.MystxVaultStore
import com.mystx.app.model.PrefKeys
import com.mystx.app.model.WritingPreferences
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PrivacyTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val prefs get() = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val chat = "example.chat"
    private val policy = AccessibilityPrivacy
    private fun allowed(pkg: String? = chat, password: Boolean = false, screen: Boolean = false) =
        policy.allows(prefs, pkg, app.packageName, password, screen)

    @Before
    fun start() {
        prefs.edit().clear().apply()
        MystxCloudClient.clearSession(app)
    }

    @Test
    fun explicitConsentAndPauseAreIndependent() {
        assertFalse(allowed())
        assertFalse(allowed(screen = true))
        assertFalse(policy.active(null))
        policy.setConsent(prefs, true)
        assertTrue(allowed())
        assertTrue(allowed(screen = true))
        assertFalse(policy.canIncludeContext(prefs, chat, app.packageName))
        prefs.edit().putBoolean(PrefKeys.ALLOW_SCREEN_CONTEXT, true).putBoolean(PrefKeys.PAUSE_TYPING, true).apply()
        assertFalse(allowed())
        assertFalse(allowed(screen = true))
        assertFalse(policy.canIncludeContext(prefs, chat, app.packageName))
        policy.setConsent(prefs, false)
        prefs.edit().putBoolean(PrefKeys.PAUSE_TYPING, false).apply()
        assertFalse(allowed())
        policy.setConsent(prefs, true)
        assertFalse(policy.canIncludeContext(prefs, chat, app.packageName))
    }

    @Test
    fun systemUnknownSensitiveAndPasswordFieldsAreNeverOverridden() {
        policy.setConsent(prefs, true)
        assertFalse(allowed(null))
        assertFalse(allowed(""))
        assertFalse(allowed(password = true))
        assertFalse(allowed(password = true, screen = true))
        for (pkg in listOf(app.packageName, "android", "com.android.systemui", "com.example.BANK",
            "com.x8bit.bitwarden", "com.google.android.apps.authenticator2", "com.phonepe.app",
            "in.org.npci.upiapp", "com.paypal.android.p2pmobile")) {
            policy.setAppAccess(prefs, pkg, AppAccess.STANDARD)
            assertFalse(pkg, allowed(pkg))
            assertFalse(pkg, allowed(pkg, screen = true))
        }
    }

    @Test
    fun appModeAppliesToLensAndContextWithoutChangingTone() {
        policy.setConsent(prefs, true)
        prefs.edit().putBoolean(PrefKeys.ALLOW_SCREEN_CONTEXT, true).apply()
        WritingPreferences.setTone(prefs, chat, "Professional")
        policy.setAppAccess(prefs, chat, AppAccess.SHORTCUTS)
        assertTrue(allowed())
        assertFalse(allowed(screen = true))
        assertFalse(policy.canIncludeContext(prefs, chat, app.packageName))
        assertTrue(policy.canIncludeContext(prefs, "other", app.packageName))
        policy.setAppAccess(prefs, chat, AppAccess.BLOCK)
        assertFalse(allowed())
        assertFalse(allowed(screen = true))
        assertTrue(allowed("other"))
        assertEquals("Professional", WritingPreferences.style(prefs, chat))
        policy.setAppAccess(prefs, chat, AppAccess.STANDARD)
        assertTrue(allowed())
        assertTrue(policy.canIncludeContext(prefs, chat, app.packageName))
    }

    @Test
    fun previousExclusionsAndPausesSurviveUpgrade() {
        prefs.edit().putStringSet(PrefKeys.EXCLUDED_APPS, setOf(chat)).putBoolean(PrefKeys.PAUSE_TYPING, true).apply()
        policy.setConsent(prefs, true)
        assertFalse(allowed("other"))
        prefs.edit().putBoolean(PrefKeys.PAUSE_TYPING, false).apply()
        assertFalse(allowed())
        assertFalse(allowed(screen = true))
        assertTrue(allowed("other"))
    }

    @Test
    fun disclosureNamesOnlyConfiguredRoutesAndHidesSensitiveUrlParts() {
        prefs.edit().putString(PrefKeys.PROVIDER_TYPE, "custom")
            .putString(PrefKeys.CUSTOM_MODEL, "test")
            .putString(PrefKeys.CUSTOM_ENDPOINT, "https://user:password@my.example/api/private?token=secret")
            .putString(PrefKeys.FAILOVER_ORDER, "groq,unknown,groq,custom").apply()
        val custom = "Custom provider (my.example)"
        val cloud = "Mystx AI (api.mystx.in)"
        assertEquals(listOf(custom), textDestinations(prefs, false))
        assertEquals(listOf(cloud), textDestinations(prefs, true))
        prefs.edit().putBoolean(PrefKeys.FAILOVER_ENABLED, true).apply()
        assertEquals(listOf(cloud, custom, "Groq (api.groq.com)"), textDestinations(prefs, true))
        prefs.edit().putString(PrefKeys.CUSTOM_ENDPOINT, "http://192.168.0.1:2345/api").apply()
        assertTrue(textDestinations(prefs, false).first().contains("unencrypted HTTP"))
        prefs.edit().remove(PrefKeys.CUSTOM_ENDPOINT).apply()
        assertEquals(listOf("Groq (api.groq.com)"), textDestinations(prefs, false))
    }

    @Test
    fun sensitiveDefaultsAreOff() {
        for (key in listOf(PrefKeys.USAGE_REPORTS, PrefKeys.PUSH_UPDATES, PrefKeys.ALLOW_SCREEN_CONTEXT,
            PrefKeys.ACCOUNT_SUGGESTIONS, PrefKeys.FAILOVER_ENABLED)) {
            assertFalse(prefs.getBoolean(key, false))
        }
        assertFalse(policy.agreed(prefs))
        assertEquals(listOf("Google Gemini (generativelanguage.googleapis.com)"), textDestinations(prefs, false))
    }

    @Test
    fun sessionTokensNeverFallBackToPlaintext() {
        val session = CloudSession("private-test-token", "private-test-refresh", "user", "name@example.com", "Test")
        MystxCloudClient.saveSession(app, session)
        val disk = app.getSharedPreferences("mystx_cloud_session", 0).getString("session_blob", "").orEmpty()
        assertFalse(disk.contains("private-test"))
        assertEquals(session.accessToken, MystxCloudClient.getSession(app)?.accessToken)
        MystxCloudClient.clearSession(app)
        assertNull(MystxCloudClient.getSession(app))
    }

    @Test
    fun vaultNeverOverwritesAnUnreadableStore() {
        val vaultPrefs = app.getSharedPreferences("mystx_vault_store", 0)
        vaultPrefs.edit().putString("vault_items_json", "unreadable").apply()
        val vault = MystxVaultStore(app)
        assertNull(vault.addTextItem("@phone", "item", "private-test-number"))
        assertFalse(vault.deleteItem("missing"))
        assertEquals("unreadable", vaultPrefs.getString("vault_items_json", null))
        vaultPrefs.edit().clear().apply()
        vault.addTextItem("@phone", "item", "private-test-number")
        assertFalse(vaultPrefs.getString("vault_items_json", "").orEmpty().contains("private-test-number"))
    }
}
