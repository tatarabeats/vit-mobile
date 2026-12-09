package com.shunp.vitmobile

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 16kHz / 16bit / Mono PCM 用 WAV ユーティリティ。
 * AudioRecord の連続録音、長無音圧縮、GapFill 切り出しで使用する。
 */
object WavUtil {
    const val SAMPLE_RATE = 16000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16
    const val BYTES_PER_SEC = SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8)
    const val HEADER_SIZE = 44

    private const val FRAME_BYTES_100MS = BYTES_PER_SEC / 10 // 3200 bytes = 100ms
    private const val SILENCE_RUN_KEEP_FRAMES = 2            // 前後 0.2s ずつ残す
    private const val MIN_LONG_SILENCE_FRAMES = 20           // 2.0s 以上の無音を短縮対象
    private const val TRIM_FLOOR_RMS = 120.0
    private const val TARGET_PEAK = 30000
    private const val HIGH_PEAK_THRESHOLD = 28000

    fun buildHeader(pcmDataSize: Long): ByteArray {
        val dataLen = pcmDataSize.coerceAtLeast(0L).coerceAtMost(0xFFFFFFFFL - 36L)
        val totalSize = 36L + dataLen
        val buf = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.put('R'.code.toByte()).put('I'.code.toByte()).put('F'.code.toByte()).put('F'.code.toByte())
        buf.putInt(totalSize.toInt())
        buf.put('W'.code.toByte()).put('A'.code.toByte()).put('V'.code.toByte()).put('E'.code.toByte())
        buf.put('f'.code.toByte()).put('m'.code.toByte()).put('t'.code.toByte()).put(' '.code.toByte())
        buf.putInt(16) // PCM subchunk size
        buf.putShort(1.toShort()) // PCM format
        buf.putShort(CHANNELS.toShort())
        buf.putInt(SAMPLE_RATE)
        buf.putInt(BYTES_PER_SEC)
        buf.putShort((CHANNELS * (BITS_PER_SAMPLE / 8)).toShort())
        buf.putShort(BITS_PER_SAMPLE.toShort())
        buf.put('d'.code.toByte()).put('a'.code.toByte()).put('t'.code.toByte()).put('a'.code.toByte())
        buf.putInt(dataLen.toInt())
        return buf.array()
    }

    fun writeWav(pcmBytes: ByteArray, dst: File) {
        dst.parentFile?.mkdirs()
        FileOutputStream(dst).use { out ->
            out.write(buildHeader(pcmBytes.size.toLong()))
            out.write(pcmBytes)
        }
    }

    fun patchHeader(file: File): Boolean {
        if (!file.exists() || file.length() < HEADER_SIZE) return false
        return try {
            val pcmSize = file.length() - HEADER_SIZE
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(0)
                raf.write(buildHeader(pcmSize))
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun durationSec(file: File): Double? {
        if (!file.exists() || !file.name.endsWith(".wav", ignoreCase = true)) return null
        val len = file.length()
        if (len < HEADER_SIZE) return null
        return (len - HEADER_SIZE).toDouble() / BYTES_PER_SEC
    }

    fun cutWav(src: File, startSec: Double, endSec: Double, dst: File): Boolean {
        if (!src.exists() || src.length() <= HEADER_SIZE) return false
        val pcmLen = src.length() - HEADER_SIZE
        val rawStart = (startSec * BYTES_PER_SEC).toLong() and -2L
        val rawEnd = (endSec * BYTES_PER_SEC).toLong() and -2L
        val startBytes = rawStart.coerceIn(0L, pcmLen)
        val endBytes = rawEnd.coerceIn(startBytes, pcmLen)
        val take = (endBytes - startBytes).toInt()
        if (take <= 0) return false
        return try {
            val buf = ByteArray(take)
            RandomAccessFile(src, "r").use { raf ->
                raf.seek(HEADER_SIZE + startBytes)
                raf.readFully(buf)
            }
            writeWav(buf, dst)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun frameStats(pcm: ByteArray, offset: Int = 0, len: Int = pcm.size - offset): Pair<Double, Int> {
        val start = offset.coerceAtLeast(0)
        val end = minOf(pcm.size, start + len.coerceAtLeast(0))
        if (end - start < 2) return 0.0 to 0
        var sumSq = 0.0
        var count = 0
        var peak = 0
        var i = start
        while (i + 1 < end) {
            val sample = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toInt()
            val a = abs(sample)
            if (a > peak) peak = a
            sumSq += sample.toDouble() * sample.toDouble()
            count++
            i += 2
        }
        if (count == 0) return 0.0 to 0
        return sqrt(sumSq / count) to peak
    }

    fun trimAndNormalizePcm(pcm: ByteArray, minPeak: Int = VoiceGate.AMP_FLOOR): ByteArray? {
        if (pcm.size < 2) return null
        val (_, overallPeak) = frameStats(pcm, 0, pcm.size)
        if (overallPeak < minPeak) return null

        val frameCount = pcm.size / FRAME_BYTES_100MS
        val trimmed = if (frameCount >= MIN_LONG_SILENCE_FRAMES) {
            val rmsList = DoubleArray(frameCount)
            for (f in 0 until frameCount) {
                rmsList[f] = frameStats(pcm, f * FRAME_BYTES_100MS, FRAME_BYTES_100MS).first
            }
            val sorted = rmsList.sorted()
            val p95 = sorted[((sorted.size - 1) * 0.95).toInt().coerceIn(0, sorted.lastIndex)]
            val thr = maxOf(TRIM_FLOOR_RMS, p95 * 0.22)

            val keep = BooleanArray(frameCount) { true }
            var runStart = -1
            for (f in 0..frameCount) {
                val isSilent = f < frameCount && rmsList[f] < thr
                if (isSilent && runStart < 0) {
                    runStart = f
                } else if (!isSilent && runStart >= 0) {
                    val runLen = f - runStart
                    if (runLen >= MIN_LONG_SILENCE_FRAMES) {
                        val dropFrom = runStart + SILENCE_RUN_KEEP_FRAMES
                        val dropTo = f - SILENCE_RUN_KEEP_FRAMES
                        for (k in dropFrom until dropTo) {
                            keep[k] = false
                        }
                    }
                    runStart = -1
                }
            }
            val rem = pcm.size % FRAME_BYTES_100MS
            val keptCount = keep.count { it }
            val out = ByteArray(keptCount * FRAME_BYTES_100MS + rem)
            var wp = 0
            for (f in 0 until frameCount) {
                if (keep[f]) {
                    System.arraycopy(pcm, f * FRAME_BYTES_100MS, out, wp, FRAME_BYTES_100MS)
                    wp += FRAME_BYTES_100MS
                }
            }
            if (rem > 0) {
                System.arraycopy(pcm, frameCount * FRAME_BYTES_100MS, out, wp, rem)
            }
            out
        } else {
            pcm
        }

        if (overallPeak >= HIGH_PEAK_THRESHOLD || overallPeak <= 0) {
            return trimmed
        }
        val scale = TARGET_PEAK.toDouble() / overallPeak.toDouble()
        val out = ByteArray(trimmed.size)
        var i = 0
        while (i + 1 < trimmed.size) {
            val sample = ((trimmed[i + 1].toInt() shl 8) or (trimmed[i].toInt() and 0xFF)).toShort().toInt()
            val scaled = (sample * scale).toInt().coerceIn(-32767, 32767)
            out[i] = (scaled and 0xFF).toByte()
            out[i + 1] = ((scaled ushr 8) and 0xFF).toByte()
            i += 2
        }
        if (trimmed.size % 2 == 1) {
            out[trimmed.lastIndex] = trimmed.last()
        }
        return out
    }
}
