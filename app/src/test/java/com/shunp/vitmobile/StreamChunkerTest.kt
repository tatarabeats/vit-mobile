package com.shunp.vitmobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamChunkerTest {
    @Test
    fun noCutBefore12Seconds() {
        val rms = List(200) { 2500.0 } + List(15) { 80.0 } // 10s speech + 0.75s pause = 10.75s
        assertNull(StreamChunker.findCutFrame(emptyList(), rms))
    }

    @Test
    fun cutsAtMidpointOfPauseAfter12Seconds() {
        // 3s silence + 9.5s voiced + 0.5s (10 frames) pause + 1.0s voiced -> 280 frames total
        val rms = List(60) { 80.0 } + List(190) { 2500.0 } + List(10) { 80.0 } + List(20) { 2500.0 }
        val cut = StreamChunker.findCutFrame(emptyList(), rms)
        assertNotNull(cut)
        // Pause spans frames 250..259 -> midpoint is 255
        assertEquals(255, cut)
    }

    @Test
    fun forcesCutAt28SecondsWhenNoPauseOccurs() {
        // 28.5s (570 frames) continuous speech with a quiet dip at frame 320
        val rms = MutableList(570) { 2500.0 }
        rms[320] = 1900.0
        // Add tiny floor frames in history so p90 > p20 * 1.5
        val history = List(40) { 80.0 }
        val cut = StreamChunker.findCutFrame(history, rms)
        assertEquals(320, cut)
    }

    @Test
    fun joinPunctChunksDropsMidSentencePeriodBeforeHiraganaAndKeepsQuestion() {
        val raw = listOf("今日はですね", "ちょっと長く話してみます？", "ところで")
        val fixed = listOf("今日はですね。", "ちょっと長く話してみます？", "ところで。")
        val joined = StreamChunker.joinPunctChunks(raw, fixed)
        assertEquals("今日はですねちょっと長く話してみます？ところで。", joined)
    }

    @Test
    fun canSkipPunctLlmRespectsQuestionsDictAndPunctDensity() {
        assertFalse(StreamChunker.canSkipPunctLlm("これって本当ですか？", emptyList()))
        assertFalse(StreamChunker.canSkipPunctLlm("今日はミルトコを使いました。", listOf("アンチグラビティ")))
        assertTrue(StreamChunker.canSkipPunctLlm("今日はアンチグラビティを使いました。", listOf("アンチグラビティ")))
        assertFalse(StreamChunker.canSkipPunctLlm("あ".repeat(60) + "。", emptyList()))
        assertTrue(StreamChunker.canSkipPunctLlm("あ".repeat(25) + "、" + "い".repeat(25) + "。", emptyList()))
    }

    @Test
    fun modelCooldownSkipsRateLimitedAndRecoversAfterExpiry() {
        val cd = StreamChunker.ModelCooldown(defaultCooldownMs = 20_000L)
        val models = listOf("m1", "m2", "m3")
        cd.markRateLimited("m1", retryAfterHeader = "30", nowMs = 1_000L)
        assertFalse(cd.isAvailable("m1", nowMs = 10_000L))
        assertEquals(listOf("m2", "m3"), cd.orderedAvailable("m1", models, nowMs = 10_000L))
        assertTrue(cd.isAvailable("m1", nowMs = 31_000L))
        assertEquals(listOf("m1", "m2", "m3"), cd.orderedAvailable("m1", models, nowMs = 31_000L))
    }

    @Test
    fun provisionalDisabledByDefaultAndLongSttCooldownSupported() {
        assertFalse(StreamChunker.ENABLE_PROVISIONAL)
        val rms = List(100) { 2500.0 } + List(10) { 80.0 }
        assertNull(
            StreamChunker.shouldTriggerProvisional(
                curRms = rms,
                thrLow = 200.0,
                cutBaseFrame = 0,
                lastVoiceSentFrame = 0,
                nowMs = 10_000L,
                lastProvMs = 0L
            )
        )
        val sttCd = StreamChunker.ModelCooldown(defaultCooldownMs = 60_000L, maxCooldownMs = 60_000L)
        sttCd.markRateLimited("whisper-large-v3", retryAfterHeader = "864", nowMs = 1_000L)
        assertFalse(sttCd.isAvailable("whisper-large-v3", nowMs = 30_000L))
        assertTrue(sttCd.isAvailable("whisper-large-v3", nowMs = 61_000L))
        val savedUntil = sttCd.untilTimestamp("whisper-large-v3")
        assertEquals(61_000L, savedUntil)
        val restoredCd = StreamChunker.ModelCooldown(defaultCooldownMs = 60_000L, maxCooldownMs = 60_000L)
        restoredCd.restoreUntil("whisper-large-v3", savedUntil)
        assertFalse(restoredCd.isAvailable("whisper-large-v3", nowMs = 30_000L))
        assertTrue(restoredCd.isAvailable("whisper-large-v3", nowMs = 61_000L))
    }

    @Test
    fun pcSttTokenMatchesSha256Derivation() {
        assertEquals(
            "ce1925784ee5c7f6f6279939e194885f27a12f1d69ff09fc3393e3e94916a3f9",
            VoiceRecorder.pcSttToken("test-key")
        )
        assertEquals("", VoiceRecorder.pcSttToken("  "))
    }

    @Test
    fun orphanTimestampParsesPendingRecFilename() {
        val f = java.io.File("pending_rec_1765781234567.wav")
        assertEquals(1765781234567L, PendingRec.timestampFromAudioName(f))
    }
}
