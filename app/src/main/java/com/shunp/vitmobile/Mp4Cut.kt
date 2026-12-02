package com.shunp.vitmobile

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * 録音（m4a / AAC）の一部を、作り直さずにそのまま切り出す（GapFill で送り直す所）。
 * AAC は 1 コマ 64ms（16kHz）なので、切り出しの位置はその単位でずれる。
 */
object Mp4Cut {
    private fun audioTrack(ex: MediaExtractor): Int {
        for (i in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) return i
        }
        return -1
    }

    fun durationSec(src: File): Double? {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(src.absolutePath)
            val t = audioTrack(ex)
            if (t < 0) return null
            val f = ex.getTrackFormat(t)
            if (!f.containsKey(MediaFormat.KEY_DURATION)) null
            else f.getLong(MediaFormat.KEY_DURATION) / 1e6
        } catch (_: Exception) {
            null
        } finally {
            ex.release()
        }
    }

    fun cut(src: File, startUs: Long, endUs: Long, dst: File): Boolean {
        val ex = MediaExtractor()
        var mux: MediaMuxer? = null
        var started = false
        var written = 0
        try {
            ex.setDataSource(src.absolutePath)
            val t = audioTrack(ex)
            if (t < 0) return false
            ex.selectTrack(t)
            val fmt = ex.getTrackFormat(t)
            val m = MediaMuxer(dst.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            mux = m
            val out = m.addTrack(fmt)
            m.start()
            started = true
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val size = if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
                maxOf(fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE), 64 * 1024) else 256 * 1024
            val buf = ByteBuffer.allocate(size)
            val info = MediaCodec.BufferInfo()
            var first = -1L
            while (true) {
                buf.clear()
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                val ts = ex.sampleTime
                if (ts > endUs) break
                if (ts >= startUs) {
                    if (first < 0) first = ts
                    info.set(0, n, ts - first, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    m.writeSampleData(out, buf, info)
                    written++
                }
                ex.advance()
            }
            return written > 0
        } catch (e: Exception) {
            android.util.Log.d("VIT", "mp4 cut failed: ${e.message}")
            return false
        } finally {
            try { if (started) mux?.stop() } catch (_: Exception) {}
            try { mux?.release() } catch (_: Exception) {}
            ex.release()
        }
    }
}
