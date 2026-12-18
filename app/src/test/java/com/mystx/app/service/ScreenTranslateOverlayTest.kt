package com.mystx.app.service

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * UI ownership and request routing only. Android/OEM permission enforcement, real screenshots,
 * recognizer accuracy and accessibility-window changes still need device tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    manifest = Config.NONE,
    application = Application::class,
    qualifiers = "w360dp-h720dp-mdpi"
)
@LooperMode(LooperMode.Mode.PAUSED)
class ScreenTranslateOverlayTest {
    private data class Request(
        val mode: LensMode,
        val crop: Rect,
        val fallback: List<ScreenTextBlock>,
        val onResult: (LensResult) -> Unit
    )

    private lateinit var app: Application
    private lateinit var clipboard: ClipboardManager
    private lateinit var overlay: ScreenTranslateOverlay
    private lateinit var source: Bitmap
    private val requests = ArrayList<Request>()
    private var cancellations = 0
    private var dismissals = 0

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("mystx_lens_translate", Context.MODE_PRIVATE)
            .edit().clear().commit()
        clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("existing", "unchanged"))
        overlay = ScreenTranslateOverlay(app, Handler(Looper.getMainLooper()))
        source = Bitmap.createBitmap(360, 720, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
    }

    @After
    fun tearDown() {
        overlay.dismiss()
        if (!source.isRecycled) source.recycle()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun copyBeforeResultRequestsLocalExtractionWithoutCopyingAccessibilityFallback() {
        val root = show()
        textView(root, "Copy").performClick()

        assertEquals(1, requests.size)
        assertEquals(LensMode.EXTRACT, requests.single().mode)
        assertTrue(requests.single().crop.width() > 0)
        assertTrue(requests.single().crop.height() > 0)
        assertEquals("unchanged", copiedText())
    }

    @Test
    fun cancelledActionIgnoresItsLateResultAndNextCopyStartsAnotherExtraction() {
        val root = show()
        textView(root, "Copy").performClick()
        val obsolete = requests.single()
        textView(root, "Cancel").performClick()
        assertEquals(1, cancellations)

        obsolete.onResult(extraction("obsolete text"))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(views(root).filterIsInstance<TextView>().any { it.text.toString() == "obsolete text" })
        assertEquals("unchanged", copiedText())

        textView(root, "Copy").performClick()
        assertEquals(2, requests.size)
        assertEquals(LensMode.EXTRACT, requests.last().mode)
        assertEquals("unchanged", copiedText())
    }

    @Test
    fun closingDuringCopyIgnoresLateResultsInsteadOfChangingTheClipboard() {
        val root = show()
        textView(root, "Copy").performClick()
        val obsolete = requests.single()
        textView(root, "Close").performClick()
        assertNull(attachedRoot())
        assertEquals(1, dismissals)

        obsolete.onResult(extraction("late copy"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("unchanged", copiedText())
        assertNull(attachedRoot())
    }

    @Test
    fun copyRetainsRepeatedLinesOperatorsAndLineBreaksFromTheRecognizedResult() {
        val root = show()
        textView(root, "Copy").performClick()
        val expected = "1\n1\n+\nx² + y²\n= 25"
        val repeated = listOf(
            ScreenTextBlock("1", Rect(40, 180, 50, 200)),
            ScreenTextBlock("1", Rect(70, 180, 80, 200)),
            ScreenTextBlock("+", Rect(50, 210, 60, 230)),
            ScreenTextBlock("x² + y²\n= 25", Rect(40, 240, 180, 290))
        )
        requests.single().onResult(LensResult.Extraction(repeated, expected))
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(expected, copiedText())
        assertTrue(clipboard.primaryClipDescription?.extras
            ?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
        assertNull(attachedRoot())
        assertEquals(1, dismissals)
    }

    @Test
    fun dismissRemovesPendingWindowExactlyOnceBeforeFirstAttachment() {
        val realManager = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        var pending: View? = null
        var removals = 0
        val manager = object : WindowManager by realManager {
            override fun addView(view: View, params: ViewGroup.LayoutParams) {
                pending = view
            }

            override fun removeViewImmediate(view: View) {
                assertSame(pending, view)
                pending = null
                removals++
            }
        }
        val context = object : ContextWrapper(app) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.WINDOW_SERVICE) manager else super.getSystemService(name)
        }
        overlay = ScreenTranslateOverlay(context, Handler(Looper.getMainLooper()))
        val root = show()
        assertSame(root, pending)
        assertFalse(root.isAttachedToWindow)
        overlay.dismiss()
        overlay.dismiss()
        assertNull(pending)
        assertEquals(1, removals)
        assertEquals(1, dismissals)
    }

    @Test
    fun dismissalClearsThePreviewBeforeTheCallerRecyclesItsScreenshot() {
        val root = show()
        val preview = views(root).filterIsInstance<ImageView>().single()
        assertNotNull(preview.drawable)

        overlay.dismiss()
        assertNull(preview.drawable)
        assertNull(attachedRoot())
        assertFalse(source.isRecycled)

        source.recycle()
        assertTrue(source.isRecycled)
    }

    @Test
    fun extractAutomaticallyScansEntireScreenshotAndSelectAllCopiesEdges() {
        val root = show(LensMode.EXTRACT)
        shadowOf(Looper.getMainLooper()).idle()
        val request = requests.single()
        assertEquals(Rect(0, 0, 360, 720), request.crop)
        assertEquals(LensMode.EXTRACT, request.mode)
        assertEquals("accessibility fallback", request.fallback.single().text)
        val result = listOf(
            ScreenTextBlock("top", Rect(5, 5, 70, 25)),
            ScreenTextBlock("bottom", Rect(5, 680, 100, 710))
        )
        request.onResult(LensResult.Extraction(result, "top\nbottom"))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(textView(root, "Copy").isEnabled)
        textView(root, "Select all").performClick()
        assertTrue(textView(root, "Copy").isEnabled)
        textView(root, "Copy").performClick()
        assertEquals("top\nbottom", copiedText())
    }

    @Test
    fun visibleAppTextStillHighlightsAndIsAvailableToCropActions() {
        val root = show()
        textView(root, "Copy").performClick()
        val request = requests.single()
        assertEquals("accessibility fallback", request.fallback.single().text)
        request.onResult(LensResult.Extraction(request.fallback, "accessibility fallback", true))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("accessibility fallback", copiedText())
    }

    @Test
    fun accessibleTextOnlyModeStillAllowsFullScreenSelection() {
        val root = show(LensMode.EXTRACT, withScreenshot = false)
        shadowOf(Looper.getMainLooper()).idle()
        val request = requests.single()
        assertEquals(Rect(0, 0, 360, 720), request.crop)
        assertEquals("accessibility fallback", request.fallback.single().text)
        request.onResult(LensResult.Extraction(request.fallback, "accessibility fallback", true))
        shadowOf(Looper.getMainLooper()).idle()
        textView(root, "Select all").performClick()
        textView(root, "Copy").performClick()
        assertEquals("accessibility fallback", copiedText())
    }

    private fun show(mode: LensMode = LensMode.TRANSLATE, withScreenshot: Boolean = true): View {
        overlay.show(
            blocks = listOf(ScreenTextBlock("accessibility fallback", Rect(60, 220, 240, 260))),
            screenshot = if (withScreenshot) source else null,
            sourceWidth = source.width,
            sourceHeight = source.height,
            initialMode = mode,
            onDismissed = { dismissals++ },
            onCancelAction = { cancellations++ }
        ) { mode, crop, fallback, _, _, onResult ->
            requests.add(Request(mode, Rect(crop), fallback, onResult))
        }
        val root = checkNotNull(attachedRoot()) { "The test overlay did not attach to WindowManager." }
        root.measure(
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, 360, 720)
        return root
    }

    private fun extraction(text: String): LensResult.Extraction =
        LensResult.Extraction(listOf(ScreenTextBlock(text, Rect(40, 180, 250, 240))), text)

    private fun copiedText(): String? =
        clipboard.primaryClip?.getItemAt(0)?.text?.toString()

    private fun attachedRoot(): View? =
        ScreenTranslateOverlay::class.java.getDeclaredField("rootOverlay").let { field ->
            field.isAccessible = true
            field.get(overlay) as? View
        }

    private fun textView(root: View, label: String): TextView =
        views(root).filterIsInstance<TextView>().first { it.text.toString() == label }

    private fun views(root: View): List<View> {
        val result = ArrayList<View>()
        fun add(view: View) {
            result.add(view)
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) add(view.getChildAt(index))
            }
        }
        add(root)
        return result
    }
}
