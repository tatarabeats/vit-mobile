package com.shunp.vitmobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NumberZeroFixTest {
    @Test
    fun candidateDetection() {
        assertTrue(NumberZeroFix.hasZeroDropCandidate("評価額6117円です"))
        assertTrue(NumberZeroFix.hasZeroDropCandidate("auレバナスが6,117円で"))
        assertTrue(NumberZeroFix.hasZeroDropCandidate("合計67円になる"))
        assertTrue(NumberZeroFix.hasZeroDropCandidate("9385円"))
        assertFalse(NumberZeroFix.hasZeroDropCandidate("2026年12月11日"))
        assertFalse(NumberZeroFix.hasZeroDropCandidate("125.57ドル"))
        assertFalse(NumberZeroFix.hasZeroDropCandidate("16:20に送信"))
        assertFalse(NumberZeroFix.hasZeroDropCandidate("15日に振り込み"))
    }

    @Test
    fun parseJapaneseNumbers() {
        assertEquals(60117L, NumberZeroFix.parseJaNumberToken("6万117"))
        assertEquals(60117L, NumberZeroFix.parseJaNumberToken("六万百十七"))
        assertEquals(60117L, NumberZeroFix.parseJaNumberToken("六万百十十七"))
        assertEquals(10500L, NumberZeroFix.parseJaNumberToken("1万500"))
        assertEquals(10500L, NumberZeroFix.parseJaNumberToken("一万五百"))
        assertEquals(100020L, NumberZeroFix.parseJaNumberToken("10万20"))
        assertEquals(1050L, NumberZeroFix.parseJaNumberToken("1千50"))
        assertEquals(60117L, NumberZeroFix.parseJaNumberToken("60,117"))
    }

    @Test
    fun repairCases() {
        assertEquals("評価額60117円", NumberZeroFix.repair("評価額6117円", "評価額6万117円"))
        assertEquals("評価額60117円", NumberZeroFix.repair("評価額6117円", "評価額六万百十七円"))
        assertEquals("評価額60117円", NumberZeroFix.repair("評価額6117円", "評価額六万百十十七円"))
        assertEquals("評価額60,117円", NumberZeroFix.repair("評価額6,117円", "評価額6万117円"))
        assertEquals("60017円", NumberZeroFix.repair("617円", "6万17円"))
        assertEquals("60007円", NumberZeroFix.repair("67円", "6万7円"))
        assertEquals("9385円", NumberZeroFix.repair("9385円", "9385円"))
        assertEquals("8450円", NumberZeroFix.repair("8450円", "8,450円"))
        assertEquals(
            "2026年と125.57ドルと15日",
            NumberZeroFix.repair("2026年と125.57ドルと15日", "20260年と12557ドルと150日")
        )
    }
}
