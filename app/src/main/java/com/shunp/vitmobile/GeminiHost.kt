package com.shunp.vitmobile

import android.view.accessibility.AccessibilityNodeInfo

/**
 * ほかのアプリの中で動く AI チャットを、自動送信の一覧の名前に読み替える。
 *
 * - Gemini は Google アプリ（googlequicksearchbox）の中で動く。画面に assistant_robin_… の部品がある時だけ
 *   Gemini（com.google.android.apps.bard）として扱う（2026-12-02 駿平さん「ジェミニで自動送信されないな。アプリ登録してるんだけど」）。
 * - Google アプリの AI モード（入力欄が searchbox_aim_…）も Gemini と同じ扱い。ふつうの Google 検索の欄では送らない
 *   （2026-12-02 駿平さん「Google GeminiのAIモード、検索画面のところでも自動で入力して送信されるように」）。
 * - X の中の Grok（画面が GrokNativeChat）は Grok アプリ（ai.x.grok）として扱う。X の投稿・DM では送らない
 *   （同日「Xアプリの中のグロックと喋ってるときも自動入力自動送信」）。
 * 部品の名前は 2026-12-02 に実機（Google アプリ・X）の画面で確かめた。
 */
object GeminiHost {
    const val GOOGLE_APP = "com.google.android.googlequicksearchbox"
    const val GEMINI = "com.google.android.apps.bard"
    const val X_APP = "com.twitter.android"
    const val GROK = "ai.x.grok"

    private class Rule(val host: String, val target: String, val nodeMarks: List<String>, val screenMarks: List<String>)

    private val RULES = listOf(
        Rule(GOOGLE_APP, GEMINI,
            nodeMarks = listOf("assistant_robin", "searchbox_aim_"),
            screenMarks = listOf("assistant_robin", "searchbox_aim_input_fragment")),
        Rule(X_APP, GROK,
            nodeMarks = listOf("GrokNativeChat"),
            screenMarks = listOf("GrokNativeChat")),
    )

    /** nodeIds = 入力欄とその親たちの部品名、screenIds = 画面全体の部品名 */
    fun mapPackage(pkg: String?, nodeIds: Sequence<String>, screenIds: Sequence<String> = emptySequence()): String? {
        val rule = RULES.firstOrNull { it.host.equals(pkg, ignoreCase = true) } ?: return pkg
        if (nodeIds.any { id -> rule.nodeMarks.any { id.contains(it) } }) return rule.target
        if (screenIds.any { id -> rule.screenMarks.any { id.contains(it) } }) return rule.target
        return pkg
    }

    /** node（入力欄、または画面の一番上）から読み替えた名前を返す */
    fun appPackage(pkg: String?, node: AccessibilityNodeInfo?): String? {
        if (node == null || RULES.none { it.host.equals(pkg, ignoreCase = true) }) return pkg
        return mapPackage(pkg, ancestors(node), screen(node))
    }

    private fun ancestors(start: AccessibilityNodeInfo): Sequence<String> = sequence {
        var n: AccessibilityNodeInfo? = start
        var depth = 0
        while (n != null && depth < 40) {
            n.viewIdResourceName?.let { yield(it) }
            n = n.parent
            depth++
        }
    }

    private fun screen(start: AccessibilityNodeInfo): Sequence<String> = sequence {
        var root: AccessibilityNodeInfo = start
        while (true) { root = root.parent ?: break }
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var seen = 0
        while (stack.isNotEmpty() && seen < 600) {
            val n = stack.removeLast()
            seen++
            n.viewIdResourceName?.let { yield(it) }
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
        }
    }
}
