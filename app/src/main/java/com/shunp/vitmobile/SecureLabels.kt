package com.shunp.vitmobile

import android.content.Context

/** カード・銀行アプリ（Prefs の一覧）のアプリ名から、ホーム画面で押されたアイコンを見分ける */
object SecureLabels {
    /** ホーム画面のアプリ（押したアイコンの文字がこの名前で届く） */
    val LAUNCHERS = setOf(
        "com.sec.android.app.launcher", // Galaxy の One UI ホーム
        "com.google.android.apps.nexuslauncher",
        "com.android.launcher3",
    )

    private var cacheKey: String? = null
    private var cache: Map<String, String> = emptyMap()

    /** アプリ名 → パッケージ。一覧が変わった時だけ作り直す */
    private fun labels(ctx: Context): Map<String, String> {
        val list = Prefs.getSecureAppPackages(ctx)
        if (list == cacheKey) return cache
        val pm = ctx.packageManager
        val out = HashMap<String, String>()
        for (pkg in list.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }) {
            try {
                val label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                if (label.isNotBlank()) out[label] = pkg
            } catch (_: Exception) { /* 入っていないアプリ */ }
        }
        cacheKey = list
        cache = out
        return out
    }

    fun match(ctx: Context, texts: List<String>): String? = match(labels(ctx), texts)

    /**
     * texts = 押した部品の文字・説明。ホーム画面の説明は「Vpass」や「Vpass, 新着通知 1件」のように
     * アプリ名の後に付け足しがあることがあるので、先頭がアプリ名で、その後が区切り文字の時も一致とする。
     */
    fun match(labels: Map<String, String>, texts: List<String>): String? {
        for (raw in texts) {
            val t = raw.trim()
            if (t.isEmpty()) continue
            labels[t]?.let { return it }
            for ((label, pkg) in labels) {
                if (t.length > label.length && t.startsWith(label) && t[label.length] in ",、 （(\n") return pkg
            }
        }
        return null
    }
}
