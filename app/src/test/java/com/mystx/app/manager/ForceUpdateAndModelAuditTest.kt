package com.mystx.app.manager

import com.mystx.app.model.BaiModels
import com.mystx.app.model.GeminiModels
import com.mystx.app.model.GroqModels
import com.mystx.app.model.ProviderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForceUpdateAndModelAuditTest {

    @Test
    fun trustedApkUrl_acceptsOfficialMystxGitHubReleases() {
        assertTrue(
            ForceUpdateManager.isTrustedApkUrl(
                "https://github.com/mystxnavadeep/Mystx-Releases/releases/latest/download/Mystx-latest.apk"
            )
        )
        assertTrue(
            ForceUpdateManager.isTrustedApkUrl(
                "https://objects.githubusercontent.com/github-production-release-asset-123/Mystx.apk"
            )
        )
    }

    @Test
    fun trustedApkUrl_rejectsCleartextAndUntrustedHosts() {
        assertFalse(ForceUpdateManager.isTrustedApkUrl("http://github.com/mystxnavadeep/Mystx-Releases/Mystx.apk"))
        assertFalse(ForceUpdateManager.isTrustedApkUrl("https://evil.example.com/Mystx.apk"))
        assertFalse(ForceUpdateManager.isTrustedApkUrl("https://github.com/otheruser/repo/releases/app.apk"))
        assertFalse(ForceUpdateManager.isTrustedApkUrl(""))
    }

    @Test
    fun modelSanitizers_handleNullAndUnknownValuesSafely() {
        assertEquals(GeminiModels.DEFAULT, GeminiModels.sanitize(null))
        assertEquals(GeminiModels.DEFAULT, GeminiModels.sanitize("unknown-model"))
        assertEquals(GroqModels.DEFAULT, GroqModels.sanitize(null))
        assertEquals(BaiModels.DEFAULT, BaiModels.sanitize(null))
        assertEquals(ProviderType.GEMINI, ProviderType.sanitize(null))
        assertEquals(ProviderType.GEMINI, ProviderType.sanitize("invalid"))
    }
}
