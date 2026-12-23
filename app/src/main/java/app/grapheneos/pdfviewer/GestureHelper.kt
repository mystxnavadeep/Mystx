package app.grapheneos.pdfviewer

import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

/*
 * The GestureHelper present a simple gesture api for the PdfViewer
 */

object GestureHelper {
    interface GestureListener {
        fun onTapUp(): Boolean
        fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean
        fun onZoom(scaleFactor: Float, focusX: Float, focusY: Float)
        fun onZoomEnd()
    }

    fun attach(context: Context, gestureView: View, listener: GestureListener): () -> Unit {
        var wasScaling = false

        val scaleDetector = ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    listener.onZoom(detector.scaleFactor, detector.focusX, detector.focusY)
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    listener.onZoomEnd()
                }
            })

        var tapped = false
        val detector = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    val handled = listener.onTapUp()
                    tapped = handled
                    return handled
                }

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float
                ): Boolean {
                    if (wasScaling) return false
                    return listener.onFling(e1, e2, velocityX, velocityY)
                }
            })

        gestureView.setOnTouchListener { view, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                wasScaling = false
            }

            tapped = false
            detector.onTouchEvent(event)
            if (tapped) view.performClick()
            scaleDetector.onTouchEvent(event)

            if (scaleDetector.isInProgress) {
                wasScaling = true
            }

            false
        }
        return { gestureView.setOnTouchListener(null) }
    }
}
