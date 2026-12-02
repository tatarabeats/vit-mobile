package com.shunp.vitmobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GapFillTest {
    /** 100ms ごとの大きさ。voicedSec の範囲だけ声（5000）、他は静か（300） */
    private fun amps(totalSec: Double, vararg voiced: Pair<Double, Double>): List<Int> =
        (0 until (totalSec * 10).toInt()).map { i ->
            val t = (i + 0.5) / 10
            if (voiced.any { t >= it.first && t <= it.second }) 5000 else 300
        }

    @Test fun tailSkippedByWhisperIsFound() {
        // 0〜60秒を話し、Whisper は 0〜20秒の区間しか返さなかった（後半が抜けた）
        val a = amps(60.0, 0.0 to 20.0, 25.0 to 58.0)
        val gaps = GapFill.findGaps(listOf(GapFill.Span(0.0, 10.0), GapFill.Span(10.0, 20.0)), 60.0, a)
        assertEquals(1, gaps.size)
        assertEquals(24.5, gaps[0].start, 0.11)
        assertEquals(58.5, gaps[0].end, 0.11)
    }

    @Test fun middleSkippedIsFound() {
        val a = amps(40.0, 0.0 to 10.0, 14.0 to 22.0, 26.0 to 38.0)
        val segs = listOf(GapFill.Span(0.0, 10.2), GapFill.Span(25.8, 38.2))
        val gaps = GapFill.findGaps(segs, 40.0, a)
        assertEquals(1, gaps.size)
        assertTrue(gaps[0].start in 13.0..14.0 && gaps[0].end in 22.0..23.0)
    }

    @Test fun silenceBetweenSegmentsIsNotResent() {
        // 黙っていた間（声なし）は送り直さない
        val a = amps(30.0, 0.0 to 10.0, 20.0 to 29.0)
        val segs = listOf(GapFill.Span(0.0, 10.0), GapFill.Span(20.0, 29.0))
        assertTrue(GapFill.findGaps(segs, 30.0, a).isEmpty())
    }

    @Test fun shortNoiseInGapIsIgnored() {
        // 隙間に 0.5 秒だけの物音 → 送り直さない
        val a = amps(30.0, 0.0 to 10.0, 15.0 to 15.4, 20.0 to 29.0)
        val segs = listOf(GapFill.Span(0.0, 10.0), GapFill.Span(20.0, 29.0))
        assertTrue(GapFill.findGaps(segs, 30.0, a).isEmpty())
    }

    @Test fun fullyCoveredHasNoGaps() {
        val a = amps(20.0, 0.0 to 19.0)
        assertTrue(GapFill.findGaps(listOf(GapFill.Span(0.0, 19.5)), 20.0, a).isEmpty())
    }

    @Test fun mergeKeepsTimeOrder() {
        val s = GapFill.merge(listOf(0.0 to "はじめ。", 30.0 to "おわり。", 12.0 to "なか。"))
        assertEquals("はじめ。なか。おわり。", s)
    }
}
