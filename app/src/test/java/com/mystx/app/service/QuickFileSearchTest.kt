package com.mystx.app.service

import org.junit.Assert.*
import org.junit.Test

class QuickFileSearchTest {
    @Test fun matchesFilenameAcrossCaseAndTerms() {
        assertTrue(QuickFileSearch.matches("Resume Nava 2026.pdf", "resume 2026"))
        assertTrue(QuickFileSearch.matches("Resume Nava 2026.pdf", "PDF"))
        assertFalse(QuickFileSearch.matches("Resume Nava 2026.pdf", "resume 2025"))
        assertFalse(QuickFileSearch.matches("Resume Nava 2026.pdf", "   "))
    }
}
