package com.mystx.app.service.ocr

import android.app.Dialog
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.RequiresApi
import com.mystx.app.R
import kotlin.math.roundToInt

/**
 * OCR-only tile. It never starts MainActivity and never sends an exported custom command.
 *
 * The modern path uses the connected service's specific shade-dismiss action. On older
 * systems (or when that system action is unavailable), TileService.showDialog() collapses
 * Quick Settings. Only a focused dialog may complete that handoff; dismissal/cancel alone
 * never requests capture. The service still verifies the actual foreground before capture.
 */
@RequiresApi(Build.VERSION_CODES.N)
class OcrQuickSettingsTileService : TileService() {
    private val handler = Handler(Looper.getMainLooper())
    private var listening = false
    private var destroyed = false
    private var pendingRequest = false
    private var requestGeneration = 0L
    private var collapseDialog: Dialog? = null
    private var unlockTimeout: Runnable? = null
    private var collapseTimeout: Runnable? = null

    private val availabilityListener: (OcrShortcutBroker.Availability) -> Unit = {
        handler.post { renderTile() }
    }

    override fun onStartListening() {
        super.onStartListening()
        listening = true
        OcrShortcutBroker.addAvailabilityListener(availabilityListener)
        renderTile()
    }

    override fun onStopListening() {
        listening = false
        OcrShortcutBroker.removeAvailabilityListener(availabilityListener)
        // Closing the shade is expected during launch; it must not cancel the OCR handoff.
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (destroyed) return
        val state = effectiveAvailability()
        if (state != OcrShortcutBroker.Availability.READY) {
            showAvailabilityMessage(state)
            renderTile()
            return
        }
        if (pendingRequest) {
            toast(R.string.ocr_tile_busy)
            return
        }
        pendingRequest = true
        val generation = ++requestGeneration
        // unlockAndRun deliberately does not callback when the user cancels unlocking.
        // Expire only the pending handoff, never turn a timeout into a capture request.
        unlockTimeout?.let(handler::removeCallbacks)
        unlockTimeout = Runnable {
            if (generation == requestGeneration && collapseDialog == null) {
                pendingRequest = false
                requestGeneration++
            }
        }.also { handler.postDelayed(it, 60_000L) }
        try {
            unlockAndRun {
                handler.post {
                    if (destroyed || generation != requestGeneration || !pendingRequest) return@post
                    unlockTimeout?.let(handler::removeCallbacks)
                    unlockTimeout = null
                    if (isLocked) {
                        pendingRequest = false
                        return@post
                    }
                    val unlockedState = effectiveAvailability()
                    if (unlockedState != OcrShortcutBroker.Availability.READY) {
                        pendingRequest = false
                        showAvailabilityMessage(unlockedState)
                        renderTile()
                        return@post
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        OcrShortcutBroker.dismissNotificationShade()
                    ) {
                        requestOcr(generation)
                    } else {
                        collapseWithTileDialog(generation)
                    }
                }
            }
        } catch (_: RuntimeException) {
            abortPending()
            toast(R.string.ocr_tile_unavailable)
        }
    }

    private fun effectiveAvailability(): OcrShortcutBroker.Availability =
        if (!OcrShortcutBroker.supportsScreenText(Build.VERSION.SDK_INT)) {
            OcrShortcutBroker.Availability.CAPTURE_UNSUPPORTED
        } else {
            OcrShortcutBroker.availability()
        }

    private fun requestOcr(generation: Long) {
        if (destroyed || generation != requestGeneration || !pendingRequest) return
        pendingRequest = false
        val result = OcrShortcutBroker.request(OcrShortcutBroker.Source.QUICK_SETTINGS)
        when (result) {
            OcrShortcutBroker.RequestResult.ACCEPTED -> Unit
            OcrShortcutBroker.RequestResult.BUSY -> toast(R.string.ocr_tile_busy)
            OcrShortcutBroker.RequestResult.SERVICE_OFF -> toast(R.string.ocr_tile_service_off)
            OcrShortcutBroker.RequestResult.CAPTURE_UNSUPPORTED -> toast(R.string.ocr_tile_unsupported)
            OcrShortcutBroker.RequestResult.UNAVAILABLE -> toast(R.string.ocr_tile_unavailable)
        }
        renderTile()
    }

    private fun collapseWithTileDialog(generation: Long) {
        if (destroyed || generation != requestGeneration || isLocked) {
            pendingRequest = false
            return
        }
        val dialog = Dialog(this, android.R.style.Theme_DeviceDefault_Dialog)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)
        dialog.setContentView(TextView(this).apply {
            text = getString(R.string.ocr_tile_opening)
            textSize = 14f
            val padding = (16 * resources.displayMetrics.density).roundToInt()
            setPadding(padding, padding, padding, padding)
        })
        dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        var dialogHadForeground = false
        collapseDialog = dialog
        var focusListener: ViewTreeObserver.OnWindowFocusChangeListener? = null

