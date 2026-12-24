package com.shunp.vitmobile

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AntigravitySentGuardTest {
    @Test fun clearsOnlyWhenConfirmedAndExactSameText() {
        assertTrue(AntigravitySentGuard.shouldClearDuplicate("同じ文章 です", "同じ文章です", confirmedSent = true))
        assertFalse(AntigravitySentGuard.shouldClearDuplicate("同じ文章です", "同じ文章です", confirmedSent = false))
        assertFalse(AntigravitySentGuard.shouldClearDuplicate("別の文章", "同じ文章です", confirmedSent = true))
        assertFalse(AntigravitySentGuard.shouldClearDuplicate("", "同じ文章です", confirmedSent = true))
        assertFalse(AntigravitySentGuard.shouldClearDuplicate(null, "同じ文章です", confirmedSent = true))
    }

    @Test fun normalizedEqualityIgnoresWhitespaceAndLineBreaks() {
        assertTrue(AntigravitySentGuard.sameNormalized("あいう\n  えお", "あいうえお"))
        assertTrue(AntigravitySentGuard.shouldClearDuplicate("はい", "はい", confirmedSent = true))
        assertFalse(AntigravitySentGuard.sameNormalized("あいう", "あいうえ"))
        assertFalse(AntigravitySentGuard.sameNormalized("   ", "   "))
    }
}
