package com.mystx.app.service

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.mystx.app.model.MystxVaultStore
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class V16ShortcutsTest {
    @Test
    fun freshInstallOffersOriginalActionsAndVaultTags() {
        val store = MystxVaultStore(ApplicationProvider.getApplicationContext<Application>())
        assertEquals(
            listOf("!numsave", "!wa", "!timer", "!yt", "!maps", "!flash"),
            MystxPowerEngine.getBangSuggestions(store, "!").map { it.trigger }
        )
        assertEquals(
            listOf("@mail", "@phone", "@upi", "@upiqr", "@resume", "@addr", "@pan", "@date", "@time", "@split"),
            store.getAvailableAtTags()
        )
    }

    @Test
    fun userShortcutCanUseAFormerToolsTrigger() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        MystxVaultStore(app).saveAppShortcut("!drop", "example.notes", "Notes")
        val reopened = MystxVaultStore(app)
        val matches = MystxPowerEngine.getBangSuggestions(reopened, "!drop")
        assertEquals(listOf("example.notes"), matches.map { it.packageName })
    }
}
