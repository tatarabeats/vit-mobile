package com.shunp.vitmobile

import java.util.Locale

/**
 * 日本語の音声認識で「6万117円」→「6117円」のように千の位などの0が落ちる現象を
 * whisper-large-v3-turbo（万・千・百表記ヒント付き）の結果と突き合わせて修復する。
 */
object NumberZeroFix {
    const val NUM_VERIFY_PROMPT =
        "一万二百円、三万五十円、五万百三十円、七万二十円のように万・千・百をそのまま表記します。"

    private val ZERO_DROP_CANDIDATE_RE =
        Regex("""(?<![\d.:])(\d,\d{3}|\d{2,4})(?![\d.:])(\s*(?:円|ドル))?""")
    private val JA_NUM_EXTRACT_RE =
        Regex("""[0-9０-９〇零一二三四五六七八九十百千万億,]+""")
    private val REPEAT_UNIT_RE = Regex("""([十百千])\1+""")

    private val JA_NUM_DIGITS = mapOf(
        '〇' to 0L, '零' to 0L, '一' to 1L, '二' to 2L, '三' to 3L, '四' to 4L,
        '五' to 5L, '六' to 6L, '七' to 7L, '八' to 8L, '九' to 9L
    )
    private val JA_SMALL_UNITS = mapOf('十' to 10L, '百' to 100L, '千' to 1000L)
    private val JA_BIG_UNITS = mapOf('万' to 10000L, '億' to 100000000L)

    fun hasZeroDropCandidate(text: String?): Boolean {
        if (text.isNullOrEmpty()) return false
        for (m in ZERO_DROP_CANDIDATE_RE.findAll(text)) {
            val digits = m.groupValues[1].replace(",", "")
            val unit = m.groupValues[2]
            if (digits.length == 2) {
                if (unit.isNotEmpty()) return true
                continue
            }
            val v = digits.toLongOrNull() ?: continue
            if (v in 1900L..2099L) continue
            return true
        }
        return false
    }

    private fun normalizeFullWidthDigits(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            if (ch in '０'..'９') sb.append(('0'.code + (ch.code - '０'.code)).toChar())
            else sb.append(ch)
        }
        return sb.toString()
    }

    fun parseJaNumberToken(token: String?): Long? {
        if (token.isNullOrBlank()) return null
        var s = normalizeFullWidthDigits(token).replace(",", "").trim()
        if (s.isEmpty()) return null
        s = REPEAT_UNIT_RE.replace(s, "$1")
        var total = 0L
        var section = 0L
        var numBuf = 0L
        var hasNum = false
        for (ch in s) {
            when {
                ch in '0'..'9' -> {
                    numBuf = numBuf * 10L + (ch - '0')
                    hasNum = true
                }
                ch in JA_NUM_DIGITS -> {
                    numBuf = numBuf * 10L + JA_NUM_DIGITS.getValue(ch)
                    hasNum = true
                }
                ch in JA_SMALL_UNITS -> {
                    val v = if (hasNum) numBuf else 1L
                    section += v * JA_SMALL_UNITS.getValue(ch)
                    numBuf = 0L
                    hasNum = false
                }
                ch in JA_BIG_UNITS -> {
                    section += numBuf
                    if (section == 0L && !hasNum) return null
                    total += section * JA_BIG_UNITS.getValue(ch)
                    section = 0L
                    numBuf = 0L
                    hasNum = false
                }
                else -> return null
            }
        }
        return total + section + numBuf
    }

    fun extractJaNumbersWithUnits(text: String?): List<Long> {
        if (text.isNullOrEmpty()) return emptyList()
        val out = ArrayList<Long>()
        val seen = HashSet<Long>()
        for (m in JA_NUM_EXTRACT_RE.findAll(text)) {
            val tok = m.value
            val hasUnit = tok.any { it == '万' || it == '千' || it == '百' || it == '億' }
            val digitsOnly = normalizeFullWidthDigits(tok).replace(",", "")
            val isLongDigits = digitsOnly.isNotEmpty() && digitsOnly.all { it in '0'..'9' } && digitsOnly.length >= 5
            if (!hasUnit && !isLongDigits) continue
            val v = parseJaNumberToken(tok) ?: continue
            if (v >= 1000L && seen.add(v)) {
                out.add(v)
            }
        }
        return out
    }

    fun isZeroDropped(shortDigits: String, fullDigits: String): Boolean {
        if (shortDigits.isEmpty() || fullDigits.length <= shortDigits.length) return false
        if (shortDigits[0] != fullDigits[0]) return false
        var i = 0
        var j = 0
        while (i < shortDigits.length && j < fullDigits.length) {
            if (shortDigits[i] == fullDigits[j]) {
                i++
                j++
            } else if (fullDigits[j] == '0') {
                j++
            } else {
                return false
            }
        }
        return i == shortDigits.length && j == fullDigits.length
    }

    fun repair(text: String, verifyText: String?): String {
        if (text.isEmpty() || verifyText.isNullOrEmpty()) return text
        val cands = extractJaNumbersWithUnits(verifyText)
        if (cands.isEmpty()) return text
        return ZERO_DROP_CANDIDATE_RE.replace(text) { m ->
            val rawNum = m.groupValues[1]
            val unit = m.groupValues[2]
            val digits = rawNum.replace(",", "")
            if (digits.length == 2 && unit.isEmpty()) return@replace m.value
            val valNum = digits.toLongOrNull()
            if (digits.length == 4 && valNum != null && valNum in 1900L..2099L) {
                return@replace m.value
            }
            val matches = cands.filter { isZeroDropped(digits, it.toString()) }
            if (matches.isEmpty()) return@replace m.value
            val best = matches.minBy { it.toString().length - digits.length }
            val formatted = if (',' in rawNum) {
                String.format(Locale.US, "%,d", best)
            } else {
                best.toString()
            }
            formatted + unit
        }
    }
}
