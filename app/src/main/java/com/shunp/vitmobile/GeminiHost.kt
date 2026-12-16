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
 * - 自作ブラウザー（Brave の作り直し）の中で動く Antigravity（antigravity.google.com の WebAPK）は
 *   com.google.antigravity として扱う。Web の部品には名前（viewId）が無いので、ラベル（文字・説明・ヒント）で見る。
 *   画面に送信ボタン（"Send message"）と、Antigravity だけにあるボタン（"Select model, current: …" など）の
 *   両方がある時だけ（2026-12-06 に実機の画面で確かめた。2026-12-06 駿平さん
 *   「アンチグラビティのアプリも自動で文字が入って送信されるようにしてほしい」）。
 * 部品の名前は 2026-12-02 に実機（Google アプリ・X）の画面で確かめた。
 */
object GeminiHost {
    const val GOOGLE_APP = "com.google.android.googlequicksearchbox"
    const val GEMINI = "com.google.android.apps.bard"
    const val X_APP = "com.twitter.android"
    const val GROK = "ai.x.grok"
    const val ANTIGRAVITY = "com.google.antigravity"
    /** 押すと入力欄が開く、畳まれた帯（AI モードの答えの画面の「質問する」。2026-12-06 実機で確かめた） */
    val COLLAPSED_BARS = listOf("searchbox_aim_search_bar")
    /** ブラウザー Web 版 AI モードの畳まれた入力バー用ラベル */
    val COLLAPSED_BAR_LABELS = listOf("追加の質問", "質問する", "AI モードで質問", "Ask anything", "Ask a follow-up")
    /** WebAPK を動かすブラウザー。WebAPK の画面はこの名前で届く */
    val BROWSERS = listOf("com.brave.browser_shunpei", "com.brave.browser", "com.android.chrome")

    /**
     * byLabel = 部品名ではなくラベル（文字・説明・ヒント）で見る（Web の画面用）。
     * needBoth = 入力欄の印と画面の印の両方が要る（ブラウザーの中のどのサイトでも送ってしまわないように）
     */
    private class Rule(val hosts: List<String>, val target: String, val nodeMarks: List<String>, val screenMarks: List<String>,
                       val byLabel: Boolean = false, val needBoth: Boolean = false) {
        constructor(host: String, target: String, nodeMarks: List<String>, screenMarks: List<String>) :
            this(listOf(host), target, nodeMarks, screenMarks)
        fun hosts(pkg: String?) = hosts.any { it.equals(pkg, ignoreCase = true) }
    }

    private val RULES = listOf(
        Rule(GOOGLE_APP, GEMINI,
            nodeMarks = listOf("assistant_robin", "searchbox_aim_"),
            screenMarks = listOf("assistant_robin", "searchbox_aim_input_fragment")),
        Rule(X_APP, GROK,
            nodeMarks = listOf("GrokNativeChat"),
            screenMarks = listOf("GrokNativeChat")),
        Rule(BROWSERS, ANTIGRAVITY,
            nodeMarks = listOf("Message input", "Send message"),
            screenMarks = listOf("Antigravity", "Select model, current", "Where the agent runs"),
            byLabel = true, needBoth = true),
        // 自作の X アプリ（x.com の WebAPK、Brave の中）の Grok。上に「新しいチャット」、入力欄の下にモード
        // （「ファスト」「エキスパート」など）が並ぶ。2026-12-07 実機の画面で確かめた（駿平さん
        // 「オリジナルXアプリのグロックと喋ってる時も自動送信をオンにして」）
        Rule(BROWSERS, GROK,
            nodeMarks = listOf("新しいチャット", "New chat"),
            screenMarks = listOf("ファスト", "エキスパート", "シンキングした時間", "Fast", "Expert", "Thought for"),
            byLabel = true, needBoth = true),
        // ブラウザー内の Google 検索 AI モード（Web 版）を Gemini として扱う。
        // 通常検索で誤爆しないよう AI モード固有の会話・履歴ラベルと Google 画面印の両方を必須にする（2026-12-12 実機確認）
        Rule(BROWSERS, GEMINI,
            nodeMarks = listOf(
                "AI モードの検索履歴", "AI モードの会話", "AI モードの回答",
                "追加の質問", "AI モードで質問", "Ask a follow-up",
                "AI Mode history", "AI Mode conversation", "AI Mode response"
            ),
            screenMarks = listOf("Google ホームへ", "google.com/search", "Google Home", "画像をアップロード"),
            byLabel = true, needBoth = true),
    )