        dialog.setOnShowListener {
            val decor = dialog.window?.decorView ?: return@setOnShowListener
            val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
                if (hasFocus) {
                    decor.post {
                        if (!destroyed && generation == requestGeneration && pendingRequest &&
                            dialog.isShowing && decor.hasWindowFocus() && !isLocked
                        ) {
                            dialogHadForeground = true
                            dialog.dismiss()
                        }
                    }
                }
            }
            focusListener = listener
            decor.viewTreeObserver.addOnWindowFocusChangeListener(listener)
            if (decor.hasWindowFocus()) listener.onWindowFocusChanged(true)
        }
        dialog.setOnCancelListener { dialogHadForeground = false }
        dialog.setOnDismissListener {
            collapseTimeout?.let(handler::removeCallbacks)
            collapseTimeout = null
            val observer = dialog.window?.decorView?.viewTreeObserver
            val listener = focusListener
            if (observer?.isAlive == true && listener != null) {
                observer.removeOnWindowFocusChangeListener(listener)
            }
            if (collapseDialog === dialog) collapseDialog = null
            val mayLaunch = dialogHadForeground
            dialogHadForeground = false
            if (mayLaunch && !destroyed && generation == requestGeneration) {
                // The dialog has relinquished its window. The host waits for verified
                // application windows; there is no guessed sleep or BACK navigation.
                handler.post { requestOcr(generation) }
            } else if (generation == requestGeneration) {
                pendingRequest = false
            }
        }
        collapseTimeout?.let(handler::removeCallbacks)
        collapseTimeout = Runnable {
            if (collapseDialog === dialog) {
                dialogHadForeground = false
                dialog.dismiss()
                pendingRequest = false
                toast(R.string.ocr_tile_collapse_failed)
            }
        }.also { handler.postDelayed(it, 4_000L) }

        try {
            showDialog(dialog)
        } catch (_: RuntimeException) {
            abortPending()
            toast(R.string.ocr_tile_collapse_failed)
        }
    }

    private fun renderTile() {
        // Android permits Tile updates only between these two listening callbacks.
        if (!listening || destroyed) return
        val tile = qsTile ?: return
        val state = effectiveAvailability()
        tile.label = getString(R.string.ocr_tile_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_ocr_scan)
        tile.state = if (state == OcrShortcutBroker.Availability.READY) {
            Tile.STATE_INACTIVE // An action, not an on/off switch.
        } else {
            Tile.STATE_UNAVAILABLE
        }
        val subtitle = getString(shortStatusMessage(state))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = subtitle
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) tile.stateDescription = subtitle
        tile.contentDescription = getString(R.string.ocr_tile_label) + ". " + subtitle
        try {
            tile.updateTile()
        } catch (_: RuntimeException) {
            // The system may stop listening between this check and its binder update.
        }
    }

    private fun shortStatusMessage(state: OcrShortcutBroker.Availability): Int = when (state) {
        OcrShortcutBroker.Availability.READY -> R.string.ocr_tile_ready
        OcrShortcutBroker.Availability.BUSY -> R.string.ocr_tile_busy_short
        OcrShortcutBroker.Availability.SERVICE_OFF -> R.string.ocr_tile_service_off_short
        OcrShortcutBroker.Availability.CAPTURE_UNSUPPORTED -> R.string.ocr_tile_unsupported_short
        OcrShortcutBroker.Availability.PAUSED -> R.string.ocr_tile_paused
        OcrShortcutBroker.Availability.SCREEN_UNAVAILABLE -> R.string.ocr_tile_screen_unavailable_short
    }

    private fun showAvailabilityMessage(state: OcrShortcutBroker.Availability) {
        toast(when (state) {
            OcrShortcutBroker.Availability.READY -> R.string.ocr_tile_ready
            OcrShortcutBroker.Availability.BUSY -> R.string.ocr_tile_busy
            OcrShortcutBroker.Availability.SERVICE_OFF -> R.string.ocr_tile_service_off
            OcrShortcutBroker.Availability.CAPTURE_UNSUPPORTED -> R.string.ocr_tile_unsupported
            OcrShortcutBroker.Availability.PAUSED -> R.string.ocr_tile_paused
            OcrShortcutBroker.Availability.SCREEN_UNAVAILABLE -> R.string.ocr_tile_screen_unavailable
        })
    }

    private fun toast(message: Int) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun abortPending() {
        pendingRequest = false
        requestGeneration++
        unlockTimeout?.let(handler::removeCallbacks)
        collapseTimeout?.let(handler::removeCallbacks)
        unlockTimeout = null
        collapseTimeout = null
        val dialog = collapseDialog
        collapseDialog = null
        try {
            dialog?.dismiss()
        } catch (_: RuntimeException) {
            // The system may already have removed its tile dialog.
        }
    }

    override fun onTileRemoved() {
        abortPending()
        super.onTileRemoved()
    }

    override fun onDestroy() {
        destroyed = true
        listening = false
        OcrShortcutBroker.removeAvailabilityListener(availabilityListener)
        abortPending()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
