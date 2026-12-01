package com.shunp.vitmobile

/**
 * Whisper が prompt（直前の発言の終わり＋辞書の言葉）をそのまま書き出した所を捨てる。
 *
 * 2026-11-23 駿平さん「長文喋った後、辞書登録した単語をただ羅列して勝手に貼り付けられるみたいなのが、結構頻発してる」:
 * 履歴に「…イメージしてるね。grok、グロック、キオクシア、ミルトコ」「…どうにかして。 grok、グロック、キオクシア、ミルトコ」。
 * 雑音だけの音（3秒）を今の prompt で送ると、Whisper が「グロック、キオクシア、ミルトコ」を
 * no_speech 0.02・avg_logprob -0.36（自信あり）で返すのを実測で確かめた。今までの区間フィルタでは落ちない。
 * 辞書の言葉が1つだけの区間は、本当に言った可能性があるので残す。
 */
object PromptEcho {
    private val SEP = Regex("[、,，。.．・\\s]+")

    private fun norm(s: String) = s.replace(SEP, "")

    private fun words(dictWords: List<String>) =
        dictWords.map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    /** 区間の文が、辞書の言葉2つ以上を区切りで並べただけ、または prompt の一部（6文字以上）をそのまま写した物なら true */
    fun isEcho(segText: String, dictWords: List<String>, prompt: String?): Boolean {
        val body = norm(segText)
        if (body.isEmpty()) return false
        val dict = words(dictWords)
        val tokens = segText.split(SEP).filter { it.isNotEmpty() }
        if (tokens.size >= 2 && tokens.all { it in dict }) return true
        if (prompt != null && body.length >= 6 && norm(prompt).contains(body)) return true
        return false
    }

    /**
     * 文のどこにあっても、辞書の言葉を辞書の順のまま2つ以上「、」で並べた所（prompt の写し）を消す。
     * 2026-12-01 駿平さん「単語リストに入れたやつをランダムなタイミングで貼り付けるのほんとやめてほしい。特にスマホ」:
     * 0.9.87 の後も履歴に「…大丈夫だわ、それは。grok、グロック、キオクシア、ミルトコみんなが君を…」
     * 「…必要ないよ。 grok、グロック、キオクシア、ミルトコ明日どんな感じで…」。文末ではなく文の途中に、
     * 次の本文とくっついて出ていたので、文末だけを切る stripTrailing では消えなかった。
     * 本当に言った「ミルトコ、キオクシアは会社」のような物を消さないよう、並びの前は文頭か区切りに限り、
     * 言葉は辞書に書いた順に続いている時だけ消す。
     */
    fun stripList(text: String, dictWords: List<String>): String {
        val order = dictWords.map { it.trim() }.filter { it.isNotEmpty() }
        if (order.size < 2) return text
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val atBoundary = i == 0 || SEP.matches(text[i - 1].toString())
            var runEnd = -1
            if (atBoundary) {
                for (k in order.indices) {
                    if (!text.startsWith(order[k], i)) continue
                    var pos = i + order[k].length
                    var idx = k
                    var count = 1
                    var lastEnd = pos
                    while (idx + 1 < order.size) {
                        var p = pos
                        while (p < text.length && text[p] in "、,， 　") p++
                        if (p == pos || !text.startsWith(order[idx + 1], p)) break
                        idx++; count++
                        pos = p + order[idx].length
                        lastEnd = pos
                    }
                    if (count >= 2 && lastEnd > runEnd) runEnd = lastEnd
                }
            }
            if (runEnd > 0) {
                // 前に付いた空白と、後ろに続く「、」・空白も一緒に消す
                while (sb.isNotEmpty() && sb.last().isWhitespace()) sb.setLength(sb.length - 1)
                i = runEnd
                while (i < text.length && text[i] in "、,， 　") i++
                continue
            }
            sb.append(text[i]); i++
        }
        return sb.toString().trim()
    }

    /** 以前の名前（文末の並びを切る）。今は stripList で文のどこでも消す */
    fun stripTrailing(text: String, dictWords: List<String>): String = stripList(text, dictWords)
}
