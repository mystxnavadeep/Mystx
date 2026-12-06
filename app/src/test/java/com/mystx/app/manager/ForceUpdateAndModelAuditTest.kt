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
    fun `isTrustedApkUrl accepts only official HTTPS GitHub release domains`() {
        assertTrue(
            ForceUpdateManager.isTrustedApkUrl(
                "https://github.com/mystxnavadeep/Mystx-Releases/releases/latest/download/Mystx-latest.apk"
            )
        )
        assertTrue(
            ForceUpdateManager.isTrustedApkUrl(
                "https://objects.githubusercontent.com/github-production-release-asset-2e65be/mystx.apk"
            )
        )
        assertFalse(
            ForceUpdateManager.isTrustedApkUrl(
                "http://github.com/mystxnavadeep/Mystx-Releases/releases/latest/download/Mystx-latest.apk"
            )
        )
        assertFalse(ForceUpdateManager.isTrustedApkUrl("https://evil.example.com/Mystx.apk"))
        assertFalse(ForceUpdateManager.isTrustedApkUrl("https://github.com/otheruser/Mystx/releases/app.apk"))
        assertFalse(ForceUpdateManager.isTrustedApkUrl(""))
    }

    @Test
    fun `model and provider sanitize handle null and retired values without crashing`() {
        assertEquals(GeminiModels.DEFAULT, GeminiModels.sanitize(null))
        assertEquals(GeminiModels.DEFAULT, GeminiModels.sanitize("retired-model"))
        assertEquals(GroqModels.DEFAULT, GroqModels.sanitize(null))
        assertEquals(GroqModels.DEFAULT, GroqModels.sanitize("unknown"))
        assertEquals(BaiModels.DEFAULT, BaiModels.sanitize(null))
        assertEquals(BaiModels.DEFAULT, BaiModels.sanitize("unknown"))
        assertEquals(ProviderType.GEMINI, ProviderType.sanitize(null))
        assertEquals(ProviderType.GEMINI, ProviderType.sanitize("invalid"))
        assertEquals(ProviderType.GROQ, ProviderType.sanitize(ProviderType.GROQ))
    }
}
