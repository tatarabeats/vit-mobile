package com.shunp.vitmobile

import android.view.accessibility.AccessibilityNodeInfo

/**
 * Gemini は Google アプリ（com.google.android.googlequicksearchbox）の中で動く。
 * 自動送信の一覧には Gemini（com.google.android.apps.bard）で登録してあるので、
 * Google アプリの中でも Gemini の画面（部品の名前が assistant_robin_…）の時だけ Gemini として扱う。
 * ふつうの Google 検索の欄では自動送信しない（2026-12-02 駿平さん「ジェミニで自動送信されないな。アプリ登録してるんだけど」）。
 */
object GeminiHost {
    const val GOOGLE_APP = "com.google.android.googlequicksearchbox"
    const val GEMINI = "com.google.android.apps.bard"
    private const val MARK = "assistant_robin"

    fun mapPackage(pkg: String?, viewIds: Sequence<String>): String? {
        if (!pkg.equals(GOOGLE_APP, ignoreCase = true)) return pkg
        return if (viewIds.any { it.contains(MARK) }) GEMINI else pkg
    }

    /** node（入力欄）か、その画面のどこかに Gemini の部品があれば Gemini の名前を返す */
    fun appPackage(pkg: String?, node: AccessibilityNodeInfo?): String? {
        if (node == null || !pkg.equals(GOOGLE_APP, ignoreCase = true)) return pkg
        return mapPackage(pkg, ids(node))
    }

    private fun ids(start: AccessibilityNodeInfo): Sequence<String> = sequence {
        start.viewIdResourceName?.let { yield(it) }
        // 入力欄から上へたどり、画面の一番上から部品の名前を見る（最大 400 個）
        var root: AccessibilityNodeInfo = start
        while (true) { root = root.parent ?: break }
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var seen = 0
        while (stack.isNotEmpty() && seen < 400) {
            val n = stack.removeLast()
            seen++
            n.viewIdResourceName?.let { yield(it) }
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
        }
    }
}
