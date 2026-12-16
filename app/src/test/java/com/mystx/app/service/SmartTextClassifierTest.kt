package com.mystx.app.service

import org.junit.Assert.*
import org.junit.Test

class SmartTextClassifierTest {
    @Test fun phoneSuggestionAndName() {
        val result = SmartTextClassifier.classify("Ravi — +91 98765 43210")
        assertEquals(listOf("+919876543210"), result.phones)
        assertEquals("Ravi", SmartTextClassifier.proposedName("Ravi — +91 98765 43210", "+919876543210"))
    }

    @Test fun linksAndEmailsAreNotPhoneNumbers() {
        val result = SmartTextClassifier.classify("https://example.com/9876543210 user9876543210@example.com")
        assertTrue(result.phones.isEmpty())
        assertEquals(listOf("https://example.com/9876543210"), result.links)
        assertEquals(listOf("user9876543210@example.com"), result.emails)
    }

    @Test fun arithmeticDoesNotBecomeContact() {
        val result = SmartTextClassifier.classify("9876543210 + 5")
        assertTrue(result.calculate)
        assertTrue(result.phones.isEmpty())
    }

    @Test fun invalidPhoneNumbersAreRejected() {
        assertNull(SmartTextClassifier.normalizePhone("123"))
        assertNull(SmartTextClassifier.normalizePhone("0000000000"))
        assertNull(SmartTextClassifier.normalizePhone("12+34567890"))
        assertEquals("+919876543210", SmartTextClassifier.normalizePhone("+91 (98765) 43210"))
    }

    @Test fun oversizedSelectionProducesNoSuggestions() {
        val result = SmartTextClassifier.classify("x".repeat(16001))
        assertTrue(result.phones.isEmpty())
        assertTrue(result.links.isEmpty())
        assertTrue(result.emails.isEmpty())
        assertFalse(result.calculate)
    }
}
