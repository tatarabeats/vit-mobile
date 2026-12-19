package com.shunp.vitmobile

/**
 * 送信ボタン候補の座標・ラベル判定（Android 非依存の純粋 Kotlin）。
 * 入力欄の上方向にある無関係なボタンや高さ 0px の遷移中ノードの誤タップを防ぐ。
 */
object SendButtonMatcher {
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        val isEmpty: Boolean get() = width <= 0 || height <= 0
        fun centerX(): Int = (left + right) / 2
        fun centerY(): Int = (top + bottom) / 2
    }

    data class SendCandidate(
        val key: String,
        val bounds: Box,
        val hasSendLabel: Boolean,
        val hasBadLabel: Boolean,
        val enabled: Boolean,
        val visible: Boolean,
        val editable: Boolean
    )

    const val BROWSER_MOVED_RETAP_COOLDOWN_MS = 450L
    const val APP_RETAP_COOLDOWN_MS = 350L
    const val MAX_BROWSER_RETAPS = 1

    val SEND_WORDS = listOf("送信", "送る", "send", "submit", "post", "reply")

    val STOP_OR_CANCEL_WORDS = listOf(
        "cancel", "キャンセル", "中断", "中止", "abort", "interrupt",
        "生成を停止", "stop generating", "停止する", "stop", "停止"
    )

    val NOT_SEND_WORDS = listOf(
        "voice", "mic", "音声", "マイク", "dictat", "stop", "停止",
        "cancel", "キャンセル", "中断", "中止", "abort", "interrupt",
        "生成を停止", "stop generating", "停止する",
        "attach", "添付", "feedback",
        "消去", "クリア", "clear", "url", "編集", "edit", "コピー", "copy",
        "アップロード", "upload", "画像", "image", "カメラ", "camera", "ファイル", "file",
        "メニュー", "menu", "新しいタブ", "new tab", "閉じる", "close", "履歴", "history",
        "スクロール", "scroll", "その他のオプション", "more options", "オプション", "回答に関する",
        "google account", "google アカウント", "アカウント", "account", "検索をクリア", "音声で検索",
        "共有", "share", "高評価", "低評価", "thumbs", "like", "dislike",
        "新しいチャット", "new chat", "ホーム", "home", "ログイン", "sign in", "サインイン",
        "さらに表示", "show more",
        "selector", "preset", "permissions", "select model", "where the agent runs", "current:",
        "保存した住所", "保存された住所", "住所を表示", "saved address", "autofill",
        "クレジットカード", "支払い方法", "お支払い", "password", "パスワード"
    )

    fun isSendLabel(label: String): Boolean {
        val norm = label.trim().lowercase()
        if (norm.isEmpty() || norm.length > 40) return false
        if (isBadLabel(norm)) return false
        return SEND_WORDS.any { norm.contains(it) }
    }

    fun isStopOrCancelLabel(label: String): Boolean {
        val norm = label.trim().lowercase()
        if (norm.isEmpty() || norm.length > 40) return false
        return STOP_OR_CANCEL_WORDS.any { norm.contains(it) }
    }

    fun isBadLabel(label: String): Boolean {
        val norm = label.lowercase()
        return NOT_SEND_WORDS.any { norm.contains(it) }
    }

    /**
     * 初回タップ後にまだ文字が残っているとき、同じボタンを再タップしてよいか判定する。
     * ブラウザー（WebUI）では送信直後に同一座標のボタンが「キャンセル / 停止」へ切り替わるため、
     * 座標がほぼ同じ位置なら再タップを物理的に禁止する。
     */
    fun shouldAllowRetap(
        isBrowser: Boolean,
        prevButtonBounds: Box?,
        currentButtonBounds: Box?,
        currentButtonHasSendLabel: Boolean,
        currentButtonHasBadLabel: Boolean,
        hasNearbyStopOrCancelButton: Boolean,
        elapsedSinceTapMs: Long,
        retapCount: Int,
        density: Float
    ): Boolean {
        if (currentButtonHasBadLabel || hasNearbyStopOrCancelButton) return false
        if (isBrowser) {
            if (retapCount >= MAX_BROWSER_RETAPS) return false
            if (!currentButtonHasSendLabel) return false
            if (prevButtonBounds == null || prevButtonBounds.isEmpty ||
                currentButtonBounds == null || currentButtonBounds.isEmpty
            ) {
                return false
            }
            val movedPx = kotlin.math.abs(currentButtonBounds.centerY() - prevButtonBounds.centerY()) +
                kotlin.math.abs(currentButtonBounds.centerX() - prevButtonBounds.centerX())
            val minMovePx = (density * 40f).toInt()
            if (movedPx < minMovePx) return false
            return elapsedSinceTapMs >= BROWSER_MOVED_RETAP_COOLDOWN_MS
        }
        return elapsedSinceTapMs >= APP_RETAP_COOLDOWN_MS
    }

    fun pick(
        inputBounds: Box?,
        candidates: List<SendCandidate>,
        beforeEnabledKeys: Set<String>,
        density: Float,
        screenHeight: Int,
        allowGuess: Boolean
    ): SendCandidate? {
        val valid = candidates.filter {
            it.visible && it.enabled && !it.editable && !it.hasBadLabel && !it.bounds.isEmpty
        }
        val hasInput = inputBounds != null && !inputBounds.isEmpty
        if (!hasInput) {
            val minY = (screenHeight * 0.25f).toInt()
            val maxW = (density * 120f).toInt()
            return valid
                .filter { it.hasSendLabel && it.bounds.centerY() > minY && it.bounds.width <= maxW }
                .maxByOrNull { it.bounds.centerY() }
        }

        val ir = inputBounds!!
        val topBand = (density * 48f).toInt()
        val bottomBand = (density * 140f).toInt()
        val maxW = maxOf((ir.width * 0.6f).toInt(), (density * 72f).toInt())
        val unlabelledMaxW = (density * 104f).toInt()
        val rightHalfMinX = maxOf(ir.centerX(), ir.left + (ir.width * 0.45f).toInt())

        fun nearInput(b: Box): Boolean =
            b.centerY() in (ir.top - topBand)..(ir.bottom + bottomBand) && b.width <= maxW

        // 1) 「送信」系ラベルがあり、入力欄の近傍にあるボタン（最も下）
        val byLabel = valid
            .filter { it.hasSendLabel && nearInput(it.bounds) }
            .maxByOrNull { it.bounds.centerY() }
        if (byLabel != null) return byLabel

        // 2) 文字挿入前には押せなかったが、挿入後に新しく押せるようになったボタン
        // ラベル無しの幅広カード/左側チップ（例: 08:51:21 552px desc=null）を誤タップしないよう幅と右側位置を絞る
        val sameRowOrBelowMinY = ir.top - (density * 12f).toInt()
        if (beforeEnabledKeys.isNotEmpty()) {
            val appeared = valid.filter {
                it.key !in beforeEnabledKeys &&
                    nearInput(it.bounds) &&
                    it.bounds.centerY() >= sameRowOrBelowMinY &&
                    (it.hasSendLabel || (it.bounds.width <= unlabelledMaxW && it.bounds.centerX() >= rightHalfMinX))
            }
            appeared.maxByOrNull { it.bounds.right * 4 + it.bounds.bottom }?.let { return it }
        }

        if (!allowGuess) return null

        // 3) 最後の1回だけ: 入力欄の同じ行の右端、または直下ツールバー右端の小さいボタン
        val rowPad = (density * 12f).toInt()
        val rightEdgePad = (density * 24f).toInt()
        val toolbarRightMinX = maxOf(ir.centerX(), ir.right - (density * 64f).toInt())
        return valid.filter { c ->
            val b = c.bounds
            if (b.width > unlabelledMaxW) return@filter false
            val sameRowRight = b.centerY() in (ir.top - rowPad)..(ir.bottom + rowPad) &&
                b.centerX() >= ir.right - rightEdgePad
            val toolbarRight = b.centerY() in ir.bottom..(ir.bottom + bottomBand) &&
                b.centerX() >= toolbarRightMinX
            sameRowRight || toolbarRight
        }.maxByOrNull { it.bounds.right * 4 + it.bounds.bottom }
    }
}
