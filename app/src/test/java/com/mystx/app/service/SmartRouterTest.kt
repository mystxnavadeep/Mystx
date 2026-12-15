package com.mystx.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartRouterTest {
    @Test fun classifiesShortWritingAndReasoning() {
        assertEquals(SmartRouter.Task.FAST_TEXT, SmartRouter.classify("Fix grammar", 20))
        assertEquals(SmartRouter.Task.REASONING, SmartRouter.classify("Solve this math problem", 20))
        assertEquals(SmartRouter.Task.GENERAL, SmartRouter.classify("Summarize", 8000))
    }
    @Test fun prefersOnlyRecognizedTaskMatches() {
        assertTrue(SmartRouter.score("gemini-flash", SmartRouter.Task.FAST_TEXT) >
            SmartRouter.score("gemini-pro", SmartRouter.Task.FAST_TEXT))
        assertTrue(SmartRouter.score("gemini-pro", SmartRouter.Task.REASONING) >
            SmartRouter.score("gemini-flash", SmartRouter.Task.REASONING))
        assertEquals(0, SmartRouter.score("unknown-model", SmartRouter.Task.GENERAL))
    }
}
