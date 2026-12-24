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
        val editable: Boolean,
        val hasLabel: Boolean = false
    )

    data class BeforeSpot(
        val key: String,
        val bounds: Box,
        val enabled: Boolean,
        val hasLabel: Boolean
    )

    enum class PickReason { BY_LABEL, APPEARED, GUESS }

    data class PickResult(
        val candidate: SendCandidate,
        val reason: PickReason
    )

    const val BROWSER_MOVED_RETAP_COOLDOWN_MS = 450L
    const val APP_RETAP_COOLDOWN_MS = 350L
    const val MAX_BROWSER_RETAPS = 1

    private val SEND_JA_WORDS = listOf("送信", "送る", "投稿", "返信", "メッセージを送")
    private val SEND_ICON_WORDS = listOf("arrow_up", "arrow up", "up arrow", "paper_plane", "paper plane")
    private val SEND_EN_REGEX = Regex("(^|[^a-z])(send|submit|post|reply)([^a-z]|$)")

    val SEND_WORDS = listOf("送信", "送る", "投稿", "返信", "メッセージを送", "send", "submit", "post", "reply")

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
        "クレジットカード", "支払い方法", "お支払い", "password", "パスワード",
        // 展開・縮小系（Sakana AI の「入力欄を広げる」誤爆防止）
        "広げる", "入力欄を戻す", "元に戻す", "拡大", "縮小", "全画面", "最大化",
        "折りたた", "たたむ", "展開", "expand", "collapse", "fullscreen", "full screen",
        "maximize", "minimize", "shrink", "resize",
        // 入力補助・ツール・非送信系
        "絵文字", "emoji", "スタンプ", "sticker", "ギャラリー", "gallery", "写真", "photo",
        "追加", "add context", "プラス", "plus", "新規", "作成", "create", "保存", "save",
        "チェックリスト", "モデル", "model", "ツール", "tools", "録音", "record",
        "音声入力", "voice mode", "通話", "call", "翻訳", "translate",
        "削除", "delete", "remove", "取り消", "undo", "redo",
        "設定", "setting", "ヘルプ", "help", "お知らせ", "通知", "notification",
        "戻る", "back", "進む", "forward",
        "検索モード", "web検索", "web search", "deep research",
        "思考", "thinking", "reasoning", "リサーチ", "research",
        "キャンバス", "canvas", "追加の質問", "質問を入力"
    )

    fun isSendLabel(label: String): Boolean {
        val norm = label.trim().lowercase()
        if (norm.isEmpty() || norm.length > 40) return false
        if (isBadLabel(norm)) return false
        if (SEND_JA_WORDS.any { norm.contains(it) }) return true
        if (SEND_ICON_WORDS.any { norm.contains(it) }) return true
        return SEND_EN_REGEX.containsMatchIn(norm)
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

    /**
     * 実タップが「貼り付けました」トースト等に吸われて 600ms 後も文字が残っているとき、
     * DOM ACTION_CLICK による1回限りの救出を許可してよいか判定する。
     * 元々送信ラベルがあったボタンでラベルが消えた場合や、停止ボタン出現・文字消去時は Cancel 誤爆防止のため禁止し、
     * 元々無ラベル（APPEARED/GUESS）だったボタンは文字が未送信のまま残っていて停止ボタンも無い時だけ救出する。
     */
    fun shouldAllowFallbackClick(
        initialHadSendLabel: Boolean,
        currentHasSendLabel: Boolean,
        currentHasBadLabel: Boolean,
        hasNearbyStopOrCancelButton: Boolean,
        inputStillHasText: Boolean
    ): Boolean {
        if (!inputStillHasText || currentHasBadLabel || hasNearbyStopOrCancelButton) return false
        if (initialHadSendLabel && !currentHasSendLabel) return false
        return true
    }

    /**
     * リタップ時に同じ spotKey を持つボタン候補が複数ある場合、前回タップ座標に最も近いものを選ぶ。
     * 無ラベル候補（!hasSendLabel）は 48dp 以内の近傍のみ同一ボタンとみなし、左下の「＋」や上部メニュー誤爆を防ぐ。
     */
    fun pickClosestRetapIndex(
        candidates: List<Pair<Box, Boolean>>,
        prevButtonBounds: Box?,
        density: Float
     ): Int? {
        if (candidates.isEmpty()) return null
        if (prevButtonBounds == null || prevButtonBounds.isEmpty) {
            return candidates.withIndex()
                .filter { it.value.second && !it.value.first.isEmpty }
                .maxByOrNull { it.value.first.centerY() }
                ?.index
        }
        val maxUnlabelledDistPx = (density * 48f).toInt()
        var bestIdx: Int? = null
        var bestDist = Int.MAX_VALUE
        for ((idx, pair) in candidates.withIndex()) {
            val (box, hasSendLbl) = pair
            if (box.isEmpty) continue
            val dist = kotlin.math.abs(box.centerX() - prevButtonBounds.centerX()) +
                kotlin.math.abs(box.centerY() - prevButtonBounds.centerY())
            if (!hasSendLbl && dist > maxUnlabelledDistPx) continue
            if (dist < bestDist) {
                bestDist = dist
                bestIdx = idx
            }
        }
        return bestIdx
    }

    internal fun isNewlyEnabled(
        c: SendCandidate,
        beforeSpots: List<BeforeSpot>,
        beforeEnabledKeys: Set<String>,
        density: Float,
        screenHeight: Int
    ): Boolean {
        if (beforeSpots.isNotEmpty()) {
            if (c.hasLabel) {
                return beforeSpots.none { it.enabled && it.key == c.key }
            }
            val tol = (density * 36f).toInt()
            return beforeSpots.none { b ->
                if (!b.enabled || b.hasLabel) return@none false
                val dx = kotlin.math.abs(b.bounds.centerX() - c.bounds.centerX())
                val dy = kotlin.math.abs(b.bounds.centerY() - c.bounds.centerY())
                val dBottom = kotlin.math.abs((screenHeight - b.bounds.bottom) - (screenHeight - c.bounds.bottom))
                dx <= tol && (dy <= tol || dBottom <= tol)
            }
        }
        return beforeEnabledKeys.isNotEmpty() && c.key !in beforeEnabledKeys
    }

    internal fun scoreSendCandidate(c: SendCandidate, ir: Box, density: Float): Int {
        val b = c.bounds
        var score = b.bottom * 3 + b.right * 2
        if (b.centerY() >= ir.bottom - (density * 36f).toInt()) {
            score += 300
        } else if (b.centerY() < ir.top) {
            score -= 500
        }
        val minIcon = (density * 22f).toInt()
        val maxIcon = (density * 76f).toInt()
        val w = b.width
        val h = b.height
        val minDim = minOf(w, h)
        val maxDim = maxOf(w, h)
        if (w in minIcon..maxIcon && h in minIcon..maxIcon && maxDim * 10 <= minDim * 18) {
            score += 200
        }
        return score
    }

    fun pick(
        inputBounds: Box?,
        candidates: List<SendCandidate>,
        beforeEnabledKeys: Set<String>,
        density: Float,
        screenHeight: Int,
        allowGuess: Boolean
    ): SendCandidate? = pickWithReason(
        inputBounds = inputBounds,
        candidates = candidates,
        beforeEnabledKeys = beforeEnabledKeys,
        density = density,
        screenHeight = screenHeight,
        allowGuess = allowGuess
    )?.candidate

    fun pickWithReason(
        inputBounds: Box?,
        candidates: List<SendCandidate>,
        beforeEnabledKeys: Set<String>,
        density: Float,
        screenHeight: Int,
        allowGuess: Boolean,
        beforeSpots: List<BeforeSpot> = emptyList(),
        allowAppearedUnlabelled: Boolean = true
    ): PickResult? {
        val minDimPx = (density * 14f).toInt()
        val valid = candidates.filter {
            it.visible && it.enabled && !it.editable && !it.hasBadLabel && !it.bounds.isEmpty &&
                (it.hasSendLabel || (it.bounds.width >= minDimPx && it.bounds.height >= minDimPx))
        }
        val hasInput = inputBounds != null && !inputBounds.isEmpty
        if (!hasInput) {
            val minY = (screenHeight * 0.25f).toInt()
            val maxW = (density * 120f).toInt()
            return valid
                .filter { it.hasSendLabel && it.bounds.centerY() > minY && it.bounds.width <= maxW }
                .maxByOrNull { it.bounds.centerY() }
                ?.let { PickResult(it, PickReason.BY_LABEL) }
        }

        val ir = inputBounds!!
        val topBand = (density * 48f).toInt()
        val bottomBand = (density * 140f).toInt()
        val maxW = maxOf((ir.width * 0.6f).toInt(), (density * 72f).toInt())
        val unlabelledMaxW = (density * 104f).toInt()
        val rightHalfMinX = maxOf(ir.centerX(), ir.left + (ir.width * 0.45f).toInt())
        val isTallInput = ir.height >= (density * 72f).toInt()
        val upperHalfCutoffY = ir.top + (ir.height * 0.45f).toInt()

        fun nearInput(b: Box): Boolean =
            b.centerY() in (ir.top - topBand)..(ir.bottom + bottomBand) && b.width <= maxW

        // 1) 「送信」系ラベルがあり、入力欄の近傍にあるボタン（スコア最大）
        valid
            .filter { it.hasSendLabel && nearInput(it.bounds) }
            .maxByOrNull { scoreSendCandidate(it, ir, density) }
            ?.let { return PickResult(it, PickReason.BY_LABEL) }

        // 2) 文字挿入前には押せなかったが、挿入後に新しく押せるようになったボタン
        // 無ラベルの「広げる」系ボタン誤爆を防ぐため、複数行入力欄の上半分を完全除外し、
        // 座標照合（BeforeSpot）で左側既存ボタンと右下の無ラベル送信ボタンを区別する。
        val sameRowOrBelowMinY = ir.top - (density * 12f).toInt()
        if (beforeSpots.isNotEmpty() || beforeEnabledKeys.isNotEmpty()) {
            val appeared = valid.filter { c ->
                val b = c.bounds
                if (!isNewlyEnabled(c, beforeSpots, beforeEnabledKeys, density, screenHeight)) return@filter false
                if (!nearInput(b) || b.centerY() < sameRowOrBelowMinY) return@filter false
                if (c.hasSendLabel) return@filter true
                allowAppearedUnlabelled &&
                    b.width <= unlabelledMaxW &&
                    b.height <= unlabelledMaxW &&
                    b.centerX() >= rightHalfMinX &&
                    !(isTallInput && b.centerY() < upperHalfCutoffY)
            }
            appeared.maxByOrNull { scoreSendCandidate(it, ir, density) }
                ?.let { return PickResult(it, PickReason.APPEARED) }
        }

        if (!allowGuess) return null

        // 3) 最後の1回だけ: 入力欄の同じ行の右端、または直下ツールバー右端のコンパクトなボタン
        val rowPad = (density * 12f).toInt()
        val rightEdgePad = (density * 24f).toInt()
        val guessBottomBand = (density * 92f).toInt()
        val minGuessPx = (density * 20f).toInt()
        val maxGuessW = (density * 96f).toInt()
        val maxGuessH = (density * 88f).toInt()
        val toolbarRightMinX = maxOf(ir.centerX(), ir.right - (density * 64f).toInt())
        return valid.filter { c ->
            val b = c.bounds
            if (b.width !in minGuessPx..maxGuessW || b.height !in minGuessPx..maxGuessH) return@filter false
            if (isTallInput && b.centerY() < upperHalfCutoffY) return@filter false
            val sameRowRight = b.centerY() in (ir.top - rowPad)..(ir.bottom + rowPad) &&
                b.centerX() >= ir.right - rightEdgePad
            val toolbarRight = b.centerY() in ir.bottom..(ir.bottom + guessBottomBand) &&
                b.centerX() >= toolbarRightMinX
            sameRowRight || toolbarRight
        }.maxByOrNull { scoreSendCandidate(it, ir, density) }
            ?.let { PickResult(it, PickReason.GUESS) }
    }
}