    fun isBrowserAddressBar(viewId: String?, hint: String?): Boolean {
        val id = viewId?.substringAfterLast('/')?.lowercase().orEmpty()
        if (id == "url_bar" || id == "location_bar" || id == "omnibox" || id == "search_box_text" ||
            id.contains("url_bar") || id.contains("omnibox")) return true
        val h = hint?.lowercase().orEmpty()
        return h.contains("url を入力") || h.contains("urlを入力") || h.contains("search or type")
    }

    fun isBrowserAddressBar(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        val hint = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            node.hintText?.toString()
        } else null
        return isBrowserAddressBar(node.viewIdResourceName, hint)
    }

    /** nodeIds = 入力欄とその親たちの部品名、screenIds = 画面全体の部品名 */
    fun mapPackage(pkg: String?, nodeIds: Sequence<String>, screenIds: Sequence<String> = emptySequence()): String? {
        for (rule in RULES) {
            if (!rule.hosts(pkg)) continue
            val onNode = nodeIds.any { id -> rule.nodeMarks.any { id.contains(it) } }
            if (rule.needBoth) {
                // 入力欄そのものに印が無くても、画面の中に入力欄の印と画面の印の両方があればよい（入力欄を自分で選ぶ時）
                val screenList = screenIds.toList()
                val inputMark = onNode || screenList.any { id -> rule.nodeMarks.any { id.contains(it) } }
                if (inputMark && screenList.any { id -> rule.screenMarks.any { id.contains(it) } }) return rule.target
                continue
            }
            if (onNode) return rule.target
            if (screenIds.any { id -> rule.screenMarks.any { id.contains(it) } }) return rule.target
        }
        return pkg
    }

    fun isHost(pkg: String?): Boolean = RULES.any { it.hosts(pkg) }

    /** node（入力欄、または画面の一番上）から読み替えた名前を返す */
    fun appPackage(pkg: String?, node: AccessibilityNodeInfo?): String? {
        if (node == null) return pkg
        val rules = RULES.filter { it.hosts(pkg) }
        if (rules.isEmpty()) return pkg
        val byLabel = rules.any { it.byLabel }
        return mapPackage(pkg, ancestors(node, byLabel), screen(node, byLabel))
    }

    private fun names(n: AccessibilityNodeInfo, byLabel: Boolean): List<String> {
        val out = ArrayList<String>(4)
        n.viewIdResourceName?.let { out.add(it) }
        if (byLabel) {
            n.text?.toString()?.take(200)?.let { out.add(it) }
            n.contentDescription?.toString()?.take(200)?.let { out.add(it) }
            n.hintText?.toString()?.let { out.add(it) }
            n.paneTitle?.toString()?.let { out.add(it) }
        }
        return out
    }

    private fun ancestors(start: AccessibilityNodeInfo, byLabel: Boolean): Sequence<String> = sequence {
        var n: AccessibilityNodeInfo? = start
        var depth = 0
        while (n != null && depth < 40) {
            yieldAll(names(n, byLabel))
            n = n.parent
            depth++
        }
    }

    private fun screen(start: AccessibilityNodeInfo, byLabel: Boolean): Sequence<String> = sequence {
        var root: AccessibilityNodeInfo = start
        while (true) { root = root.parent ?: break }
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var seen = 0
        val limit = 3000
        while (stack.isNotEmpty() && seen < limit) {
            val n = stack.removeLast()
            seen++
            yieldAll(names(n, byLabel))
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
        }
    }
}
