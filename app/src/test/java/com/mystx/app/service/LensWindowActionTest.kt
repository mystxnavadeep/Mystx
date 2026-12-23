package com.mystx.app.service

import org.junit.Assert.assertEquals
import org.junit.Test

class LensWindowActionTest {
    private fun action(sender: String?, password: Boolean = false) =
        lensWindowAction(sender, "mystx", password) { it != "reader" }

    @Test fun handleAndSelectionOverlayEventsRecheckTheLiveApp() {
        for (sender in listOf(null, "", "mystx", "reader")) {
            assertEquals(LensWindowAction.RECHECK, action(sender))
        }
    }

    @Test fun passwordFocusAlwaysBlocksEvenWithoutAnAppName() {
        for (sender in listOf(null, "mystx", "reader", "com.android.systemui")) {
            assertEquals(LensWindowAction.BLOCK, action(sender, password = true))
        }
    }

    @Test fun protectedAppsStillBlockImmediately() {
        assertEquals(LensWindowAction.BLOCK, action("bank"))
        assertEquals(LensWindowAction.BLOCK, action("android"))
    }

    @Test fun quickSettingsCanCloseWithoutCancellingPendingCapture() {
        assertEquals(LensWindowAction.SHADE, action("com.android.systemui"))
    }
}
