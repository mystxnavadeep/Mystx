package com.mystx.app.service

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import com.mystx.app.api.AiPrompts
import com.mystx.app.api.MystxCloudClient
import com.mystx.app.manager.CommandManager
import com.mystx.app.model.GeminiModels
import com.mystx.app.model.HistoryManager
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CommandBarTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Test fun attachedAndSpacedCommandsUseTheSamePrefix() {
        val manager = CommandManager(app)
        for (gap in listOf("", " ")) {
            val draft = "Eme chestunavuu$gap"
            for (token in listOf("?", "?h", "?he", "?hen")) {
                assertEquals(token, manager.partialTrigger(draft + token))
            }
            assertEquals("?heng", manager.findCommand(draft + "?heng")?.trigger)
            assertEquals("?human", manager.findCommand(draft + "?human")?.trigger)
        }
        assertNull(manager.partialTrigger("https://example.org/?he"))
        assertNull(manager.findCommand("https://example.org/?human"))
        assertNull(manager.partialTrigger("hello??he"))
        assertNull(manager.partialTrigger("hello?he "))
        manager.setTriggerPrefix("/")
        assertEquals("/hu", manager.partialTrigger("draft/hu"))
    }

    @Test fun typingOnTheKeyboardKeepsTheSameWindowAndTapsTheLatestSuggestion() {
        val bar = CommandAutocompleteOverlay(app, Handler(Looper.getMainLooper()))
        val manager = CommandManager(app)
        val taps = mutableListOf<String>()
        fun container(): FrameLayout? = ReflectionHelpers.getField(bar, "currentContainer")
        fun show(token: String) {
            bar.show(manager.getCommands().filter { it.trigger.startsWith(token) }, 620) {
                taps.add(it.trigger)
            }
            shadowOf(Looper.getMainLooper()).idle()
        }
        try {
            show("?")
            val window = checkNotNull(container())
            val params = window.layoutParams as WindowManager.LayoutParams
            assertEquals(0, params.flags and WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
            for (token in listOf("?h", "?he", "?hen")) {
                val outside = MotionEvent.obtain(0, 0, MotionEvent.ACTION_OUTSIDE, 0f, 0f, 0)
                try { window.dispatchTouchEvent(outside) } finally { outside.recycle() }
                show(token)
                assertSame(window, container())
            }
            val row = ReflectionHelpers.getField<LinearLayout>(bar, "currentPillRow")
            assertEquals(1, row.childCount)
            assertTrue(row.getChildAt(0).performClick())
            assertEquals(listOf("?heng"), taps)
        } finally {
            bar.dismiss()
        }
    }

    @Test fun regenerateIsSingleUseAndExpiresWithTheBar() {
        val bar = CommandAutocompleteOverlay(app, Handler(Looper.getMainLooper()))
        val target = RegenerateTarget("chat", 4, "input", "answer")
        var taps = 0
        fun show(): android.view.View {
            bar.showRegenerate(target, 620) { taps++ }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(target, bar.retryTarget)
            return ReflectionHelpers.getField<LinearLayout>(bar, "currentPillRow").getChildAt(0)
        }
        try {
            val button = show()
            button.performClick()
            button.performClick()
            assertEquals(1, taps)
            assertNull(bar.retryTarget)
            val expired = show()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(9))
            assertNull(bar.retryTarget)
            expired.performClick()
            assertEquals(1, taps)
            show().performClick()
            assertEquals(2, taps)
        } finally {
            bar.dismiss()
        }
    }

    @Test fun retryRequiresExactEditorAndUneditedDraft() {
        val target = RegenerateTarget("chat", 4, "input", "answer")
        assertTrue(target.matches("chat", 4, "input", "answer"))
        assertFalse(target.matches("mail", 4, "input", "answer"))
        assertFalse(target.matches("chat", 5, "input", "answer"))
        assertFalse(target.matches("chat", 4, "other", "answer"))
        assertFalse(target.matches("chat", 4, "input", "answer "))
        assertFalse(target.matches("chat", 4, "input", null))
    }

    @Test fun regenerationSkipsHistoryButOnlySuccessfulReplacementSupersedesIt() {
        HistoryManager.clear(app)
        val key = HistoryManager.cacheKey(app, "translate")
        fun save(answer: String) = HistoryManager.addEntry(app, "draft", "?heng", answer, false, key)
        fun lookup(fresh: Boolean) = HistoryManager.findCachedResponse(
            app, "draft", "?heng", cacheKey = key, forceFresh = fresh
        )
        try {
            save("old")
            assertNull(lookup(true))
            assertEquals("old", lookup(false))
            save("revised")
            assertEquals("revised", lookup(false))
            assertEquals(1, HistoryManager.getHistory(app).size)
            assertNull(lookup(true))
        } finally {
            HistoryManager.clear(app)
        }
    }

    @Test fun hinglishTranslatesInsteadOfReplyingAndRespectsCustomCommands() {
        val task = AiPrompts.command(AiPrompts.defaults.getValue("heng"), "?heng")
        assertTrue(task.contains("second person"))
        assertTrue(task.contains("Never answer a question"))
        assertTrue(task.contains("Kya kar rahe ho?"))
        assertEquals("My template", AiPrompts.command("My template", "?heng"))
    }

    @Test fun providerOutageSwitchesOnceWithinMystx() = runBlocking {
        val attempts = mutableListOf<String>()
        val result = MystxCloudClient.requestCloudText("gemini-2.5-flash-lite") { model ->
            attempts.add(model)
            if (attempts.size == 1) 503 to outage else 200 to """{"text":"done"}"""
        }
        assertEquals(200, result.first)
        assertEquals(GeminiModels.DEFAULT, attempts.first())
        assertEquals(2, attempts.distinct().size)
        assertTrue(attempts.all { it in GeminiModels.ALL })
    }

    @Test fun noReplayOnQuotaAuthTimeoutOrSuccessfulOutput() = runBlocking {
        for (status in listOf(0, 400, 401, 403, 429, 200)) {
            var count = 0
            MystxCloudClient.requestCloudText(GeminiModels.DEFAULT) {
                count++
                status to if (status == 200) """{"text":"ok"}""" else outage
            }
            assertEquals(1, count)
        }
    }

    companion object {
        private const val outage = """{"error":"All AI providers failed or are temporarily unavailable"}"""
    }
}
