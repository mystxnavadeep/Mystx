package com.mystx.app.ui

import com.mystx.app.Tab
import com.mystx.app.ui.components.tourTip
import org.junit.Assert.*
import org.junit.Test

class OnboardingTest {
    @Test fun onlyFirstEligibleVisitAutomaticallyRequestsNotificationPermission() {
        for (sdk in listOf(33, 34, 35, 36)) {
            assertEquals(NotificationAction.AUTO_PROMPT, notificationAction(sdk, false, false, false))
            assertEquals(NotificationAction.ASK_AGAIN, notificationAction(sdk, false, true, true))
            assertEquals(NotificationAction.SETTINGS, notificationAction(sdk, false, true, false))
            assertEquals(NotificationAction.SETTINGS, notificationAction(sdk, true, false, false))
        }
    }

    @Test fun olderAndroidVersionsUseSettingsEvenOnFirstVisit() {
        for (sdk in listOf(26, 30, 31, 32)) {
            assertEquals(NotificationAction.SETTINGS, notificationAction(sdk, false, false, false))
        }
    }

    @Test fun tourCoversEveryTabAndUsesTheSelectedShortcutPrefix() {
        assertEquals(Tab.entries.size, Tab.entries.map { tourTip(it, "?") }.distinct().size)
        assertTrue(tourTip(Tab.Commands, "/").contains("i am late /fix"))
        assertFalse(tourTip(Tab.Commands, "/").contains("?fix"))
        assertTrue(tourTip(Tab.History, "?").contains("Regenerate"))
    }
}
