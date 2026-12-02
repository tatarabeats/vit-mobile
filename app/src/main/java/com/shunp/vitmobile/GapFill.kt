package com.shunp.vitmobile

/**
 * Whisper が長い録音の途中（間を置いた後など）の声を書き起こさずに飛ばした所を見つける。
 *
 * 2026-12-02 駿平さん「結構いっぱい喋ったんだけど、後半の部分が完全にカットされてて」:
 * 17:07〜17:10 の約3分の録音が 371 字で返り、VIT 側の区間フィルタは何も捨てていなかった
 * （Whisper が返さなかった）。Whisper が間の後の声を飛ばすのは OpenAI の掲示板でも報告がある。
 *
 * Whisper の区間（start〜end 秒）で覆われていない所のうち、録音中に取った音の大きさ（100ms ごと）で
 * 声が十分ある所を返す。呼び出し側はその所だけを切り出して送り直す。
 * Android 依存なし。単体テストから直接叩ける。
 */
object GapFill {
    data class Span(val start: Double, val end: Double)

    /** これより短い隙間は見ない（区間どうしの普通の切れ目） */
    const val MIN_GAP_SEC = 2.0
    /** 隙間の中の声がこれ以上ある時だけ送り直す */
    const val MIN_VOICED_SEC = 0.8
    /** 切り出す時に、声の前後に足す余白 */
    const val PAD_SEC = 0.5
    const val MAX_GAPS = 8

    fun findGaps(
        segments: List<Span>,
        durationSec: Double,
        amps: List<Int>,
        threshold: Int = VoiceGate.voicedThreshold(amps),
    ): List<Span> {
        if (durationSec <= 0 || amps.isEmpty()) return emptyList()
        val frame = durationSec / amps.size
        // 覆われている所をまとめる
        val covered = ArrayList<Span>()
        for (s in segments.filter { it.end > it.start }.sortedBy { it.start }) {
            val last = covered.lastOrNull()
            if (last != null && s.start <= last.end) covered[covered.lastIndex] = Span(last.start, maxOf(last.end, s.end))
            else covered.add(s)
        }
        val holes = ArrayList<Span>()
        var cursor = 0.0
        for (c in covered) {
            if (c.start - cursor >= MIN_GAP_SEC) holes.add(Span(cursor, c.start))
            cursor = maxOf(cursor, c.end)
        }
        if (durationSec - cursor >= MIN_GAP_SEC) holes.add(Span(cursor, durationSec))

        val out = ArrayList<Span>()
        for (h in holes) {
            var first = -1.0
            var last = -1.0
            var voiced = 0
            for (i in amps.indices) {
                val t = (i + 0.5) * frame
                if (t < h.start || t > h.end) continue
                if (amps[i] > threshold) {
                    voiced++
                    if (first < 0) first = t
                    last = t
                }
            }
            if (voiced * frame < MIN_VOICED_SEC) continue
            out.add(Span(maxOf(h.start, first - PAD_SEC), minOf(h.end, last + PAD_SEC)))
            if (out.size >= MAX_GAPS) break
        }
        return out
    }

    /** 区間の文と送り直した文を、時刻の順につなぐ */
    fun merge(pieces: List<Pair<Double, String>>): String =
        pieces.sortedBy { it.first }.joinToString("") { it.second.trim() }.trim()
}
