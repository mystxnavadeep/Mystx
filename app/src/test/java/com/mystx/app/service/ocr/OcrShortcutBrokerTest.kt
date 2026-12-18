package com.mystx.app.service.ocr

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OcrShortcutBrokerTest {
    private val owners = mutableListOf<Any>()
    private val listeners = mutableListOf<(OcrShortcutBroker.Availability) -> Unit>()

    @Before
    fun startDisconnected() {
        val owner = Any()
        OcrShortcutBroker.attach(owner, { OcrShortcutBroker.Availability.READY }, {
            OcrShortcutBroker.RequestResult.ACCEPTED
        })
        OcrShortcutBroker.detach(owner)
    }

    @After
    fun disconnect() {
        listeners.forEach(OcrShortcutBroker::removeAvailabilityListener)
        owners.forEach(OcrShortcutBroker::detach)
    }

    @Test
    fun visibleTextShortcutsStartOnAndroid10() {
        assertFalse(OcrShortcutBroker.supportsScreenText(28))
        for (api in 29..37) assertTrue(OcrShortcutBroker.supportsScreenText(api))
    }

    @Test
    fun disconnectedShortcutCannotStartCapture() {
        assertEquals(OcrShortcutBroker.Availability.SERVICE_OFF, OcrShortcutBroker.availability())
        assertEquals(
            OcrShortcutBroker.RequestResult.SERVICE_OFF,
            OcrShortcutBroker.request(OcrShortcutBroker.Source.QUICK_SETTINGS)
        )
        assertFalse(OcrShortcutBroker.dismissNotificationShade())
    }

    @Test
    fun oldServiceCannotDetachOrReceiveRequestsForNewConnection() {
        val oldOwner = owner()
        var oldRequests = 0
        OcrShortcutBroker.attach(oldOwner, { OcrShortcutBroker.Availability.READY }, {
            oldRequests++
            OcrShortcutBroker.RequestResult.ACCEPTED
        })
        val newOwner = owner()
        var newRequests = 0
        OcrShortcutBroker.attach(newOwner, { OcrShortcutBroker.Availability.READY }, {
            newRequests++
            OcrShortcutBroker.RequestResult.ACCEPTED
        })
        OcrShortcutBroker.detach(oldOwner)

        assertEquals(
            OcrShortcutBroker.RequestResult.ACCEPTED,
            OcrShortcutBroker.request(OcrShortcutBroker.Source.EDGE)
        )
        assertEquals(0, oldRequests)
        assertEquals(1, newRequests)
    }

    @Test
    fun unavailableStatesNeverInvokeCaptureOrShadeActions() {
        val unavailable = mapOf(
            OcrShortcutBroker.Availability.BUSY to OcrShortcutBroker.RequestResult.BUSY,
            OcrShortcutBroker.Availability.SERVICE_OFF to OcrShortcutBroker.RequestResult.SERVICE_OFF,
            OcrShortcutBroker.Availability.CAPTURE_UNSUPPORTED to OcrShortcutBroker.RequestResult.CAPTURE_UNSUPPORTED,
            OcrShortcutBroker.Availability.PAUSED to OcrShortcutBroker.RequestResult.UNAVAILABLE,
            OcrShortcutBroker.Availability.SCREEN_UNAVAILABLE to OcrShortcutBroker.RequestResult.UNAVAILABLE
        )
        unavailable.forEach { (state, expected) ->
            var calls = 0
            OcrShortcutBroker.attach(
                owner(),
                { state },
                { calls++; OcrShortcutBroker.RequestResult.ACCEPTED },
                { calls++; true }
            )
            assertEquals(expected, OcrShortcutBroker.request(OcrShortcutBroker.Source.QUICK_SETTINGS))
            assertFalse(OcrShortcutBroker.dismissNotificationShade())
            assertEquals(0, calls)
        }
    }

    @Test
    fun backToBackShortcutsRespectHostsBusyState() {
        var state = OcrShortcutBroker.Availability.READY
        var calls = 0
        OcrShortcutBroker.attach(owner(), { state }, {
            calls++
            state = OcrShortcutBroker.Availability.BUSY
            OcrShortcutBroker.RequestResult.ACCEPTED
        })

        assertEquals(
            OcrShortcutBroker.RequestResult.ACCEPTED,
            OcrShortcutBroker.request(OcrShortcutBroker.Source.EDGE)
        )
        assertEquals(
            OcrShortcutBroker.RequestResult.BUSY,
            OcrShortcutBroker.request(OcrShortcutBroker.Source.QUICK_SETTINGS)
        )
        assertEquals(1, calls)
    }

    @Test
    fun sourceAndShadeActionAreDelegatedOnlyToCurrentHost() {
        var received: OcrShortcutBroker.Source? = null
        var shadeCalls = 0
        OcrShortcutBroker.attach(
            owner(),
            { OcrShortcutBroker.Availability.READY },
            { received = it; OcrShortcutBroker.RequestResult.ACCEPTED },
            { shadeCalls++; true }
        )
        assertTrue(OcrShortcutBroker.dismissNotificationShade())
        OcrShortcutBroker.request(OcrShortcutBroker.Source.QUICK_SETTINGS)
        assertEquals(OcrShortcutBroker.Source.QUICK_SETTINGS, received)
        assertEquals(1, shadeCalls)
    }

    @Test
    fun aFailingObserverDoesNotBreakOtherObservers() {
        var state = OcrShortcutBroker.Availability.READY
        OcrShortcutBroker.attach(owner(), { state }, { OcrShortcutBroker.RequestResult.ACCEPTED })
        val seen = mutableListOf<OcrShortcutBroker.Availability>()
        val failing: (OcrShortcutBroker.Availability) -> Unit = { throw IllegalStateException("detached UI") }
        val healthy: (OcrShortcutBroker.Availability) -> Unit = { seen.add(it) }
        listeners.add(failing)
        listeners.add(healthy)
        OcrShortcutBroker.addAvailabilityListener(failing)
        OcrShortcutBroker.addAvailabilityListener(healthy)
        state = OcrShortcutBroker.Availability.BUSY
        OcrShortcutBroker.notifyAvailabilityChanged()

        assertEquals(
            listOf(OcrShortcutBroker.Availability.READY, OcrShortcutBroker.Availability.BUSY),
            seen
        )
    }

    private fun owner(): Any = Any().also(owners::add)
}
