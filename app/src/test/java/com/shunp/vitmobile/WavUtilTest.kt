package com.shunp.vitmobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class WavUtilTest {
    private fun makePcm(seconds: Double, amp: Short): ByteArray {
        val samples = (seconds * WavUtil.SAMPLE_RATE).toInt()
        val out = ByteArray(samples * 2)
        val lo = (amp.toInt() and 0xFF).toByte()
        val hi = ((amp.toInt() ushr 8) and 0xFF).toByte()
        for (i in 0 until samples) {
            out[i * 2] = lo
            out[i * 2 + 1] = hi
        }
        return out
    }

    @Test
    fun writeWavAndDurationAndCutWavWorkAccurately() {
        val dir = Files.createTempDirectory("wavutil-test").toFile()
        try {
            val src = File(dir, "full.wav")
            val pcm = makePcm(3.0, 4000)
            WavUtil.writeWav(pcm, src)
            val dur = WavUtil.durationSec(src)
            assertNotNull(dur)
            assertEquals(3.0, dur!!, 0.001)

            val cut = File(dir, "cut.wav")
            assertTrue(WavUtil.cutWav(src, 0.5, 2.0, cut))
            assertEquals(1.5, WavUtil.durationSec(cut)!!, 0.001)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun trimAndNormalizePcmDropsSilenceOnlyAndCompressesLongPause() {
        val quiet = makePcm(1.0, 50)
        assertNull(WavUtil.trimAndNormalizePcm(quiet))

        val speech1 = makePcm(1.0, 2000)
        val pause = makePcm(3.0, 10)
        val speech2 = makePcm(1.0, 2000)
        val combined = speech1 + pause + speech2
        val out = WavUtil.trimAndNormalizePcm(combined)
        assertNotNull(out)
        // 3.0s pause compressed to ~0.4s -> total ~2.4s (significantly smaller than 5.0s)
        assertTrue(out!!.size < combined.size * 0.65)
        // Peak normalized close to 30000
        val (_, peak) = WavUtil.frameStats(out, 0, out.size)
        assertTrue(peak >= 28000)
    }
}
