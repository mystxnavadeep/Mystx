package com.mystx.app.service.ocr

import java.util.concurrent.CopyOnWriteArraySet

/**
 * In-process bridge from OCR shortcuts to the connected accessibility service.
 *
 * This is deliberately not an Intent/broadcast command surface. Calls that reach the host
 * must be made on the main thread; the host owns access checks, sensitive-screen checks,
 * shade/window readiness, and the single active OCR session.
 */
object OcrShortcutBroker {
    // Android 10 can select visible accessibility text. Android 11 adds pixels.
    fun supportsScreenText(api: Int): Boolean = api >= android.os.Build.VERSION_CODES.Q

    enum class Source { EDGE, QUICK_SETTINGS }

    enum class Availability {
        READY,
        BUSY,
        SERVICE_OFF,
        CAPTURE_UNSUPPORTED,
        PAUSED,
        SCREEN_UNAVAILABLE
    }

    enum class RequestResult {
        ACCEPTED,
        BUSY,
        SERVICE_OFF,
        CAPTURE_UNSUPPORTED,
        UNAVAILABLE
    }

    private data class Registration(
        val owner: Any,
        val availability: () -> Availability,
        val onRequest: (Source) -> RequestResult,
        val dismissShade: () -> Boolean
    )

    @Volatile private var registration: Registration? = null
    private val listeners = CopyOnWriteArraySet<(Availability) -> Unit>()
    private val registrationLock = Any()

    fun attach(
        owner: Any,
        availability: () -> Availability,
        onRequest: (Source) -> RequestResult,
        dismissShade: () -> Boolean = { false }
    ) {
        synchronized(registrationLock) {
            registration = Registration(owner, availability, onRequest, dismissShade)
        }
        notifyAvailabilityChanged()
    }

    /** An old service instance must not detach a newer connection. */
    fun detach(owner: Any) {
        val changed = synchronized(registrationLock) {
            if (registration?.owner === owner) {
                registration = null
                true
            } else {
                false
            }
        }
        if (changed) notifyAvailabilityChanged()
    }

    fun availability(): Availability {
        val current = registration ?: return Availability.SERVICE_OFF
        return try {
            current.availability()
        } catch (_: RuntimeException) {
            Availability.SERVICE_OFF
        }
    }

    fun request(source: Source): RequestResult {
        val current = registration ?: return RequestResult.SERVICE_OFF
        val state = try {
            current.availability()
        } catch (_: RuntimeException) {
            return RequestResult.SERVICE_OFF
        }
        val blocked = when (state) {
            Availability.READY -> null
            Availability.BUSY -> RequestResult.BUSY
            Availability.SERVICE_OFF -> RequestResult.SERVICE_OFF
            Availability.CAPTURE_UNSUPPORTED -> RequestResult.CAPTURE_UNSUPPORTED
            Availability.PAUSED, Availability.SCREEN_UNAVAILABLE -> RequestResult.UNAVAILABLE
        }
        if (blocked != null) return blocked
        if (registration !== current) return RequestResult.SERVICE_OFF
        return try {
            current.onRequest(source)
        } catch (_: RuntimeException) {
            RequestResult.UNAVAILABLE
        }
    }

    /**
     * The host checks API level and getSystemActions() before performing the specific
     * DISMISS_NOTIFICATION_SHADE action. Never substitute GLOBAL_ACTION_BACK.
     */
    fun dismissNotificationShade(): Boolean {
        val current = registration ?: return false
        return try {
            current.availability() == Availability.READY &&
                registration === current && current.dismissShade()
        } catch (_: RuntimeException) {
            false
        }
    }

    fun addAvailabilityListener(listener: (Availability) -> Unit) {
        listeners.add(listener)
        try {
            listener(availability())
        } catch (_: RuntimeException) {
            // A stale UI observer must not affect the service or other observers.
        }
    }

    fun removeAvailabilityListener(listener: (Availability) -> Unit) {
        listeners.remove(listener)
    }

    fun notifyAvailabilityChanged() {
        val state = availability()
        listeners.forEach { listener ->
            try {
                listener(state)
            } catch (_: RuntimeException) {
                // Listeners are informational; they never own an OCR launch.
            }
        }
    }
}
