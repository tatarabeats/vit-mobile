package com.shunp.vitmobile

import java.util.concurrent.ConcurrentHashMap

/**
 * PC版（app_core.py）と同一の録音中ストリーミング分割・先読み・句読点スキップ・
 * チャンク結合・モデル別クールダウン管理ロジック。Android 依存なし。
 */
object StreamChunker {
    const val ENABLE_PROVISIONAL = false
    const val MIN_CHUNK_SEC = 12.0
    const val PAUSE_SEC = 0.45
    const val MAX_CHUNK_SEC = 28.0
    const val MIN_VOICED_SEC = 0.8
    const val PROVISIONAL_PAUSE_SEC = 0.25
    const val PROVISIONAL_MIN_INTERVAL_MS = 2500L

    data class Levels(val thrLow: Double, val thr: Double)

    fun levels(historyRms: List<Double>, curRms: List<Double>): Levels? {
        val total = historyRms.size + curRms.size
        if (total == 0) return null
        val all = ArrayList<Double>(total)
        all.addAll(historyRms)
        all.addAll(curRms)
        all.sort()
        val p20 = all[((all.size - 1) * 0.20).toInt().coerceIn(0, all.lastIndex)]
        val p90 = all[((all.size - 1) * 0.90).toInt().coerceIn(0, all.lastIndex)]
        if (p90 <= p20 * 1.5) return null
        val thrLow = maxOf(p20 * 1.6, p20 + 0.06 * (p90 - p20))
        val thr = p20 + 0.2 * (p90 - p20)
        return Levels(thrLow = thrLow, thr = thr)
    }

    fun findCutFrame(
        historyRms: List<Double>,
        curRms: List<Double>,
        frameSec: Double = 0.05
    ): Int? {
        val needFrames = ((MIN_CHUNK_SEC + PAUSE_SEC) / frameSec).toInt()
        if (curRms.size < needFrames) return null

        val minStart = (MIN_CHUNK_SEC / frameSec).toInt()
        val lv = levels(historyRms, curRms)
        var cut: Int? = null
        var quiet: BooleanArray? = null

        if (lv != null) {
            val pauseFrames = maxOf(1, (PAUSE_SEC / frameSec).toInt())
            val q = BooleanArray(curRms.size) { curRms[it] < lv.thrLow }
            quiet = q
            var run = 0
            for (k in curRms.lastIndex downTo minStart) {
                if (q[k]) {
                    run++
                } else {
                    if (run >= pauseFrames) {
                        cut = k + 1 + run / 2
                        break
                    }
                    run = 0
                }
            }
            if (cut == null && run >= pauseFrames) {
                cut = minStart + run / 2
            }
        }
        if (cut == null && curRms.size * frameSec >= MAX_CHUNK_SEC) {
            var bestIdx = minStart
            var minVal = curRms[minStart]
            for (k in (minStart + 1) until curRms.size) {
                if (curRms[k] < minVal) {
                    minVal = curRms[k]
                    bestIdx = k
                }
            }
            cut = bestIdx
        }
        if (cut == null || cut < minStart) return null
        if (quiet != null) {
            var voiced = 0
            for (i in 0 until cut) {
                if (!quiet[i]) voiced++
            }
            if (voiced * frameSec < MIN_VOICED_SEC) return null
        }
        return cut
    }

    fun shouldTriggerProvisional(
        curRms: List<Double>,
        thrLow: Double,
        cutBaseFrame: Int,
        lastVoiceSentFrame: Int,
        nowMs: Long,
        lastProvMs: Long,
        frameSec: Double = 0.05,
        allowProvisional: Boolean = ENABLE_PROVISIONAL
    ): Int? {
        if (!allowProvisional) return null
        if (nowMs - lastProvMs < PROVISIONAL_MIN_INTERVAL_MS) return null
        val pq = maxOf(1, (PROVISIONAL_PAUSE_SEC / frameSec).toInt())
        if (curRms.size <= pq) return null
        for (i in (curRms.size - pq) until curRms.size) {
            if (curRms[i] >= thrLow) return null
        }
        var lastVoicedIdx = -1
        for (i in curRms.lastIndex downTo 0) {
            if (curRms[i] >= thrLow) {
                lastVoicedIdx = i
                break
            }
        }
        if (lastVoicedIdx < 0) return null
        val lastVoice = cutBaseFrame + lastVoicedIdx + 1
        if (lastVoice <= lastVoiceSentFrame) return null
        return lastVoice
    }

    fun canSkipPunctLlm(text: String, dictWords: List<String> = emptyList()): Boolean {
        if (text.isBlank()) return true
        if ('?' in text || '？' in text) return false
        val cleanDict = dictWords.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanDict.isNotEmpty() && text.length >= 4 && cleanDict.none { it in text }) {
            return false
        }
        if (text.length <= 12) return true
        val hasPunct = '、' in text || '。' in text
        if (!hasPunct) return false
        if (text.length < 40) return true
        val punctCount = text.count { it in "。、．，" }
        return punctCount * 35 >= text.length
    }

    fun joinPunctChunks(rawList: List<String>, fixedList: List<String>): String {
        val out = StringBuilder()
        var prevRaw = ""
        for (i in rawList.indices) {
            val raw = rawList[i]
            val fixed = fixedList.getOrElse(i) { "" }
            if (fixed.isBlank()) {
                prevRaw += raw
                continue
            }
            val cur = out.toString()
            val prevEndedSentence = prevRaw.trimEnd().lastOrNull()?.let { it in "。．?？!！" } == true
            val nextStartsHiragana = fixed.trimStart().firstOrNull()?.let { it in '\u3041'..'\u309F' } == true
            if ((cur.endsWith("。") || cur.endsWith("．")) && !prevEndedSentence && nextStartsHiragana) {
                out.deleteCharAt(out.length - 1)
            }
            out.append(fixed)
            prevRaw = raw
        }
        return out.toString()
    }

    class ModelCooldown(
        private val defaultCooldownMs: Long = 20_000L,
        private val maxCooldownMs: Long = 120_000L
    ) {
        private val untilMs = ConcurrentHashMap<String, Long>()

        fun markRateLimited(
            model: String,
            retryAfterHeader: String? = null,
            nowMs: Long = System.currentTimeMillis()
        ) {
            val parsed = retryAfterHeader?.trim()?.toDoubleOrNull()
            val waitMs = if (parsed != null) {
                (parsed * 1000.0).toLong().coerceIn(2_000L, maxCooldownMs)
            } else {
                defaultCooldownMs
            }
            untilMs[model] = nowMs + waitMs
        }

        fun isAvailable(model: String, nowMs: Long = System.currentTimeMillis()): Boolean =
            nowMs >= (untilMs[model] ?: 0L)

        fun untilTimestamp(model: String): Long = untilMs[model] ?: 0L

        fun restoreUntil(model: String, until: Long) {
            if (until > 0L) untilMs[model] = until
        }

        fun anyAvailable(models: List<String>, nowMs: Long = System.currentTimeMillis()): Boolean =
            models.any { isAvailable(it, nowMs) }

        fun orderedAvailable(
            preferred: String,
            models: List<String>,
            nowMs: Long = System.currentTimeMillis()
        ): List<String> {
            val order = if (preferred in models) {
                listOf(preferred) + models.filter { it != preferred }
            } else {
                models
            }
            return order.filter { isAvailable(it, nowMs) }
        }
    }
}
